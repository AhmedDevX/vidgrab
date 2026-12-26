package com.vidgrab.app

import java.io.File
import java.io.RandomAccessFile

/** Puts a picture into an audio file as its cover, so the phone's player and every other one shows the video's
 *  thumbnail instead of a grey square. The thumbnail is already downloaded next to the file (Covers); this writes it
 *  into the m4a itself.
 *
 *  Why not yt-dlp's --embed-thumbnail: that needs a remux of the whole file by the bundled ffmpeg and only works on a
 *  file it produced in the same run. This is a box rewrite: the picture goes in as moov/udta/meta/ilst/covr, which is
 *  the tag every player reads, and the media bytes are copied unchanged.
 *
 *  Everything here works on the file's own box structure, so it can be tested on a desktop JVM.
 */
object CoverArt {

    private class Box(val type: String, val start: Long, val size: Long, val header: Int) {
        val bodyStart get() = start + header
        val bodySize get() = size - header
        val end get() = start + size
    }

    private fun readAt(raf: RandomAccessFile, at: Long, n: Int): ByteArray {
        val b = ByteArray(n); raf.seek(at); raf.readFully(b); return b
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<Box> {
        val out = ArrayList<Box>()
        var pos = from
        while (pos + 8 <= to) {
            val hdr = readAt(raf, pos, 8)
            var size = ((hdr[0].toLong() and 0xff) shl 24) or ((hdr[1].toLong() and 0xff) shl 16) or
                ((hdr[2].toLong() and 0xff) shl 8) or (hdr[3].toLong() and 0xff)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) {
                val big = readAt(raf, pos + 8, 8)
                size = 0; for (i in 0 until 8) size = (size shl 8) or (big[i].toLong() and 0xff)
                header = 16
            } else if (size == 0L) size = to - pos
            if (size < header || pos + size > to) break
            out.add(Box(type, pos, size, header))
            pos += size
        }
        return out
    }

    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xff) shl 24) or ((b[at + 1].toLong() and 0xff) shl 16) or
            ((b[at + 2].toLong() and 0xff) shl 8) or (b[at + 3].toLong() and 0xff)

    private fun put32(b: ByteArray, at: Int, v: Long) {
        b[at] = ((v shr 24) and 0xff).toByte(); b[at + 1] = ((v shr 16) and 0xff).toByte()
        b[at + 2] = ((v shr 8) and 0xff).toByte(); b[at + 3] = (v and 0xff).toByte()
    }

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArray(8 + body.size)
        put32(out, 0, out.size.toLong())
        System.arraycopy(type.toByteArray(Charsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(body, 0, out, 8, body.size)
        return out
    }

    private fun full(type: String, ver: Int, flags: Int, body: ByteArray): ByteArray {
        val b = ByteArray(4 + body.size)
        b[0] = ver.toByte()
        b[1] = ((flags shr 16) and 0xff).toByte(); b[2] = ((flags shr 8) and 0xff).toByte(); b[3] = (flags and 0xff).toByte()
        System.arraycopy(body, 0, b, 4, body.size)
        return box(type, b)
    }

    /** True when [img] is a PNG rather than a JPEG, which is the only thing the covr data type needs to know. */
    /** True when this meta box already carries a covr picture. */
    private fun hasCover(raf: RandomAccessFile, meta: Box): Boolean {
        val kids = boxes(raf, meta.bodyStart + 4, meta.end)
        val ilst = kids.firstOrNull { it.type == "ilst" } ?: return false
        return boxes(raf, ilst.bodyStart, ilst.end).any { it.type == "covr" }
    }

    private fun isPng(img: ByteArray) = img.size > 8 && (img[0].toInt() and 0xff) == 0x89 && img[1].toInt() == 0x50

    /**
     * Writes [jpg] into [audio] as its cover picture and returns "" when it worked, or the reason it did not. The file
     * is only replaced once the whole new copy has been written next to it, so a failure leaves the audio as it was.
     */
    fun embed(audio: File, jpg: File, tags: Map<String, String> = emptyMap()): String {
        val img = try { jpg.readBytes() } catch (t: Throwable) { null }
        if (img == null && tags.isEmpty()) return "cover unreadable"
        if (img != null && img.size < 100) return "cover empty"
        if (img != null && img.size > 8_000_000) return "cover too large"
        val raf = try { RandomAccessFile(audio, "r") } catch (t: Throwable) { return "audio unreadable" }
        val tmp = File(audio.parentFile, audio.name + ".covr")
        try {
            val len = raf.length()
            val top = boxes(raf, 0, len)
            val moov = top.firstOrNull { it.type == "moov" } ?: return "no moov"
            val kids = boxes(raf, moov.bodyStart, moov.end)
            val moovBody = readAt(raf, moov.bodyStart, moov.bodySize.toInt())
            // A picture that could not be fetched is not a reason to lose the song's tags: the cover is written only
            // when there is one, and the tags go in either way.
            val covr = if (img == null) ByteArray(0) else
                box("covr", box("data", byteArrayOf(0, 0, 0, if (isPng(img)) 14 else 13, 0, 0, 0, 0) + img))
            // The song's own tags, written beside the picture. The extractor's --embed-metadata used to supply them, and
            // the phone's Artists and Albums pages group on them: a download that arrives without them loses its artist.
            // A data atom with type 1 is UTF-8 text, the same shape as the cover's data atom above.
            val tagItems = java.io.ByteArrayOutputStream()
            for ((k, v) in tags) {
                if (k.length != 4 || v.isBlank()) continue
                tagItems.write(box(k, box("data", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0) + v.toByteArray(Charsets.UTF_8))))
            }
            val withTags = tagItems.toByteArray() + covr
            if (withTags.isEmpty()) return "nothing to write"
            val hdlr = full("hdlr", 0, 0, byteArrayOf(0, 0, 0, 0) + "mdir".toByteArray(Charsets.ISO_8859_1) +
                "appl".toByteArray(Charsets.ISO_8859_1) + ByteArray(9))
            // An m4a from the extractor usually carries udta/meta/ilst already (ffmpeg writes the encoder tag there),
            // so the cover joins that ilst instead of a second meta being nested beside it. A file that already has a
            // covr is left alone: the first picture wins.
            val udta = kids.firstOrNull { it.type == "udta" }
            val udtaBody: ByteArray
            if (udta == null) {
                udtaBody = full("meta", 0, 0, hdlr + box("ilst", withTags))
            } else {
                val uk = boxes(raf, udta.bodyStart, udta.end)
                val meta = uk.firstOrNull { it.type == "meta" }
                if (meta != null) {
                    val mk = boxes(raf, meta.bodyStart + 4, meta.end)
                    if (mk.any { it.type == "ilst" } && boxes(raf, mk.first { it.type == "ilst" }.bodyStart, mk.first { it.type == "ilst" }.end).any { it.type == "covr" }) {
                        return "already tagged"
                    }
                    val head = readAt(raf, meta.bodyStart, 4)
                    val out = java.io.ByteArrayOutputStream()
                    out.write(head)
                    var hadHdlr = false
                    var ilstBytes = ByteArray(0)
                    for (k in mk) {
                        if (k.type == "ilst") { ilstBytes = readAt(raf, k.bodyStart, k.bodySize.toInt()); continue }
                        if (k.type == "hdlr") hadHdlr = true
                        out.write(readAt(raf, k.start, k.size.toInt()))
                    }
                    if (!hadHdlr) out.write(hdlr)
                    out.write(box("ilst", ilstBytes + withTags))
                    // Rebuild the udta with the meta replaced by the one that now carries the cover.
                    val before = java.io.ByteArrayOutputStream()
                    for (k in uk) {
                        if (k.type == "meta") before.write(box("meta", out.toByteArray()))
                        else before.write(readAt(raf, k.start, k.size.toInt()))
                    }
                    udtaBody = before.toByteArray()
                } else {
                    val withMeta = java.io.ByteArrayOutputStream()
                    withMeta.write(readAt(raf, udta.bodyStart, udta.bodySize.toInt()))
                    withMeta.write(full("meta", 0, 0, hdlr + box("ilst", withTags)))
                    udtaBody = withMeta.toByteArray()
                }
            }
            val newMoov = if (udta == null) box("moov", moovBody + box("udta", udtaBody))
            else {
                val at = (udta.start - moov.bodyStart).toInt()
                box("moov", moovBody.copyOfRange(0, at) + box("udta", udtaBody) +
                    moovBody.copyOfRange(at + udta.size.toInt(), moovBody.size))
            }
            val delta = (newMoov.size - moov.size).toLong()
            if (delta > 0) {
                for (k in kids) {
                    if (k.type != "stbl") continue
                    val stblOff = (k.start - moov.bodyStart).toInt()
                    for (c in boxes(raf, k.bodyStart, k.end)) {
                        if (c.type != "stco" && c.type != "co64") continue
                        val bodyOff = (c.bodyStart - moov.bodyStart).toInt()
                        val wide = c.type == "co64"
                        val n = u32(moovBody, bodyOff + 4).toInt()
                        for (i in 0 until n) {
                            val at = bodyOff + 8 + i * (if (wide) 8 else 4)
                            if (at + (if (wide) 8 else 4) > moovBody.size) return "truncated chunk table"
                            if (wide) {
                                var v = 0L
                                for (j in 0 until 8) v = (v shl 8) or (moovBody[at + j].toLong() and 0xff)
                                v += delta
                                for (j in 0 until 8) moovBody[at + j] = ((v shr (56 - 8 * j)) and 0xff).toByte()
                            } else {
                                put32(moovBody, at, u32(moovBody, at) + delta)
                            }
                        }
                    }
                    if (stblOff < 0) return "bad sample table"
                }
            }
            val fixed = newMoov
            // Copy: everything before the moov, the new moov, then the rest shifted.
            tmp.delete()
            java.io.RandomAccessFile(tmp, "rw").use { o ->
                o.setLength(0)
                val buf = ByteArray(1 shl 20)
                fun copy(from: Long, n: Long) {
                    var left = n; var at = from
                    while (left > 0) {
                        val want = minOf(left, buf.size.toLong()).toInt()
                        raf.seek(at); raf.readFully(buf, 0, want)
                        o.write(buf, 0, want)
                        at += want; left -= want
                    }
                }
                copy(0, moov.start)
                o.write(fixed)
                copy(moov.end, len - moov.end)
                o.fd.sync()
            }
            raf.close()
            // Swap the finished copy in. A phone that refuses the rename keeps the original, which is still playable.
            if (!tmp.renameTo(audio)) {
                try { audio.delete() } catch (_: Throwable) {}
                if (!tmp.renameTo(audio)) return "could not replace the file"
            }
            return ""
        } catch (t: Throwable) {
            return t.message ?: "cover write failed"
        } finally {
            try { raf.close() } catch (_: Throwable) {}
            if (tmp.exists()) try { tmp.delete() } catch (_: Throwable) {}
        }
    }
}
