package com.vidgrab.app

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Joins a video-only MP4 and an audio-only MP4 into one file by copying the media data and rewriting the sample
 *  tables, without decoding anything and without asking the platform to re-mux.
 *
 *  The platform muxer costs about a millisecond per sample on the phone this was written for: a two hour video is
 *  460,000 samples and seven minutes of merge after a one minute download. Copying the two payloads and shifting the
 *  chunk offsets is one bulk pass over the bytes, and the tables are a few hundred kilobytes.
 *
 *  Everything here works on the files' own box structure, so it can be tested on a desktop JVM. A file whose tables
 *  cannot be read, or a fragmented file whose samples live in moof boxes, is refused with [Fail] and the caller keeps
 *  its old merge path: a correct slow file beats a fast broken one.
 */
object Mp4Remux {

    class Fail(message: String) : Exception(message)

    /** What the merge actually wrote, taken from the sample tables, not from a duration read. */
    class Result(
        val vSamples: Long, val aSamples: Long,
        val vEndUs: Long, val aEndUs: Long,
        val bytes: Long,
    )

    private const val BUF = 1 shl 20

    // ---------------------------------------------------------------- boxes

    private class Box(val type: String, val start: Long, val size: Long, val header: Int) {
        val bodyStart get() = start + header
        val bodySize get() = size - header
        val end get() = start + size
    }

    private fun readAt(raf: RandomAccessFile, at: Long, n: Int): ByteArray {
        val b = ByteArray(n)
        raf.seek(at)
        raf.readFully(b)
        return b
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<Box> {
        val out = ArrayList<Box>()
        var pos = from
        while (pos + 8 <= to) {
            val hdr = readAt(raf, pos, 8)
            val size32 = ((hdr[0].toLong() and 0xff) shl 24) or ((hdr[1].toLong() and 0xff) shl 16) or
                ((hdr[2].toLong() and 0xff) shl 8) or (hdr[3].toLong() and 0xff)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var size = size32
            var header = 8
            if (size32 == 1L) {
                val big = readAt(raf, pos + 8, 8)
                size = 0
                for (i in 0 until 8) size = (size shl 8) or (big[i].toLong() and 0xff)
                header = 16
            } else if (size32 == 0L) {
                size = to - pos
            }
            if (size < header || pos + size > to) break
            out.add(Box(type, pos, size, header))
            pos += size
        }
        return out
    }

    private fun child(raf: RandomAccessFile, parent: Box, type: String): Box? =
        boxes(raf, parent.bodyStart, parent.end).firstOrNull { it.type == type }

    private fun path(raf: RandomAccessFile, start: Box, vararg types: String): Box? {
        var cur: Box? = start
        for (t in types) {
            cur = cur?.let { child(raf, it, t) } ?: return null
        }
        return cur
    }

    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xff) shl 24) or ((b[at + 1].toLong() and 0xff) shl 16) or
            ((b[at + 2].toLong() and 0xff) shl 8) or (b[at + 3].toLong() and 0xff)

    private fun u64(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    private fun put32(b: ByteArray, at: Int, v: Long) {
        b[at] = ((v shr 24) and 0xff).toByte()
        b[at + 1] = ((v shr 16) and 0xff).toByte()
        b[at + 2] = ((v shr 8) and 0xff).toByte()
        b[at + 3] = (v and 0xff).toByte()
    }

    private fun put64(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 8) b[at + i] = ((v shr (56 - 8 * i)) and 0xff).toByte()
    }

    // ---------------------------------------------------------------- one input

    /** One input file: its single track, where its media data sits, and where that data will sit in the output. */
    private class Input(
        val file: File,
        val raf: RandomAccessFile,
        val moov: Box,
        val trak: Box,
        val stbl: Box,
        val handler: String,
        val mdhdTimescale: Long,
        val sampleCount: Long,
        val endUs: Long,
        /** Media data spans in this file, in output order. */
        val spans: List<Box>,
        /** Where each span's body starts in the output. */
        val newStarts: LongArray,
    )

    private fun open(file: File): Input {
        val raf = RandomAccessFile(file, "r")
        val top = boxes(raf, 0, raf.length())
        val moov = top.firstOrNull { it.type == "moov" } ?: throw Fail("no moov in " + file.name)
        val traks = boxes(raf, moov.bodyStart, moov.end).filter { it.type == "trak" }
        if (traks.size != 1) throw Fail("expected one track in " + file.name + ", found " + traks.size)
        val trak = traks[0]
        val stbl = path(raf, trak, "mdia", "minf", "stbl") ?: throw Fail("no sample table in " + file.name)
        if (path(raf, moov, "mvex") != null || path(raf, trak, "mvex") != null) throw Fail("fragmented: " + file.name)
        val hdlr = path(raf, trak, "mdia", "hdlr") ?: throw Fail("no handler in " + file.name)
        val handler = String(readAt(raf, hdlr.bodyStart + 8, 4), Charsets.ISO_8859_1)
        val mdhd = path(raf, trak, "mdia", "mdhd") ?: throw Fail("no media header in " + file.name)
        val mdhdBody = readAt(raf, mdhd.bodyStart, mdhd.bodySize.toInt())
        val version = mdhdBody[0].toInt()
        val timescale = if (version == 1) u32(mdhdBody, 20) else u32(mdhdBody, 12)
        if (timescale <= 0) throw Fail("bad timescale in " + file.name)

        // Sample count and the time the last sample ends, both from the tables.
        val stsz = child(raf, stbl, "stsz") ?: throw Fail("no sample sizes in " + file.name)
        val stszBody = readAt(raf, stsz.bodyStart, minOf(stsz.bodySize, 12L).toInt())
        val fixed = u32(stszBody, 4)
        val sampleCount = if (fixed != 0L) u32(stszBody, 8) else u32(stszBody, 8)
        val stts = child(raf, stbl, "stts") ?: throw Fail("no time table in " + file.name)
        val sttsBody = readAt(raf, stts.bodyStart, stts.bodySize.toInt())
        val entries = u32(sttsBody, 4).toInt()
        var total = 0L
        var i = 0
        while (i < entries && 8 + 8 * (i + 1) <= sttsBody.size) {
            val count = u32(sttsBody, 8 + 8 * i)
            val delta = u32(sttsBody, 12 + 8 * i)
            total += count * delta
            i++
        }
        val endUs = if (timescale > 0) total * 1_000_000L / timescale else 0L
        if (sampleCount <= 0) throw Fail("no samples in " + file.name)

        val spans = top.filter { it.type == "mdat" }
        if (spans.isEmpty()) throw Fail("no media data in " + file.name)
        return Input(file, raf, moov, trak, stbl, handler, timescale, sampleCount, endUs, spans, LongArray(spans.size))
    }

    /** A trak rebuilt with its chunk offsets moved to where the payload landed in the output. */
    private fun rebuildTrak(inp: Input): ByteArray {
        val stco = child(inp.raf, inp.stbl, "stco") ?: child(inp.raf, inp.stbl, "co64")
            ?: throw Fail("no chunk offsets in " + inp.file.name)
        val is64 = stco.type == "co64"
        val stcoBody = readAt(inp.raf, stco.bodyStart, stco.bodySize.toInt())
        val count = u32(stcoBody, 4).toInt()
        val ents = count
        val need = 8 + ents * (if (is64) 8 else 4)
        if (need > stcoBody.size) throw Fail("truncated chunk table in " + inp.file.name)
        for (i in 0 until ents) {
            val at = 8 + i * (if (is64) 8 else 4)
            val old = if (is64) u64(stcoBody, at) else u32(stcoBody, at)
            // Which media span this chunk lives in, and where that span now starts.
            var idx = -1
            for (k in inp.spans.indices) {
                val s = inp.spans[k]
                if (old >= s.bodyStart && old < s.end) { idx = k; break }
            }
            if (idx < 0) throw Fail("chunk offset outside the media data in " + inp.file.name)
            val moved = inp.newStarts[idx] + (old - inp.spans[idx].bodyStart)
            if (is64) put64(stcoBody, at, moved) else {
                if (moved > 0xffffffffL) throw Fail("offset needs 64 bits in " + inp.file.name)
                put32(stcoBody, at, moved)
            }
        }
        // Rebuild trak with the new stco body, leaving every other byte as it was.
        val newStco = box(stco.type, stcoBody)
        val newStbl = rebuild(inp.raf, inp.stbl, mapOf("stco" to newStco, "co64" to newStco))
        val minf = path(inp.raf, inp.trak, "mdia", "minf")!!
        val newMinf = rebuild(inp.raf, minf, mapOf("stbl" to newStbl))
        val mdia = path(inp.raf, inp.trak, "mdia")!!
        val newMdia = rebuild(inp.raf, mdia, mapOf("minf" to newMinf))
        return rebuild(inp.raf, inp.trak, mapOf("mdia" to newMdia))
    }

    /** Copy [box] with some of its children replaced; children not named are copied byte for byte. */
    private fun rebuild(raf: RandomAccessFile, box: Box, replace: Map<String, ByteArray>): ByteArray {
        val kids = boxes(raf, box.bodyStart, box.end)
        var size = box.header.toLong()
        for (k in kids) size += if (replace.containsKey(k.type)) replace[k.type]!!.size.toLong() else k.size
        if (size > Int.MAX_VALUE) throw Fail("box too large")
        val out = ByteArray(size.toInt())
        var at = 0
        // Header of the outer box: keep the original bytes, then fix the 32-bit size.
        val head = readAt(raf, box.start, box.header)
        System.arraycopy(head, 0, out, 0, box.header)
        put32(out, 0, size)
        at = box.header
        for (k in kids) {
            val bytes = replace[k.type] ?: readAt(raf, k.start, k.size.toInt())
            System.arraycopy(bytes, 0, out, at, bytes.size)
            at += bytes.size
        }
        return out
    }

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArray(8 + body.size)
        put32(out, 0, (8 + body.size).toLong())
        System.arraycopy(type.toByteArray(Charsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(body, 0, out, 8, body.size)
        return out
    }

    // ---------------------------------------------------------------- merge

    fun isFragmented(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { raf ->
            val top = boxes(raf, 0, raf.length())
            val moov = top.firstOrNull { it.type == "moov" } ?: return true
            top.any { it.type == "moof" } || path(raf, moov, "mvex") != null
        }
    } catch (_: Throwable) { true }

    /** Merge [video] and [audio] into [out]. Throws [Fail] when either file's tables cannot be used. */
    fun merge(video: File, audio: File, out: File): Result {
        if (isFragmented(video) || isFragmented(audio)) throw Fail("fragmented input")
        val v = open(video)
        val a = open(audio)
        try {
            if (v.handler != "vide" && a.handler != "vide") throw Fail("no video track")
            if (v.handler != "soun" && a.handler != "soun") throw Fail("no audio track")
            val ftyp = run {
                val raf = RandomAccessFile(video, "r")
                try {
                    val top = boxes(raf, 0, raf.length())
                    val f = top.firstOrNull { it.type == "ftyp" } ?: throw Fail("no ftyp")
                    readAt(raf, f.start, f.size.toInt())
                } finally { raf.close() }
            }
            // Layout: ftyp | mdat(video payloads, audio payloads) | moov
            val mdatBody = v.spans.sumOf { it.bodySize } + a.spans.sumOf { it.bodySize }
            val mdatStart = ftyp.size.toLong()
            val mdatHeader = 8L
            var at = mdatStart + mdatHeader
            for (i in v.spans.indices) { v.newStarts[i] = at; at += v.spans[i].bodySize }
            for (i in a.spans.indices) { a.newStarts[i] = at; at += a.spans[i].bodySize }

            val vTrak = rebuildTrak(v)
            val aTrak = rebuildTrak(a)
            val mvhd = child(v.raf, v.moov, "mvhd") ?: throw Fail("no movie header")
            val mvhdBytes = readAt(v.raf, mvhd.start, mvhd.size.toInt())
            val moovBody = mvhdBytes + vTrak + aTrak
            val moov = box("moov", moovBody)

            RandomAccessFile(out, "rw").use { o ->
                o.setLength(0)
                o.write(ftyp)
                val mh = ByteArray(8)
                put32(mh, 0, mdatHeader + mdatBody)
                System.arraycopy("mdat".toByteArray(Charsets.ISO_8859_1), 0, mh, 4, 4)
                o.write(mh)
                copy(v, v.spans, o)
                copy(a, a.spans, o)
                o.write(moov)
                o.fd.sync()
            }
            val result = Result(v.sampleCount, a.sampleCount, v.endUs, a.endUs, out.length())
            // The output must be about the size of its parts: a table rewrite cannot shrink the media.
            val inBytes = video.length() + audio.length()
            // One percent, or 64 KB on a small file: the merge drops each input's edit lists and metadata, which is a
            // rounding error on a 400 MB download and most of a 20 KB one. Media itself is never dropped.
            if (result.bytes < inBytes - maxOf(inBytes / 100, 65536L)) throw Fail("output smaller than its parts")
            return result
        } finally {
            try { v.raf.close() } catch (_: Throwable) {}
            try { a.raf.close() } catch (_: Throwable) {}
        }
    }

    private fun copy(inp: Input, spans: List<Box>, out: RandomAccessFile) {
        val buf = ByteArray(BUF)
        for (s in spans) {
            inp.raf.seek(s.bodyStart)
            var left = s.bodySize
            while (left > 0) {
                val n = minOf(left, buf.size.toLong()).toInt()
                inp.raf.readFully(buf, 0, n)
                out.write(buf, 0, n)
                left -= n
            }
        }
    }
}
