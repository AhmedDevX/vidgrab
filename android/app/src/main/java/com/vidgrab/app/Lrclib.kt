package com.vidgrab.app

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Online lyrics lookup on LRCLIB (lrclib.net): a free, open lyrics database with a public API that needs no key.
 *  Only the song name goes out (never the file or anything else). Never throws; null means "nothing good found". */
object Lrclib {
    private val noise = Regex("""[(\[{][^)\]}]*[)\]}]""")
    private val junk = Regex("""(?i)\b(official|video|audio|lyrics?|lyric video|clip|hd|4k|remastered|ft\.?|feat\.?|featuring)\b""")

    /** "Artist - Title.mp3 (Official Video)" gives "Artist Title". Pure, no Android classes. */
    fun cleanQuery(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        var t = if (dot > 0 && fileName.length - dot <= 6) fileName.substring(0, dot) else fileName
        t = noise.replace(t, " ").replace(junk, " ")
        t = t.replace(Regex("""[\-\u2013\u2014_|]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        return t
    }

    private fun tokens(s: String): Set<String> =
        s.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }.toSet()

    /** Share of the wanted words found in a result's "title artist" text, 0..1. Pure. */
    fun score(query: String, trackName: String, artistName: String): Double {
        val want = tokens(query); if (want.isEmpty()) return 0.0
        val have = tokens("$trackName $artistName")
        return want.count { it in have }.toDouble() / want.size
    }

    /** The best lyrics for [fileName], preferring timed lines. [durationSec] (0 = unknown) must match within 8 s. */
    fun find(fileName: String, durationSec: Int): String? = try {
        val q = cleanQuery(fileName)
        if (q.length < 2) null else {
            val c = (URL("https://lrclib.net/api/search?q=" + URLEncoder.encode(q, "UTF-8")).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 10000
                setRequestProperty("User-Agent", "SamaGrab-app (https://github.com/AhmedDevX/vidgrab)")
            }
            if (c.responseCode != 200) null else {
                val arr = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
                var best: String? = null; var bestScore = 0.0
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optBoolean("instrumental", false)) continue
                    val synced = o.optString("syncedLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                    val plain = o.optString("plainLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                    val text = synced ?: plain ?: continue
                    val d = o.optDouble("duration", 0.0)
                    if (durationSec > 0 && d > 0 && Math.abs(d - durationSec) > 8) continue
                    var s = score(q, o.optString("trackName"), o.optString("artistName"))
                    if (synced != null) s += 0.05
                    if (s > bestScore) { bestScore = s; best = text }
                }
                if (bestScore >= 0.6) best else null
            }
        }
    } catch (_: Exception) { null }
}
