package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** The cover picture in the file itself, which is what a phone's player shows for a song. */
class CoverArtTest {

    private fun fixture(name: String): File {
        val src = javaClass.classLoader!!.getResourceAsStream(name) ?: throw AssertionError("missing fixture $name")
        val f = File.createTempFile("fx-", "-" + name)
        src.use { i -> f.outputStream().use { i.copyTo(it) } }
        f.deleteOnExit()
        return f
    }

    private fun jpeg(): File {
        val f = File.createTempFile("cover", ".jpg")
        val head = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0)
        f.writeBytes(head + ByteArray(600) + byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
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

    private fun hasCovr(file: File): Boolean = RandomAccessFile(file, "r").use { raf ->
        val moov = boxes(raf, 0, raf.length()).firstOrNull { it.type == "moov" } ?: return@use false
        val udta = boxes(raf, moov.body, moov.end).firstOrNull { it.type == "udta" } ?: return@use false
        val meta = boxes(raf, udta.body, udta.end).firstOrNull { it.type == "meta" } ?: return@use false
        val ilst = boxes(raf, meta.body + 4, meta.end).firstOrNull { it.type == "ilst" } ?: return@use false
        boxes(raf, ilst.body, ilst.end).any { it.type == "covr" }
    }

    @Test
    fun theCoverGoesIntoTheFile() {
        for (name in listOf("fx_a.m4a", "fx_a_frag.m4a")) {
            val audio = fixture(name)
            val before = audio.length()
            assertTrue("the fixture starts without a cover", !hasCovr(audio))
            assertEquals("the cover is written", "", CoverArt.embed(audio, jpeg()))
            assertTrue("$name now carries a covr picture", hasCovr(audio))
            assertTrue("the file grew by the picture", audio.length() > before)
            assertNotEquals("the media is still there", 0L, audio.length())
            assertTrue("a second run leaves the first picture alone", CoverArt.embed(audio, jpeg()).isNotEmpty())
        }
    }
}
