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
 * and the caller falls back to yt-dlp with the reason written to wagha-timing.txt.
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
    fun fetch(
        part: Part, out: File, workers: Int, chunk: Long,
        onBytes: (Long) -> Unit, gate: () -> Unit = {}, cancelled: () -> Boolean = { false },
    ): File {
        val total = part.size
        val w = workers.coerceIn(1, 8)
        if (total <= 0) {
            // The size is unknown: one connection, no ranges, nothing to split.
            range(part, longArrayOf(0, -1), out, onBytes, gate, cancelled)
            return out
        }
        // Fixed-size ranges (the size from Settings) unless that would make more than a few per connection,
        // in which case the file is split evenly between the connections.
        val step = if (chunk in 1 until total) maxOf(chunk, (total + w - 1) / w) else (total + w - 1) / w
        val ranges = ArrayList<LongArray>()
        var s = 0L
        while (s < total) {
            val e = minOf(total - 1, s + step - 1)
            ranges += longArrayOf(s, e)
            s = e + 1
        }
        val dir = File(out.parentFile, out.name + ".parts").apply { mkdirs() }
        val next = AtomicInteger(0)
        val bad = ConcurrentLinkedQueue<Throwable>()
        val threads = (0 until minOf(w, ranges.size)).map {
            Thread {
                while (true) {
                    if (cancelled()) return@Thread
                    val i = next.getAndIncrement()
                    if (i >= ranges.size) return@Thread
                    val f = File(dir, "p$i")
                    val want = ranges[i][1] - ranges[i][0] + 1
                    if (f.length() == want) continue          // already here: a stopped download continues
                    try {
                        if (f.length() > want) f.delete()
                        range(part, ranges[i], f, onBytes, gate, cancelled)
                    } catch (t: Throwable) {
                        bad += t
                        return@Thread
                    }
                }
            }.apply { isDaemon = true; name = "fastdl-$it"; start() }
        }
        threads.forEach { try { it.join() } catch (_: InterruptedException) {} }
        if (cancelled()) {
            dir.deleteRecursively()
            throw Fail("cancelled")
        }
        bad.peek()?.let {
            dir.deleteRecursively()
            throw Fail(it.message ?: it.toString())
        }
        // The ranges are joined in order: that is the original file.
        try {
            out.delete()
            FileOutputStream(out).use { o ->
                for (i in ranges.indices) {
                    val f = File(dir, "p$i")
                    if (f.length() != ranges[i][1] - ranges[i][0] + 1) throw Fail("missing range $i")
                    f.inputStream().use { it.copyTo(o, 64 * 1024) }
                }
            }
            if (out.length() != total) throw Fail("size ${out.length()} != $total")
        } finally {
            dir.deleteRecursively()
        }
        return out
    }

    /** One range, up to three tries. A server that ignores Range and answers 200 is handled by skipping
     *  to our slice, so a plain download still works. */
    private fun range(
        part: Part, r: LongArray, f: File,
        onBytes: (Long) -> Unit, gate: () -> Unit, cancelled: () -> Boolean,
    ) {
        val whole = r[1] < 0
        var attempt = 0
        while (true) {
            attempt++
            val want = if (whole) -1L else r[1] - r[0] + 1
            var have = if (whole) 0L else f.length()
            if (!whole && have > want) { f.delete(); have = 0 }
            if (!whole && have == want) return
            var c: HttpURLConnection? = null
            try {
                val from = if (whole) 0L else r[0] + have
                c = URL(part.url).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", part.ua.ifBlank { "Mozilla/5.0" })
                c.setRequestProperty("Accept-Encoding", "identity")
                if (!whole) c.setRequestProperty("Range", "bytes=$from-${r[1]}")
                val code = c.responseCode
                if (code == 416) { f.delete(); return }               // nothing left in this range
                if (code !in 200..299) throw Fail("HTTP $code")
                // 200 for a range request means the server ignored Range: skip forward to our slice.
                var skip = if (!whole && code == 200) from else 0L
                c.inputStream.use { i ->
                    FileOutputStream(f, !whole).use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled()) throw Fail("cancelled")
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
                                o.write(buf, off, n - off)
                                onBytes((n - off).toLong())
                                have += n - off
                            }
                            if (!whole && have >= want) break
                        }
                    }
                }
                if (whole || have >= want) return
                throw Fail("short range: $have of $want")
            } catch (e: Throwable) {
                val msg = e.message ?: e.toString()
                if (msg == "cancelled" || cancelled() || attempt >= 3) {
                    throw if (e is Fail) e else Fail(msg)
                }
            } finally {
                try { c?.disconnect() } catch (_: Throwable) {}
            }
            try { Thread.sleep(400L * attempt) } catch (_: InterruptedException) { return }
        }
    }

    /** Joins [video] and [audio] into [out] without re-encoding: the samples are copied as they are.
     *  False when the files are not MP4 tracks this can copy, and then nothing is left behind. */
    fun mux(video: File, audio: File, out: File): Boolean {
        var muxer: MediaMuxer? = null
        var ve: MediaExtractor? = null
        var ae: MediaExtractor? = null
        var started = false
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
            return out.length() > 0
        } catch (_: Throwable) {
            return false
        } finally {
            try { if (started) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { ve?.release() } catch (_: Throwable) {}
            try { ae?.release() } catch (_: Throwable) {}
            if (out.length() == 0L) out.delete()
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
