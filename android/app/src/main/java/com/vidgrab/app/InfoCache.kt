package com.vidgrab.app

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** Keeps the video info yt-dlp printed when the link was read, so the download can reuse it
 *  (`--load-info-json`) instead of reading the page and solving YouTube's JS challenge a second time.
 *  Stream links inside it expire, so entries older than a few hours are ignored. */
object InfoCache {
    private const val MAX_AGE_MS = 4L * 60 * 60 * 1000
    private const val KEEP = 14

    private fun dir(ctx: Context) = File(ctx.cacheDir, "info").apply { mkdirs() }

    private fun fileFor(ctx: Context, url: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "$h.json")
    }

    private fun modeFile(ctx: Context, url: String): File = File(dir(ctx), fileFor(ctx, url).name + ".mode")

    fun save(ctx: Context, url: String, json: String, fast: Boolean = false) {
        try {
            val d = dir(ctx)
            d.listFiles()?.filter { it.name.endsWith(".json") }?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)?.forEach { it.delete() }
            fileFor(ctx, url).writeText(json)
            modeFile(ctx, url).writeText(if (fast) "fast" else "normal")
        } catch (_: Exception) {}
    }

    /** The saved info for this link when it is recent enough AND was read with the player client now in use.
     *  The stream links inside belong to the client that read them, so info from the other mode is ignored
     *  (for example after the Fast YouTube mode switch changed) and the link is read again. */
    fun fresh(ctx: Context, url: String, fast: Boolean = false): File? {
        val f = fileFor(ctx, url)
        if (!f.isFile || f.length() == 0L) return null
        val mode = try { modeFile(ctx, url).readText().trim() } catch (_: Exception) { "" }
        val want = if (fast) "fast" else "normal"
        if (mode.isNotEmpty() && mode != want) return null
        if (mode.isEmpty() && fast) return null
        return if (System.currentTimeMillis() - f.lastModified() < MAX_AGE_MS) f else null
    }

    fun drop(ctx: Context, url: String) {
        try { fileFor(ctx, url).delete() } catch (_: Exception) {}
        try { modeFile(ctx, url).delete() } catch (_: Exception) {}
    }
}
