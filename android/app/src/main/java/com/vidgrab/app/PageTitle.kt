package com.vidgrab.app

import java.net.HttpURLConnection
import java.net.URL

/** The page's own title for a link that is not YouTube, so a downloaded file is named after the video and not after
 *  the description block a site hands to a downloader. Facebook in particular gives yt-dlp a title that is really the
 *  post's metadata ("76K views · 840 reactions | ... - IT Hi Tech - 0 min").
 *
 *  One bounded GET, in the order a page states its own name: og:title, then the <title> tag, then a "title" field in
 *  the page's JSON. Null when nothing readable comes back, and the caller keeps what it already had.
 */
object PageTitle {

    private const val UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
        "(KHTML, like Gecko) Version/16.0 Safari/605.1.15"

    /** Titles that are the site talking about itself rather than about the video: the login wall, the error page,
     *  the bare app name. Measured from a network Facebook does not trust: every facebook.com page answered
     *  "Facebook - log in or sign up", Instagram answered "Instagram", TikTok "TikTok - Make Your Day". Naming a
     *  download after any of those is worse than keeping the name the downloader already had. */
    private val WALL = listOf(
        "log in or sign up", "login or sign up", "log into facebook", "facebook - log in", "error facebook",
        "instagram", "tiktok - make your day", "tiktok", "facebook", "youtube", "vimeo", "dailymotion",
        "page not found", "content not available", "video unavailable", "something went wrong"
    )

    /** True when [title] says nothing about a video, only about the site or its wall. */
    fun isWall(title: String): Boolean {
        val t = title.trim().lowercase()
        if (t.length < 3) return true
        if (WALL.any { it == t }) return true
        return WALL.any { w -> w.length > 8 && t.contains(w) }
    }

    /** The title inside [html], or null. Pure: no network, so it can be checked on its own. */
    fun parse(html: String): String? {
        val head = if (html.length > 400_000) html.substring(0, 400_000) else html
        val candidates = listOf(
            Regex("<meta[^>]+property=[\"']og:title[\"'][^>]*content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE),
            Regex("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]*property=[\"']og:title[\"']", RegexOption.IGNORE_CASE),
            Regex("<meta[^>]+name=[\"']twitter:title[\"'][^>]*content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE),
            Regex("<title[^>]*>([^<]{1,300})</title>", RegexOption.IGNORE_CASE),
            Regex("\"title\"\\s*:\\s*\"([^\"]{3,200})\"", RegexOption.IGNORE_CASE)
        )
        for (r in candidates) {
            val m = r.find(head) ?: continue
            val t = clean(m.groupValues[1])
            if (t.length >= 3 && !isWall(t)) return t
        }
        return null
    }

    /** Entities a title can carry, the whitespace a page wraps it in, and the " | Facebook" tail a title tag adds. */
    private fun clean(raw: String): String {
        var t = raw
        t = t.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        t = t.replace(Regex("&#(\\d{1,5});")) { m ->
            val n = m.groupValues[1].toIntOrNull() ?: 0
            if (n in 32..0x2FFF) String(Character.toChars(n)) else ""
        }
        t = t.replace(Regex("\\s+"), " ").trim()
        // The site's own name at the end of a <title> tag ("... | Facebook", " - YouTube") says nothing about the video.
        t = t.replace(Regex("\\s*[|\\-\u2013\u2014]\\s*(Facebook|Instagram|TikTok|X|Twitter|Pinterest|Reddit|Vimeo|Dailymotion)\\s*$",
            RegexOption.IGNORE_CASE), "")
        return t.trim()
    }

    /** Reads the title of [url]. Blocking; call from a background thread. */
    fun of(url: String, timeoutMs: Int = 4500): String? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            if (c.responseCode !in 200..299) return null
            val body = c.inputStream.bufferedReader().use { it.readText() }
            parse(body)
        } catch (_: Throwable) {
            null
        } finally {
            try { c?.disconnect() } catch (_: Throwable) {}
        }
    }
}
