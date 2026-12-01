package com.vidgrab.app

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Checks the latest GitHub release of the app's own repo and offers an in-app update (Android APK). */
object Updater {
    private const val API = "https://api.github.com/repos/AhmedDevX/vidgrab/releases/latest"
    private var checked = false

    class Release(val tag: String, val pageUrl: String, val apkUrl: String?, val apkSize: Long)

    /** Numbers in a version string, so "v1.2.3" -> [1, 2, 3]. */
    fun parts(v: String): List<Int> = Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()

    fun isNewer(latest: String, current: String): Boolean {
        val a = parts(latest); val b = parts(current)
        if (a.isEmpty() || b.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The asset suffix matching this phone's main ABI, or null (e.g. x86 emulators). */
    fun apkSuffix(abis: Array<String>): String? {
        val first = abis.firstOrNull() ?: return null
        return when {
            first.startsWith("arm64") -> "phone-64bit.apk"
            first.startsWith("armeabi") -> "phone-32bit.apk"
            else -> null
        }
    }

    /** Result of one check: a release, or an error kind (OFFLINE, RATE_LIMIT, OTHER). */
    class Fetch(val rel: Release?, val err: Int)
    const val ERR_NONE = 0
    const val ERR_OFFLINE = 1
    const val ERR_RATE = 2
    const val ERR_OTHER = 3

    private fun fetchLatest(): Fetch = try {
        val c = (URL(API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "VidGrab-app")
        }
        val code = c.responseCode
        if (code == 403 || code == 429) Fetch(null, ERR_RATE)
        else if (code != 200) Fetch(null, ERR_OTHER) else {
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val suffix = apkSuffix(Build.SUPPORTED_ABIS)
            var url: String? = null; var size = 0L
            val assets = j.optJSONArray("assets")
            if (assets != null && suffix != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(suffix)) { url = a.optString("browser_download_url"); size = a.optLong("size") }
            }
            Fetch(Release(j.optString("tag_name"), j.optString("html_url"), url, size), ERR_NONE)
        }
    } catch (_: java.net.UnknownHostException) { Fetch(null, ERR_OFFLINE)
    } catch (_: java.net.SocketTimeoutException) { Fetch(null, ERR_OFFLINE)
    } catch (_: java.net.ConnectException) { Fetch(null, ERR_OFFLINE)
    } catch (_: Exception) { Fetch(null, ERR_OTHER) }

    private fun currentVersion(act: AppCompatActivity) =
        try { act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }

    private fun offer(act: AppCompatActivity, rel: Release, current: String) {
        GlassDialog.build(
            act, act.getString(R.string.update_title),
            act.getString(R.string.update_message, rel.tag, "v$current"),
            act.getString(R.string.update_btn), { startUpdate(act, rel) },
            act.getString(R.string.update_later), null,
            badge = R.drawable.ic_download,
        ).dialog.show()
    }

    /** Settings > Check for updates: always answers (newer version, latest version, or what went wrong). */
    fun checkNow(act: AppCompatActivity, button: TextView?) {
        val old = button?.text
        button?.isEnabled = false; button?.text = act.getString(R.string.update_checking)
        act.lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) { fetchLatest() }
            button?.isEnabled = true; button?.text = old
            if (act.isFinishing || act.isDestroyed) return@launch
            val current = currentVersion(act)
            val rel = f.rel
            if (rel == null || rel.tag.isEmpty()) {
                val msg = when (f.err) {
                    ERR_OFFLINE -> R.string.update_err_offline
                    ERR_RATE -> R.string.update_err_rate
                    else -> R.string.update_err_other
                }
                GlassDialog.build(act, act.getString(R.string.update_check_title), act.getString(msg),
                    act.getString(R.string.help_close), null, null, null, badge = R.drawable.ic_download).dialog.show()
            } else if (isNewer(rel.tag, current)) {
                offer(act, rel, current)
            } else {
                GlassDialog.build(act, act.getString(R.string.update_check_title), act.getString(R.string.update_latest, "v$current"),
                    act.getString(R.string.help_close), null, null, null, badge = R.drawable.ic_check).dialog.show()
            }
        }
    }

    /** Call once from MainActivity.onCreate. Runs once per app process. */
    fun checkOnOpen(act: AppCompatActivity) {
        if (!Notifs.enabled(act, Notifs.KEY_UPDATE)) return   // the user turned the update prompt off
        if (checked) return
        checked = true
        act.lifecycleScope.launch {
            val rel = withContext(Dispatchers.IO) { fetchLatest() }.rel ?: return@launch
            val current = currentVersion(act)
            if (rel.tag.isEmpty() || !isNewer(rel.tag, current)) return@launch
            if (act.isFinishing || act.isDestroyed) return@launch
            offer(act, rel, current)
        }
    }

    private fun startUpdate(act: AppCompatActivity, rel: Release) {
        val url = rel.apkUrl
        if (url == null) {
            // No matching APK for this device: send the user to the release page instead.
            Toast.makeText(act, R.string.update_no_apk, Toast.LENGTH_LONG).show()
            try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.pageUrl))) } catch (_: Exception) {}
            return
        }
        val dir = File(act.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { if (!it.name.endsWith(rel.tag + ".apk")) it.delete() }
        val file = File(dir, "VidGrab-${rel.tag}.apk")
        if (file.exists() && rel.apkSize > 0 && file.length() == rel.apkSize) { install(act, file); return }

        val bar = GlowProgress(act)
        val label = TextView(act).apply {
            text = act.getString(R.string.update_downloading, 0)
            setTextColor(0xFFD9CDBF.toInt()); textSize = 14f
            setPadding(0, 0, 0, (10 * act.resources.displayMetrics.density).toInt())
        }
        var job: Job? = null
        val parts = GlassDialog.build(
            act, act.getString(R.string.update_title), null,
            null, null, android.R.string.cancel.let { act.getString(it) }, { job?.cancel() }, cancelable = false, badge = R.drawable.ic_download)
        parts.body.addView(label); parts.body.addView(bar)
        parts.dialog.show()
        val dialog = parts.dialog
        job = act.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val tmp = File(dir, "download.part")
                    val c = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000; readTimeout = 20000
                        setRequestProperty("User-Agent", "VidGrab-app")
                        instanceFollowRedirects = true
                    }
                    if (c.responseCode != 200) return@withContext false
                    val total = if (c.contentLengthLong > 0) c.contentLengthLong else rel.apkSize
                    var done = 0L; var lastPct = -1
                    c.inputStream.use { ins ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (isActive) {
                                val n = ins.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n); done += n
                                if (total > 0) {
                                    val pct = (done * 100 / total).toInt()
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        withContext(Dispatchers.Main) { bar.setTarget(pct.toFloat()); label.text = act.getString(R.string.update_downloading, pct) }
                                    }
                                }
                            }
                        }
                    }
                    if (!isActive || (total > 0 && done != total)) { tmp.delete(); return@withContext false }
                    file.delete(); tmp.renameTo(file)
                } catch (_: Exception) { false }
            }
            dialog.dismiss()
            if (ok) install(act, file)
            else if (isActive) Toast.makeText(act, R.string.update_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun install(act: AppCompatActivity, file: File) {
        if (!act.packageManager.canRequestPackageInstalls()) {
            // First time: Android needs the user to allow installs from this app. The APK stays downloaded.
            Toast.makeText(act, R.string.update_allow_install, Toast.LENGTH_LONG).show()
            try {
                act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName)))
            } catch (_: Exception) {}
            return
        }
        try {
            val uri = FileProvider.getUriForFile(act, act.packageName + ".updates", file)
            act.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(act, R.string.update_failed, Toast.LENGTH_LONG).show()
        }
    }
}
