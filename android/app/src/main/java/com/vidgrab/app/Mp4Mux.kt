package com.vidgrab.app

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * Fast MP4 stream-copy join at box level.
 *
 * MediaMuxer copies sample-by-sample through MediaExtractor; on Ahmed's
 * Honor that took 39.7s for 229MB. This parses the sample tables
 * (regular stbl or fragmented moof/trun, including ctts composition
 * offsets), writes a fresh interleaved moov, and moves sample bytes
 * with FileChannel.transferTo in large consecutive runs. No re-encode.
 * Any unsupported shape returns false and the caller falls back.
 */
object Mp4Mux {
    class Sample(val offset: Long, val size: Int, var duration: Long, val cto: Long, val sync: Boolean)
    class Track(
        val src: File, val handler: String, val timescale: Long,
        val tkhd: ByteArray, val mdhd: ByteArray, val hdlr: ByteArray,
        val minfHeader: ByteArray, val dinf: ByteArray, val stsd: ByteArray,
        val samples: MutableList<Sample>
    ) { var duration: Long = samples.sumOf { it.duration } }

    private class Box(val type: String, val start: Long, val size: Long, val header: Int) {
        val body get() = start + header
        val end get() = start + size
    }

    fun mux(video: File, audio: File, out: File): Boolean {
        return try {
            val v = parse(video, "vide") ?: return false
            val a = parse(audio, "soun") ?: return false
            if (v.samples.isEmpty() || a.samples.isEmpty()) return false
            write(v, a, out)
            out.length() > 0
        } catch (_: Throwable) {
            try { out.delete() } catch (_: Throwable) {}
            false
        }
    }

    // ---------- parsing ----------
    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<Box> {
        val list = ArrayList<Box>(); var p = from
        while (p + 8 <= to) {
            raf.seek(p)
            var size = raf.readInt().toLong() and 0xffffffffL
            val type = readType(raf)
            var header = 8
            if (size == 1L) { size = raf.readLong(); header = 16 }
            else if (size == 0L) size = to - p
            if (size < header || p + size > to) break
            list.add(Box(type, p, size, header)); p += size
        }
        return list
    }
    private fun readType(raf: RandomAccessFile): String {
        val b = ByteArray(4); raf.readFully(b); return String(b, Charsets.ISO_8859_1)
    }
    private fun bytes(raf: RandomAccessFile, box: Box): ByteArray {
        val b = ByteArray(box.size.toInt()); raf.seek(box.start); raf.readFully(b); return b
    }
    private fun u32(raf: RandomAccessFile, at: Long): Long { raf.seek(at); return raf.readInt().toLong() and 0xffffffffL }
    private fun u64(raf: RandomAccessFile, at: Long): Long { raf.seek(at); return raf.readLong() }
    private fun u16(raf: RandomAccessFile, at: Long): Int { raf.seek(at); return raf.readUnsignedShort() }

    private fun parse(file: File, wantHandler: String): Track? {
        RandomAccessFile(file, "r").use { raf ->
            val top = boxes(raf, 0, raf.length())
            val moov = top.firstOrNull { it.type == "moov" } ?: return null
            val moovKids = boxes(raf, moov.body, moov.end)
            // trex defaults for fragmented files
            var trexDur = 0L; var trexSize = 0; var trexFlags = 0L
            moovKids.firstOrNull { it.type == "mvex" }?.let { mvex ->
                boxes(raf, mvex.body, mvex.end).firstOrNull { it.type == "trex" }?.let { trex ->
                    trexDur = u32(raf, trex.body + 12); trexSize = u32(raf, trex.body + 16).toInt()
                    trexFlags = u32(raf, trex.body + 20)
                }
            }
            for (trak in moovKids.filter { it.type == "trak" }) {
                val tk = boxes(raf, trak.body, trak.end)
                val mdia = tk.firstOrNull { it.type == "mdia" } ?: continue
                val mk = boxes(raf, mdia.body, mdia.end)
                val hdlr = mk.firstOrNull { it.type == "hdlr" } ?: continue
                raf.seek(hdlr.body + 8); val handler = readType(raf)
                if (handler != wantHandler) continue
                val mdhd = mk.firstOrNull { it.type == "mdhd" } ?: return null
                val version = u32(raf, mdhd.body) ushr 24
                val timescale = u32(raf, mdhd.body + if (version == 1L) 20 else 12)
                if (timescale <= 0) return null
                val minf = mk.firstOrNull { it.type == "minf" } ?: return null
                val fk = boxes(raf, minf.body, minf.end)
                val stbl = fk.firstOrNull { it.type == "stbl" } ?: return null
                val sk = boxes(raf, stbl.body, stbl.end)
                val stsd = sk.firstOrNull { it.type == "stsd" } ?: return null
                val headerBox = fk.firstOrNull { it.type == "vmhd" || it.type == "smhd" || it.type == "nmhd" }
                val dinf = fk.firstOrNull { it.type == "dinf" }
                val samples = ArrayList<Sample>()
                val stsz = sk.firstOrNull { it.type == "stsz" }
                val count = if (stsz != null) u32(raf, stsz.body + 8).toInt() else 0
                if (count > 0) {
                    if (!regularSamples(raf, sk, stsz!!, count, samples)) return null
                } else {
                    fragmentedSamples(raf, top, trexDur, trexSize, trexFlags, samples)
                }
                if (samples.isEmpty()) return null
                // last sample duration: reuse previous if zero
                for (i in samples.indices) if (samples[i].duration <= 0)
                    samples[i].duration = if (i > 0) samples[i - 1].duration else timescale / 30
                return Track(file, handler, timescale,
                    tk.firstOrNull { it.type == "tkhd" }?.let { bytes(raf, it) } ?: ByteArray(0),
                    bytes(raf, mdhd), bytes(raf, hdlr),
                    headerBox?.let { bytes(raf, it) } ?: ByteArray(0),
                    dinf?.let { bytes(raf, it) } ?: defaultDinf(),
                    bytes(raf, stsd), samples)
            }
            return null
        }
    }

    private fun regularSamples(raf: RandomAccessFile, sk: List<Box>, stsz: Box, count: Int,
                               out: MutableList<Sample>): Boolean {
        val fixedSize = u32(raf, stsz.body + 4).toInt()
        val sizes = IntArray(count) { if (fixedSize > 0) fixedSize else u32(raf, stsz.body + 12 + it * 4L).toInt() }
        val durations = LongArray(count)
        sk.firstOrNull { it.type == "stts" }?.let { stts ->
            var idx = 0; val n = u32(raf, stts.body + 4).toInt()
            for (i in 0 until n) {
                val c = u32(raf, stts.body + 8 + i * 8L).toInt(); val d = u32(raf, stts.body + 12 + i * 8L)
                repeat(c) { if (idx < count) durations[idx++] = d }
            }
        }
        val ctos = LongArray(count)
        sk.firstOrNull { it.type == "ctts" }?.let { ctts ->
            val ver = (u32(raf, ctts.body) ushr 24).toInt()
            var idx = 0; val n = u32(raf, ctts.body + 4).toInt()
            for (i in 0 until n) {
                val c = u32(raf, ctts.body + 8 + i * 8L).toInt()
                val raw = u32(raf, ctts.body + 12 + i * 8L)
                val d = if (ver == 1) raw.toInt().toLong() else raw
                repeat(c) { if (idx < count) ctos[idx++] = d }
            }
        }
        val sync = HashSet<Int>()
        val stss = sk.firstOrNull { it.type == "stss" }
        if (stss != null) {
            val n = u32(raf, stss.body + 4).toInt()
            for (i in 0 until n) sync.add(u32(raf, stss.body + 8 + i * 4L).toInt() - 1)
        }
        val stscBox = sk.firstOrNull { it.type == "stsc" } ?: return false
        val stco = sk.firstOrNull { it.type == "stco" }
        val co64 = sk.firstOrNull { it.type == "co64" }
        if (stco == null && co64 == null) return false
        val chunkCount = u32(raf, (stco ?: co64)!!.body + 4).toInt()
        val chunkOffsets = LongArray(chunkCount) {
            if (co64 != null) u64(raf, co64.body + 8 + it * 8L) else u32(raf, stco!!.body + 8 + it * 4L)
        }
        val stscN = u32(raf, stscBox.body + 4).toInt()
        val stsc = Array(stscN) {
            intArrayOf(u32(raf, stscBox.body + 8 + it * 12L).toInt(),
                u32(raf, stscBox.body + 12 + it * 12L).toInt())
        }
        var sample = 0
        for (chunk in 0 until chunkCount) {
            var perChunk = 0
            for (e in stsc) if (e[0] <= chunk + 1) perChunk = e[1]
            var off = chunkOffsets[chunk]
            repeat(perChunk) {
                if (sample >= count) return@repeat
                out.add(Sample(off, sizes[sample], durations[sample], ctos[sample],
                    stss == null || sync.contains(sample)))
                off += sizes[sample]; sample++
            }
        }
        return sample == count
    }

    private fun fragmentedSamples(raf: RandomAccessFile, top: List<Box>, trexDur: Long,
                                  trexSize: Int, trexFlags: Long, out: MutableList<Sample>) {
        for (moof in top.filter { it.type == "moof" }) {
            for (traf in boxes(raf, moof.body, moof.end).filter { it.type == "traf" }) {
                val tk = boxes(raf, traf.body, traf.end)
                val tfhd = tk.firstOrNull { it.type == "tfhd" } ?: continue
                val tfFlags = (u32(raf, tfhd.body) and 0xffffff).toInt()
                var p = tfhd.body + 8
                var baseOffset = moof.start
                if (tfFlags and 0x000001 != 0) { baseOffset = u64(raf, p); p += 8 }
                if (tfFlags and 0x000002 != 0) p += 4
                var defDur = trexDur; var defSize = trexSize; var defFlags = trexFlags
                if (tfFlags and 0x000008 != 0) { defDur = u32(raf, p); p += 4 }
                if (tfFlags and 0x000010 != 0) { defSize = u32(raf, p).toInt(); p += 4 }
                if (tfFlags and 0x000020 != 0) { defFlags = u32(raf, p); p += 4 }
                for (trun in tk.filter { it.type == "trun" }) {
                    val ver = (u32(raf, trun.body) ushr 24).toInt()
                    val flags = (u32(raf, trun.body) and 0xffffff).toInt()
                    val n = u32(raf, trun.body + 4).toInt()
                    var q = trun.body + 8
                    var dataOffset = 0L
                    if (flags and 0x000001 != 0) { dataOffset = u32(raf, q).toInt().toLong(); q += 4 }
                    var firstFlags = defFlags
                    if (flags and 0x000004 != 0) { firstFlags = u32(raf, q); q += 4 }
                    var off = baseOffset + dataOffset
                    for (i in 0 until n) {
                        var dur = defDur; var size = defSize; var sflags = if (i == 0) firstFlags else defFlags; var cto = 0L
                        if (flags and 0x000100 != 0) { dur = u32(raf, q); q += 4 }
                        if (flags and 0x000200 != 0) { size = u32(raf, q).toInt(); q += 4 }
                        if (flags and 0x000400 != 0) { sflags = u32(raf, q); q += 4 }
                        if (flags and 0x000800 != 0) {
                            val raw = u32(raf, q); cto = if (ver == 1) raw.toInt().toLong() else raw; q += 4
                        }
                        val nonSync = (sflags ushr 16) and 1L == 1L
                        out.add(Sample(off, size, dur, cto, !nonSync))
                        off += size
                    }
                }
            }
        }
    }

    // ---------- writing ----------
    private class Chunk(val track: Track, val from: Int, val count: Int) {
        var offset = 0L
        val bytes get() = (from until from + count).sumOf { track.samples[it].size.toLong() }
    }

    private fun write(v: Track, a: Track, out: File) {
        // Interleave ~1 second of each track per chunk group.
        val chunks = ArrayList<Chunk>()
        var vi = 0; var ai = 0
        while (vi < v.samples.size || ai < a.samples.size) {
            if (vi < v.samples.size) {
                var n = 0; var t = 0L
                while (vi + n < v.samples.size && (n == 0 || t < v.timescale)) { t += v.samples[vi + n].duration; n++ }
                chunks.add(Chunk(v, vi, n)); vi += n
            }
            if (ai < a.samples.size) {
                var n = 0; var t = 0L
                while (ai + n < a.samples.size && (n == 0 || t < a.timescale)) { t += a.samples[ai + n].duration; n++ }
                chunks.add(Chunk(a, ai, n)); ai += n
            }
        }
        val ftyp = box("ftyp") { d ->
            d.writeBytes("isom"); d.writeInt(0x200)
            d.writeBytes("isom"); d.writeBytes("iso2"); d.writeBytes("avc1"); d.writeBytes("mp41")
        }
        // moov size depends only on sample/chunk counts (co64 fixed width)
        val moov = buildMoov(v, a, chunks)
        var pos = ftyp.size + 16L // mdat header (64-bit size)
        for (c in chunks) { c.offset = pos; pos += c.bytes }
        val moovFinal = buildMoov(v, a, chunks)
        check(moov.size == moovFinal.size)
        out.delete()
        RandomAccessFile(out, "rw").use { raf ->
            val ch = raf.channel
            ch.write(java.nio.ByteBuffer.wrap(ftyp))
            val mdatSize = 16 + chunks.sumOf { it.bytes }
            val hdr = ByteArrayOutputStream(); DataOutputStream(hdr).apply {
                writeInt(1); writeBytes("mdat"); writeLong(mdatSize); flush()
            }
            ch.write(java.nio.ByteBuffer.wrap(hdr.toByteArray()))
            val srcChannels = HashMap<File, FileChannel>()
            try {
                for (c in chunks) {
                    val src = srcChannels.getOrPut(c.track.src) {
                        RandomAccessFile(c.track.src, "r").channel
                    }
                    var i = c.from; val end = c.from + c.count
                    while (i < end) {
                        // merge consecutive samples into one transfer run
                        var runBytes = c.track.samples[i].size.toLong(); var j = i + 1
                        while (j < end && c.track.samples[j].offset ==
                            c.track.samples[j - 1].offset + c.track.samples[j - 1].size) {
                            runBytes += c.track.samples[j].size; j++
                        }
                        var done = 0L
                        while (done < runBytes) {
                            val n = src.transferTo(c.track.samples[i].offset + done,
                                runBytes - done, ch)
                            if (n <= 0) throw IllegalStateException("short copy")
                            done += n
                        }
                        i = j
                    }
                }
            } finally { srcChannels.values.forEach { try { it.close() } catch (_: Throwable) {} } }
            ch.write(java.nio.ByteBuffer.wrap(moovFinal))
        }
    }

    private fun buildMoov(v: Track, a: Track, chunks: List<Chunk>): ByteArray {
        val movieScale = 1000L
        val mvhd = box("mvhd") { d ->
            d.writeInt(0); d.writeInt(0); d.writeInt(0); d.writeInt(movieScale.toInt())
            val dur = maxOf(v.duration * movieScale / v.timescale, a.duration * movieScale / a.timescale)
            d.writeInt(dur.toInt()); d.writeInt(0x00010000); d.writeShort(0x0100); d.writeShort(0)
            d.writeInt(0); d.writeInt(0)
            intArrayOf(0x00010000,0,0, 0,0x00010000,0, 0,0,0x40000000).forEach { d.writeInt(it) }
            repeat(6) { d.writeInt(0) }; d.writeInt(3)
        }
        return box("moov") { d ->
            d.write(mvhd)
            d.write(buildTrak(v, 1, chunks.filter { it.track === v }))
            d.write(buildTrak(a, 2, chunks.filter { it.track === a }))
        }
    }

    private fun buildTrak(t: Track, id: Int, chunks: List<Chunk>): ByteArray {
        val tkhd = if (t.tkhd.isNotEmpty()) patchTkhd(t, id) else ByteArray(0)
        val mdhd = patchMdhd(t)
        val stbl = box("stbl") { d ->
            d.write(t.stsd)
            d.write(rleBox("stts", t.samples.map { it.duration }))
            if (t.samples.any { it.cto != 0L }) d.write(rleBox("ctts", t.samples.map { it.cto }, signed = true))
            val syncIdx = t.samples.indices.filter { t.samples[it].sync }
            if (syncIdx.size < t.samples.size) d.write(box("stss") { s ->
                s.writeInt(0); s.writeInt(syncIdx.size); syncIdx.forEach { s.writeInt(it + 1) }
            })
            d.write(box("stsc") { s ->
                // run-length of samples-per-chunk
                val runs = ArrayList<IntArray>()
                chunks.forEachIndexed { i, c ->
                    if (runs.isEmpty() || runs.last()[1] != c.count) runs.add(intArrayOf(i + 1, c.count))
                }
                s.writeInt(0); s.writeInt(runs.size)
                runs.forEach { s.writeInt(it[0]); s.writeInt(it[1]); s.writeInt(1) }
            })
            d.write(box("stsz") { s ->
                s.writeInt(0); s.writeInt(0); s.writeInt(t.samples.size)
                t.samples.forEach { s.writeInt(it.size) }
            })
            d.write(box("co64") { s ->
                s.writeInt(0); s.writeInt(chunks.size); chunks.forEach { s.writeLong(it.offset) }
            })
        }
        val minf = box("minf") { d -> d.write(t.minfHeader); d.write(t.dinf); d.write(stbl) }
        val mdia = box("mdia") { d -> d.write(mdhd); d.write(t.hdlr); d.write(minf) }
        return box("trak") { d -> d.write(tkhd); d.write(mdia) }
    }

    private fun patchTkhd(t: Track, id: Int): ByteArray {
        val b = t.tkhd.copyOf()
        val ver = b[8].toInt()
        val idAt = if (ver == 1) 8 + 4 + 8 + 8 else 8 + 4 + 4 + 4
        put32(b, idAt, id.toLong())
        val durAt = idAt + 8
        val movieDur = t.duration * 1000 / t.timescale
        if (ver == 1) put64(b, durAt, movieDur) else put32(b, durAt, movieDur)
        b[11] = 7 // enabled | in_movie | in_preview
        return b
    }
    private fun patchMdhd(t: Track): ByteArray {
        val b = t.mdhd.copyOf(); val ver = b[8].toInt()
        if (ver == 1) put64(b, 8 + 4 + 8 + 8 + 4, t.duration)
        else put32(b, 8 + 4 + 4 + 4 + 4, t.duration)
        return b
    }
    private fun put32(b: ByteArray, at: Int, v: Long) {
        for (i in 0..3) b[at + i] = (v ushr (24 - 8 * i)).toByte()
    }
    private fun put64(b: ByteArray, at: Int, v: Long) {
        for (i in 0..7) b[at + i] = (v ushr (56 - 8 * i)).toByte()
    }

    private fun rleBox(type: String, values: List<Long>, signed: Boolean = false): ByteArray {
        val runs = ArrayList<LongArray>()
        for (v in values) {
            if (runs.isEmpty() || runs.last()[1] != v) runs.add(longArrayOf(1, v)) else runs.last()[0]++
        }
        return box(type) { d ->
            d.writeInt(if (signed) 0x01000000 else 0); d.writeInt(runs.size)
            runs.forEach { d.writeInt(it[0].toInt()); d.writeInt(it[1].toInt()) }
        }
    }

    private fun defaultDinf(): ByteArray = box("dinf") { d ->
        d.write(box("dref") { r ->
            r.writeInt(0); r.writeInt(1)
            r.write(box("url ") { u -> u.writeInt(1) })
        })
    }

    private fun box(type: String, body: (DataOutputStream) -> Unit): ByteArray {
        val payload = ByteArrayOutputStream(); DataOutputStream(payload).apply { body(this); flush() }
        val out = ByteArrayOutputStream(); DataOutputStream(out).apply {
            writeInt(payload.size() + 8); writeBytes(type); write(payload.toByteArray()); flush()
        }
        return out.toByteArray()
    }
}
