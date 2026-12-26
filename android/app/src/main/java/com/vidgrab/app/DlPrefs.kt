package com.vidgrab.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Download settings (Settings > Downloads). The pure helpers at the top have no Android classes. */
object DlPrefs {
    const val DEFAULT_WIFI = 4
    const val DEFAULT_MOBILE = 2
    const val MAX_ALLOWED = 8

    fun clampCount(n: Int): Int = n.coerceIn(1, MAX_ALLOWED)

    /** yt-dlp --limit-rate value, or null for unlimited. */
    fun rateArg(kbps: Int): String? = if (kbps <= 0) null else "${kbps}K"

    /** The total limit is shared by the downloads that may run together. */
    fun perDownloadKbps(totalKbps: Int, parallel: Int): Int =
        if (totalKbps <= 0) 0 else (totalKbps / parallel.coerceAtLeast(1)).coerceAtLeast(16)

    fun limitLabel(kbps: Int): String = when {
        kbps <= 0 -> ""
        kbps >= 1024 && kbps % 1024 == 0 -> "${kbps / 1024} MB/s"
        else -> "$kbps KB/s"
    }

    // ---- stored values

    /** Parallel fragments inside one download (yt-dlp --concurrent-fragments); saved value "frag_n".
     *  Default 8: a phone network throttles one connection hard, and the fragments of a video are independent
     *  requests, so the start is several times quicker than with the old default of 4. */
    fun fragments(c: Context): Int = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getInt("frag_n", 8).coerceIn(1, 16)

    /** yt-dlp --buffer-size. yt-dlp's own default is 1 KiB, which makes the reader do a read call per kilobyte;
     *  a megabyte per connection keeps the socket busy without holding more than a few MB in memory. */
    val BUFFER_ARG = "--buffer-size" to "1M"

    /** HTTP range chunk size for a plain (non-fragmented) download: yt-dlp --http-chunk-size, saved value "chunk",
     *  default "10M". A single connection is often throttled; asking for the file in ranges uses several. "0" turns it off. */
    fun chunk(c: Context): String {
        val v = p(c).getString("chunk", "20M") ?: "20M"
        return if (v == "0" || v.matches(Regex("\\d+[KMG]"))) v else "20M"
    }

    fun setChunk(c: Context, v: String) { p(c).edit().putString("chunk", v).apply() }

    /** The multi-connection downloader (FastDl): the same streams, fetched over several range connections at
     *  once and joined into one file, instead of one connection per stream. Saved value "fast_dl", off by default:
     *  a site limits each of several connections in parallel, so on a normal network one connection is the faster
     *  way, and this is kept for a network that slows a single connection down. */
    fun fastDl(c: Context): Boolean = p(c).getBoolean("fast_dl", true)

    /** How many range connections the fast downloader opens for the video stream before it starts measuring.
     *  "fast_conns", 8 by default: the count his own logs show being answered. */
    fun fastConns(c: Context): Int = p(c).getInt("fast_conns", 8).coerceIn(2, 16)
    fun setFastConns(c: Context, n: Int) { p(c).edit().putInt("fast_conns", n.coerceIn(2, 16)).apply() }

    /** The most connections the fast downloader may grow to for the video stream. "fast_max_conns", 24 by default:
     *  a phone address is throttled per connection, so the total is roughly the count times each one's allowance,
     *  and 24 is where his 2.8 MB/s over 12 connections would reach about 5.6 MB/s. The pool only grows while a
     *  growth step is still buying speed, so a slower line simply stops at a lower count. */
    fun fastMaxConns(c: Context): Int = p(c).getInt("fast_max_conns", 24).coerceIn(2, 32)

    /** The smallest range the fast downloader asks for. The file is split between the connections, so this only
     *  keeps the number of requests down on a big file. "fast_chunk", "4M" by default. */
    fun fastChunk(c: Context): String {
        val v = p(c).getString("fast_chunk", "4M") ?: "4M"
        return if (v.matches(Regex("\\d+[KMG]"))) v else "4M"
    }
    fun setFastChunk(c: Context, v: String) { p(c).edit().putString("fast_chunk", v).apply() }

    private fun p(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    fun treeUri(c: Context): String? = p(c).getString("dl_tree", null)?.takeIf { it.isNotBlank() }
    fun setTreeUri(c: Context, uri: String?) {
        p(c).edit().apply { if (uri == null) remove("dl_tree") else putString("dl_tree", uri) }.apply()
    }
    fun maxWifi(c: Context) = clampCount(p(c).getInt("dl_max_wifi", DEFAULT_WIFI))
    fun maxMobile(c: Context) = clampCount(p(c).getInt("dl_max_mobile", DEFAULT_MOBILE))
    fun setMaxWifi(c: Context, n: Int) { p(c).edit().putInt("dl_max_wifi", clampCount(n)).apply() }
    fun setMaxMobile(c: Context, n: Int) { p(c).edit().putInt("dl_max_mobile", clampCount(n)).apply() }
    fun limitKbps(c: Context) = p(c).getInt("dl_limit_kbps", 0).coerceAtLeast(0)
    fun setLimitKbps(c: Context, k: Int) { p(c).edit().putInt("dl_limit_kbps", k.coerceAtLeast(0)).apply() }
    fun allowMobile(c: Context) = p(c).getBoolean("dl_allow_mobile", true)

    /** True on Wi-Fi or Ethernet (a connection that is not mobile data). */
    fun onWifi(c: Context): Boolean {
        return try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: Exception) { false }
    }

    /** How many downloads may run together right now. */
    fun maxNow(c: Context) = if (onWifi(c)) maxWifi(c) else maxMobile(c)

    /** Mobile data is refused only when the user turned it off and the phone is not on Wi-Fi. */
    fun blockedByWifiOnly(c: Context) = !allowMobile(c) && !onWifi(c)
}
