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
    /** One lock for the json+mode pair: two reads of the same link finishing together
     *  must not interleave into new JSON with the other read's mode. */
    private val lock = Any()

    private fun dir(ctx: Context) = File(ctx.cacheDir, "info").apply { mkdirs() }

    private fun fileFor(ctx: Context, url: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "$h.json")
    }

    private fun modeFile(ctx: Context, url: String): File = File(dir(ctx), fileFor(ctx, url).name + ".mode")

    /** Write via a temp file in the same folder, then rename over the target, so a
     *  reader (or a process kill) never sees a half-written file. Caller holds [lock]. */
    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp-" + System.nanoTime())
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw java.io.IOException("could not save cache file")
            }
        } finally {
            try { tmp.delete() } catch (_: Exception) {}
        }
    }

    fun save(ctx: Context, url: String, json: String, fast: Boolean = false) {
        synchronized(lock) {
            try {
                val d = dir(ctx)
                val mine = fileFor(ctx, url).name
                d.listFiles()?.filter { it.name.endsWith(".json") && it.name != mine }
                    ?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)
                    ?.forEach { f -> f.delete(); File(d, f.name + ".mode").delete() }
                // No mode, then the JSON, then the mode. That order is safe in every window: a kill before the JSON
                // write leaves the old JSON with no mode, a kill after it leaves the new JSON with no mode, and
                // fresh() trusts nothing without a mode. Writing the mode first left a window where old normal JSON
                // sat under a new "fast" mode and fresh(fast = true) accepted it.
                try { modeFile(ctx, url).delete() } catch (_: Exception) {}
                writeAtomic(fileFor(ctx, url), json)
                writeAtomic(modeFile(ctx, url), if (fast) "fast" else "normal")
            } catch (_: Exception) {}
        }
    }

    /** The saved info for this link when it is recent enough AND was read with the player client now in use.
     *  The stream links inside belong to the client that read them, so info from the other mode is ignored
     *  (for example after the Fast YouTube mode switch changed) and the link is read again. */
    fun fresh(ctx: Context, url: String, fast: Boolean = false): File? = synchronized(lock) {
        val f = fileFor(ctx, url)
        if (!f.isFile || f.length() == 0L) return@synchronized null
        val mode = try { modeFile(ctx, url).readText().trim() } catch (_: Exception) { "" }
        val want = if (fast) "fast" else "normal"
        // A missing or unknown mode means the entry was interrupted mid-write: never trusted, whichever mode is
        // asked for. The link is read once more and the cache is written again.
        if (mode != want) return@synchronized null
        if (System.currentTimeMillis() - f.lastModified() < MAX_AGE_MS) f else null
    }

    fun drop(ctx: Context, url: String) {
        synchronized(lock) {
            try { fileFor(ctx, url).delete() } catch (_: Exception) {}
            try { modeFile(ctx, url).delete() } catch (_: Exception) {}
        }
    }
}
