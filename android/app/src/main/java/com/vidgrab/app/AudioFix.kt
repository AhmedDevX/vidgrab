package com.vidgrab.app

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.RandomAccessFile

/**
 * Checks what a video download actually produced, and repairs the two things a link can take away.
 *
 * On a site that keeps the sound of a video in its own stream (Pinterest does), the audio has to be fetched as a
 * second stream and merged. When that stream cannot be fetched, the last fallback selector "best*" hands back a
 * single video-only stream and the run still counts as a success, so the file was saved with no sound at all and
 * nothing said so. That same file arrives as a fragmented MP4 with no index, and a player cannot seek in it: every
 * seek lands back at 0:00 while the picture plays on.
 *
 * Nothing here re-encodes. The sound is fetched on its own and the streams are copied into a plain MP4, which both
 * plays with sound and seeks. A file that already has sound and an index is left exactly as it is.
 */
object AudioFix {
    /** Audio tracks in [f], or -1 when the file cannot be read (unknown, so nothing is changed). */
    fun audioTracks(f: File): Int {
        var ex: MediaExtractor? = null
        return try {
            ex = MediaExtractor().apply { setDataSource(f.absolutePath) }
            var n = 0
            for (i in 0 until ex.trackCount) {
                val mime = try { ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) } catch (_: Exception) { null }
                if (mime != null && mime.startsWith("audio/")) n++
            }
            n
        } catch (_: Throwable) {
            -1
        } finally {
            try { ex?.release() } catch (_: Throwable) {}
        }
    }

    /** The picture tracks. Counted the same way as [audioTracks], so a log line can say both and neither can be read
     *  as the other. */
    fun videoTracks(f: File): Int = countTracks(f, "video/")

    private fun countTracks(f: File, prefix: String): Int {
        var ex: MediaExtractor? = null
        return try {
            ex = MediaExtractor().apply { setDataSource(f.absolutePath) }
            var n = 0
            for (i in 0 until ex.trackCount) {
                val mime = try { ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) } catch (_: Exception) { null }
                if (mime != null && mime.startsWith(prefix)) n++
            }
            n
        } catch (_: Throwable) {
            -1
        } finally {
            try { ex?.release() } catch (_: Throwable) {}
        }
    }

    /** True when [f] is a fragmented MP4: its header carries mvex and its samples live in moof boxes, so it holds no
     *  index a player could seek with. */
    fun fragmented(f: File): Boolean = try {
        val len = f.length()
        if (len <= 0) {
            false
        } else {
            val window = 2L * 1024 * 1024
            val head = part(f, 0, minOf(window, len))
            val tail = if (len > window) part(f, len - window, window) else null
            has(head, "mvex") || (tail != null && has(tail, "mvex"))
        }
    } catch (_: Throwable) {
        false
    }

    /** The file to save: [produced] itself when it already has sound and an index, otherwise a repaired copy. */
    fun repair(
        ctx: Context, url: String, produced: File, tmpDir: File, infoFile: File?,
        procId: String? = null, cancelled: () -> Boolean = { false },
    ): File {
        if (produced.length() <= 0) return produced
        var out = produced
        if (audioTracks(out) == 0) {
            // The extra run for the sound is its own yt-dlp process under its own id, so a cancel can kill it
            // instead of leaving it downloading in the background.
            val audio = fetchAudio(ctx, url, audioId(infoFile), tmpDir, procId)
            if (cancelled()) {
                try { audio?.delete() } catch (_: Exception) {}
                return produced
            }
            if (audio != null) {
                val merged = File(tmpDir, "wagha-merged.mp4")
                if (FastDl.mux(out, audio, merged)) {
                    try { out.delete() } catch (_: Exception) {}
                    out = merged
                }
                try { audio.delete() } catch (_: Exception) {}
            }
        }
        // No index: rebuild the same streams into a plain MP4, so the bar can seek instead of snapping back to 0:00.
        if (cancelled()) return out
        if (audioTracks(out) > 0 && fragmented(out)) {
            val plain = File(tmpDir, "wagha-plain.mp4")
            if (FastDl.mux(out, out, plain)) {
                try { out.delete() } catch (_: Exception) {}
                out = plain
            }
        }
        return out
    }

    /** The id of the link's audio-only stream from a saved read, or "ba" (the best audio-only stream) when the read is
     *  gone. This runs only when a produced video has no sound at all, so the one extra request is worth it. */
    private fun audioId(infoFile: File?): String {
        val json = try {
            infoFile?.useLines { s -> s.map { it.trim() }.firstOrNull { it.startsWith("{") } }
        } catch (_: Exception) {
            null
        }
        return (json?.let { SizeEstimate.audioIdFromInfo(it) }) ?: "ba"
    }

    /** One run for the sound alone. Null when it does not produce a file. */
    private fun fetchAudio(ctx: Context, url: String, id: String, tmpDir: File, procId: String? = null): File? = try {
        tmpDir.listFiles()?.filter { it.name.startsWith("wagha-audio") }?.forEach { try { it.delete() } catch (_: Exception) {} }
        val req = YoutubeDLRequest(url)
        Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
        req.addOption("--no-playlist")
        Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
        req.addOption("--retries", "2")
        req.addOption("--fragment-retries", "2")
        req.addOption("--socket-timeout", "20")
        req.addOption("-f", id)
        req.addOption("-o", tmpDir.absolutePath + "/wagha-audio.%(ext)s")
        YoutubeDL.getInstance().execute(req, procId, null)
        tmpDir.listFiles()
            ?.filter { it.name.startsWith("wagha-audio") && it.length() > 0 && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.lastModified() }
    } catch (_: Throwable) {
        null
    }

    private fun part(f: File, at: Long, n: Long): ByteArray = RandomAccessFile(f, "r").use { r ->
        r.seek(at)
        val b = ByteArray(n.toInt())
        var read = 0
        while (read < b.size) {
            val k = r.read(b, read, b.size - read)
            if (k <= 0) break
            read += k
        }
        if (read == b.size) b else b.copyOf(read)
    }

    private fun has(b: ByteArray, s: String): Boolean {
        val p = s.toByteArray(Charsets.ISO_8859_1)
        if (p.isEmpty() || b.size < p.size) return false
        outer@ for (i in 0..b.size - p.size) {
            for (j in p.indices) if (b[i + j] != p[j]) continue@outer
            return true
        }
        return false
    }
}
