package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** The merge rebuilds the sample table of a fragmented input, so the input's own edit list cannot be copied into the
 *  result: it describes the timeline of a table that no longer exists. A DASH init states segment_duration 0
 *  ("unknown") and media_time 1024, and 1.6.54 shipped exactly that, which is a video track a player starts late or
 *  never starts at all while every count and the movie length still add up.
 *
 *  These tests put that edit list into the fragmented fixture, merge it, and read the result the way a player does. */
class Mp4RemuxEditListTest {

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

    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xff) shl 24) or ((b[at + 1].toLong() and 0xff) shl 16) or
            ((b[at + 2].toLong() and 0xff) shl 8) or (b[at + 3].toLong() and 0xff)

    private fun put32(b: ByteArray, at: Int, v: Long) {
        b[at] = ((v shr 24) and 0xff).toByte()
        b[at + 1] = ((v shr 16) and 0xff).toByte()
        b[at + 2] = ((v shr 8) and 0xff).toByte()
        b[at + 3] = (v and 0xff).toByte()
    }

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArray(8 + body.size)
        put32(out, 0, (8 + body.size).toLong())
        System.arraycopy(type.toByteArray(Charsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(body, 0, out, 8, body.size)
        return out
    }

    /** The same file with one edit in front of its first track: [segmentDuration] movie ticks of [mediaTime]. A
     *  negative [mediaTime] is an empty edit, which holds the track back by a gap instead of playing anything. */
    private fun withEditList(file: File, segmentDuration: Long, mediaTime: Long): File {
        val d = file.readBytes()
        val raf = RandomAccessFile(file, "r")
        val moov: B
        val trak: B
        try {
            moov = boxes(raf, 0, raf.length()).firstOrNull { it.type == "moov" } ?: throw AssertionError("no moov")
            trak = boxes(raf, moov.body, moov.end).firstOrNull { it.type == "trak" } ?: throw AssertionError("no trak")
        } finally {
            raf.close()
        }
        val elstBody = ByteArray(20)
        put32(elstBody, 0, 0)                    // version 0, no flags
        put32(elstBody, 4, 1)                    // one entry
        put32(elstBody, 8, segmentDuration)
        put32(elstBody, 12, mediaTime and 0xffffffffL)
        put32(elstBody, 16, 0x00010000)          // media_rate 1.0
        val edts = box("edts", box("elst", elstBody))
        // trak body: everything before the end, with the edit box appended after the track header.
        val trakBody = d.copyOfRange(trak.body.toInt(), trak.end.toInt())
        val newTrak = box("trak", trakBody + edts)
        val moovBody = d.copyOfRange(moov.body.toInt(), moov.end.toInt())
        val at = (trak.start - moov.body).toInt()
        val newMoov = box("moov", moovBody.copyOfRange(0, at) + newTrak + moovBody.copyOfRange(at + trak.size.toInt(), moovBody.size))
        val bytes = d.copyOfRange(0, moov.start.toInt()) + newMoov + d.copyOfRange(moov.end.toInt(), d.size)
        // The index grew in front of the media, so every fragment moved. A fragment that states where its data sits
        // absolutely (base-data-offset-present) has to be told the new place, or the file is not the one under test.
        val delta = (newMoov.size - moov.size).toLong()
        var i = 0
        while (i + 16 <= bytes.size) {
            if (bytes[i + 4] == 't'.code.toByte() && bytes[i + 5] == 'f'.code.toByte() &&
                bytes[i + 6] == 'h'.code.toByte() && bytes[i + 7] == 'd'.code.toByte()) {
                val flags = u32(bytes, i + 8)
                if (flags and 0x1L != 0L && i + 24 <= bytes.size) {
                    var v = 0L
                    for (k in 0 until 8) v = (v shl 8) or (bytes[i + 16 + k].toLong() and 0xff)
                    v += delta
                    for (k in 0 until 8) bytes[i + 16 + k] = ((v shr (56 - 8 * k)) and 0xff).toByte()
                }
            }
            i++
        }
        val out = File.createTempFile("edit-", "-" + file.name)
        out.deleteOnExit()
        out.writeBytes(bytes)
        return out
    }

    /** Every edit in the merged file, as (segment duration, media time), with the handler of the track it belongs to. */
    private fun edits(file: File): List<Pair<String, Pair<Long, Long>>> {
        val raf = RandomAccessFile(file, "r")
        try {
            val out = ArrayList<Pair<String, Pair<Long, Long>>>()
            val moov = boxes(raf, 0, raf.length()).firstOrNull { it.type == "moov" } ?: throw AssertionError("no moov")
            for (trak in boxes(raf, moov.body, moov.end).filter { it.type == "trak" }) {
                val hdlr = boxes(raf, trak.body, trak.end).firstOrNull { it.type == "mdia" }
                    ?.let { boxes(raf, it.body, it.end).firstOrNull { k -> k.type == "hdlr" } }
                    ?: throw AssertionError("no handler")
                val kind = ByteArray(4)
                raf.seek(hdlr.body + 8); raf.readFully(kind)
                val edts = boxes(raf, trak.body, trak.end).firstOrNull { it.type == "edts" } ?: continue
                val elst = boxes(raf, edts.body, edts.end).firstOrNull { it.type == "elst" } ?: continue
                val b = ByteArray(elst.size.toInt() - elst.header)
                raf.seek(elst.body); raf.readFully(b)
                val n = u32(b, 4).toInt()
                for (i in 0 until n) {
                    val at = 8 + i * 12
                    out.add(String(kind, Charsets.ISO_8859_1) to (u32(b, at) to u32(b, at + 4).let { v ->
                        if (v > 0x7fffffffL) v - 0x100000000L else v
                    }))
                }
            }
            return out
        } finally {
            raf.close()
        }
    }

    @Test
    fun aDashEditListIsRebuiltInsteadOfCopied() {
        val v = withEditList(fixture("fx_v_frag.mp4"), 0L, 1024L)
        val a = fixture("fx_a_frag.m4a")
        val out = File.createTempFile("merge-", ".mp4")
        try {
            Mp4Remux.merge(v, a, out)
            val edits = edits(out)
            assertTrue("no track may carry an edit that starts before its media: $edits", edits.all { it.second.second >= 0 })
            assertTrue("every edit must state a real length, was $edits", edits.all { it.second.first > 0 })
            assertEquals("one edit per track at most: $edits", edits.map { it.first }.distinct().size, edits.size)
        } finally {
            out.delete()
        }
    }

    @Test
    fun anEmptyEditFromTheInputIsKept() {
        // media_time -1 is a gap in front of the media: the stream is asking to be held back by that much, which is how
        // a muxer states an offset. This test used to demand the opposite - that the gap never survive - and that rule
        // was the bug: dropped, the whole track moves earlier by the gap and the other stream sits behind it for the
        // rest of the file. That is what every download did, and it looked like the picture lagging the sound.
        val v = withEditList(fixture("fx_v_frag.mp4"), 3000L, -1L)
        val a = fixture("fx_a_frag.m4a")
        val out = File.createTempFile("merge-", ".mp4")
        try {
            val r = Mp4Remux.merge(v, a, out)
            assertEquals("the merge must report the hold it applied", 3_000_000L, r.vHoldUs)
            val edits = edits(out)
            val picture = edits.filter { it.first == "vide" }
            assertEquals("the picture must carry the delay it asked for: $edits", 2, picture.size)
            assertEquals("the empty edit holds it back by the stated 3000 ms of movie time", 3000L, picture[0].second.first)
            assertEquals(-1L, picture[0].second.second)
            assertTrue("the sound must not be held back: $edits", edits.none { it.first == "soun" })
        } finally {
            out.delete()
        }
    }

    @Test
    fun aDelayTheInputAsksForIsKept() {
        // A stream whose init segment says "hold me back 500 ms" has to say it after the merge too. The merge used to
        // drop the empty edit whenever the track's own start was zero, which moved the sound 500 ms earlier and left
        // the picture behind it for the rest of the file: constant, on every download, and invisible in startV/startA.
        val v = fixture("fx_v_frag.mp4")
        val a = withEditList(fixture("fx_a_frag.m4a"), 500L, -1L)
        val out = File.createTempFile("merge-", ".mp4")
        try {
            val r = Mp4Remux.merge(v, a, out)
            assertEquals("the merge must report the hold it applied", 500_000L, r.aHoldUs)
            val edits = edits(out)
            val sound = edits.filter { it.first == "soun" }
            assertEquals("the sound must carry an empty edit and then its play: $edits", 2, sound.size)
            assertEquals("the empty edit holds the sound back 500 ms of movie time", 500L, sound[0].second.first)
            assertEquals(-1L, sound[0].second.second)
            assertEquals("the play starts at the beginning of the media", 0L, sound[1].second.second)
            assertTrue("the picture must not be held back: $edits", edits.none { it.first == "vide" })
        } finally {
            out.delete()
        }
    }

    @Test
    fun aPlainInputWithoutAnEditListGetsNoneInvented() {
        val out = File.createTempFile("merge-", ".mp4")
        try {
            Mp4Remux.merge(fixture("fx_v_frag.mp4"), fixture("fx_a_frag.m4a"), out)
            val edits = edits(out)
            assertNull("nothing to state, so no edit list: $edits", edits.firstOrNull { it.first == "soun" })
            assertTrue("no empty edit either way: $edits", edits.none { it.second.second < 0 })
        } finally {
            out.delete()
        }
    }
}
