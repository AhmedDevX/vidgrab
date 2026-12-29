package com.vidgrab.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads a public TikTok video's streams straight from the page TikTok itself serves: one request for the page,
 * then one range request per connection for the media. No Python, no extractor.
 *
 * Why this exists. On his phone a TikTok download spent 8,835 ms between the run starting and yt-dlp printing
 * "[info] ...: Downloading 1 format(s)" (his 1.6.58 log), while the 980 KiB file itself moved in 9 ms. That run had
 * `saved_info=true`: it was handed `--load-info-json` and made no page request at all, so the whole of those 8.8 s
 * was the bundled Python starting up and importing yt-dlp. The same saved-info run costs 0.23 s on a desktop, and
 * the same line is printed. Nothing in yt-dlp's options can make its own start-up cheaper; only not starting it can.
 *
 * What the page gives (checked against the video in his log, id 7724471117825510657): `video.bitrateInfo[]` holds
 * one entry per quality with `PlayAddr.UrlList[0]`, `Width`, `Height`, `DataSize` and `CodecType`; `video.playAddr`
 * and `video.downloadAddr` hold the standard and the watermarked copy; `video.cover` the picture. The media URLs
 * only answer with the cookies the same page request set (`ttwid` and friends): without them the CDN answers 403,
 * with them it answers 206 to a byte range. So the cookie string travels with the read.
 *
 * TikTok's bot check answers with an empty body and an `x-tt-system-error` header. A visit to the home page first
 * gives the session its cookies, which is what the reference app (Flow by Jo0sef) does; here it is only the
 * fallback, because the video page sets them itself in one request.
 *
 * Everything here is best effort and read-only: any answer this reader does not understand returns null, and the
 * caller runs yt-dlp exactly as it did before, with the reason written to wagha-timing.txt.
 */
object TikTok {

    /** One quality of the video. [height] is the short side of the picture, which is the number a quality choice
     *  names: a portrait 1280x720 video is the one TikTok calls 720p, and it is the id yt-dlp printed in his log. */
    class Stream(
        val url: String,
        val height: Int,
        val size: Long,
        val codec: String,
        val bitrateKbps: Int,
        val ext: String = "mp4",
    )

    class Info(
        val id: String,
        val title: String,
        val uploader: String,
        val seconds: Long,
        val thumb: String,
        val streams: List<Stream>,
        /** The tallest picture the video has, in the same short-side unit as [Stream.height]. */
        val topHeight: Int,
        /** The cookies the media URLs were minted with. The CDN refuses them without it. */
        val cookie: String,
        val at: Long,
        /** How long the read itself took, so the timeline can say it without a second clock. */
        val readMs: Long,
    )

    /** A desktop browser's own string: TikTok serves the page to it, and the reference app uses the same shape. */
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    /** The media host wants the site as the referrer. */
    const val REFERER = "https://www.tiktok.com/"

    private const val MARKER = "__UNIVERSAL_DATA_FOR_REHYDRATION__"
    private const val MARKER_OLD = "SIGI_STATE"

    /** A read is reused for this long. The media URLs carry their own expiry, which is checked separately. */
    private const val TTL_MS = 20L * 60 * 1000

    private val memo = ConcurrentHashMap<String, Info>()

    /** The last thing this reader decided, for the timing file. Never shown as an error on its own. */
    @Volatile
    var lastNote: String = ""
        private set

    fun isTikTok(u: String): Boolean {
        val h = try { java.net.URI(u).host?.lowercase() ?: "" } catch (_: Throwable) { "" }
        return h == "tiktok.com" || h.endsWith(".tiktok.com")
    }

    /** The numeric video id, when the link carries one. A short link (vt./vm.tiktok.com) does not. */
    fun videoId(u: String): String? =
        Regex("/video/(\\d{6,25})").find(u)?.groupValues?.get(1)
            ?: Regex("[?&](?:item_id|aweme_id)=(\\d{6,25})").find(u)?.groupValues?.get(1)

    /** The read for this link while it is still fresh, without any network use. */
    fun cached(url: String): Info? {
        val i = memo[url] ?: videoId(url)?.let { id -> memo.values.firstOrNull { it.id == id } } ?: return null
        if (System.currentTimeMillis() - i.at > TTL_MS) { memo.remove(url); return null }
        return i
    }

    fun forget(url: String) {
        memo.remove(url)
        val id = videoId(url) ?: return
        memo.entries.removeAll { it.value.id == id }
    }

    /** The streams a quality sheet can show. A TikTok stream is the picture and the sound in one file, so both
     *  flags are true and the size is the whole file. */
    fun fmts(i: Info): List<Fmt> = i.streams.filter { it.height > 0 }.map { s ->
        Fmt(
            height = s.height,
            hasVideo = true,
            hasAudio = true,
            size = s.size,
            tbrKbps = s.bitrateKbps,
            id = s.height.toString() + s.codec,
            vcodec = s.codec,
            acodec = "aac",
            ext = s.ext,
        )
    }

    /** The stream a quality choice means: the tallest one at or below the cap, H.264 before H.265 at the same
     *  height because it plays everywhere, and the smallest one when the video has nothing under the cap (the cap
     *  is a ceiling, not a promise: something has to be downloaded). */
    fun pick(i: Info, cap: Int?): Stream? {
        val usable = i.streams.filter { it.height > 0 }
        if (usable.isEmpty()) return i.streams.firstOrNull()
        val max = cap ?: Int.MAX_VALUE
        val under = usable.filter { it.height <= max }
        if (under.isEmpty()) return usable.minByOrNull { it.height }
        val top = under.maxOf { it.height }
        return under.filter { it.height == top }.minByOrNull { if (it.codec == "H.264") 0 else 1 } ?: under.first()
    }

    /** True when every link in this read has already expired, judged from the read's age alone. */
    fun stale(i: Info, nowMs: Long = System.currentTimeMillis()): String? {
        val ageMin = (nowMs - i.at) / 60_000L
        return if (i.at > 0 && ageMin >= 15) "read is " + ageMin + " min old" else null
    }

    // ---- cookies ----------------------------------------------------------------------------------------------

    /** The session's cookies, kept between runs: the media host refuses a URL minted for another session, and a
     *  repeat visit does not always set them again. */
    @Volatile private var jar: String? = null
    private val jarLock = Any()

    private fun loadJar(ctx: Context?): String = synchronized(jarLock) {
        jar?.let { return it }
        val saved = try {
            ctx?.getSharedPreferences("tiktok_session", Context.MODE_PRIVATE)?.getString("cookies", "") ?: ""
        } catch (_: Throwable) { "" }
        jar = saved
        saved
    }

    private fun saveJar(ctx: Context?, value: String) = synchronized(jarLock) {
        jar = value
        try { ctx?.getSharedPreferences("tiktok_session", Context.MODE_PRIVATE)?.edit()?.putString("cookies", value)?.apply() } catch (_: Throwable) {}
    }

    /** Adds the cookies a response set to the jar, keeping one value per name. */
    private fun mergeCookies(ctx: Context?, from: List<String>) {
        if (from.isEmpty()) return
        val now = LinkedHashMap<String, String>()
        for (pair in loadJar(ctx).split(';')) {
            val k = pair.substringBefore('=', "").trim()
            if (k.isNotEmpty()) now[k] = pair.substringAfter('=', "").trim()
        }
        for (line in from) {
            val first = line.substringBefore(';').trim()
            val k = first.substringBefore('=', "").trim()
            if (k.isEmpty()) continue
            now[k] = first.substringAfter('=', "").trim()
        }
        saveJar(ctx, now.entries.joinToString("; ") { it.key + "=" + it.value })
    }

    // ---- reading ----------------------------------------------------------------------------------------------

    private class Resp(val code: Int, val body: String, val url: String, val setCookies: List<String>) {
        val ok: Boolean get() = code in 200..299
    }

    private fun fetch(url: String, cookie: String, timeoutMs: Int = 15_000): Resp? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "GET"
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            // Nothing is decompressed here, so the body has to arrive as it is written.
            c.setRequestProperty("Accept-Encoding", "identity")
            if (cookie.isNotBlank()) c.setRequestProperty("Cookie", cookie)
            val code = c.responseCode
            val finalUrl = c.url.toString()
            val cookies = ArrayList<String>()
            for ((k, v) in c.headerFields) if (k != null && k.equals("Set-Cookie", true)) cookies.addAll(v ?: emptyList())
            val sb = StringBuilder()
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            if (stream != null) {
                stream.bufferedReader(Charsets.UTF_8).use { r ->
                    val buf = CharArray(8192)
                    while (true) {
                        val n = r.read(buf)
                        if (n <= 0) break
                        sb.append(buf, 0, n)
                        // The video's data sits in one script tag near the top of the document. Once that tag is
                        // closed there is nothing further to read, and the rest of the page is a second of waiting
                        // on a phone connection.
                        if (sb.length > 4096) {
                            val at = sb.indexOf(MARKER).let { if (it >= 0) it else sb.indexOf(MARKER_OLD) }
                            if (at >= 0 && sb.indexOf("</script>", at) > at) break
                        }
                    }
                }
            }
            Resp(code, sb.toString(), finalUrl, cookies)
        } catch (_: Exception) {
            null
        } finally {
            try { c?.disconnect() } catch (_: Throwable) {}
        }
    }

    /** One visit to the site's home page, which gives the session its cookies. Only used when the video page is
     *  refused: the video page sets the same cookies by itself. */
    private fun seed(ctx: Context?) {
        val r = fetch("https://www.tiktok.com/", loadJar(ctx), 8000) ?: return
        mergeCookies(ctx, r.setCookies)
    }

    private fun gone(html: String): Boolean =
        html.contains("Couldn't find this account") || html.contains("Video currently unavailable") ||
            html.contains("This video is unavailable") || html.contains("\"statusCode\":10204") ||
            html.contains("Sorry, we couldn't find this page")

    private fun blocked(r: Resp): Boolean {
        if (r.code == 403 || r.code == 429) return true
        if (r.body.isEmpty()) return true
        return r.body.length < 1024 && !r.body.contains(MARKER) && !r.body.contains(MARKER_OLD)
    }

    /**
     * Reads [url] and returns every quality it offers. Null when this reader could not understand the answer; the
     * reason is in [lastNote] and the caller falls back to the extractor.
     */
    fun read(ctx: Context?, url: String): Info? {
        if (!isTikTok(url)) { lastNote = "not a TikTok link"; return null }
        cached(url)?.let { return it }
        lastNote = ""
        val started = System.currentTimeMillis()
        var wasGone = false
        var wasBlocked = 0
        var soft = 0
        var target = url
        for (attempt in 0 until 3) {
            if (attempt > 0) {
                try { Thread.sleep(400L * attempt * attempt) } catch (_: InterruptedException) {}
                seed(ctx)
            }
            val r = fetch(target, loadJar(ctx))
            if (r == null) { wasBlocked++; continue }
            mergeCookies(ctx, r.setCookies)
            if (r.url.isNotBlank() && r.url != target && r.url.startsWith("http")) target = r.url
            val info = parse(r.body, r.url, loadJar(ctx), started)
            if (info != null) {
                memo[url] = info
                if (url != info.id) memo[info.id] = info
                lastNote = ""
                return info
            }
            if (gone(r.body)) { wasGone = true; break }
            if (blocked(r)) { wasBlocked++; continue }
            soft++
        }
        lastNote = when {
            wasGone -> "the video is not available publicly"
            wasBlocked > 0 -> "TikTok refused the request (bot check) " + wasBlocked + " time(s)"
            soft > 0 -> "the page had no video data in it"
            else -> "no answer"
        }
        return null
    }

    /** Turns one page into the qualities it lists. Package visible so a test can feed it a page without a network. */
    internal fun parse(html: String, finalUrl: String, cookie: String, started: Long): Info? {
        if (html.isEmpty()) return null
        val m = Regex("<script id=\"" + MARKER + "\"[^>]*>([\\s\\S]*?)</script>").find(html)
            ?: Regex("<script id=\"" + MARKER_OLD + "\"[^>]*>([\\s\\S]*?)</script>").find(html)
            ?: return null
        val data = try { JSONObject(m.groupValues[1]) } catch (_: Throwable) { return null }
        var item: JSONObject? = data.optJSONObject("__DEFAULT_SCOPE__")
            ?.optJSONObject("webapp.video-detail")
            ?.optJSONObject("itemInfo")
            ?.optJSONObject("itemStruct")
        if (item == null) {
            val module = data.optJSONObject("ItemModule")
            val key = module?.keys()?.asSequence()?.firstOrNull()
            if (module != null && key != null) item = module.optJSONObject(key)
        }
        val node = item ?: return null
        val video = node.optJSONObject("video") ?: return null

        val id = node.optString("id", "").ifBlank { videoId(finalUrl) ?: "" }.ifBlank { videoId(html) ?: "" }
        val title = node.optString("desc", "").replace(Regex("\\s+"), " ").trim().take(120)
        val author = node.optJSONObject("author")
        val uploader = author?.optString("nickname", "")?.ifBlank { author.optString("uniqueId", "") } ?: ""
        // Seconds on every page seen so far; a millisecond value is what a different shape would give.
        val raw = video.optLong("duration", 0L)
        val seconds = if (raw > 100_000L) raw / 1000L else raw
        val thumb = video.optString("cover", "").ifBlank { video.optString("originCover", "") }
        val picW = video.optInt("width", 0)
        val picH = video.optInt("height", 0)
        val picShort = if (picW > 0 && picH > 0) minOf(picW, picH) else 0

        val streams = ArrayList<Stream>()
        val seen = HashSet<String>()
        val list = video.optJSONArray("bitrateInfo")
        if (list != null) {
            for (i in 0 until list.length()) {
                val b = list.optJSONObject(i) ?: continue
                val pa = b.optJSONObject("PlayAddr") ?: continue
                val urls = pa.optJSONArray("UrlList") ?: continue
                if (urls.length() == 0) continue
                val u = urls.optString(0, "")
                if (u.isBlank()) continue
                val w = pa.optInt("Width", 0)
                val h = pa.optInt("Height", 0)
                // The short side names the quality: a portrait video's Height is its long side, and calling a
                // 1280x720 portrait clip "1280p" would put it above a 1080p landscape one.
                val p = if (w > 0 && h > 0) minOf(w, h) else maxOf(w, h)
                val type = b.optString("CodecType", "").lowercase()
                val codec = if (type.contains("h265") || type.contains("hvc") || type.contains("bytevc1") ||
                    type.contains("hevc")) "H.265" else "H.264"
                if (!seen.add(p.toString() + codec)) continue
                val size = pa.optString("DataSize", "0").toLongOrNull() ?: 0L
                streams.add(Stream(u, p, size, codec, (b.optLong("Bitrate", 0L) / 1000L).toInt()))
            }
        }
        // The standard copy, when the quality list was empty or the page only carries this one. Its height is the
        // video's own, which is a guess at the picture's size, not a claim about a quality the site offered.
        if (streams.isEmpty()) {
            val u = video.optString("playAddr", "").ifBlank { video.optString("downloadAddr", "") }
            if (u.isNotBlank()) streams.add(Stream(u, picShort, 0L, "H.264", 0))
        }
        if (streams.isEmpty()) return null
        streams.sortWith(compareByDescending<Stream> { it.height }.thenBy { if (it.codec == "H.264") 0 else 1 })
        val top = streams.maxOfOrNull { it.height } ?: 0
        if (id.isBlank() && title.isBlank() && streams.isEmpty()) return null
        return Info(
            id = id.ifBlank { "tiktok" },
            title = title,
            uploader = uploader,
            seconds = seconds,
            thumb = thumb,
            streams = streams,
            topHeight = maxOf(top, picShort),
            cookie = cookie,
            at = System.currentTimeMillis(),
            readMs = System.currentTimeMillis() - started,
        )
    }
}
