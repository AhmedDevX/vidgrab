package com.vidgrab.app

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Search-as-you-type suggestions from YouTube's public suggest endpoint (suggestqueries.google.com, ds=yt, no key).
 *  It is an unofficial, undocumented endpoint that YouTube's own search box also uses. Only the text typed so far goes out,
 *  plus what any web request carries (IP address, user agent). Never throws; empty list on any problem. */
object Suggest {
    /** Parses the reply `["typed",["one","two",...],...]`. Pure, no Android classes. */
    fun parse(body: String, max: Int = 6): List<String> = try {
        val arr = JSONArray(body).optJSONArray(1)
        val out = ArrayList<String>()
        if (arr != null) for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty() && s !in out) out.add(s)
            if (out.size >= max) break
        }
        out
    } catch (_: Exception) { emptyList() }

    fun fetch(text: String): List<String> = try {
        val q = text.trim()
        if (q.length < 2) emptyList() else {
            val c = (URL("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=" + URLEncoder.encode(q, "UTF-8"))
                .openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000; readTimeout = 4000
                setRequestProperty("User-Agent", "SamaGrab-app")
            }
            if (c.responseCode != 200) emptyList()
            else parse(c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        }
    } catch (_: Exception) { emptyList() }
}
