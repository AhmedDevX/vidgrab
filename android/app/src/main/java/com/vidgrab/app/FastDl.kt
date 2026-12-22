package com.vidgrab.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A media stream fetched over several HTTP range connections at once, and a video stream joined with its
 * audio into one MP4 without re-encoding.
 *
 * Why this exists: yt-dlp reads a plain https link on one connection. Its --http-chunk-size option asks
 * for the file in ranges, but those ranges are read one after another on that same connection (http.py
 * loops over the chunks sequentially), so a download still depends on a single TCP stream that the CDN is
 * free to throttle. YouTube's own players open several range connections per stream, which is why they
 * start at once and stay fast. This does the same for the links YtFast has already read.
 *
 * What it does not do: it does not sign or refresh an expired link, it does not read a playlist, and the
 * join needs an MP4/H.264 video track with AAC audio (YtFast keeps only those). Every failure is a [Fail],
 * and the caller falls back to yt-dlp with the reason written to samagrab-timing.txt.
 */
object FastDl {

    /** One stream: where it is, which user agent it expects, and how many bytes it holds (0 when unknown). */
    class Part(val url: String, val ua: String, val size: Long, val ext: String)

    class Fail(message: String) : Exception(message)

    /** "10M" -> 10485760, "512K" -> 524288. 0 when the value is not a size. */
    fun chunkBytes(v: String): Long {
        val m = Regex("^(\\d+)([KMG]?)$").find(v.trim().uppercase()) ?: return 0
        val n = m.groupValues[1].toLongOrNull() ?: return 0
        return when (m.groupValues[2]) {
            "K" -> n * 1024
            "M" -> n * 1024 * 1024
            "G" -> n * 1024 * 1024 * 1024
            else -> n
        }
    }

    /**
     * Downloads [part] into [out] using [workers] connections at once. Ranges already on disk with every
     * byte are kept, so a download that was stopped continues where it stopped. [onBytes] receives each
     * piece as it lands; [gate] is called before every read (the caller waits there while a download is
     * paused); [cancelled] ends the download.
     */
    /** What the timing file needs to explain a slow transfer from facts: every connection that actually opened,
     *  how many bytes it moved and how long it lived, and how long the whole download waited for its first byte.
     *  A refused or retried attempt is a connection of its own, which is exactly what shows a throttled run. */
    class Stats {
        private class C(val start: Long) { var bytes = 0L; var end = 0L }
        private val map = java.util.concurrent.ConcurrentHashMap<Int, C>()
        private val seq = java.util.concurrent.atomic.AtomicInteger()
        private val firstAt = java.util.concurrent.atomic.AtomicLong(0)
        private val retries = java.util.concurrent.atomic.AtomicInteger()

        fun open(): Int {
            val id = seq.incrementAndGet()
            map[id] = C(System.currentTimeMillis())
            return id
        }

        fun read(id: Int, n: Int) {
            if (n <= 0) return
            map[id]?.let { synchronized(it) { it.bytes += n } }
            firstAt.compareAndSet(0, System.currentTimeMillis())
        }

        fun close(id: Int) { map[id]?.let { synchronized(it) { if (it.end == 0L) it.end = System.currentTimeMillis() } } }
        fun retry() { retries.incrementAndGet() }

        /** "conns=9 firstByteMs=820 perConn=1:1.9MB/s(1.2s),2:2.1MB/s(1.1s),... retries=0" - ids, not URLs. */
        fun summary(since: Long): String {
            val first = firstAt.get()
            val sb = StringBuilder()
            sb.append("conns=").append(seq.get())
            sb.append(" firstByteMs=").append(if (first > 0) first - since else -1)
            sb.append(" retries=").append(retries.get())
            val parts = map.entries.sortedBy { it.key }.map { (id, c) ->
                val ms = (if (c.end > 0) c.end else System.currentTimeMillis()) - c.start
                val secs = (ms / 1000.0).coerceAtLeast(0.001)
                val bps = c.bytes / secs
                id.toString() + ":" + String.format(java.util.Locale.US, "%.2fMB/s(%.1fs,%dMB)", bps / 1e6, secs, c.bytes / 1_000_000)
            }
            if (parts.isNotEmpty()) sb.append(" perConn=").append(parts.joinToString(","))
            return sb.toString()
        }
    }

    /**
     * Flow-style transfer, rebuilt from scratch for the twin: one ranged GET is both the probe and the
     * first chunk, the file is preallocated at its full size, and every worker pulls the next fixed-size
     * range from one shared cursor and writes it positionally into that single file. No per-slice files
     * and no concatenation pass at the end, so the last byte downloaded is the last byte of work.
     * A sidecar bitmap remembers finished ranges, so a stopped download resumes instead of restarting.
     */
    fun fetch(
        part: Part, out: File, workers: Int, chunk: Long,
        onBytes: (Long) -> Unit, onCode: (Int) -> Unit = {}, gate: () -> Unit = {}, cancelled: () -> Boolean = { false },
        budget: Budget? = null, onSlice: (Int, Long) -> Unit = { _, _ -> }, startDelayMs: Long = 0,
        stats: Stats? = null, onRetry: (String, Long, Int) -> Unit = { _, _, _ -> },
    ): File {
        val w = workers.coerceIn(1, 16)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        if (part.size <= 0) {
            streamWhole(part, out, onBytes, onCode, gate, cancelled, budget, stats)
            return out
        }
        val chunkSize = if (chunk > 0) chunk.coerceAtLeast(1_000_000L) else 8_000_000L
        var total = part.size
        val bitmapFile = File(out.parentFile, out.name + ".bitmap")
        val done = loadBitmap(bitmapFile, out, total, chunkSize, part.url)
        val nChunks = ((total + chunkSize - 1) / chunkSize).toInt()
        if (done.isNotEmpty()) {
            var resumed = 0L
            for (i in done) resumed += minOf(chunkSize, total - i * chunkSize)
            if (resumed > 0) onBytes(resumed)
            if (done.size >= nChunks && out.length() == total) { bitmapFile.delete(); return out }
        }
        out.parentFile?.mkdirs()
        val raf = java.io.RandomAccessFile(out, "rw")
        try {
            if (raf.length() != total) raf.setLength(total)
            val channel = raf.channel
            // Probe = first chunk on this thread, unless a resumed download already has it.
            var cursorStart = 0L
            if (0 !in done) {
                val probe = probeFirstChunk(part, channel, minOf(chunkSize, total), onBytes, onCode, gate, cancelled, budget, stats)
                when (probe) {
                    is Probe.Whole -> { bitmapFile.delete(); return out }
                    is Probe.Done -> {
                        if (probe.serverTotal > 0 && probe.serverTotal != total) {
                            // The server is the truth about its own file; resize and re-plan around it.
                            total = probe.serverTotal
                            if (raf.length() != total) raf.setLength(total)
                        }
                        markDone(bitmapFile, total, chunkSize, part.url, 0)
                        done += 0
                        cursorStart = chunkSize
                        onSlice(0, probe.ms)
                    }
                    is Probe.Retry -> cursorStart = 0L   // workers take chunk 0 with the normal retry policy
                }
            } else {
                cursorStart = chunkSize
            }
            val cursor = AtomicLong(cursorStart)
            val bad = ConcurrentLinkedQueue<Throwable>()
            val threads = (0 until w).map { wi ->
                Thread {
                    val delay = startDelayMs + minOf(wi, 8) * 30L
                    if (delay > 0) try { Thread.sleep(delay) } catch (_: InterruptedException) { return@Thread }
                    while (true) {
                        if (stop.get() || cancelled()) return@Thread
                        val offset = cursor.getAndAdd(chunkSize)
                        if (offset >= total) return@Thread
                        val idx = (offset / chunkSize).toInt()
                        if (idx in done) continue
                        val end = minOf(total - 1, offset + chunkSize - 1)
                        val t0 = System.currentTimeMillis()
                        try {
                            downloadRange(part, channel, offset, end, onBytes, onCode, gate, cancelled, budget, stop, stats, onRetry)
                            synchronized(done) { done += idx }
                            markDone(bitmapFile, total, chunkSize, part.url, idx)
                            onSlice(idx, System.currentTimeMillis() - t0)
                        } catch (t: Throwable) {
                            bad += t
                            stop.set(true)
                            return@Thread
                        }
                    }
                }.apply { isDaemon = true; name = "wagha-dl-$wi"; start() }
            }
            threads.forEach { try { it.join() } catch (_: InterruptedException) {} }
            if (cancelled()) throw Fail("cancelled")
            bad.peek()?.let { throw Fail(it.message ?: it.toString()) }
            val expect = ((total + chunkSize - 1) / chunkSize).toInt()
            if (done.size < expect) throw Fail("missing ranges: ${done.size} of $expect")
            if (out.length() != total) throw Fail("size ${out.length()} != $total")
            bitmapFile.delete()
            return out
        } finally {
            try { raf.close() } catch (_: Throwable) {}
        }
    }

    private sealed class Probe {
        class Done(val serverTotal: Long, val ms: Long) : Probe()
        object Whole : Probe()
        object Retry : Probe()
    }

    /** The first ranged GET. 206: its body is chunk 0, written at offset 0. 200: the server ignored
     *  Range, so the body is the whole file and it is streamed to the end on this one connection.
     *  403 is a refusal and stops everything; anything else is left for the workers to retry. */
    private fun probeFirstChunk(
        part: Part, channel: java.nio.channels.FileChannel, want: Long,
        onBytes: (Long) -> Unit, onCode: (Int) -> Unit, gate: () -> Unit, cancelled: () -> Boolean,
        budget: Budget?, stats: Stats?,
    ): Probe {
        val t0 = System.currentTimeMillis()
        var c: HttpURLConnection? = null
        var cid = -1
        try {
            cid = stats?.open() ?: -1
            c = open(part, "bytes=0-" + (want - 1))
            val code = c.responseCode
            onCode(code)
            if (code == 403) throw Fail("HTTP 403")
            if (code == 200) {
                var pos = 0L
                c.inputStream.use { i ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw Fail("cancelled")
                        gate()
                        val n = i.read(buf)
                        if (n < 0) break
                        writeAt(channel, buf, n, pos)
                        pos += n
                        stats?.read(cid, n)
                        onBytes(n.toLong())
                        budget?.await(n)
                    }
                }
                if (pos <= 0) throw Fail("empty body")
                return Probe.Whole
            }
            if (code != 206) return Probe.Retry
            val serverTotal = c.getHeaderField("Content-Range")
                ?.substringAfter('/', "")?.toLongOrNull() ?: 0L
            var have = 0L
            c.inputStream.use { i ->
                val buf = ByteArray(64 * 1024)
                while (have < want) {
                    if (cancelled()) throw Fail("cancelled")
                    gate()
                    val n = i.read(buf, 0, minOf(buf.size.toLong(), want - have).toInt())
                    if (n < 0) break
                    writeAt(channel, buf, n, have)
                    have += n
                    stats?.read(cid, n)
                    onBytes(n.toLong())
                    budget?.await(n)
                }
            }
            if (have < want) {
                // Short probe: hand chunk 0 to the workers, but take the counted bytes back so the
                // progress bar does not count them twice when the range is fetched again.
                if (have > 0) onBytes(-have)
                return Probe.Retry
            }
            return Probe.Done(serverTotal, System.currentTimeMillis() - t0)
        } catch (e: Fail) {
            throw e
        } catch (_: Throwable) {
            return Probe.Retry
        } finally {
            stats?.close(cid)
            try { c?.disconnect() } catch (_: Throwable) {}
        }
    }

    /** One range into the preallocated file, up to four tries, resuming inside the range where the
     *  last try stopped. A 200 answer means Range was ignored: skip forward to our offset. */
    private fun downloadRange(
        part: Part, channel: java.nio.channels.FileChannel, offset: Long, end: Long,
        onBytes: (Long) -> Unit, onCode: (Int) -> Unit, gate: () -> Unit, cancelled: () -> Boolean,
        budget: Budget?, stop: java.util.concurrent.atomic.AtomicBoolean,
        stats: Stats?, onRetry: (String, Long, Int) -> Unit,
    ) {
        val want = end - offset + 1
        var have = 0L
        var attempt = 0
        while (true) {
            attempt++
            var c: HttpURLConnection? = null
            var cid = -1
            var msg = ""
            try {
                cid = stats?.open() ?: -1
                c = open(part, "bytes=" + (offset + have) + "-" + end)
                val code = c.responseCode
                onCode(code)
                if (code == 403) { stop.set(true); throw Fail("HTTP 403") }
                if (code !in 200..299) throw Fail("HTTP $code")
                var skip = if (code == 200) offset + have else 0L
                c.inputStream.use { i ->
                    val buf = ByteArray(64 * 1024)
                    while (have < want) {
                        if (cancelled()) throw Fail("cancelled")
                        if (stop.get()) throw Fail("stopped")
                        gate()
                        val n = i.read(buf)
                        if (n < 0) break
                        var off = 0
                        if (skip > 0) {
                            val k = minOf(skip, n.toLong()).toInt()
                            skip -= k
                            off = k
                        }
                        if (off < n) {
                            val take = minOf((n - off).toLong(), want - have).toInt()
                            writeAt(channel, buf, off, take, offset + have)
                            have += take
                            stats?.read(cid, take)
                            onBytes(take.toLong())
                            budget?.await(take)
                        }
                    }
                }
                if (have >= want) return
                throw Fail("short range: $have of $want")
            } catch (e: Throwable) {
                msg = e.message ?: e.toString()
                if (msg == "cancelled" || msg == "stopped" || cancelled() || attempt >= 4 || msg.contains("403")) {
                    throw if (e is Fail) e else Fail(msg)
                }
            } finally {
                stats?.close(cid)
                try { c?.disconnect() } catch (_: Throwable) {}
            }
            val wait = if (msg.contains("429")) minOf(attempt.toLong() * attempt * 1500L, 10_000L) else 800L
            stats?.retry()
            onRetry(msg, wait, attempt)
            try { Thread.sleep(wait) } catch (_: InterruptedException) { throw Fail("cancelled") }
        }
    }

    /** Unknown size: one plain connection, streamed to disk. */
    private fun streamWhole(
        part: Part, out: File,
        onBytes: (Long) -> Unit, onCode: (Int) -> Unit, gate: () -> Unit, cancelled: () -> Boolean,
        budget: Budget?, stats: Stats?,
    ) {
        var c: HttpURLConnection? = null
        var cid = -1
        try {
            cid = stats?.open() ?: -1
            c = open(part, null)
            val code = c.responseCode
            onCode(code)
            if (code !in 200..299) throw Fail("HTTP $code")
            out.parentFile?.mkdirs()
            c.inputStream.use { i ->
                FileOutputStream(out).use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw Fail("cancelled")
                        gate()
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        stats?.read(cid, n)
                        onBytes(n.toLong())
                        budget?.await(n)
                    }
                }
            }
        } finally {
            stats?.close(cid)
            try { c?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun open(part: Part, range: String?): HttpURLConnection {
        val c = URL(part.url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", part.ua.ifBlank { "Mozilla/5.0" })
        c.setRequestProperty("Accept-Encoding", "identity")
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    private fun writeAt(channel: java.nio.channels.FileChannel, buf: ByteArray, n: Int, pos: Long) =
        writeAt(channel, buf, 0, n, pos)

    private fun writeAt(channel: java.nio.channels.FileChannel, buf: ByteArray, off: Int, n: Int, pos: Long) {
        val bb = ByteBuffer.wrap(buf, off, n)
        var p = pos
        while (bb.hasRemaining()) p += channel.write(bb, p)
    }

    // Sidecar bitmap: header "total chunkSize urlHash" then one byte per range. Only trusted when the
    // header matches this exact download and the preallocated file is already at full size.
    private fun loadBitmap(file: File, out: File, total: Long, chunkSize: Long, url: String): MutableSet<Int> {
        val done = java.util.Collections.synchronizedSet(HashSet<Int>())
        try {
            if (!file.exists() || out.length() != total) return done
            val lines = file.readText().split('\n')
            if (lines.size < 2) return done
            if (lines[0] != "$total $chunkSize ${url.hashCode()}") return done
            lines[1].split(',').forEach { it.toIntOrNull()?.let { i -> done += i } }
        } catch (_: Throwable) {
        }
        return done
    }

    private val bitmapLock = Any()
    private fun markDone(file: File, total: Long, chunkSize: Long, url: String, idx: Int) {
        synchronized(bitmapLock) {
            try {
                val cur = loadBitmapRaw(file, total, chunkSize, url).toMutableSet()
                cur += idx
                file.writeText("$total $chunkSize ${url.hashCode()}\n" + cur.sorted().joinToString(","))
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadBitmapRaw(file: File, total: Long, chunkSize: Long, url: String): Set<Int> {
        return try {
            if (!file.exists()) return emptySet()
            val lines = file.readText().split('\n')
            if (lines.size < 2 || lines[0] != "$total $chunkSize ${url.hashCode()}") emptySet()
            else lines[1].split(',').mapNotNull { it.toIntOrNull() }.toSet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    /** One byte budget shared by every connection of one download, so the total stays under the limit the user set
     *  in Settings instead of each connection being limited on its own. */
    class Budget(private val bytesPerSec: Long) {
        private val started = System.currentTimeMillis()
        private val sent = AtomicLong(0)
        fun await(n: Int) {
            if (bytesPerSec <= 0) return
            val total = sent.addAndGet(n.toLong())
            val targetMs = total * 1000L / bytesPerSec
            val elapsed = System.currentTimeMillis() - started
            val sleep = targetMs - elapsed
            if (sleep > 0) {
                try { Thread.sleep(sleep.coerceAtMost(500)) } catch (_: InterruptedException) {}
            }
        }
    }

    /** Joins [video] and [audio] into [out] without re-encoding: the samples are copied as they are.
     *  False when the files are not MP4 tracks this can copy, and then nothing is left behind. */
    fun mux(video: File, audio: File, out: File): Boolean {
        // Box-level stream copy first: seconds instead of MediaMuxer's
        // sample-by-sample pass (39.7s for 229MB on Ahmed's Honor).
        if (Mp4Mux.mux(video, audio, out)) return true
        var muxer: MediaMuxer? = null
        var ve: MediaExtractor? = null
        var ae: MediaExtractor? = null
        var started = false
        var done = false
        try {
            ve = MediaExtractor().apply { setDataSource(video.absolutePath) }
            ae = MediaExtractor().apply { setDataSource(audio.absolutePath) }
            val vt = track(ve, "video/")
            val at = track(ae, "audio/")
            if (vt < 0 || at < 0) return false
            out.delete()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vo = muxer.addTrack(ve.getTrackFormat(vt))
            val ao = muxer.addTrack(ae.getTrackFormat(at))
            muxer.start()
            started = true
            pass(ve, vt, muxer, vo)
            pass(ae, at, muxer, ao)
            muxer.stop()
            started = false
            muxer.release()
            muxer = null
            done = out.length() > 0
            return done
        } catch (_: Throwable) {
            return false
        } finally {
            try { if (started) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { ve?.release() } catch (_: Throwable) {}
            try { ae?.release() } catch (_: Throwable) {}
            // A mux that did not finish must not leave a half-written MP4 where the next attempt would find it.
            if (!done) out.delete()
        }
    }

    private fun track(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val mime = try { ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) } catch (_: Exception) { null }
            if (mime != null && mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun pass(ex: MediaExtractor, track: Int, muxer: MediaMuxer, outTrack: Int) {
        ex.selectTrack(track)
        val buf = ByteBuffer.allocateDirect(1 shl 20)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val n = ex.readSampleData(buf, 0)
            if (n < 0) break
            info.offset = 0
            info.size = n
            info.presentationTimeUs = ex.sampleTime
            info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            muxer.writeSampleData(outTrack, buf, info)
            ex.advance()
        }
    }
}
