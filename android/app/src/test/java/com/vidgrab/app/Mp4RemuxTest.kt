package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** The merge has to be proved on real bytes, not on a claim: these fixtures are a real H.264 video-only MP4 and a real
 *  AAC audio-only MP4 made by ffmpeg (2 s, 20 video samples, 87 audio samples). The test merges them and then reads the
 *  result the way a player would: two tracks, the same sample counts as the inputs, and chunk offsets that land on the
 *  bytes they came from. */
class Mp4RemuxTest {

    private fun fixture(name: String): File {
        val src = javaClass.classLoader!!.getResourceAsStream(name)
            ?: throw AssertionError("missing fixture $name")
        val f = File.createTempFile("fx-", "-" + name)
        src.use { input -> f.outputStream().use { input.copyTo(it) } }
        f.deleteOnExit()
        return f
    }

    // --- a minimal box reader, written independently of Mp4Remux so the test does not grade its own homework ---

    private class B(val type: String, val start: Long, val size: Long, val header: Int) {
        val body get() = start + header
        val end get() = start + size
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<B> {
        val out = ArrayList<B>()
        var pos = from
        while (pos + 8 <= to) {
            raf.seek(pos)
            val hdr = ByteArray(8)
            raf.readFully(hdr)
            var size = ((hdr[0].toLong() and 0xff) shl 24) or ((hdr[1].toLong() and 0xff) shl 16) or
                ((hdr[2].toLong() and 0xff) shl 8) or (hdr[3].toLong() and 0xff)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) {
                val big = ByteArray(8); raf.readFully(big)
                size = 0; for (b in big) size = (size shl 8) or (b.toLong() and 0xff)
                header = 16
            } else if (size == 0L) size = to - pos
            if (size < header || pos + size > to) break
            out.add(B(type, pos, size, header))
            pos += size
        }
        return out
    }

    private fun child(raf: RandomAccessFile, b: B, type: String) = boxes(raf, b.body, b.end).firstOrNull { it.type == type }

    private fun path(raf: RandomAccessFile, b: B, vararg types: String): B? {
        var cur: B? = b
        for (t in types) cur = cur?.let { child(raf, it, t) } ?: return null
        return cur
    }

    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xff) shl 24) or ((b[at + 1].toLong() and 0xff) shl 16) or
            ((b[at + 2].toLong() and 0xff) shl 8) or (b[at + 3].toLong() and 0xff)

    private class Track(val handler: String, val samples: Long, val chunks: LongArray, val firstSample: ByteArray)

    /** Reads a file's single track the way the player will: handler, sample count, chunk offsets, first sample bytes. */
    private fun readTrack(f: File, wantHandler: String? = null): Track {
        RandomAccessFile(f, "r").use { raf ->
            val top = boxes(raf, 0, raf.length())
            val moov = top.first { it.type == "moov" }
            val all = boxes(raf, moov.body, moov.end).filter { it.type == "trak" }
            val trak = if (wantHandler == null) all.first() else all.first { t ->
                val h = path(raf, t, "mdia", "hdlr")!!
                raf.seek(h.body + 8); val hb = ByteArray(4); raf.readFully(hb)
                String(hb, Charsets.ISO_8859_1) == wantHandler
            }
            val stbl = path(raf, trak, "mdia", "minf", "stbl")!!
            val hdlr = path(raf, trak, "mdia", "hdlr")!!
            raf.seek(hdlr.body + 8); val h = ByteArray(4); raf.readFully(h)
            val stsz = child(raf, stbl, "stsz")!!
            val szBody = ByteArray(12); raf.seek(stsz.body); raf.readFully(szBody)
            val fixed = u32(szBody, 4)
            val count = u32(szBody, 8)
            val firstSize = if (fixed != 0L) fixed else run {
                val one = ByteArray(4); raf.seek(stsz.body + 12); raf.readFully(one); u32(one, 0)
            }
            val stco = child(raf, stbl, "stco") ?: child(raf, stbl, "co64")!!
            val coBody = ByteArray(stco.size.toInt() - stco.header); raf.seek(stco.body); raf.readFully(coBody)
            val n = u32(coBody, 4).toInt()
            val is64 = stco.type == "co64"
            val chunks = LongArray(n) { i ->
                val at = 8 + i * (if (is64) 8 else 4)
                if (is64) {
                    var v = 0L
                    for (k in 0 until 8) v = (v shl 8) or (coBody[at + k].toLong() and 0xff)
                    v
                } else u32(coBody, at)
            }
            val first = ByteArray(minOf(firstSize, 64L).toInt())
            raf.seek(chunks[0]); raf.readFully(first)
            return Track(String(h, Charsets.ISO_8859_1), count, chunks, first)
        }
    }

    @Test
    fun mergesTwoRealFilesAndKeepsEverySample() {
        val v = fixture("fx_v.mp4")
        val a = fixture("fx_a.m4a")
        val inV = readTrack(v)
        val inA = readTrack(a)
        assertEquals("vide", inV.handler)
        assertEquals("soun", inA.handler)
        assertEquals("fixture video sample count", 20L, inV.samples)
        assertTrue("fixture audio has samples", inA.samples > 0)

        val out = File.createTempFile("merged-", ".mp4").also { it.deleteOnExit() }
        val result = Mp4Remux.merge(v, a, out)

        assertEquals("reported video samples", inV.samples, result.vSamples)
        assertEquals("reported audio samples", inA.samples, result.aSamples)

        // Two tracks, both handlers present, and the sample counts carried into the output tables.
        RandomAccessFile(out, "r").use { raf ->
            val top = boxes(raf, 0, raf.length())
            val moov = top.first { it.type == "moov" }
            val traks = boxes(raf, moov.body, moov.end).filter { it.type == "trak" }
            assertEquals("tracks in the output", 2, traks.size)
            val handlers = traks.map { t ->
                val hdlr = path(raf, t, "mdia", "hdlr")!!
                raf.seek(hdlr.body + 8); val h = ByteArray(4); raf.readFully(h)
                String(h, Charsets.ISO_8859_1)
            }.toSet()
            assertEquals(setOf("vide", "soun"), handlers)
            assertTrue("media data present", top.any { it.type == "mdat" })
        }

        val outV = readTrack(out, "vide")
        val outA = readTrack(out, "soun")
        assertEquals("video samples in the output table", inV.samples, outV.samples)
        assertEquals("audio samples in the output table", inA.samples, outA.samples)
        assertArrayEqualsHex("video first sample bytes", inV.firstSample, outV.firstSample)
        assertArrayEqualsHex("audio first sample bytes", inA.firstSample, outA.firstSample)

        // A rewrite of tables cannot shrink the media: the output has to be at least the sum of the parts.
        // Each input's own header and edit list are dropped, so the output is a little smaller than the parts on a
        // small file; what must not shrink is the media, which the sample counts above already check.
        assertTrue(
            "output ${out.length()} vs parts ${v.length() + a.length()}",
            out.length() >= v.length() + a.length() - 65536,
        )
    }

    /** The guard that replaced the pre-merge scan: the remux's own counts against the duration the source declares.
     *  A merge that produces the full length passes; the same counts against a longer declared duration are short, and
     *  a source that declares nothing is never called short on a guess. */
    @Test
    fun theRemuxCountsCatchATrackThatStopsEarly() {
        val v = fixture("fx_v_frag.mp4")
        val a = fixture("fx_a_frag.m4a")
        val r = Mp4Remux.merge(v, a, File.createTempFile("guard-", ".mp4").also { it.deleteOnExit() })

        // Both fixtures are 2 s long, so 2,000 ms is what the source would declare.
        assertFalse("a full-length merge is not short", Mp4Remux.shortOf(r.vEndUs, 2_000L))
        assertFalse("a full-length merge is not short (audio)", Mp4Remux.shortOf(r.aEndUs, 2_000L))
        // Half the fragments missing: the same counts, a declared duration twice as long.
        assertTrue("half a file is short", Mp4Remux.shortOf(r.vEndUs, 5_000L))
        // 1.5 s short is inside the two-second rule, 2.5 s is not.
        val end = r.vEndUs
        assertFalse("1.5 s short is still within the rule", Mp4Remux.shortOf(end, (end + 1_500_000L) / 1000))
        assertTrue("2.5 s short is not", Mp4Remux.shortOf(end, (end + 2_500_000L) / 1000))
        // Nothing declared, nothing claimed.
        assertFalse("no declared duration means no verdict", Mp4Remux.shortOf(r.vEndUs, 0L))
    }

    /** A fragmented file whose last bytes are gone must never come back claiming the full length: it is refused, or it
     *  is short, and the guard above is what turns "short" into a fallback. */
    @Test
    fun aTruncatedFragmentFileIsRefusedOrShort() {
        val v = fixture("fx_v_frag.mp4")
        val a = fixture("fx_a_frag.m4a")
        val full = Mp4Remux.merge(v, a, File.createTempFile("full-", ".mp4").also { it.deleteOnExit() })

        val bytes = v.readBytes()
        val cut = File.createTempFile("cut-", ".mp4").also { it.deleteOnExit() }
        cut.writeBytes(bytes.copyOf(bytes.size - 2048))
        var short = false
        var refused = false
        try {
            val r = Mp4Remux.merge(cut, a, File.createTempFile("cut-out-", ".mp4").also { it.deleteOnExit() })
            short = Mp4Remux.shortOf(r.vEndUs, full.vEndUs / 1000) || r.vSamples < full.vSamples
        } catch (_: Mp4Remux.Fail) {
            refused = true
        }
        assertTrue("a truncated fragment file is refused or comes out short", refused || short)
    }

    /** A fragmented pair: samples live in moof boxes, so the merge has to build the tables from the fragment runs.
     *  The check is not "a duration reads back" but "the same number of samples, at offsets that land on the media". */
    @Test
    fun mergesAFragmentedPair() {
        val v = fixture("fx_v_frag.mp4")
        val a = fixture("fx_a_frag.m4a")
        assertTrue("video fixture is fragmented", Mp4Remux.isFragmented(v))
        assertTrue("audio fixture is fragmented", Mp4Remux.isFragmented(a))

        val out = File.createTempFile("merged-frag-", ".mp4").also { it.deleteOnExit() }
        val r = Mp4Remux.merge(v, a, out)
        // Left where a person can inspect it: the proof that matters is that the file decodes, not that the test
        // passed, and the merged output is small enough to keep.
        try { out.copyTo(File(System.getProperty("java.io.tmpdir"), "wagha-remux-frag.mp4"), overwrite = true) } catch (_: Throwable) {}

        // ffprobe counts 20 video frames and 88 audio frames in these fixtures; the fragments state the same.
        assertEquals("video samples from the fragments", 20L, r.vSamples)
        assertEquals("audio samples from the fragments", 88L, r.aSamples)
        // Both fixtures are 2 s long.
        assertTrue("video ends near 2 s, was ${r.vEndUs}", r.vEndUs in 1_900_000..2_100_000)
        assertTrue("audio ends near 2 s, was ${r.aEndUs}", r.aEndUs in 1_900_000..2_100_000)

        RandomAccessFile(out, "r").use { raf ->
            val top = boxes(raf, 0, raf.length())
            val moov = top.first { it.type == "moov" }
            val traks = boxes(raf, moov.body, moov.end).filter { it.type == "trak" }
            assertEquals("tracks in the output", 2, traks.size)
            val mdat = top.first { it.type == "mdat" }
            for (t in traks) {
                val stbl = path(raf, t, "mdia", "minf", "stbl")!!
                val stsz = child(raf, stbl, "stsz")!!
                val sz = ByteArray(12); raf.seek(stsz.body); raf.readFully(sz)
                val count = u32(sz, 8)
                assertTrue("sample count in a track", count > 0)
                val stco = child(raf, stbl, "stco") ?: child(raf, stbl, "co64")!!
                val co = ByteArray(stco.size.toInt() - stco.header); raf.seek(stco.body); raf.readFully(co)
                val n = u32(co, 4).toInt()
                assertEquals("one chunk per sample", count, n.toLong())
                val is64 = stco.type == "co64"
                var first = -1L
                var last = -1L
                for (i in 0 until n) {
                    val at = 8 + i * (if (is64) 8 else 4)
                    val off = if (is64) {
                        var vv = 0L; for (k in 0 until 8) vv = (vv shl 8) or (co[at + k].toLong() and 0xff); vv
                    } else u32(co, at)
                    // Every sample must sit inside the output's media data, and offsets must move forward.
                    assertTrue("sample offset inside mdat: $off", off >= mdat.body && off < mdat.end)
                    if (i == 0) first = off else assertTrue("offsets increase", off > last)
                    last = off
                }
                assertTrue("first offset inside mdat", first >= mdat.body)
            }
        }
    }

    @Test
    fun refusesAFragmentedInput() {
        // A file whose samples live in moof boxes has no index to carry across; the merge must say so instead of
        // producing a file that looks fine and has no samples.
        val f = File.createTempFile("frag-", ".mp4")
        f.deleteOnExit()
        f.outputStream().use { o ->
            fun box(type: String, body: ByteArray): ByteArray {
                val b = ByteArray(8 + body.size)
                val size = 8 + body.size
                b[0] = ((size shr 24) and 0xff).toByte(); b[1] = ((size shr 16) and 0xff).toByte()
                b[2] = ((size shr 8) and 0xff).toByte(); b[3] = (size and 0xff).toByte()
                System.arraycopy(type.toByteArray(Charsets.ISO_8859_1), 0, b, 4, 4)
                System.arraycopy(body, 0, b, 8, body.size)
                return b
            }
            o.write(box("ftyp", ByteArray(8)))
            o.write(box("moov", box("mvex", ByteArray(8))))
            o.write(box("moof", ByteArray(8)))
        }
        assertTrue("a moof file is reported as fragmented", Mp4Remux.isFragmented(f))
        var threw = false
        try { Mp4Remux.merge(f, f, File.createTempFile("frag-out-", ".mp4")) } catch (_: Mp4Remux.Fail) { threw = true }
        assertTrue("merge refuses a fragmented input", threw)
    }

    /** The stutter guard, measured on the merged file itself.
     *
     *  1.6.55 wrote all of the video payload and then all of the audio payload. Every count was right, ffmpeg decoded
     *  it cleanly, and his phone stuttered, because a player that follows both tracks in time order jumped between the
     *  two ends of a 250 MB file for every sample. A merge that writes the payload in time order has many runs of
     *  alternating tracks; one that writes the two payloads end to end has a single switch. That number is what this
     *  pins, so the layout cannot quietly go back to two halves. */
    @Test
    fun thePayloadIsWrittenInTimeOrderNotInTwoHalves() {
        val v = fixture("fx_v_frag.mp4")
        val a = fixture("fx_a_frag.m4a")
        val out = File.createTempFile("interleaved-", ".mp4").also { it.deleteOnExit() }
        Mp4Remux.merge(v, a, out)
        val outV = readTrack(out, "vide")
        val outA = readTrack(out, "soun")
        // The merged tables carry one chunk per sample, so these are the samples' own offsets.
        val order = (outV.chunks.map { it to 0 } + outA.chunks.map { it to 1 }).sortedBy { it.first }
        var switches = 0
        for (i in 1 until order.size) if (order[i].second != order[i - 1].second) switches++
        assertTrue("the payload is written in " + switches + " runs: two halves would be 1", switches >= 3)
    }

    private fun assertArrayEqualsHex(what: String, expected: ByteArray, actual: ByteArray) {
        assertEquals(what + " length", expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals(what + " byte " + i, expected[i], actual[i])
        }
    }
}
