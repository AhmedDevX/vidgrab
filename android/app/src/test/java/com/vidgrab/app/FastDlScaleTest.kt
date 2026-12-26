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
import java.util.Locale

/**
 * The connection pool against a server that gives every connection the same allowance.
 *
 * That is the shape of his 1.6.52 log: 238 MB at 2.8 MB/s over 12 connections, 0.24 MB/s each, while a single
 * connection alone reached 3.2 MB/s. The line was never the limit; the number of connections was. So a fixed pool of
 * 8 and a pool that grows while growing still pays are run against the same server, and the growing one has to win.
 */
class FastDlScaleTest {

    private lateinit var server: ServerSocket
    private val payload = ByteArray(16 * 1024 * 1024) { (it % 251).toByte() }
    private val perConn = 400 * 1024

    @Before
    fun setUp() {
        server = ServerSocket(0, 200, java.net.InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Throwable) { break }
                Thread { serve(s) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }
    }

    @After
    fun tearDown() { try { server.close() } catch (_: Throwable) {} }

    private fun part() = FastDl.Part("http://127.0.0.1:" + server.localPort + "/f", "ua", payload.size.toLong(), "bin")

    private fun run(start: Int, max: Int): Pair<Long, String> {
        val out = File.createTempFile("scale", ".bin")
        val lines = ArrayList<String>()
        val t0 = System.currentTimeMillis()
        try {
            FastDl.fetch(part(), out, start, 1024L * 1024, {}, maxWorkers = max,
                onRate = { m -> synchronized(lines) { lines.add(m) } })
            val ms = System.currentTimeMillis() - t0
            assertEquals("the file is whole", payload.size.toLong(), out.length())
            assertTrue("the bytes are in the right places", out.readBytes().contentEquals(payload))
            return ms to lines.joinToString(" | ")
        } finally { out.delete() }
    }

    @Test
    fun aGrowingPoolBeatsAFixedOne() {
        val fixedMs = run(8, 8).first
        val (adaptiveMs, log) = run(8, 16)
        val fixed = payload.size / 1024.0 / 1024.0 / (fixedMs / 1000.0)
        val adaptive = payload.size / 1024.0 / 1024.0 / (adaptiveMs / 1000.0)
        println(String.format(Locale.US, "fixed8 %.2f MB/s (%d ms) | adaptive %.2f MB/s (%d ms) | %.2fx | %s",
            fixed, fixedMs, adaptive, adaptiveMs, adaptive / fixed, log))
        assertTrue("a pool that grows while growth pays must be clearly faster than a fixed 8: " +
            String.format(Locale.US, "%.2f vs %.2f MB/s", adaptive, fixed), adaptive > fixed * 1.4)
    }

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
                val m = Regex("bytes=(\\d+)-(\\d+)").find(range ?: "") ?: return
                val from = m.groupValues[1].toLong()
                val to = minOf(m.groupValues[2].toLong(), payload.size - 1L)
                val len = (to - from + 1).toInt()
                val out = sock.getOutputStream()
                out.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: $len\r\n\r\n").toByteArray())
                var sent = 0
                val step = 64 * 1024
                val pause = (step * 1000L / perConn).toInt()
                while (sent < len) {
                    val n = minOf(step, len - sent)
                    out.write(payload, (from + sent).toInt(), n)
                    out.flush()
                    sent += n
                    Thread.sleep(pause.toLong())
                }
            }
        } catch (_: Throwable) {}
    }
}
