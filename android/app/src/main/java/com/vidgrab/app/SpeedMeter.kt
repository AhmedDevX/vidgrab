package com.vidgrab.app

/** Smooths the live speed and time-left figures so a moving row reads steadily instead of flickering.
 *
 *  Both download paths hand over a number about once a second: yt-dlp prints "at 1.20MiB/s ETA 00:12" on its
 *  progress line, and the multi-connection range downloader reports the bytes as they land. Both are fed here, and
 *  the app shows this average rather than the raw sample, because a raw figure on a mobile connection can double and
 *  halve between two ticks and looks broken. The weight is high enough to settle in about three ticks and still move
 *  when the speed really changes; a gap longer than [RESET_GAP_MS] (a pause, a stalled connection) restarts it
 *  instead of dragging a stale number into the new phase.
 *
 *  No Android classes: the behaviour is checked on a plain JVM.
 */
object SpeedMeter {
    private class S {
        var bps = 0.0
        var at = 0L
    }

    private val map = HashMap<Int, S>()

    /** Weight of one new sample. */
    private const val ALPHA = 0.35

    /** A gap this long between samples restarts the average. */
    private const val RESET_GAP_MS = 4000L

    /** Feeds one observation of bytes per second and returns the smoothed figure. A zero sample is ignored, so a
     *  progress line that reports no speed cannot drag a good average to zero. */
    @Synchronized
    fun feed(id: Int, bps: Double, now: Long = System.currentTimeMillis()): Double {
        if (bps <= 0.0) return map[id]?.bps ?: 0.0
        val s = map.getOrPut(id) { S() }
        s.bps = when {
            s.bps <= 0.0 || now - s.at > RESET_GAP_MS -> bps
            else -> s.bps + ALPHA * (bps - s.bps)
        }
        s.at = now
        return s.bps
    }

    /** The smoothed speed for this job; 0.0 when nothing has been fed yet. */
    @Synchronized
    fun bps(id: Int): Double = map[id]?.bps ?: 0.0

    /** Seconds left at [bps] for [received] of [total]; -1 when it cannot be known yet. */
    fun etaSeconds(received: Long, total: Long, bps: Double): Long {
        if (total <= 0L || received <= 0L || received >= total || bps <= 1.0) return -1L
        return ((total - received) / bps).toLong().coerceAtLeast(0L)
    }

    @Synchronized
    fun clear(id: Int) {
        map.remove(id)
    }

    /** "1.2 MB/s" or "640 KB/s" in the app's own units; empty when there is no figure yet. */
    fun speedText(ctx: android.content.Context, bps: Double): String = when {
        bps <= 0.0 -> ""
        bps >= 1_000_000.0 -> ctx.getString(R.string.speed_mbps, bps / 1_000_000.0)
        else -> ctx.getString(R.string.speed_kbps, bps / 1_000.0)
    }

    /** "0:12", or "1:02:03" once it is over an hour. */
    fun clock(sec: Long): String {
        val s = sec.coerceAtLeast(0L)
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }
}
