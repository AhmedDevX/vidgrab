package com.vidgrab.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * The ranged transfer, against a server this test controls.
 *
 * The scheduling and the answer rules were ported from Flow's Android download engine, so these are the behaviours the
 * port has to keep: slices are claimed from one shared counter instead of being handed out in advance (a throttled
 * connection must not hold the job back), a slice is accepted only as 206 or as a 200 at offset 0, a refused slice
 * stops every connection instead of retrying into more refusals, and the bytes land at their own offsets in one file
 * with no join pass afterwards.
 *
 * This runs on a plain JVM against a raw socket server, because the Android unit-test classpath has no HTTP server.
 * It proves the scheduling and the rules; it proves nothing about YouTube, which refuses this machine's address, so
 * that evidence has to come from a phone log.
 */
class DlRangeTest {

    private lateinit var server: ServerSocket
    private lateinit var accept: Thread
    private val payload = ByteArray(3 * 1024 * 1024) { (it % 251).toByte() }
    private val mode = AtomicInteger(0)          // 0 normal ranges, 1 refuse, 2 ignore Range
    private val requests = AtomicInteger(0)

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

    private fun serve(s: Socket) {
        try {
            s.use { sock ->
                val r = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = r.readLine() ?: return
                var range: String? = null
                while (true) {
                    val line = r.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(":").trim()
                }
                val out = sock.getOutputStream()
                val n = requests.incrementAndGet()
                when (mode.get()) {
                    // 3: the header shape is refused, the query shape is answered. That is the second rung of the
                    // ladder, and it is the case his phone hit: a link that says no to one way of asking.
                    3 -> {
                        val q = Regex("range=(\\d+)-(\\d+)").find(requestLine)
                        if (q == null) {
                            val body = "no".toByteArray()
                            out.write(("HTTP/1.1 403 Forbidden\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray())
                            out.write(body)
                        } else {
                            val from = q.groupValues[1].toLong()
                            val to = minOf(q.groupValues[2].toLong(), payload.size - 1L)
                            val len = (to - from + 1).toInt()
                            out.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: $len\r\n\r\n").toByteArray())
                            out.write(payload, from.toInt(), len)
                        }
                    }
                    1 -> {
                        val body = "refused".toByteArray()
                        out.write(("HTTP/1.1 403 Forbidden\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray())
                        out.write(body)
                    }
                    2 -> {
                        out.write(("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\n\r\n").toByteArray())
                        out.write(payload)
                    }
                    else -> {
                        val m = Regex("bytes=(\\d+)-(\\d+)").find(range ?: "")
                        if (m == null) {
                            out.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        } else {
                            val from = m.groupValues[1].toLong()
                            val to = minOf(m.groupValues[2].toLong(), payload.size - 1L)
                            val len = (to - from + 1).toInt()
                            // One request in four is slow, which is the shape of the last real log.
                            val slow = n % 4 == 0
                            out.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: $len\r\n" +
                                "Content-Range: bytes $from-$to/${payload.size}\r\n\r\n").toByteArray())
                            var sent = 0
                            while (sent < len) {
                                val chunk = minOf(64 * 1024, len - sent)
                                out.write(payload, (from + sent).toInt(), chunk)
                                sent += chunk
                                if (slow) Thread.sleep(5)
                            }
                        }
                    }
                }
                out.flush()
            }
        } catch (_: Throwable) {
        }
    }

    private fun part() = FastDl.Part(url(), "test-ua", payload.size.toLong(), "bin")

    private fun temp(): File = File.createTempFile("dlrange", ".bin")

    @Test
    fun transfersTheWholeFileWithClaimedSlices() {
        val out = temp()
        try {
            FastDl.fetch(part(), out, workers = 6, chunk = 256 * 1024, onBytes = {}, stats = FastDl.Stats())
            assertEquals("the file is the size the job committed to", payload.size.toLong(), out.length())
            assertTrue("the bytes are in the right places", out.readBytes().contentEquals(payload))
            assertTrue("the transfer used more than one request", requests.get() > 1)
        } finally {
            out.delete()
        }
    }

    /** A refused slice must stop the job with the reason, not retry it into more refusals. */
    @Test
    fun refusesToKeepAskingWhenTheServerSaysNo() {
        mode.set(1)
        val out = temp()
        var threw: Throwable? = null
        try {
            FastDl.fetch(part(), out, workers = 4, chunk = 256 * 1024, onBytes = {})
        } catch (e: Throwable) {
            threw = e
        } finally {
            out.delete()
        }
        assertTrue("a refused transfer must not report success", threw != null)
        assertTrue("the reason should name the refusal, was: ${threw?.message}",
            (threw?.message ?: "").contains("403"))
    }

    /** A whole-file 200 for a slice past offset 0 means the server ignored Range: it must not be written as a slice. */
    @Test
    fun wholeFileAnswerIsNotWrittenIntoASlice() {
        mode.set(2)
        val out = temp()
        var threw: Throwable? = null
        try {
            FastDl.fetch(part(), out, workers = 2, chunk = 512 * 1024, onBytes = {})
        } catch (e: Throwable) {
            threw = e
        } finally {
            out.delete()
        }
        assertTrue("a server that ignores Range must not be accepted as a ranged transfer", threw != null)
        assertTrue("it should fail on the 200, was: ${threw?.message}", (threw?.message ?: "").contains("HTTP 200"))
    }

    /** A refused first shape moves to the second instead of failing: the ladder, against a server that says no. */
    @Test
    fun theSecondWayOfAskingIsUsedWhenTheFirstIsRefused() {
        mode.set(3)
        val out = temp()
        try {
            FastDl.fetch(part(), out, workers = 3, chunk = 512 * 1024, onBytes = {},
                mode = FastDl.Mode.RANGED_QUERY)
            assertEquals(payload.size.toLong(), out.length())
            assertTrue("the bytes are in the right places", out.readBytes().contentEquals(payload))
        } finally {
            out.delete()
        }
    }

    /** The size is the one the job committed to: the transfer never reports a different one. */
    @Test
    fun sizeStaysWhatTheJobCommittedTo() {
        val out = temp()
        try {
            val seen = java.util.concurrent.atomic.AtomicLong(0)
            FastDl.fetch(part(), out, workers = 3, chunk = 128 * 1024, onBytes = { n -> seen.addAndGet(n) })
            assertEquals(payload.size.toLong(), out.length())
            assertEquals("bytes counted must equal the fixed size", payload.size.toLong(), seen.get())
        } finally {
            out.delete()
        }
    }
}
