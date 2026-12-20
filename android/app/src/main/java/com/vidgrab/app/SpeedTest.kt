package com.vidgrab.app

import android.content.Context
import android.os.Build
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest

/** Times yt-dlp's link reading step by step, so a slow start can be traced to one step.
 *  Runs the normal way and then with the fast client, and returns a plain-text report. */
object SpeedTest {
    fun run(ctx: Context, url: String): String {
        val sb = StringBuilder()
        val version = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "?" }
        sb.append("Sama Grab ").append(version).append(" | Android ").append(Build.VERSION.RELEASE)
            .append(" | ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        sb.append("URL: ").append(url).append('\n')
        Engine.ensureInit(ctx)
        if (!Engine.ready) return sb.append("Engine failed to start: ").append(Engine.error).toString()
        for (fast in listOf(false, true)) {
            sb.append("\n=== ").append(if (fast) "FAST client (android_vr)" else "NORMAL").append(" ===\n")
            val t0 = System.currentTimeMillis()
            try {
                val req = YoutubeDLRequest(url)
                Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
                if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                req.addOption("--no-playlist")
                req.addOption("-v")
                req.addOption("--dump-json")
                req.addOption("--no-cache-dir")
                YoutubeDL.getInstance().execute(req, null) { _, _, line ->
                    val l = line.trim()
                    if (l.isNotEmpty() && !l.startsWith("{")) {
                        val s = (System.currentTimeMillis() - t0) / 1000.0
                        sb.append("+").append(String.format(java.util.Locale.US, "%.1f", s)).append("s ").append(l.take(220)).append('\n')
                    }
                }
                sb.append("DONE in ").append((System.currentTimeMillis() - t0) / 1000).append(" s\n")
            } catch (e: Exception) {
                sb.append("FAILED after ").append((System.currentTimeMillis() - t0) / 1000).append(" s: ")
                    .append((e.message ?: e.toString()).take(300)).append('\n')
            }
        }
        return sb.toString()
    }
}
