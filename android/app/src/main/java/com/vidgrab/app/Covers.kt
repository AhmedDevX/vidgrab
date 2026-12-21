package com.vidgrab.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import java.io.File
import java.security.MessageDigest

/** Cover art and lyrics for downloaded audio. yt-dlp writes the thumbnail and any real (uploaded) subtitles
 *  next to the audio file; we keep copies in the app's private folder, keyed by the saved file name. */
object Covers {
    class Line(val ms: Long, val text: String)

    // Sized by memory (about 1/12 of the app heap) instead of a fixed 40 pictures, so long lists keep their covers.
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 12).toInt().coerceIn(4 shl 20, 48 shl 20)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** Files with no picture at all: remembered so a list does not re-open them on every redraw. */
    private val noCover = java.util.Collections.synchronizedSet(HashSet<String>())
    fun cached(name: String, maxPx: Int): Bitmap? = cache.get("$name@$maxPx")
    private val sidecarExt = setOf("jpg", "jpeg", "png", "webp", "lrc", "vtt", "srt", "ass", "json", "description", "part")

    fun isSidecar(f: File) = f.extension.lowercase() in sidecarExt

    private fun key(name: String): String =
        MessageDigest.getInstance("SHA-1").digest(name.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun dir(ctx: Context, sub: String) = File(ctx.filesDir, sub).apply { mkdirs() }
    fun forget(name: String) { noCover.removeAll { it.startsWith("$name@") } }
    fun coverFile(ctx: Context, name: String) = File(dir(ctx, "covers"), key(name) + ".jpg")
    fun lyricsFile(ctx: Context, name: String) = File(dir(ctx, "lyrics"), key(name) + ".txt")

    /** The song name beside its keyed lyrics file. The file name is a hash, so without this the words cannot be
     *  matched back to a song by anything that walks the folder: that is why they were missing from the backup. */
    private fun lyricsName(ctx: Context, name: String) = File(dir(ctx, "lyrics"), key(name) + ".name")

    /** Saves the words for [name], and the name itself, so a backup can carry them. Never throws. */
    fun saveLyrics(ctx: Context, name: String, text: String) {
        try {
            if (text.isBlank()) { deleteLyrics(ctx, name); return }
            lyricsFile(ctx, name).writeText(text)
            lyricsName(ctx, name).writeText(name)
        } catch (_: Exception) {}
    }

    fun deleteLyrics(ctx: Context, name: String) {
        try { lyricsFile(ctx, name).delete(); lyricsName(ctx, name).delete() } catch (_: Exception) {}
    }

    /** Every saved set of words, by song name, for the backup. Songs with no name beside them are skipped rather
     *  than guessed at. Never throws. */
    fun allLyrics(ctx: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        try {
            val dir = dir(ctx, "lyrics")
            dir.listFiles { f -> f.name.endsWith(".name") }?.forEach { side ->
                try {
                    val name = side.readText().trim()
                    if (name.isEmpty()) return@forEach
                    val txt = File(dir, side.name.removeSuffix(".name") + ".txt")
                    if (txt.isFile && txt.length() > 0) out[name] = txt.readText()
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return out
    }

    /** After a rename: the saved cover and lyrics follow the new name. Never throws. */
    fun moveKeyed(ctx: Context, oldName: String, newName: String) {
        try {
            val a = coverFile(ctx, oldName); if (a.exists()) a.renameTo(coverFile(ctx, newName))
            val words = try { if (lyricsFile(ctx, oldName).exists()) lyricsFile(ctx, oldName).readText() else null } catch (_: Exception) { null }
            if (words != null) saveLyrics(ctx, newName, words)
            deleteLyrics(ctx, oldName)
        } catch (_: Exception) {}
    }

    /** Copies the thumbnail and the first lyrics/subtitle file that belong to [audio] in [tmpDir]. Never throws. */
    fun saveSidecars(ctx: Context, audio: File, savedName: String, tmpDir: File) {
        try {
            val base = audio.nameWithoutExtension
            val files = tmpDir.listFiles()?.filter { it.name.startsWith(base) && it != audio } ?: return
            files.firstOrNull { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }?.let {
                val bmp = BitmapFactory.decodeFile(it.absolutePath)
                if (bmp != null) { coverFile(ctx, savedName).outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 90, o) }; forget(savedName) }
            }
            files.firstOrNull { it.extension.lowercase() == "lrc" }?.let {
                saveLyrics(ctx, savedName, it.readText())
            }
        } catch (_: Exception) {}
    }

    /** Saved thumbnail first, then a picture embedded in the file. Null if none. Blocking: call off the main thread for lists. */
    fun loadCover(ctx: Context, uri: Uri, name: String, maxPx: Int): Bitmap? {
        val ck = "$name@$maxPx"
        cache.get(ck)?.let { return it }
        if (ck in noCover) return null
        var bmp: Bitmap? = null
        try {
            val f = coverFile(ctx, name)
            if (f.exists()) {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, o)
                var s = 1
                while (o.outWidth / (s * 2) >= maxPx) s *= 2
                bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
            }
            if (bmp == null) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(ctx, uri)
                    r.embeddedPicture?.let {
                        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(it, 0, it.size, o)
                        var s = 1
                        while (o.outWidth / (s * 2) >= maxPx) s *= 2
                        bmp = BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = s })
                    }
                } finally { try { r.release() } catch (_: Exception) {} }
            }
        } catch (_: Exception) {}
        if (bmp != null) cache.put(ck, bmp!!) else noCover.add(ck)
        return bmp
    }

    /** Lyrics text from the saved .lrc, else an ID3v2 USLT frame inside an mp3. Null if none. */
    fun lyricsText(ctx: Context, uri: Uri, name: String): String? {
        try {
            val f = lyricsFile(ctx, name)
            if (f.exists()) return f.readText().takeIf { it.isNotBlank() }
        } catch (_: Exception) {}
        return try { id3Lyrics(ctx, uri) } catch (_: Exception) { null }
    }

    /** Minimal ID3v2.3/2.4 reader for the unsynchronised lyrics frame (USLT). */
    private fun id3Lyrics(ctx: Context, uri: Uri): String? {
        ctx.contentResolver.openInputStream(uri)?.use { ins ->
            val h = ByteArray(10)
            if (ins.read(h) < 10 || String(h, 0, 3) != "ID3") return null
            val ver = h[3].toInt()
            if (ver != 3 && ver != 4) return null
            val size = ((h[6].toInt() and 0x7f) shl 21) or ((h[7].toInt() and 0x7f) shl 14) or
                ((h[8].toInt() and 0x7f) shl 7) or (h[9].toInt() and 0x7f)
            if (size <= 0 || size > 4_000_000) return null
            val tag = ByteArray(size)
            var read = 0
            while (read < size) { val n = ins.read(tag, read, size - read); if (n < 0) break; read += n }
            var p = 0
            while (p + 10 <= read) {
                val id = String(tag, p, 4)
                if (id[0] == '\u0000') break
                val fs = if (ver == 4)
                    ((tag[p + 4].toInt() and 0x7f) shl 21) or ((tag[p + 5].toInt() and 0x7f) shl 14) or
                        ((tag[p + 6].toInt() and 0x7f) shl 7) or (tag[p + 7].toInt() and 0x7f)
                else ((tag[p + 4].toInt() and 0xff) shl 24) or ((tag[p + 5].toInt() and 0xff) shl 16) or
                    ((tag[p + 6].toInt() and 0xff) shl 8) or (tag[p + 7].toInt() and 0xff)
                if (fs <= 0 || p + 10 + fs > read) break
                if (id == "USLT" && fs > 5) {
                    val enc = tag[p + 10].toInt()
                    var q = p + 14 // skip encoding + 3-byte language
                    val end = p + 10 + fs
                    val wide = enc == 1 || enc == 2
                    // skip the content descriptor (terminated by 1 or 2 zero bytes)
                    while (q < end) {
                        if (wide) { if (q + 1 < end && tag[q].toInt() == 0 && tag[q + 1].toInt() == 0) { q += 2; break } ; q += 2 }
                        else { if (tag[q].toInt() == 0) { q += 1; break }; q += 1 }
                    }
                    val cs = when (enc) { 0 -> Charsets.ISO_8859_1; 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 }
                    return String(tag, q, (end - q).coerceAtLeast(0), cs).takeIf { it.isNotBlank() }
                }
                p += 10 + fs
            }
        }
        return null
    }

    /** "[mm:ss.xx] text" lines in time order. Empty list when the text has no timestamps (plain lyrics). */
    fun parseLrc(text: String): List<Line> {
        val re = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
        val out = mutableListOf<Line>()
        for (raw in text.lines()) {
            val stamps = re.findAll(raw).toList()
            if (stamps.isEmpty()) continue
            val body = raw.replace(re, "").trim()
            for (m in stamps) {
                val frac = m.groupValues[3]
                val ms = m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 +
                    (if (frac.isEmpty()) 0 else (frac.padEnd(3, '0').take(3)).toLong())
                out += Line(ms, body)
            }
        }
        return out.sortedBy { it.ms }
    }
}
