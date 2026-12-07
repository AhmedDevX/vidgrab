package com.vidgrab.app

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.InflaterInputStream

/**
 * Applies a ".vgd" delta file to the installed APK and writes the new APK.
 *
 * The file is made by tools/make_delta.py (a bsdiff patch re-packed with zlib, so no extra library is needed).
 * Layout: "VGD1", base size (8), base SHA-256 (32), new size (8), new SHA-256 (32), then the byte lengths of
 * three zlib sections (8 each: control, diff, extra), then the three sections.
 * Nothing is trusted: the base file must match the recorded size and SHA-256, and the result must match the
 * recorded SHA-256, or [apply] throws and the caller falls back to the full download.
 */
object DeltaPatch {
    class Bad(msg: String) : Exception(msg)

    private const val HEADER = 4 + 8 + 32 + 8 + 32 + 24

    fun sha256(f: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest()
    }

    private class Limited(private val ins: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int { if (left <= 0) return -1; val b = ins.read(); if (b >= 0) left--; return b }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = ins.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
        override fun close() { ins.close() }
    }

    private fun section(patch: File, off: Long, len: Long): InputStream {
        val fin = FileInputStream(patch)
        var skipped = 0L
        while (skipped < off) { val s = fin.skip(off - skipped); if (s <= 0) throw Bad("short patch"); skipped += s }
        return InflaterInputStream(BufferedInputStream(Limited(fin, len), 64 * 1024), java.util.zip.Inflater(), 64 * 1024)
    }

    /** Size of the base file the patch was made for, or -1 when [patch] is not a delta file. */
    fun baseSizeOf(patch: File): Long = try {
        DataInputStream(FileInputStream(patch)).use { d ->
            val m = ByteArray(4); d.readFully(m)
            if (String(m, Charsets.ISO_8859_1) != "VGD1") -1L else d.readLong()
        }
    } catch (_: Exception) { -1L }

    /** [progress] gets 0..100 while the new file is written. */
    fun apply(base: File, patch: File, out: File, progress: (Int) -> Unit = {}, alive: () -> Boolean = { true }) {
        val (baseSize, baseHash, newSize, newHash, lens) = DataInputStream(BufferedInputStream(FileInputStream(patch))).use { d ->
            val m = ByteArray(4); d.readFully(m)
            if (String(m, Charsets.ISO_8859_1) != "VGD1") throw Bad("not a delta file")
            val bs = d.readLong(); val bh = ByteArray(32); d.readFully(bh)
            val ns = d.readLong(); val nh = ByteArray(32); d.readFully(nh)
            Header(bs, bh, ns, nh, longArrayOf(d.readLong(), d.readLong(), d.readLong()))
        }
        if (baseSize != base.length()) throw Bad("base size differs")
        if (newSize <= 0 || newSize > 2_000_000_000L) throw Bad("bad new size")
        // Section lengths must add up to the patch file exactly, checked without overflow:
        // a crafted length near Long.MAX_VALUE must not wrap the sum back to the file size.
        var accounted = HEADER.toLong()
        for (len in lens) {
            if (len < 0 || len > patch.length() - accounted) throw Bad("patch size differs")
            accounted += len
        }
        if (accounted != patch.length()) throw Bad("patch size differs")
        // Fail before writing anything when the result cannot fit (the caller then uses
        // the full download, which needs the same room and reports its own failure).
        val usable = out.absoluteFile.parentFile?.usableSpace ?: 0L
        if (usable in 1 until newSize) throw Bad("not enough space for the updated APK")
        if (!sha256(base).contentEquals(baseHash)) throw Bad("installed APK is not the expected one")

        val md = MessageDigest.getInstance("SHA-256")
        val ctrl = DataInputStream(section(patch, HEADER.toLong(), lens[0]))
        val diff = section(patch, HEADER + lens[0], lens[1])
        val extra = section(patch, HEADER + lens[0] + lens[1], lens[2])
        try {
            RandomAccessFile(base, "r").use { old ->
                out.outputStream().buffered(256 * 1024).use { w ->
                    val a = ByteArray(64 * 1024); val b = ByteArray(64 * 1024)
                    var oldPos = 0L; var newPos = 0L; var lastPct = -1
                    while (newPos < newSize) {
                        if (!alive()) throw Bad("cancelled")
                        val x = ctrl.readLong(); val y = ctrl.readLong(); val z = ctrl.readLong()
                        if (x < 0 || y < 0 || x > newSize - newPos || y > newSize - newPos - x) throw Bad("bad control")
                        var left = x
                        while (left > 0) {
                            val n = minOf(left, a.size.toLong()).toInt()
                            readFully(diff, a, n)
                            // Bytes of the old file that lie outside it count as zero, as in bsdiff.
                            java.util.Arrays.fill(b, 0, n, 0)
                            val from = maxOf(oldPos, 0L); val to = minOf(oldPos + n, baseSize)
                            if (to > from) { old.seek(from); old.readFully(b, (from - oldPos).toInt(), (to - from).toInt()) }
                            for (i in 0 until n) a[i] = (a[i] + b[i]).toByte()
                            w.write(a, 0, n); md.update(a, 0, n)
                            oldPos += n; newPos += n; left -= n
                        }
                        left = y
                        while (left > 0) {
                            val n = minOf(left, a.size.toLong()).toInt()
                            readFully(extra, a, n)
                            w.write(a, 0, n); md.update(a, 0, n)
                            newPos += n; left -= n
                        }
                        oldPos += z
                        val pct = (newPos * 100 / newSize).toInt()
                        if (pct != lastPct) { lastPct = pct; progress(pct) }
                    }
                }
            }
        } catch (e: Throwable) {
            // Never leave a partial result behind for a later step to mistake for the APK.
            try { out.delete() } catch (_: Exception) {}
            throw e
        } finally { ctrl.close(); diff.close(); extra.close() }
        if (out.length() != newSize || !md.digest().contentEquals(newHash)) {
            try { out.delete() } catch (_: Exception) {}
            throw Bad("result does not match")
        }
    }

    private data class Header(val baseSize: Long, val baseHash: ByteArray, val newSize: Long, val newHash: ByteArray, val lens: LongArray)

    private fun readFully(ins: InputStream, buf: ByteArray, n: Int) {
        var got = 0
        while (got < n) { val r = ins.read(buf, got, n - got); if (r < 0) throw Bad("patch ended early"); got += r }
    }
}
