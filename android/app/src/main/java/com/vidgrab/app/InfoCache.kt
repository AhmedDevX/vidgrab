package com.vidgrab.app

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** Keeps the video info yt-dlp printed when the link was read, so the download can reuse it
 *  (`--load-info-json`) instead of reading the page and solving YouTube's JS challenge a second time.
 *  Stream links inside it expire, so entries older than a few hours are ignored. */
object InfoCache {
    private const val MAX_AGE_MS = 4L * 60 * 60 * 1000
    private const val KEEP = 8

    private fun dir(ctx: Context) = File(ctx.cacheDir, "info").apply { mkdirs() }

    private fun fileFor(ctx: Context, url: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "$h.json")
    }

    fun save(ctx: Context, url: String, json: String) {
        try {
            val d = dir(ctx)
            d.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)?.forEach { it.delete() }
            fileFor(ctx, url).writeText(json)
        } catch (_: Exception) {}
    }

    /** The saved info for this link when it is recent enough, else null. */
    fun fresh(ctx: Context, url: String): File? {
        val f = fileFor(ctx, url)
        return if (f.isFile && f.length() > 0 && System.currentTimeMillis() - f.lastModified() < MAX_AGE_MS) f else null
    }

    fun drop(ctx: Context, url: String) { try { fileFor(ctx, url).delete() } catch (_: Exception) {} }
}
