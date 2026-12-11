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
    /** Titles that are the whole of a wall page. Compared for EQUALITY only, never "contains", so a real title
     *  such as "Instagram marketing tips" is not thrown away for mentioning a site. Each entry is a shape that was
     *  actually seen, not a guess: "Facebook - log in or sign up" and "Error Facebook" measured on facebook.com,
     *  "Instagram" on instagram.com, "TikTok - Make Your Day" on tiktok.com. The list stays short on purpose. */
    private val WALL_EXACT = listOf(
        "facebook - log in or sign up", "log in or sign up", "log into facebook", "error facebook",
        "instagram", "tiktok - make your day", "facebook", "youtube", "vimeo", "dailymotion",
        "page not found", "content not available", "video unavailable", "something went wrong"
    )

    /** Phrases that only a wall page carries, wherever they sit in the title. */
    private val WALL_PHRASE = listOf(
        "log in or sign up", "log into facebook", "make your day", "error facebook",
        "page isn't available", "content isn't available", "video isn't available"
    )

    /** True when [title] says nothing about a video, only about the site or its wall. */
    fun isWall(title: String): Boolean {
        val t = title.trim().lowercase()
        if (t.length < 3) return true
        if (WALL_EXACT.any { it == t }) return true
        return WALL_PHRASE.any { t.contains(it) }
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

    /** Never more than this much HTML is read: a page's title is in the head, and a huge body must not be pulled into
     *  memory on a phone. */
    private const val MAX_BYTES = 512 * 1024
    /** Redirects followed by hand, so a loop cannot run away. */
    private const val MAX_REDIRECTS = 3

    /**
     * Reads the title of [url]. One attempt, no retries, bounded in time, bytes and redirects, and it never runs
     * before the download starts: the caller uses it in the rename step, after the file is already on disk, so a
     * slow or refused page costs nothing but a name. Any failure returns null and the caller keeps what it had.
     * Blocking; call from a background thread.
     */
    fun of(url: String, timeoutMs: Int = 4500): String? {
        var target = url
        var hops = 0
        while (hops <= MAX_REDIRECTS) {
            var c: HttpURLConnection? = null
            try {
                c = URL(target).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return null
                    target = try { URL(URL(target), loc).toString() } catch (_: Throwable) { return null }
                    hops++
                    continue
                }
                if (code !in 200..299) return null
                // Only a page is worth parsing; a video or a JSON blob has no title to read.
                val type = (c.contentType ?: "").lowercase()
                if (type.isNotEmpty() && !type.startsWith("text/html") && !type.startsWith("application/xhtml")) return null
                val buf = ByteArray(16 * 1024)
                val out = java.io.ByteArrayOutputStream()
                c.inputStream.use { ins ->
                    while (out.size() < MAX_BYTES) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, minOf(n, MAX_BYTES - out.size()))
                    }
                }
                return parse(String(out.toByteArray(), Charsets.UTF_8))
            } catch (_: Throwable) {
                return null
            } finally {
                try { c?.disconnect() } catch (_: Throwable) {}
            }
        }
        return null
    }
}
