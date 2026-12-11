package com.vidgrab.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Reads the signed-in user's own YouTube / YouTube Music lists through YouTube's internal web API ("innertube"), the same
 *  calls the web pages make. It is undocumented, changes without notice, and YouTube's terms do not allow apps to use it:
 *  that is why it is optional (Settings switch) and every caller falls back to plain search results when it fails.
 *  Everything here was written from how the web API looked when it was last known; it was NOT run against the live service
 *  when it was built, so the parsers are best effort. */
object Innertube {
    class Chan(val id: String, val title: String, val avatar: String?)
    class Section(val title: String, val items: List<FeedItem>)

    private val versions = HashMap<String, String>()

    private fun get(url: String, cookie: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Cookie", cookie)
        return try { c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
    }

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

    private fun clientVersion(origin: String, fallback: String): String {
        versions[origin]?.let { return it }
        val v = try {
            val html = get("$origin/", YtAuth.cookieHeader(origin))
            Regex("\"(?:INNERTUBE_CONTEXT_CLIENT_VERSION|INNERTUBE_CLIENT_VERSION)\"\\s*:\\s*\"([0-9.]+)\"").find(html)?.groupValues?.get(1) ?: fallback
        } catch (_: Exception) { fallback }
        versions[origin] = v
        return v
    }

    /** One "browse" call, signed with the user's cookies. Throws with a short reason on any problem. */
    fun browse(music: Boolean, browseId: String): JSONObject {
        val origin = if (music) "https://music.youtube.com" else "https://www.youtube.com"
        val auth = YtAuth.authHeader(origin) ?: throw IllegalStateException("not signed in")
        val name = if (music) "WEB_REMIX" else "WEB"
        val ver = clientVersion(origin, if (music) "1.20250101.01.00" else "2.20250101.00.00")
        val body = JSONObject()
            .put("context", JSONObject().put("client", JSONObject().put("clientName", name).put("clientVersion", ver)
                .put("hl", Locale.getDefault().language)))
            .put("browseId", browseId).toString()
        val c = URL("$origin/youtubei/v1/browse?prettyPrint=false").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = 20000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Cookie", YtAuth.cookieHeader(origin))
            c.setRequestProperty("Authorization", auth)
            c.setRequestProperty("X-Goog-AuthUser", "0")
            c.setRequestProperty("X-Origin", origin); c.setRequestProperty("Origin", origin); c.setRequestProperty("Referer", "$origin/")
            c.setRequestProperty("X-YouTube-Client-Name", if (music) "67" else "1")
            c.setRequestProperty("X-YouTube-Client-Version", ver)
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            if (code != 200) throw IllegalStateException("HTTP $code")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }

    /** A "search" or "browse" call WITHOUT sign-in (the public web client): one quick request, no yt-dlp start-up.
     *  Returns null on any problem, so the caller falls back to yt-dlp. Hypothesis: YouTube may change or refuse it. */
    fun anon(endpoint: String, body: JSONObject): JSONObject? {
        return try {
            val origin = "https://www.youtube.com"
            val ver = versions[origin] ?: "2.20250101.00.00"
            body.put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", ver)
                .put("hl", Locale.getDefault().language)))
            val c = URL("$origin/youtubei/v1/$endpoint?prettyPrint=false").openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000; c.readTimeout = 12000
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("X-YouTube-Client-Name", "1"); c.setRequestProperty("X-YouTube-Client-Version", ver)
                c.setRequestProperty("Origin", origin); c.setRequestProperty("Referer", "$origin/")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                if (c.responseCode != 200) null else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            } finally { c.disconnect() }
        } catch (_: Exception) { null }
    }

    /** Public search results as video cards, or an empty list. */
    fun anonSearch(query: String): Pair<List<FeedItem>, String>? {
        // Not filtered to videos only: that answer is 40% smaller (400-586 KB against 666-815 KB measured on three
        // queries) but it returns 20 results where this one yields 31-55, and only 12-16 of them are the same videos,
        // because the unfiltered answer also carries the shelf contents the screen already shows. A different list is
        // not worth 40% of a request that is not the slow part.
        val j = anon("search", JSONObject().put("query", query)) ?: return null
        val l = videos(j).filter { it.id.length == 11 }
        return if (l.isEmpty()) null else l to j.toString()
    }

    /** A channel tab (params from YouTube's own tab links, as plain base64 text) as cards, or null. */
    fun anonChannel(channelId: String, params: String, kind: String): List<FeedItem>? {
        val j = anon("browse", JSONObject().put("browseId", channelId).put("params", params)) ?: return null
        val l = when (kind) { "shorts" -> shorts(j); "playlists" -> playlists(j); else -> videos(j) }
        return if (l.isEmpty()) null else l
    }

    /** Short videos (the Shorts tab): the newer card and the older reel card. */
    fun shorts(root: JSONObject): List<FeedItem> {
        val out = ArrayList<FeedItem>(); val seen = HashSet<String>()
        walk(root) { k, o ->
            if (k == "shortsLockupViewModel") {
                val id = findStr(o, "videoId") ?: o.optString("entityId").removePrefix("shorts-shelf-item-")
                val title = txt(o.optJSONObject("overlayMetadata")?.optJSONObject("primaryText")).ifEmpty { o.optString("accessibilityText").substringBefore(",") }
                val views = txt(o.optJSONObject("overlayMetadata")?.optJSONObject("secondaryText"))
                if (id.length == 11 && title.isNotEmpty() && seen.add(id))
                    out += FeedItem(id, title, "", 0, 0, "https://www.youtube.com/shorts/$id",
                        bestThumb(findArr(o.optJSONObject("thumbnail"), "sources")) ?: "https://i.ytimg.com/vi/$id/oar2.jpg", false, viewsText = views)
            } else if (k == "reelItemRenderer") {
                val id = o.optString("videoId"); val title = txt(o.optJSONObject("headline"))
                if (id.length == 11 && title.isNotEmpty() && seen.add(id))
                    out += FeedItem(id, title, "", 0, 0, "https://www.youtube.com/shorts/$id",
                        bestThumb(o.optJSONObject("thumbnail")?.optJSONArray("thumbnails")) ?: "https://i.ytimg.com/vi/$id/oar2.jpg", false,
                        viewsText = txt(o.optJSONObject("viewCountText")))
            }
        }
        return out
    }

    /** Playlist cards (the Playlists tab). */
    fun playlists(root: JSONObject): List<FeedItem> {
        val out = ArrayList<FeedItem>(); val seen = HashSet<String>()
        walk(root) { k, l ->
            if (k == "lockupViewModel" && l.optString("contentType", "").contains("PLAYLIST")) {
                val id = l.optString("contentId", "")
                val lm = l.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                val title = txt(lm?.optJSONObject("title"))
                if (id.isNotEmpty() && title.isNotEmpty() && seen.add(id)) {
                    val parts = ArrayList<String>(); allStr(lm?.optJSONObject("metadata"), "content", parts)
                    out += FeedItem(id, title, "", 0, 0, "https://www.youtube.com/playlist?list=$id",
                        bestThumb(findArr(l.optJSONObject("contentImage"), "sources")), true, viewsText = parts.firstOrNull() ?: "")
                }
            }
        }
        return out
    }

    // ------------------------------------------------------------ parsing helpers

    private fun walk(n: Any?, f: (String, JSONObject) -> Unit) {
        when (n) {
            is JSONObject -> { val it = n.keys(); while (it.hasNext()) { val k = it.next(); val v = n.opt(k); if (v is JSONObject) f(k, v); walk(v, f) } }
            is JSONArray -> for (i in 0 until n.length()) walk(n.opt(i), f)
        }
    }

    /** The channel id (UC...) found anywhere inside the given parts of a card, or "". */
    private fun chanIdIn(vararg parts: JSONObject?): String {
        var found = ""
        for (part in parts) {
            if (part == null || found.isNotEmpty()) continue
            walk(part) { _, o -> if (found.isEmpty()) o.optString("browseId", "").takeIf { it.startsWith("UC") }?.let { found = it } }
        }
        return found
    }

    private fun txt(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText", "").takeIf { it.isNotEmpty() }?.let { return it }
        o.optString("content", "").takeIf { it.isNotEmpty() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return ""
        val sb = StringBuilder(); for (i in 0 until runs.length()) sb.append(runs.optJSONObject(i)?.optString("text", "") ?: "")
        return sb.toString()
    }

    private fun fixUrl(u: String): String? = when { u.startsWith("//") -> "https:$u"; u.startsWith("http") -> u; else -> null }

    /** The picture closest to 640 px wide from a list of {url,width}. */
    private fun bestThumb(arr: JSONArray?): String? {
        if (arr == null) return null
        var best: String? = null; var bd = Int.MAX_VALUE
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val u = fixUrl(e.optString("url", "")) ?: continue
            val w = e.optInt("width", 0)
            val d = if (w > 0) Math.abs(w - 640) else 3000
            if (d < bd) { bd = d; best = u }
        }
        return best
    }

    private fun firstThumb(arr: JSONArray?): String? {
        if (arr == null || arr.length() == 0) return null
        return fixUrl(arr.optJSONObject(0)?.optString("url", "") ?: "")
    }

    /** First array found under [key] anywhere below [node]. */
    private fun findArr(node: Any?, key: String): JSONArray? {
        var out: JSONArray? = null
        fun go(n: Any?) {
            if (out != null) return
            when (n) {
                is JSONObject -> { val it = n.keys(); while (it.hasNext() && out == null) { val k = it.next(); val v = n.opt(k); if (k == key && v is JSONArray) { out = v; return }; go(v) } }
                is JSONArray -> for (i in 0 until n.length()) go(n.opt(i))
            }
        }
        go(node); return out
    }

    private fun findStr(node: Any?, key: String): String? {
        var out: String? = null
        fun go(n: Any?) {
            if (out != null) return
            when (n) {
                is JSONObject -> { val it = n.keys(); while (it.hasNext() && out == null) { val k = it.next(); val v = n.opt(k); if (k == key && v is String && v.isNotEmpty()) { out = v; return }; go(v) } }
                is JSONArray -> for (i in 0 until n.length()) go(n.opt(i))
            }
        }
        go(node); return out
    }

    private fun allStr(node: Any?, key: String, into: MutableList<String>) {
        when (node) {
            is JSONObject -> { val it = node.keys(); while (it.hasNext()) { val k = it.next(); val v = node.opt(k); if (k == key && v is String) into += v else allStr(v, key, into) } }
            is JSONArray -> for (i in 0 until node.length()) allStr(node.opt(i), key, into)
        }
    }

    private fun parseDur(s: String): Long {
        val p = s.trim().split(":").mapNotNull { it.toLongOrNull() }
        if (p.isEmpty() || p.size > 3 || s.any { !it.isDigit() && it != ':' && !it.isWhitespace() }) return 0
        return p.fold(0L) { a, b -> a * 60 + b }
    }

    // ------------------------------------------------------------ videos (Home, subscriptions)

    private fun videoRenderer(v: JSONObject): FeedItem? {
        val id = v.optString("videoId", ""); if (id.isEmpty()) return null
        val title = txt(v.optJSONObject("title")); if (title.isEmpty()) return null
        val ch = txt(v.optJSONObject("ownerText")).ifEmpty { txt(v.optJSONObject("longBylineText")) }.ifEmpty { txt(v.optJSONObject("shortBylineText")) }
        val views = txt(v.optJSONObject("viewCountText")).ifEmpty { txt(v.optJSONObject("shortViewCountText")) }
        val thumb = bestThumb(v.optJSONObject("thumbnail")?.optJSONArray("thumbnails")) ?: "https://i.ytimg.com/vi/$id/mqdefault.jpg"
        val avatar = firstThumb(findArr(v.optJSONObject("channelThumbnailSupportedRenderers"), "thumbnails"))
        return FeedItem(id, title, ch, parseDur(txt(v.optJSONObject("lengthText"))), 0, "https://www.youtube.com/watch?v=$id", thumb, false,
            avatar = avatar, viewsText = views,
            channelId = chanIdIn(v.optJSONObject("ownerText"), v.optJSONObject("longBylineText"), v.optJSONObject("shortBylineText"),
                v.optJSONObject("channelThumbnailSupportedRenderers")))
    }

    private fun lockup(l: JSONObject): FeedItem? {
        if (!l.optString("contentType", "").contains("VIDEO")) return null
        val id = l.optString("contentId", ""); if (id.isEmpty()) return null
        val lm = l.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val title = txt(lm.optJSONObject("title")); if (title.isEmpty()) return null
        val parts = ArrayList<String>(); allStr(lm.optJSONObject("metadata"), "content", parts)
        val thumb = bestThumb(findArr(l.optJSONObject("contentImage"), "sources")) ?: "https://i.ytimg.com/vi/$id/mqdefault.jpg"
        val texts = ArrayList<String>(); allStr(l.optJSONObject("contentImage"), "text", texts)
        val dur = texts.map { parseDur(it) }.firstOrNull { it > 0 } ?: 0L
        val avatar = firstThumb(findArr(lm.optJSONObject("image"), "sources"))
        return FeedItem(id, title, parts.getOrNull(0) ?: "", dur, 0, "https://www.youtube.com/watch?v=$id", thumb, false,
            avatar = avatar, viewsText = parts.getOrNull(1) ?: "", channelId = chanIdIn(lm))
    }

    fun videos(root: JSONObject): List<FeedItem> {
        val out = ArrayList<FeedItem>(); val seen = HashSet<String>()
        walk(root) { k, o ->
            val item = when (k) {
                "videoRenderer", "gridVideoRenderer", "compactVideoRenderer" -> videoRenderer(o)
                "lockupViewModel" -> lockup(o)
                else -> null
            }
            if (item != null && seen.add(item.id)) out += item
        }
        return out
    }

    fun channels(root: JSONObject): List<Chan> {
        val out = ArrayList<Chan>(); val seen = HashSet<String>()
        walk(root) { k, o ->
            if (k == "channelRenderer" || k == "gridChannelRenderer") {
                val id = o.optString("channelId", "")
                if (id.isNotEmpty() && seen.add(id)) out += Chan(id, txt(o.optJSONObject("title")), firstThumb(o.optJSONObject("thumbnail")?.optJSONArray("thumbnails")))
            }
        }
        return out
    }

    // ------------------------------------------------------------ YouTube Music home

    private fun musicItem(r: JSONObject, rowStyle: Boolean): FeedItem? {
        val title: String; val sub: String
        if (rowStyle) {
            val cols = r.optJSONArray("flexColumns")
            fun col(i: Int) = txt(cols?.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
            title = col(0); sub = col(1)
        } else { title = txt(r.optJSONObject("title")); sub = txt(r.optJSONObject("subtitle")) }
        if (title.isEmpty()) return null
        val videoId = findStr(r, "videoId")
        val playlistId = findStr(r, "playlistId")
        val thumb = bestThumb(findArr(r, "thumbnails"))
        val (url, pl) = when {
            videoId != null -> "https://www.youtube.com/watch?v=$videoId" to false
            playlistId != null -> "https://music.youtube.com/playlist?list=$playlistId" to true
            else -> return null
        }
        return FeedItem(videoId ?: playlistId!!, title, sub, 0, 0, url, thumb, pl, list = rowStyle)
    }

    fun musicSections(root: JSONObject): List<Section> {
        val out = ArrayList<Section>()
        walk(root) { k, o ->
            if (k == "musicCarouselShelfRenderer" || k == "musicShelfRenderer") {
                val head = o.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")?.optJSONObject("title") ?: o.optJSONObject("title")
                val items = ArrayList<FeedItem>()
                val arr = o.optJSONArray("contents")
                if (arr != null) for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    val item = e.optJSONObject("musicTwoRowItemRenderer")?.let { musicItem(it, false) }
                        ?: e.optJSONObject("musicResponsiveListItemRenderer")?.let { musicItem(it, true) }
                    if (item != null) items += item
                }
                if (items.isNotEmpty()) out += Section(txt(head), items)
            }
        }
        return out
    }
}
