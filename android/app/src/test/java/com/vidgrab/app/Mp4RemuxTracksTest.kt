package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * The merged file as a player reads it, not as the merge counts it.
 *
 * 1.6.52 shipped every video with sound and no picture. The tables were right, so no count could see it: both tracks
 * carried track ID 1, because each input is a one-track file, and a player keys its sources by that number. These
 * tests pin what a player needs: two tracks with two different IDs, a real duration in each track header, and the
 * index in front of the media.
 */
class Mp4RemuxTracksTest {

    private fun fixture(name: String): File {
        val src = javaClass.classLoader!!.getResourceAsStream(name) ?: throw AssertionError("missing fixture $name")
        val f = File.createTempFile("fx-", "-" + name)
        src.use { i -> f.outputStream().use { i.copyTo(it) } }
        f.deleteOnExit()
        return f
    }

    private class B(val type: String, val start: Long, val size: Long, val header: Int) {
        val body get() = start + header
        val end get() = start + size
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<B> {
        val out = ArrayList<B>()
        var pos = from
        while (pos + 8 <= to) {
            raf.seek(pos)
            val h = ByteArray(8); raf.readFully(h)
            var size = ((h[0].toLong() and 0xff) shl 24) or ((h[1].toLong() and 0xff) shl 16) or
                ((h[2].toLong() and 0xff) shl 8) or (h[3].toLong() and 0xff)
            val type = String(h, 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) { val b = ByteArray(8); raf.readFully(b); size = 0; for (x in b) size = (size shl 8) or (x.toLong() and 0xff); header = 16 }
            else if (size == 0L) size = to - pos
            if (size < header || pos + size > to) break
            out.add(B(type, pos, size, header))
            pos += size
        }
        return out
    }

    private fun u32(b: ByteArray, at: Int) =
        ((b[at].toLong() and 0xff) shl 24) or ((b[at + 1].toLong() and 0xff) shl 16) or
            ((b[at + 2].toLong() and 0xff) shl 8) or (b[at + 3].toLong() and 0xff)

    @Test
    fun twoTracksTwoIdsAndARealLength() {
        val v = fixture("fx_v_frag.mp4")
        val a = fixture("fx_a_frag.m4a")
        val out = File.createTempFile("merged", ".mp4")
        try {
            val r = Mp4Remux.merge(v, a, out)
            RandomAccessFile(out, "r").use { raf ->
                val top = boxes(raf, 0, raf.length())
                val moov = top.firstOrNull { it.type == "moov" } ?: throw AssertionError("no moov")
                val mdat = top.firstOrNull { it.type == "mdat" } ?: throw AssertionError("no mdat")
                assertTrue("the index must come before the media so a player can open and seek at once", moov.start < mdat.start)
                val traks = boxes(raf, moov.body, moov.end).filter { it.type == "trak" }
                assertEquals("one picture track and one sound track", 2, traks.size)
                val ids = ArrayList<Long>()
                val durs = ArrayList<Long>()
                for (t in traks) {
                    val tkhd = boxes(raf, t.body, t.end).firstOrNull { it.type == "tkhd" } ?: throw AssertionError("no tkhd")
                    val b = ByteArray(40)
                    raf.seek(tkhd.body); raf.readFully(b)
                    val ver = b[0].toInt()
                    ids.add(if (ver == 1) u32(b, 20) else u32(b, 12))
                    durs.add(if (ver == 1) u32(b, 28) else u32(b, 20))
                }
                assertEquals("two tracks, two different IDs: a player keys its sources by this number", 2, ids.distinct().size)
                assertTrue("every track header must state a real length, was $durs", durs.all { it > 0 })
                assertTrue("the video track reaches the end it wrote", r.vEndUs > 0 && r.aEndUs > 0)
            }
        } finally { out.delete() }
    }
}
