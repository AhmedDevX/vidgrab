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
import java.util.concurrent.atomic.AtomicLongArray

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
    class Part(
        val url: String,
        val ua: String,
        val size: Long,
        val ext: String,
        /** The site the link belongs to, for a host that refuses a request without it. Empty for YouTube's own
         *  links, which never asked for one. */
        val referer: String = "",
        /** The session's cookies, for a host whose media URL is only served to the session that minted it (TikTok
         *  answers 403 without them and 206 with them). Empty for every other site. */
        val cookie: String = "",
    )

    /**
     * The ways of asking for the same file, in the order the ported engine tries them. A refusal or a stall moves one
     * step down the list instead of failing the job or resolving the link a second time.
     *
     * Their ladder has one more rung that we do not need: they ask a googlevideo host through a redirector as a last
     * resort. Our last rung is the same idea without the host rewrite, and the order and the trigger are theirs.
     */
    enum class Mode {
        /** Range header on several connections. */
        RANGED_HEADER,
        /** The range carried in the query string instead of the header. */
        RANGED_QUERY,
        /** One plain connection, no ranges. */
        SINGLE_PLAIN,
        /** One plain connection with the leanest request we can make. */
        SINGLE_FRESH,
    }

    class Fail(message: String) : Exception(message)

    /** The site refused this way of asking on most of the connections. Different from a stall: the link itself is
     *  refused, so asking it another way is not worth the seconds it costs. */
    class Refused(message: String) : Exception(message)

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
     * byte are kept, so a download that was stopped continues where it stopped. [onBytes] receives each byte of
     * the file the first time it lands, and nothing for a byte that was already there, so the caller's progress
     * can never add up to more than the file holds; [gate] is called before every read (the caller waits there
     * while a download is paused); [cancelled] ends the download.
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

    fun fetch(
        part: Part, out: File, workers: Int, chunk: Long,
        onBytes: (Long) -> Unit, onCode: (Int) -> Unit = {}, gate: () -> Unit = {}, cancelled: () -> Boolean = { false },
        budget: Budget? = null, onSlice: (Int, Long) -> Unit = { _, _ -> }, startDelayMs: Long = 0,
        stats: Stats? = null, onRetry: (String, Long, Int) -> Unit = { _, _, _ -> },
        mode: Mode = Mode.RANGED_HEADER, onStall: () -> Unit = {},
        /** The most connections this transfer may grow to. Equal to [workers] means a fixed pool. */
        maxWorkers: Int = workers,
        /** Called about every 1.5 s with one line about the pool: how many connections, what the whole transfer moved
         *  and what each connection got. This is what a log needs to say where a ceiling came from. */
        onRate: (String) -> Unit = {},
    ): File {
        val total = part.size
        val single = mode == Mode.SINGLE_PLAIN || mode == Mode.SINGLE_FRESH
        val w = if (single) 1 else workers.coerceIn(1, 16)
        val wMax = if (single) 1 else maxWorkers.coerceIn(w, 32)
        val limiter = budget
        // Set when one slice is refused for good (403) or gives up: the rest stop too, instead of adding more
        // requests to a site that is already refusing them.
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        if (total <= 0) {
            // The size is unknown: one connection, no ranges, nothing to split.
            range(part, longArrayOf(0, -1), out, onBytes, onCode, gate, cancelled, limiter, stop, stats, onRetry)
            return out
        }
        // Slices are not handed out in advance. Every connection asks the shared counter for the next slice, so a
        // connection the host is throttling holds only the slice it is on while the fast ones take the slices behind
        // it. This is the scheduling from the download engine we ported, and it is the answer to the last log, where
        // half the connections ran at 0.03 MB/s and half at 0.22: the job now finishes at the speed of the fast half
        // instead of waiting for the slow one. The bytes go straight into the file at their own offset, so there are no
        // per-slice files and no join pass copying the whole download a second time.
        val slice = when {
            single -> total
            chunk > 0 -> chunk
            else -> defaultSlice(total)
        }
        val claim = AtomicLong(0)
        // A refusal on one connection is not the end of the attempt: the site refuses some requests and serves others,
        // and killing all of them on the first refusal is what turned a partly refused link into a dead download. The
        // attempt fails when a majority of the connections have been refused, or when the bytes do not add up.
        val refused = java.util.concurrent.atomic.AtomicInteger(0)
        val majority = (w + 1) / 2
        val bad = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        // Bytes actually written. The file is pre-sized so positional writes can land anywhere, so its length is not
        // evidence of a finished transfer: a job that wrote nothing would still read as the full size.
        val written = AtomicLong(0)
        // What the file holds, counted once per byte, instead of what crossed the network. A slice that fails part
        // way is retried from its own start, so traffic counts the same bytes again; the progress line then showed
        // more downloaded than the file holds (88.3 MB of a 47.7 MB download) and the check at the end of this
        // function, which exists to refuse a file with a hole in it, could be satisfied by bytes that were written
        // twice. [coveredEnd] is the highest offset covered in each slice, so [mark] adds only what is new.
        val slices = ((total + slice - 1) / slice).toInt().coerceAtLeast(1)
        val coveredEnd = AtomicLongArray(slices)
        val covered = AtomicLong(0)
        fun mark(pos: Long, len: Int) {
            if (len <= 0) return
            val i = (pos / slice).toInt().coerceIn(0, slices - 1)
            val base = i.toLong() * slice
            val end = minOf(pos + len, total, base + slice)
            if (end <= base) return
            while (true) {
                val old = coveredEnd.get(i)
                if (end <= old) return
                if (coveredEnd.compareAndSet(i, old, end)) {
                    val fresh = end - maxOf(old, base)
                    if (fresh > 0) { covered.addAndGet(fresh); onBytes(fresh) }
                    return
                }
            }
        }
        val count: (Long, Int) -> Unit = { pos, len -> written.addAndGet(len.toLong()); mark(pos, len) }
        out.delete()
        val raf = java.io.RandomAccessFile(out, "rw").apply { setLength(total) }
        val ch = raf.channel
        // ---- the pool grows while the transfer runs ---------------------------------
        // A phone address gets a per-connection allowance from the host, so the total is roughly the number of
        // connections times what each one is allowed. His 1.6.52 log: 238 MB at 2.8 MB/s over 12 connections, while
        // one of those connections alone reached 3.2 MB/s (4 MB in 1.3 s). The line was never the limit, the pool was.
        // So the pool starts at the count that is known to be answered and grows while growing still pays: it adds
        // half again, waits one window, and grows again only when that window is at least 12% faster than the one
        // before. A step that buys nothing means the line is the limit, and the pool stays where it is.
        val cap = if (single) 1 else minOf(wMax, slices)
        val poolLock = Any()
        var spawned = 0
        var level = 0
        val live = java.util.concurrent.atomic.AtomicInteger(0)
        val noGrowth = java.util.concurrent.atomic.AtomicBoolean(false)
        fun spawn() {
            val k = synchronized(poolLock) { spawned++ }
            live.incrementAndGet()
            Thread {
                try {
                    // Connections open one after another, not all in the same instant: a burst of range requests from
                    // one address is what gets a 429, and every attempt after it is refused too. A connection the pool
                    // adds later goes out at once, because the earlier ones have already shown the address is served.
                    val delay = startDelayMs + if (k < 8) k * 300L else 0L
                    if (delay > 0) try { Thread.sleep(delay) } catch (_: InterruptedException) { return@Thread }
                while (!stop.get() && !cancelled()) {
                    val at = claim.getAndAdd(slice)
                    if (at >= total) return@Thread
                    val to = minOf(total - 1, at + slice - 1)
                    val t0 = System.currentTimeMillis()
                    var last: Throwable? = null
                    var ok = false
                    for (attempt in 1..3) {
                        if (stop.get() || cancelled()) return@Thread
                        gate()
                        try {
                            slice(part, at, to, ch, count, onCode, gate, cancelled, limiter, stop, stats, onRetry, mode)
                            ok = true
                            break
                        } catch (t: Throwable) {
                            last = t
                            if (stop.get() || cancelled()) {
                                // A refusal sets stop for every connection; the reason still has to reach the caller.
                                bad.compareAndSet(null, t)
                                return@Thread
                            }
                            // A refusal of this address means more connections is the wrong way to go.
                            val m = (t.message ?: "").lowercase()
                            if (m.contains("403") || m.contains("429") || m.contains("refused")) noGrowth.set(true)
                            onRetry(t.message ?: t.toString(), 800L, attempt)
                            try { Thread.sleep(800) } catch (_: InterruptedException) { return@Thread }
                        }
                    }
                    if (!ok) {
                        val n = refused.incrementAndGet()
                        if (n >= majority) {
                            bad.compareAndSet(null, Refused((last?.message ?: "slice at $at failed")))
                            stop.set(true)
                        } else {
                            // This connection is done, the others keep pulling the slices that are left.
                            onRetry("connection refused ($n of $majority)", 0L, 0)
                        }
                        return@Thread
                    }
                    onSlice((at / slice).toInt(), System.currentTimeMillis() - t0)
                }
                } finally { live.decrementAndGet() }
            }.apply { isDaemon = true; name = "fastdl-$k"; start() }
        }
        level = cap
        repeat(cap) { spawn() }
        val grow = Thread {
            var lastAt = System.currentTimeMillis()
            var lastCovered = 0L
            var atLastGrow = 0.0
            var grew = false
            val fmt = java.util.Locale.US
            while (!stop.get() && !cancelled()) {
                try { Thread.sleep(1500) } catch (_: InterruptedException) { return@Thread }
                val now = System.currentTimeMillis()
                val cov = covered.get()
                val dt = (now - lastAt).coerceAtLeast(200)
                val agg = (cov - lastCovered) * 1000.0 / dt
                lastAt = now
                lastCovered = cov
                if (cov >= total) return@Thread
                onRate(String.format(fmt, "rate conns=%d agg=%.2fMB/s per=%.2fMB/s got=%dMB",
                    level, agg / 1e6, agg / 1e6 / level.coerceAtLeast(1), cov / 1_000_000))
                if (noGrowth.get() || level >= cap) continue
                if (grew && agg < atLastGrow * 1.12) {
                    noGrowth.set(true)
                    onRate(String.format(fmt, "growth stopped at %d connections: %d more bought %.2fMB/s, under 12%%",
                        level, level / 3, agg / 1e6))
                    continue
                }
                // Not worth a new connection when the file is nearly done: it would land after the last slice.
                if (cov + (agg * 2).toLong() >= total) continue
                val add = maxOf(2, level / 2).coerceAtMost(cap - level)
                if (add <= 0) continue
                repeat(add) { spawn() }
                level += add
                grew = true
                atLastGrow = agg
                onRate(String.format(fmt, "grow to %d connections at %.2fMB/s", level, agg / 1e6))
            }
        }.apply { isDaemon = true; name = "fastdl-grow"; start() }
        // Their stall rule: nothing moved for 20 s is not a slow connection, it is the wrong way of asking, so the
        // transfer stops and the caller moves one step down the ladder instead of waiting it out.
        val watch = Thread {
            var lastCount = -1L
            var since = System.currentTimeMillis()
            while (!stop.get() && !cancelled()) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                val now = written.get()
                if (now != lastCount) { lastCount = now; since = System.currentTimeMillis(); continue }
                if (System.currentTimeMillis() - since > 20_000) {
                    bad.compareAndSet(null, Fail("no data for 20 s"))
                    stop.set(true)
                    onStall()
                    return@Thread
                }
            }
        }.apply { isDaemon = true; name = "fastdl-stall"; start() }
        // Waits for every connection, including the ones the grower adds while it runs.
        while (live.get() > 0) { try { Thread.sleep(50) } catch (_: InterruptedException) {} }
        grow.interrupt()
        watch.interrupt()
        try { raf.close() } catch (_: Throwable) {}
        if (cancelled()) {
            out.delete()
            throw Fail("cancelled")
        }
        bad.get()?.let {
            out.delete()
            throw if (it is Refused) Refused(it.message ?: "refused") else Fail(it.message ?: it.toString())
        }
        // Coverage, not traffic: a retried slice must not make up for a slice that never arrived whole.
        if (covered.get() != total) throw Fail("covered ${covered.get()} of $total bytes")
        return out
    }

    /** Their default slice when the extractor did not name one: 8 pieces above 64 MB, 6 above 16 MB, else 4. */
    private fun defaultSlice(total: Long): Long {
        val n = when {
            total > 64L * 1024 * 1024 -> 8
            total > 16L * 1024 * 1024 -> 6
            else -> 4
        }
        return ((total + n - 1) / n).coerceAtLeast(1)
    }

    /** One slice, one attempt: ask for exactly this range and write it where it belongs. */
    private fun slice(
        part: Part, from: Long, to: Long, ch: java.nio.channels.FileChannel,
        onWrite: (Long, Int) -> Unit, onCode: (Int) -> Unit, gate: () -> Unit, cancelled: () -> Boolean,
        limit: Budget?, stop: java.util.concurrent.atomic.AtomicBoolean?, stats: Stats?,
        onRetry: (String, Long, Int) -> Unit, mode: Mode,
    ) {
        var c: HttpURLConnection? = null
        var cid = -1
        try {
            cid = stats?.open() ?: -1
            val target = if (mode == Mode.RANGED_QUERY)
                part.url + (if (part.url.contains('?')) "&" else "?") + "range=$from-$to" else part.url
            c = URL(target).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", part.ua.ifBlank { "Mozilla/5.0" })
            c.setRequestProperty("Accept-Encoding", "identity")
            if (part.referer.isNotBlank()) c.setRequestProperty("Referer", part.referer)
            if (part.cookie.isNotBlank()) c.setRequestProperty("Cookie", part.cookie)
            when (mode) {
                Mode.RANGED_HEADER -> c.setRequestProperty("Range", "bytes=$from-$to")
                // Their second rung: the same request with the range in the query instead of the header.
                Mode.RANGED_QUERY -> { c.setRequestProperty("Accept", "*/*") }
                else -> { c.setRequestProperty("Accept", "*/*") }
            }
            val code = c.responseCode
            onCode(code)
            // The rule from their engine: a slice is 206, or a 200 only when it is the first slice at offset 0 (a
            // server that ignored Range). Anything else is a refusal: stop every connection instead of retrying it.
            val plain = mode == Mode.SINGLE_PLAIN || mode == Mode.SINGLE_FRESH
            if (code != 206 && !(code == 200 && (from == 0L || plain))) {
                val why = try {
                    val body = c.errorStream?.bufferedReader()?.use { it.readText() }?.replace(Regex("\\s+"), " ")?.take(200) ?: ""
                    if (body.isBlank()) "" else " body=" + body
                } catch (_: Throwable) { "" }
                stop?.set(true)
                throw Fail("HTTP $code" + why)
            }
            var skip = if (code == 200 && from > 0) from else 0L
            c.inputStream.use { i ->
                val buf = ByteArray(64 * 1024)
                var pos = from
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
                        ch.write(java.nio.ByteBuffer.wrap(buf, off, n - off), pos)
                        pos += (n - off)
                        stats?.read(cid, n - off)
                        // The bytes landed at the offset this read started from; pos has already moved past them.
                        onWrite(pos - (n - off), n - off)
                        limit?.await(n - off)
                    }
                    if (pos > to) break
                }
            }
            if (from > 0 && skip > 0) throw Fail("short slice at $from")
        } finally {
            // The connection's own lifetime, not the age of the job: the timing file divided each connection's bytes
            // by the time from its open to the end of the whole download, so a 4 MB slice that took 2 s at the start
            // read as 0.05 MB/s and the slowest-looking connection was simply the one that opened first. Every
            // per-connection number in his 1.6.52 log was that artefact; the slice marks were the only real ones.
            stats?.close(cid)
            try { c?.disconnect() } catch (_: Throwable) {}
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

    /** One range, up to three tries. A server that ignores Range and answers 200 is handled by skipping
     *  to our slice, so a plain download still works. */
    private fun range(
        part: Part, r: LongArray, f: File,
        onBytes: (Long) -> Unit, onCode: (Int) -> Unit, gate: () -> Unit, cancelled: () -> Boolean,
        limit: Budget? = null, stop: java.util.concurrent.atomic.AtomicBoolean? = null,
        stats: Stats? = null, onRetry: (String, Long, Int) -> Unit = { _, _, _ -> },
    ) {
        val whole = r[1] < 0
        var attempt = 0
        var wait = 0L
        var msgForRetry = ""
        while (true) {
            attempt++
            val want = if (whole) -1L else r[1] - r[0] + 1
            var have = if (whole) 0L else f.length()
            if (!whole && have > want) { f.delete(); have = 0 }
            if (!whole && have == want) return
            var c: HttpURLConnection? = null
            var cid = -1
            try {
                val from = if (whole) 0L else r[0] + have
                cid = stats?.open() ?: -1
                c = URL(part.url).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", part.ua.ifBlank { "Mozilla/5.0" })
                c.setRequestProperty("Accept-Encoding", "identity")
                if (part.referer.isNotBlank()) c.setRequestProperty("Referer", part.referer)
                if (part.cookie.isNotBlank()) c.setRequestProperty("Cookie", part.cookie)
                if (!whole) c.setRequestProperty("Range", "bytes=$from-${r[1]}")
                val code = c.responseCode
                onCode(code)
                if (code == 416) { f.delete(); return }               // nothing left in this range
                // A refused link stays refused: asking again only adds requests. Stop the other connections too and
                // let the caller fall back to yt-dlp, which gets its own fresh link.
                // A refusal says why in its body ("The download client has been asked to..." or a bot check) and in a
                // couple of headers, so the reason travels up into wagha-timing.txt instead of being guessed at later.
                if (code == 403 || code !in 200..299) {
                    val why = try {
                        val body = c.errorStream?.bufferedReader()?.use { it.readText() }?.replace(Regex("\\s+"), " ")?.take(200) ?: ""
                        val t = c.getHeaderField("x-goog-hash") ?: ""
                        (if (body.isNotBlank()) " body=" + body else "") + (if (t.isNotBlank()) " x-goog-hash=" + t else "")
                    } catch (_: Throwable) { "" }
                    if (code == 403) { stop?.set(true); throw Fail("HTTP 403" + why) }
                    throw Fail("HTTP $code" + why)
                }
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
                                stats?.read(cid, n - off)
                                onBytes((n - off).toLong())
                                have += n - off
                                limit?.await(n - off)
                            }
                            if (!whole && have >= want) break
                        }
                    }
                }
                if (whole || have >= want) return
                throw Fail("short range: $have of $want")
            } catch (e: Throwable) {
                val msg = e.message ?: e.toString()
                msgForRetry = msg
                if (msg == "cancelled" || cancelled() || attempt >= 4 || msg.contains("403")) {
                    throw if (e is Fail) e else Fail(msg)
                }
                // 429 is a rate limit, not a refusal: wait longer each time instead of hammering, and keep the bytes
                // already on disk so the retry continues where it stopped.
                wait = if (msg.contains("429")) minOf(attempt.toLong() * attempt * 1500L, 10_000L) else 400L * attempt
            } finally {
                stats?.close(cid)
                try { c?.disconnect() } catch (_: Throwable) {}
            }
            stats?.retry()
            onRetry(msgForRetry, wait, attempt)
            try { Thread.sleep(wait) } catch (_: InterruptedException) { return }
        }
    }

    /** Joins [video] and [audio] into [out] without re-encoding: the samples are copied as they are.
     *  False when the files are not MP4 tracks this can copy, and then nothing is left behind. */
    /** The same copy, written straight into the destination descriptor: no third pass over the finished file. */
    /** What the mux actually copied, per track. A track whose extractor runs out early used to end the loop silently
     *  and the finished file still looked valid: it had two tracks and a duration. These counters are what makes that
     *  visible, and [ok] is what refuses to hand out a file that lost samples. */
    class MuxReport {
        var vSamples = 0L; var vBytes = 0L; var vLastUs = 0L; var vDurUs = 0L
        var aSamples = 0L; var aBytes = 0L; var aLastUs = 0L; var aDurUs = 0L
        var inBytes = 0L; var outBytes = 0L
        /** Where the merge's time went, from one sample in every 64: the extractor's read, the muxer's write, and the
         *  advance. 94.7 s for 146 MB is 0.7 ms a sample, which is far more than either call should cost, so the next
         *  log has to say which of the three is paying it instead of guessing from the total. */
        var readUs = 0L; var writeUs = 0L; var advanceUs = 0L; var timed = 0L

        /** A track that stopped more than two seconds before its own declared duration lost samples. */
        fun vShort() = vDurUs > 0 && vLastUs < vDurUs - 2_000_000
        fun aShort() = aDurUs > 0 && aLastUs < aDurUs - 2_000_000

        /** The output must be about the size of its two inputs; a remux cannot be smaller by a percent. */
        fun tooSmall() = inBytes > 0 && outBytes < inBytes - maxOf(inBytes / 100, 65536L)

        fun ok() = !vShort() && !aShort() && !tooSmall()

        fun text(): String = "mux v=" + vSamples + " samples/" + vBytes + "B to " + (vLastUs / 1000) + "ms of " + (vDurUs / 1000) +
            "ms a=" + aSamples + " samples/" + aBytes + "B to " + (aLastUs / 1000) + "ms of " + (aDurUs / 1000) +
            "ms in=" + inBytes + "B out=" + outBytes + "B" +
            (if (timed > 0) " per-sample(us) read=" + readUs / timed + " write=" + writeUs / timed +
                " advance=" + advanceUs / timed + " of " + timed + " timed" else "") +
            (if (vShort()) " VIDEO SHORT" else "") + (if (aShort()) " AUDIO SHORT" else "") + (if (tooSmall()) " OUTPUT SMALL" else "")
    }

    /** Where a file's own track really ends, read without copying anything. A file whose samples stop well before its
     *  declared duration was truncated in transit; a file whose samples reach the end lost them in the merge. The two
     *  look identical from the saved file and need opposite fixes, so this is written before the merge starts. */
    /** Decodes the first samples of both tracks of a finished file and returns "" when both produce output, or the
     *  reason when one does not.
     *
     *  Why this exists: a merged file can have every count right and still open to sound only. His 1.6.52 build did
     *  exactly that on every video, and no table check caught it because the tables were fine. A decoder is the only
     *  reader that answers the question a player asks, so the answer is taken from one before the file is kept.
     *  A codec this phone cannot create at all is not evidence of a broken file, so it is reported as unknown, not as
     *  a failure. */
    fun decodeCheck(file: File, samples: Int = 6): String {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            var v = -1
            var a = -1
            for (i in 0 until ex.trackCount) {
                val m = try { ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) } catch (_: Throwable) { null } ?: ""
                if (m.startsWith("video/") && v < 0) v = i
                if (m.startsWith("audio/") && a < 0) a = i
            }
            if (v < 0) return "no video track"
            if (a < 0) return "no audio track"
            val vr = decodeTrack(ex, v, samples, true)
            if (vr != null) return "video: " + vr
            val ar = decodeTrack(ex, a, samples, false)
            if (ar != null) return "audio: " + ar
            return ""
        } catch (t: Throwable) {
            return t.message ?: t.toString()
        } finally {
            try { ex.release() } catch (_: Throwable) {}
        }
    }

    /** Null when the track decoded at least one frame, or the reason it did not. A track whose format this phone has
     *  no decoder for returns null: that says nothing about the file. */
    private fun decodeTrack(ex: MediaExtractor, index: Int, samples: Int, wantFrame: Boolean): String? {
        val fmt = try { ex.getTrackFormat(index) } catch (_: Throwable) { return "no format" }
        val mime = try { fmt.getString(android.media.MediaFormat.KEY_MIME) } catch (_: Throwable) { null } ?: return "no mime"
        var codec: MediaCodec? = null
        return try {
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()
            ex.selectTrack(index)
            val info = MediaCodec.BufferInfo()
            var fed = 0
            var out = 0
            var frames = 0
            var eos = false
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && (out == 0 || (wantFrame && frames == 0))) {
                if (fed < samples && !eos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)
                        val n = if (buf == null) -1 else ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                            fed++
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    out++
                    if (info.size > 0) frames++
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (out == 0) "no output from the decoder" else if (wantFrame && frames == 0) "decoded nothing with a picture in it" else null
        } catch (t: Throwable) {
            val m = (t.message ?: t.toString())
            if (m.contains("Failed to initialize", true) || m.contains("no decoder", true)) null else m.take(120)
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
        }
    }

    fun trackEnd(file: File, prefix: String = ""): String = try {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            var t = -1
            for (i in 0 until ex.trackCount) {
                val m = try { ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) } catch (_: Throwable) { null } ?: ""
                if (prefix.isEmpty() || m.startsWith(prefix)) { t = i; break }
            }
            if (t < 0) "no track" else {
                ex.selectTrack(t)
                val dur = try { ex.getTrackFormat(t).getLong(android.media.MediaFormat.KEY_DURATION) } catch (_: Throwable) { 0L }
                var n = 0L
                var last = 0L
                val buf = java.nio.ByteBuffer.allocateDirect(1 shl 20)
                // The same stop condition the merge uses: readSampleData going below zero. advance() returning false
                // is not the end of the data on these files (it said 2,557 s of 6,785 s of audio while the merge read
                // all of it), so it must not end the scan.
                while (true) {
                    if (ex.readSampleData(buf, 0) < 0) break
                    n++; last = ex.sampleTime
                    ex.advance()
                }
                n.toString() + " samples to " + (last / 1000) + "ms of " + (dur / 1000) + "ms"
            }
        } finally { try { ex.release() } catch (_: Throwable) {} }
    } catch (t: Throwable) { "read failed: " + (t.message ?: t.toString()).take(60) }

    fun muxTo(video: File, audio: File, fd: java.io.FileDescriptor, report: MuxReport? = null): Boolean =
        muxInto(video, audio, fd, null, report)

    fun mux(video: File, audio: File, out: File, report: MuxReport? = null): Boolean = muxInto(video, audio, null, out, report)

    private fun muxInto(video: File, audio: File, fd: java.io.FileDescriptor?, out: File?, report: MuxReport? = null): Boolean {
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
            out?.delete()
            muxer = if (fd != null) MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                else MediaMuxer(out!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vo = muxer.addTrack(ve.getTrackFormat(vt))
            val ao = muxer.addTrack(ae.getTrackFormat(at))
            // The declared duration of each track, so a track that stops early can be told apart from one that ends.
            report?.let { r ->
                r.vDurUs = try { ve.getTrackFormat(vt).getLong(android.media.MediaFormat.KEY_DURATION) } catch (_: Throwable) { 0L }
                r.aDurUs = try { ae.getTrackFormat(at).getLong(android.media.MediaFormat.KEY_DURATION) } catch (_: Throwable) { 0L }
                r.inBytes = video.length() + audio.length()
            }
            muxer.start()
            started = true
            passMerged(ve, vt, ae, at, muxer, vo, ao, report)
            muxer.stop()
            started = false
            muxer.release()
            muxer = null
            done = fd != null || out!!.length() > 0
            report?.let { r ->
                r.outBytes = out?.length() ?: 0L
                // A file that lost samples is not a finished download. Say so instead of saving it: the caller falls
                // back to the path that produces a correct file.
                if (!r.ok()) done = false
            }
            return done
        } catch (_: Throwable) {
            return false
        } finally {
            try { if (started) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { ve?.release() } catch (_: Throwable) {}
            try { ae?.release() } catch (_: Throwable) {}
            // A mux that did not finish must not leave a half-written MP4 where the next attempt would find it.
            if (!done) out?.delete()
        }
    }

    private fun track(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val mime = try { ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) } catch (_: Exception) { null }
            if (mime != null && mime.startsWith(prefix)) return i
        }
        return -1
    }

    /** Both tracks in one pass, in timestamp order. The old two-pass copy (all video, then all audio) made
     *  MediaMuxer sort samples across tracks itself, which on his phone cost 13.5 seconds for a 50 MB file: 4 MB/s
     *  for what is only a copy. Interleaved arrival is what the muxer is built for, and it is also the layout that
     *  makes the finished MP4 seek properly. Nothing is re-encoded either way. */
    private fun passMerged(ve: MediaExtractor, vt: Int, ae: MediaExtractor, at: Int, muxer: MediaMuxer, vo: Int, ao: Int, report: MuxReport? = null) {
        ve.selectTrack(vt)
        ae.selectTrack(at)
        // 4 MB: a 1080p key frame does not always fit the old 1 MB buffer.
        val buf = ByteBuffer.allocateDirect(4 shl 20)
        val info = MediaCodec.BufferInfo()
        var vDone = false
        var aDone = false
        // One getSampleTime per sample, not two: the track that was not read keeps the time it already had. Each of
        // these is a call into the extractor, and at 135,000 samples the ones that answer the same question twice are
        // worth removing.
        var vT = ve.sampleTime
        var aT = ae.sampleTime
        var k = 0L
        while (!vDone || !aDone) {
            val video = aDone || (!vDone && vT <= aT)
            val ex = if (video) ve else ae
            val outTrack = if (video) vo else ao
            val clock = report != null && (k and 63L) == 0L
            val t0 = if (clock) System.nanoTime() else 0L
            val n = ex.readSampleData(buf, 0)
            val t1 = if (clock) System.nanoTime() else 0L
            if (n < 0) { if (video) vDone = true else aDone = true; continue }
            info.offset = 0
            info.size = n
            info.presentationTimeUs = ex.sampleTime
            info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            muxer.writeSampleData(outTrack, buf, info)
            val t2 = if (clock) System.nanoTime() else 0L
            ex.advance()
            if (clock) {
                val t3 = System.nanoTime()
                val r = report
                if (r != null) {
                    r.readUs += (t1 - t0) / 1000
                    r.writeUs += (t2 - t1) / 1000
                    r.advanceUs += (t3 - t2) / 1000
                    r.timed++
                }
            }
            if (video) vT = if (vDone) Long.MAX_VALUE else ve.sampleTime
            else aT = if (aDone) Long.MAX_VALUE else ae.sampleTime
            report?.let { r ->
                if (video) { r.vSamples++; r.vBytes += n; r.vLastUs = info.presentationTimeUs }
                else { r.aSamples++; r.aBytes += n; r.aLastUs = info.presentationTimeUs }
            }
            k++
        }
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
