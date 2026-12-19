package com.vidgrab.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * What the downloader reports, and what it refuses, against a server this test controls.
 *
 * The progress line used to count traffic instead of the file: a slice that failed part way was retried from its own
 * start, and every byte was counted again, so the row could read "88.3 MB / 47.7 MB" at 99% for a 47.7 MB download.
 * The same inflated count was the check that decides whether a download arrived whole, so a file with a hole in it
 * could pass it. These tests pin the two rules that replace it: the reported progress never passes the file size and
 * ends exactly at it, and a slice that never arrives whole is refused rather than saved.
 *
 * A plain JVM against a raw socket server, because the Android unit-test classpath has no HTTP server. It proves the
 * counting and the refusal; it proves nothing about YouTube, which refuses this machine's address.
 */
class FastDlProgressTest {

    private lateinit var server: ServerSocket
    private lateinit var accept: Thread
    private val payload = ByteArray(1_048_576) { (it % 251).toByte() }

    /** 0 normal, 1 drop one slice's first request mid-body, 2 answer one slice short, 3 slow but correct. */
    private val mode = AtomicInteger(0)
    private val dropped = AtomicBoolean(false)
    private val requests = AtomicInteger(0)

    /** The slice the misbehaving server targets: the second one, at 256 KB. */
    private val target = 256L * 1024

    @Before
    fun setUp() {
        server = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        accept = Thread {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Throwable) { break }
                Thread { serve(s) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }
    }

    @After
    fun tearDown() {
        try { server.close() } catch (_: Throwable) {}
    }

    private fun url() = "http://127.0.0.1:" + server.localPort + "/file"

    private fun part() = FastDl.Part(url(), "test-ua", payload.size.toLong(), "bin")

    private fun temp(): File = File.createTempFile("dlprogress", ".bin")

    private fun serve(s: Socket) {
        try {
            s.use { sock ->
                val r = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                r.readLine() ?: return
                var range: String? = null
                while (true) {
                    val line = r.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(":").trim()
                }
                val m = Regex("bytes=(\\d+)-(\\d+)").find(range ?: "")
                val out = sock.getOutputStream()
                if (m == null) {
                    out.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                val from = m.groupValues[1].toLong()
                val to = minOf(m.groupValues[2].toLong(), payload.size - 1L)
                val len = (to - from + 1).toInt()
                requests.incrementAndGet()
                val atTarget = from == target

                // A slice that answers honestly and then dies mid-body: the client must retry it, and the bytes it
                // already received must not be counted twice.
                if (mode.get() == 1 && atTarget && dropped.compareAndSet(false, true)) {
                    out.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: $len\r\n" +
                        "Content-Range: bytes $from-$to/${payload.size}\r\n\r\n").toByteArray())
                    out.write(payload, from.toInt(), len / 2)
                    out.flush()
                    // A reset, not a clean end: a clean end would look like a finished slice.
                    sock.setSoLinger(true, 0)
                    return
                }

                // A slice that ends early and says so. Nothing throws on the client, so the gap can only be caught by
                // the coverage check at the end.
                if (mode.get() == 2 && atTarget) {
                    val short = len / 2
                    out.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: $short\r\n" +
                        "Content-Range: bytes $from-${from + short - 1}/${payload.size}\r\n\r\n").toByteArray())
                    out.write(payload, from.toInt(), short)
                    out.flush()
                    return
                }

                out.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: $len\r\n" +
                    "Content-Range: bytes $from-$to/${payload.size}\r\n\r\n").toByteArray())
                var sent = 0
                val step = if (mode.get() == 3) 8 * 1024 else 64 * 1024
                while (sent < len) {
                    val n = minOf(step, len - sent)
                    out.write(payload, (from + sent).toInt(), n)
                    sent += n
                    // Slow but healthy: every piece arrives, in many small reads.
                    if (mode.get() == 3) Thread.sleep(1)
                }
                out.flush()
            }
        } catch (_: Throwable) {
        }
    }

    /** Counts what the row would show, and remembers if it ever passed the size of the file. */
    private class Watch(val size: Long) {
        val sum = AtomicLong(0)
        val over = AtomicBoolean(false)
        val calls = AtomicInteger(0)
        val onBytes: (Long) -> Unit = { n ->
            calls.incrementAndGet()
            val s = sum.addAndGet(n)
            if (s > size) over.set(true)
        }
    }

    @Test
    fun aRetriedSliceIsCountedOnceAndTheTotalEndsAtTheFileSize() {
        mode.set(1)
        val out = temp()
        val w = Watch(payload.size.toLong())
        try {
            FastDl.fetch(part(), out, workers = 3, chunk = 256 * 1024, onBytes = w.onBytes)
            assertTrue("the slice was retried", dropped.get())
            assertTrue("the transfer needed more than one request", requests.get() > 4)
            assertFalse("progress passed the size of the file", w.over.get())
            assertEquals("the progress adds up to exactly the file", payload.size.toLong(), w.sum.get())
            assertTrue("the bytes are in the right places", out.readBytes().contentEquals(payload))
        } finally {
            out.delete()
        }
    }

    @Test
    fun aSliceThatNeverArrivesWholeIsRefused() {
        mode.set(2)
        val out = temp()
        val w = Watch(payload.size.toLong())
        try {
            FastDl.fetch(part(), out, workers = 3, chunk = 256 * 1024, onBytes = w.onBytes)
            fail("a download with a hole in it must not be handed back")
        } catch (e: FastDl.Fail) {
            assertTrue("the refusal says what is missing: ${e.message}", e.message!!.contains("covered"))
            assertTrue("the short bytes were counted once", w.sum.get() < payload.size.toLong())
        } finally {
            out.delete()
        }
    }

    /** The rule must not cost a slow download its file: many small reads, every byte delivered, must end at the size. */
    @Test
    fun aSlowButCompleteTransferStillFinishes() {
        mode.set(3)
        val out = temp()
        val w = Watch(payload.size.toLong())
        try {
            FastDl.fetch(part(), out, workers = 2, chunk = 256 * 1024, onBytes = w.onBytes)
            assertFalse("progress passed the size of the file", w.over.get())
            assertEquals("the progress adds up to exactly the file", payload.size.toLong(), w.sum.get())
            assertTrue("the bytes are in the right places", out.readBytes().contentEquals(payload))
        } finally {
            out.delete()
        }
    }
}
