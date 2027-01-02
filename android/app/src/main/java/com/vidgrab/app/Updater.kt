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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Checks the latest GitHub release of the app's own repo and offers an in-app update (Android APK). */
object Updater {
    /** Ceiling for an update download whose size the release did not state (APK or delta). */
    private const val MAX_UPDATE_BYTES = 2_000_000_000L
    private const val API = "https://api.github.com/repos/AhmedDevX/vidgrab/releases/latest"
    /** The release list, used instead of [API] when the installed build is itself a -test build. /releases/latest
     *  skips prereleases, and every build he installs is a prerelease, so that endpoint could never see the update
     *  he is being told about: the in-app update never offered one, and the small delta was never reached. */
    private const val API_LIST = "https://api.github.com/repos/AhmedDevX/vidgrab/releases?per_page=100"
    private var checked = false

    class Release(val tag: String, val pageUrl: String, val apkUrl: String?, val apkSize: Long,
                  /** Every asset of the release: name -> (download url, size). The delta files are found here. */
                  val assets: Map<String, Pair<String, Long>> = emptyMap(),
                  /** File name of the APK asset and its SHA-256 from the release API ("digest"), when GitHub gave one. */
                  val apkName: String? = null, val apkDigest: String? = null)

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

    /** A release object as the app needs it: the APK for this phone's ABI, its size, and every asset by name. */
    private fun releaseOf(j: JSONObject): Release {
        val suffix = apkSuffix(Build.SUPPORTED_ABIS)
        var url: String? = null; var size = 0L; var apkName: String? = null; var apkDigest: String? = null
        val all = HashMap<String, Pair<String, Long>>()
        val assets = j.optJSONArray("assets")
        if (assets != null) for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            all[name] = Pair(a.optString("browser_download_url"), a.optLong("size"))
            if (suffix != null && name.endsWith(suffix)) {
                url = a.optString("browser_download_url"); size = a.optLong("size"); apkName = name
                apkDigest = a.optString("digest").lowercase().removePrefix("sha256:").takeIf { Regex("[0-9a-f]{64}").matches(it) }
            }
        }
        return Release(j.optString("tag_name"), j.optString("html_url"), url, size, all, apkName, apkDigest)
    }

    /** The newest release in a list, drafts left out. Prereleases count: a phone on a -test build is offered the next
     *  -test build, which is the only kind he installs. */
    fun newestOf(a: JSONArray): JSONObject? {
        var best: JSONObject? = null
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optBoolean("draft")) continue
            val tag = o.optString("tag_name")
            if (tag.isEmpty()) continue
            val held = best
            if (held == null || isNewer(tag, held.optString("tag_name"))) best = o
        }
        return best
    }

    /** The best release out of the list page and the one GitHub marks latest. The list is ordered by the date each
     *  release was created, which for a release cut from an older commit is that commit's date: 1.6.67-test was tagged
     *  on a commit three weeks old and landed 57 rows down, so a phone reading the first page never saw it and said
     *  "you are on the latest". Asking /releases/latest as well makes the newest release a candidate whatever row it
     *  sits on, and the list still covers the -test builds that endpoint skips while they are prereleases. */
    fun newestOf(listBody: String, latestBody: String?): JSONObject? {
        val all = JSONArray()
        runCatching { JSONArray(listBody) }.getOrNull()?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { all.put(it) }
        }
        if (latestBody != null) runCatching { JSONObject(latestBody) }.getOrNull()
            ?.let { if (it.optString("tag_name").isNotEmpty()) all.put(it) }
        return newestOf(all)
    }

    private fun get(url: String, timeoutMs: Int): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs; readTimeout = timeoutMs
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "VidGrab-app")
        }
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP " + c.responseCode)
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** [current] decides which endpoint is asked: a -test build looks at the release list, anything else keeps to
     *  /releases/latest so a test build is never offered to a normal install. */
    private fun fetchLatest(current: String): Fetch = try {
        val testBuild = current.contains("-test", ignoreCase = true)
        val c = (URL(if (testBuild) API_LIST else API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "VidGrab-app")
        }
        val code = c.responseCode
        if (code == 403 || code == 429) Fetch(null, ERR_RATE)
        else if (code != 200) Fetch(null, ERR_OTHER) else {
            val body = c.inputStream.bufferedReader().use { it.readText() }
            if (testBuild) {
                // The list alone is not enough: a release can sit below the page. If /releases/latest cannot be read,
                // the list is still used on its own rather than failing the whole check.
                val latest = runCatching { get(API, 8000) }.getOrNull()
                val o = newestOf(body, latest)
                if (o == null) Fetch(null, ERR_OTHER) else Fetch(releaseOf(o), ERR_NONE)
            } else Fetch(releaseOf(JSONObject(body)), ERR_NONE)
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
            val current = currentVersion(act)
            val f = withContext(Dispatchers.IO) { fetchLatest(current) }
            button?.isEnabled = true; button?.text = old
            if (act.isFinishing || act.isDestroyed) return@launch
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
            val current = currentVersion(act)
            val rel = withContext(Dispatchers.IO) { fetchLatest(current) }.rel ?: return@launch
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

        val bar = GlowProgress(act)
        val dp = act.resources.displayMetrics.density
        // What this update is about to download, and if it is the whole file, why. He asked why updates are 76 MB;
        // the answer belongs on this screen, not in a log.
        val plan = deltaAsset(act, rel)
        val mobile = onMobileData(act)
        fun pathText(reason: Int?): String {
            val head = if (plan != null && reason == null) act.getString(R.string.update_path_delta, sizeText(plan.second))
                else act.getString(R.string.update_path_full, sizeText(rel.apkSize))
            val why = when {
                reason != null -> act.getString(deltaFailText(reason))     // the small one failed on this phone
                plan != null -> ""                                          // the small one is being used
                else -> act.getString(whyNoDelta(act))                       // there is none for this install
            }
            val lines = ArrayList<String>()
            lines += head
            if (why.isNotEmpty()) lines += why
            if (mobile) lines += act.getString(R.string.update_on_mobile)
            return lines.joinToString("\n")
        }
        val path = TextView(act).apply {
            text = pathText(null)
            setTextColor(Ui.bodyText(act)); textSize = 14f
            setPadding(0, 0, 0, (10 * dp).toInt())
        }
        val label = TextView(act).apply {
            text = act.getString(R.string.update_downloading, 0)
            setTextColor(Ui.bodyText(act)); textSize = 14f
            setPadding(0, 0, 0, (10 * dp).toInt())
        }
        var job: Job? = null
        val parts = GlassDialog.build(
            act, act.getString(R.string.update_title), null,
            null, null, android.R.string.cancel.let { act.getString(it) }, { job?.cancel() }, cancelable = false, badge = R.drawable.ic_download)
        parts.body.addView(path); parts.body.addView(label); parts.body.addView(bar)
        parts.dialog.show()
        val dialog = parts.dialog
        job = act.lifecycleScope.launch {
            val onPct = { pct: Int, patching: Boolean ->
                act.runOnUiThread {
                    bar.setTarget(pct.toFloat())
                    label.text = act.getString(if (patching) R.string.update_patching else R.string.update_downloading, pct)
                }
            }
            var ok = false
            var badHash = false
            // The expected SHA-256 of the new APK: the release API digest, else a "<apk name>.sha256" file on the release.
            val want = withContext(Dispatchers.IO) { expectedSha(rel) }
            // A copy downloaded earlier is reused only when its size (and checksum, when known) match.
            if (file.exists() && rel.apkSize > 0 && file.length() == rel.apkSize) {
                ok = withContext(Dispatchers.IO) { want == null || hex(DeltaPatch.sha256(file)) == want }
                if (!ok) file.delete()
            }
            // 1) Small delta file for the installed version: built on the phone, checked by SHA-256.
            val d = deltaAsset(act, rel)
            var deltaCode = -1
            if (!ok && d != null) {
                deltaCode = withContext(Dispatchers.IO) { tryDelta(d.first, d.second, File(act.applicationInfo.sourceDir), dir, file, want, onPct) }
                ok = deltaCode == 0
                // The small update was offered and did not work out: say which step failed before the full file starts.
                if (!ok) act.runOnUiThread { path.text = pathText(if (deltaCode > 0) deltaCode else 1) }
            }
            // 2) No delta, or anything about it failed: the normal full APK download.
            if (!ok && isActive) {
                onPct(0, false)
                ok = withContext(Dispatchers.IO) {
                    try {
                        val tmp = File(dir, "download.part")
                        if (!fetchTo(url, tmp, rel.apkSize) { onPct(it, false) }) { tmp.delete(); return@withContext false }
                        // Check the file before the install screen can open.
                        if (want != null && hex(DeltaPatch.sha256(tmp)) != want) { tmp.delete(); badHash = true; return@withContext false }
                        file.delete(); tmp.renameTo(file) && file.length() > 0
                    } catch (_: Exception) { false }
                }
            }
            dialog.dismiss()
            if (ok) install(act, file)
            else if (isActive) Toast.makeText(act, if (badHash) R.string.update_bad_hash else R.string.update_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Expected SHA-256 (lower-case hex) of the release APK, or null when the release publishes none. */
    private fun expectedSha(rel: Release): String? {
        rel.apkDigest?.let { return it }
        val name = rel.apkName ?: return null
        val side = rel.assets["$name.sha256"] ?: return null
        return try {
            val c = (URL(side.first).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000; readTimeout = 10000
                setRequestProperty("User-Agent", "VidGrab-app")
                instanceFollowRedirects = true
            }
            if (c.responseCode != 200) null else {
                // Read at most 4 KiB: the sidecar is one hash line, and a server must not be
                // able to make the app buffer an unbounded body just to find it.
                val buf = ByteArray(4096)
                var got = 0
                c.inputStream.use { ins ->
                    while (got < buf.size) {
                        val n = ins.read(buf, got, buf.size - got)
                        if (n < 0) break
                        got += n
                    }
                }
                Regex("[0-9a-fA-F]{64}").find(String(buf, 0, got))?.value?.lowercase()
            }
        } catch (_: Exception) { null }
    }

    /** A size the way a person reads it: "1.0 MB", "76.8 MB", "820 KB". */
    private fun sizeText(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** True when the phone is on mobile data right now, which is where the size of an update matters most. */
    private fun onMobileData(act: AppCompatActivity): Boolean = try {
        val cm = act.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val n = cm.activeNetwork
        val caps = if (n == null) null else cm.getNetworkCapabilities(n)
        caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    } catch (_: Throwable) { false }

    /** Why the small update was not used, as a string id, so the sheet can say which of the cases it is. */
    private fun deltaFailText(code: Int): Int = when (code) {
        2 -> R.string.update_delta_base_mismatch
        3 -> R.string.update_delta_patch_failed
        4 -> R.string.update_delta_result_mismatch
        else -> R.string.update_delta_download_failed
    }

    /** Why this update cannot be a small one, in words a user can read. Only asked when [deltaAsset] returned null. */
    private fun whyNoDelta(act: AppCompatActivity): Int = when {
        !act.applicationInfo.splitSourceDirs.isNullOrEmpty() -> R.string.update_no_delta_split
        apkSuffix(Build.SUPPORTED_ABIS) == null -> R.string.update_no_delta_device
        else -> R.string.update_no_delta_old
    }

    /** The delta asset for the installed version, or null (then the full APK is used). Needs a plain single-APK install. */
    private fun deltaAsset(act: AppCompatActivity, rel: Release): Pair<String, Long>? {
        if (!act.applicationInfo.splitSourceDirs.isNullOrEmpty()) return null   // split installs: the base file is not the whole app
        val suffix = apkSuffix(Build.SUPPORTED_ABIS)?.removeSuffix(".apk") ?: return null
        val cur = currentVersion(act).removePrefix("v")
        if (cur.isEmpty()) return null
        return rel.assets["delta-from-$cur-$suffix.vgd"]?.takeIf { it.first.isNotEmpty() && it.second > 0 }
    }

    /** 0 when the small update was built and moved into place, otherwise which step failed (see [deltaFailText]).
     *  The installed APK is only ever opened read-only, and nothing is written over [file] until the rebuilt APK has
     *  matched the release's own SHA-256, so a failed patch cannot leave a half-written update behind. */
    private fun CoroutineScope.tryDelta(url: String, size: Long, base: File, dir: File, file: File, want: String?, onPct: (Int, Boolean) -> Unit): Int {
        val part = File(dir, "delta.part"); val built = File(dir, "apply.part")
        return try {
            if (!fetchTo(url, part, size) { onPct(it, false) }) return 1
            // The patch names the size of the file it was made from. A different size means this install is not the
            // release it says it is (restored from a backup, or replaced by a different build), and patching it would
            // produce nonsense, so the whole file is used instead.
            if (DeltaPatch.baseSizeOf(part) != base.length()) return 2
            onPct(0, true)
            try {
                DeltaPatch.apply(base, part, built, { onPct(it, true) }, { isActive })   // throws if the base hash differs
            } catch (_: Throwable) { return 3 }
            if (want != null && hex(DeltaPatch.sha256(built)) != want) return 4
            file.delete(); if (built.renameTo(file) && file.length() > 0) 0 else 3
        } catch (_: Throwable) { 3
        } finally { part.delete(); built.delete() }
    }

    /** Downloads [url] into [tmp]; true only when the whole expected size arrived. */
    private fun CoroutineScope.fetchTo(url: String, tmp: File, expected: Long, onPct: (Int) -> Unit): Boolean {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 20000
            setRequestProperty("User-Agent", "VidGrab-app")
            instanceFollowRedirects = true
        }
        if (c.responseCode != 200) return false
        // The release API size is the contract: a different Content-Length, or a body that
        // runs past it (or past a sane ceiling when no size is known), fails instead of
        // filling the disk. The checksum/signature still decides what may install.
        val cap = if (expected > 0) expected else MAX_UPDATE_BYTES
        if (c.contentLengthLong > cap) return false
        val total = if (c.contentLengthLong > 0) c.contentLengthLong else expected
        var done = 0L; var lastPct = -1
        c.inputStream.use { ins ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (isActive) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    if (done + n > cap) return false
                    out.write(buf, 0, n); done += n
                    if (total > 0) {
                        val pct = minOf(100, (done * 100 / total).toInt())
                        if (pct != lastPct) { lastPct = pct; onPct(pct) }
                    }
                }
            }
        }
        return isActive && done > 0 && (expected <= 0 || done == expected) && !(total > 0 && done != total)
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
