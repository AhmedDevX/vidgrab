package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** The merge rebuilds both sample tables from zero, so every statement a fragmented input makes about where its track
 *  starts has to be carried into the result by hand: the decode time its first fragment states in tfdt, plus the
 *  composition offset of its first presented frame. Dropping that made two streams that do not begin at the same
 *  instant play shifted against each other for the whole file, with every sample count and both durations still
 *  adding up - which is exactly what his 1.6.66 log showed: v=124287 samples to 4971480 ms, a=214106 to 4971531 ms,
 *  and a picture that ran behind the sound.
 *
 *  These tests move the audio fixture's tfdt one second forward and read the result the way a player does. */
class Mp4RemuxSyncTest {

    private fun fixture(name: String): File {
        val src = javaClass.classLoader!!.getResourceAsStream(name)
            ?: throw AssertionError("missing fixture $name")
        val f = File.createTempFile("fx-", "-" + name)
        src.use { input -> f.outputStream().use { input.copyTo(it) } }
        f.deleteOnExit()
        return f
    }

    // --- a box reader written for the test, not shared with Mp4Remux ---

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

    private fun put32(b: ByteArray, at: Int, v: Long) {
        b[at] = ((v shr 24) and 0xff).toByte(); b[at + 1] = ((v shr 16) and 0xff).toByte()
        b[at + 2] = ((v shr 8) and 0xff).toByte(); b[at + 3] = (v and 0xff).toByte()
    }

    /** Moves the decode time the file's first fragment states, in the input's own media ticks. */
    private fun shiftFirstTfdt(f: File, ticks: Long) {
        RandomAccessFile(f, "rw").use { raf ->
            val top = boxes(raf, 0, raf.length())
            val moof = top.first { it.type == "moof" }
            val traf = boxes(raf, moof.body, moof.end).first { it.type == "traf" }
            val tfdt = child(raf, traf, "tfdt") ?: throw AssertionError("fixture has no tfdt")
            val body = ByteArray(tfdt.size.toInt() - tfdt.header)
            raf.seek(tfdt.body); raf.readFully(body)
            if (body[0].toInt() == 1) {
                val v = ticks
                for (i in 0 until 8) body[4 + i] = ((v shr (56 - 8 * i)) and 0xff).toByte()
            } else {
                put32(body, 4, ticks)
            }
            raf.seek(tfdt.body); raf.write(body)
        }
    }

    private fun timescale(raf: RandomAccessFile, trak: B): Long {
        val mdhd = path(raf, trak, "mdia", "mdhd")!!
        val b = ByteArray(mdhd.size.toInt() - mdhd.header)
        raf.seek(mdhd.body); raf.readFully(b)
        return if (b[0].toInt() == 1) u32(b, 20) else u32(b, 12)
    }

    private fun handler(raf: RandomAccessFile, trak: B): String {
        val h = path(raf, trak, "mdia", "hdlr")!!
        val b = ByteArray(4)
        raf.seek(h.body + 8); raf.readFully(b)
        return String(b, Charsets.ISO_8859_1)
    }

    /** The track's edits as a player reads them: (segment duration in movie ticks, media time). */
    private class Edit(val duration: Long, val mediaTime: Long)

    private fun edits(f: File, wantHandler: String): List<Edit> {
        RandomAccessFile(f, "r").use { raf ->
            val moov = boxes(raf, 0, raf.length()).first { it.type == "moov" }
            val trak = boxes(raf, moov.body, moov.end).first { it.type == "trak" && handler(raf, it) == wantHandler }
            val elst = path(raf, trak, "edts", "elst") ?: return emptyList()
            val b = ByteArray(elst.size.toInt() - elst.header)
            raf.seek(elst.body); raf.readFully(b)
            val version = b[0].toInt()
            val count = u32(b, 4).toInt()
            val out = ArrayList<Edit>()
            var at = 8
            for (i in 0 until count) {
                if (version == 1) {
                    val dur = ((u32(b, at).toLong() shl 32) or u32(b, at + 4))
                    val mt = ((u32(b, at + 8).toLong() shl 32) or u32(b, at + 12))
                    out.add(Edit(dur, mt)); at += 20
                } else {
                    out.add(Edit(u32(b, at), u32(b, at + 4).let { if (it > 0x7fffffffL) it - 0x100000000L else it }))
                    at += 12
                }
            }
            return out
        }
    }

    private var lastMerged: File? = null

    private fun merge(video: File, audio: File, name: String): Mp4Remux.Result {
        val out = File.createTempFile("merged-", ".mp4")
        out.deleteOnExit()
        val r = Mp4Remux.merge(video, audio, out)
        lastMerged = out
        // Kept where the CI job can pick it up, so the file the merge really writes can be opened by a real player
        // and measured, not only read back by this test's own box reader.
        val keep = File("build/test-sync").apply { mkdirs() }
        out.copyTo(File(keep, name), overwrite = true)
        return r
    }

    @Test
    fun aStreamThatStartsLaterKeepsItsOffset() {
        val video = fixture("fx_v_frag.mp4")
        val audio = fixture("fx_a_frag.m4a")
        val audioScale = RandomAccessFile(audio, "r").use { raf ->
            val moov = boxes(raf, 0, raf.length()).first { it.type == "moov" }
            timescale(raf, boxes(raf, moov.body, moov.end).first { it.type == "trak" })
        }
        // One second of the audio's own media time, stated the way a DASH fragment states it.
        shiftFirstTfdt(audio, audioScale)
        val r = merge(video, audio, "audio-late-by-1s.mp4")
        val merged = lastMerged!!
        // The number the merge itself worked out for each stream's start, before any edit list is written: the audio
        // one comes from the tfdt this test moved, so a zero here means the fragment's start was never read.
        assertTrue("the audio's start must come from its tfdt, was " + r.aStartUs + "us", r.aStartUs in 990_000L..1_010_000L)
        assertTrue("the video starts at the top, was " + r.vStartUs + "us", r.vStartUs < 40_000L)
        val vEdits = edits(merged, "vide")
        val aEdits = edits(merged, "soun")
        // The video starts the movie, so it has no empty edit in front.
        assertTrue("the video must not be held back: " + vEdits.map { it.duration to it.mediaTime },
            vEdits.none { it.mediaTime < 0 })
        // The audio starts a second later and must say so, in movie ticks.
        assertEquals("the audio must carry one empty edit and one real edit: " +
            aEdits.map { it.duration to it.mediaTime }, 2, aEdits.size)
        assertEquals("the empty edit holds the audio back by one second of movie time", -1L, aEdits[0].mediaTime)
        // One second of movie time, less the composition offset the video's own first frame carries (the picture's
        // edit starts there), which is at most a frame or two. A tenth of a second is the tolerance for that.
        assertTrue("the empty edit must hold the audio back about a second, was " + aEdits[0].duration +
            " movie ticks: " + aEdits.map { it.duration to it.mediaTime },
            aEdits[0].duration in 900L..1000L)
    }

    @Test
    fun streamsThatStartTogetherGetNoEmptyEdit() {
        merge(fixture("fx_v_frag.mp4"), fixture("fx_a_frag.m4a"), "streams-aligned.mp4")
        val merged = lastMerged!!
        assertTrue("no empty edit on the video: " + edits(merged, "vide").map { it.mediaTime },
            edits(merged, "vide").none { it.mediaTime < 0 })
        assertTrue("no empty edit on the audio: " + edits(merged, "soun").map { it.mediaTime },
            edits(merged, "soun").none { it.mediaTime < 0 })
    }
}
