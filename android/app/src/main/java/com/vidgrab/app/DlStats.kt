package com.vidgrab.app

/** Reads size, speed and time left out of a yt-dlp progress line such as
 *  "[download]  45.2% of   27.00MiB at    1.20MiB/s ETA 00:12". Pure (no Android classes). */
object DlStats {
    /** pct is the percentage the line itself reported, for callers whose own progress source came up empty.
     *  [bps] and [etaSec] are the same figures as numbers, so a live row can smooth them instead of re-reading text. */
    class Stats(val done: String?, val total: String?, val speed: String?, val eta: String?, val pct: Double,
                val bps: Double = 0.0, val etaSec: Long = -1L, val doneBytes: Long = 0L, val totalBytes: Long = 0L)

    private val RX = Regex("""(\d+(?:\.\d+)?)%\s+of\s+~?\s*([\d.]+)\s*([KMGT]?i?B)(?:\s+at\s+([\d.]+)\s*([KMGT]?i?B)/s)?(?:\s+ETA\s+([\d:]+))?""")

    private fun unit(u: String) = u.replace("iB", "B")

    private fun fmt(n: Double): String = if (n >= 100) "%.0f".format(n) else if (n >= 10) "%.1f".format(n) else "%.2f".format(n)

    fun parse(line: String): Stats? {
        val m = RX.find(line) ?: return null
        val pct = m.groupValues[1].toDoubleOrNull() ?: return null
        val total = m.groupValues[2].toDoubleOrNull() ?: return null
        val u = unit(m.groupValues[3])
        val speed = if (m.groupValues[4].isNotEmpty()) fmt(m.groupValues[4].toDouble()) + " " + unit(m.groupValues[5]) + "/s" else null
        val eta = m.groupValues[6].ifEmpty { null }
        val bps = if (m.groupValues[4].isNotEmpty()) {
            val v = m.groupValues[4].toDoubleOrNull() ?: 0.0
            v * when (unit(m.groupValues[5])) { "KB" -> 1e3; "MB" -> 1e6; "GB" -> 1e9; "TB" -> 1e12; else -> 1.0 }
        } else 0.0
        val etaSec = eta?.split(':')?.mapNotNull { it.toLongOrNull() }?.let { p ->
            when (p.size) { 3 -> p[0] * 3600 + p[1] * 60 + p[2]; 2 -> p[0] * 60 + p[1]; 1 -> p[0]; else -> -1L }
        } ?: -1L
        // yt-dlp marks a size it only estimated (HLS, live) with a tilde; keep the mark so an estimate is not read as exact.
        val approx = m.value.contains('~')
        val mult = when (u) { "KB" -> 1e3; "MB" -> 1e6; "GB" -> 1e9; "TB" -> 1e12; else -> 1.0 }
        val totalB = (total * mult).toLong()
        return Stats(fmt(total * pct / 100.0) + " " + u, (if (approx) "~" else "") + fmt(total) + " " + u, speed, eta, pct,
            bps, etaSec, (totalB * pct / 100.0).toLong(), totalB)
    }

    fun bytes(n: Long): String = when {
        n >= 1_000_000_000L -> fmt(n / 1e9) + " GB"
        n >= 1_000_000L -> fmt(n / 1e6) + " MB"
        n >= 1_000L -> fmt(n / 1e3) + " KB"
        else -> "$n B"
    }
}
