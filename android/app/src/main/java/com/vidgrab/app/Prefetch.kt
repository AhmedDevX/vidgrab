package com.vidgrab.app

import android.content.Context
import android.net.ConnectivityManager
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.util.concurrent.LinkedBlockingQueue

/** Reads link info in the background (Wi-Fi only, one at a time) so the quality sheet and the download start sooner. */
object Prefetch {
    private val queue = LinkedBlockingQueue<Pair<Context, String>>()
    private val seen = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var worker: Thread? = null

    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getBoolean("prefetch_info", true)

    private fun unmetered(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetwork != null && !cm.isActiveNetworkMetered
    } catch (_: Exception) { false }

    fun enqueue(ctx: Context, url: String) {
        val app = ctx.applicationContext
        if (!enabled(app) || !unmetered(app) || !url.startsWith("http")) return
        // A TikTok link is read by the app itself, so the prefetch reads it that way too: starting the engine for it
        // would spend seconds to produce nothing the native read does not already have.
        if (TikTok.isTikTok(url)) {
            if (TikTok.cached(url) != null || !seen.add(url)) return
            Thread { try { TikTok.read(app, url) } catch (_: Throwable) {} }.apply { isDaemon = true; start() }
            return
        }
        val fast = Engine.fastModeEnabled(app)
        if (InfoCache.fresh(app, url, fast) != null || !seen.add(url)) return
        queue.offer(app to url)
        synchronized(this) {
            if (worker?.isAlive == true) return
            worker = Thread { run() }.apply { isDaemon = true; start() }
        }
    }

    private fun run() {
        while (true) {
            val (app, url) = queue.poll(20, java.util.concurrent.TimeUnit.SECONDS) ?: return
            try {
                if (!unmetered(app)) continue
                Engine.ensureInit(app)
                if (!Engine.ready) continue
                val fast = Engine.fastModeEnabled(app)
                if (InfoCache.fresh(app, url, fast) != null) continue
                fun read(f: Boolean): String {
                    val req = YoutubeDLRequest(url)
                    Engine.jsRuntimeOption(app)?.let { req.addOption(it.first, it.second) }
                    Engine.cacheDirOption(app).let { req.addOption(it.first, it.second) }
                    if (f) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                    req.addOption("--no-playlist")
                    req.addOption("--dump-json")
                    req.addOption("--socket-timeout", "15")
                    return YoutubeDL.getInstance().execute(req, null, null).out
                }
                var used = fast
                val raw = try { read(fast) } catch (e: Exception) { if (fast) { used = false; read(false) } else throw e }
                val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                if (line != null) InfoCache.save(app, url, line, used)
            } catch (_: Throwable) {
            }
        }
    }
}
