package com.vidgrab.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Reads a public YouTube video's stream list straight from YouTube's own player endpoint, the request the
 *  web and app players make. One small POST returns the formats with their exact byte size (contentLength) and a
 *  direct stream URL, so the quality sheet can show real sizes in a few hundred milliseconds instead of waiting for
 *  a full yt-dlp read, and a download can start on the direct URL with nothing left to extract.
 *
 *  The response shape, the accepted clients and the exact field names are YouTube's, are undocumented and change
 *  without notice: every caller falls back to the normal yt-dlp path when this returns null. Nothing is downloaded
 *  here; the direct links are IP bound and expire, so they are only kept for a short time and dropped on failure.
 */
object YtFast {

    /** One stream: a video-only, audio-only or muxed entry of the player response. */
    class Stream(
        val itag: Int,
        val url: String,
        val size: Long,
        val height: Int,
        val fps: Int,
        val mime: String,
        val codec: String,
        val bitrateKbps: Int,
        val ext: String,
        /** Audio only: the track's language ("ar", "en-US"), the name YouTube gives it ("Arabic original"),
         *  whether YouTube plays it by default for this request, and whether it is an automatic dub of the
         *  original. Empty and false on video streams. Every track of one video shares the same itag, so these
         *  four are the only thing that tells them apart. */
        val lang: String = "",
        val trackName: String = "",
        val isDefault: Boolean = false,
        val isAutoDub: Boolean = false,
    ) {
        /** The same ranking yt-dlp gives a track: the original first, then the one the site marks default, and a
         *  track the uploader made before any automatic dub. */
        val trackPref: Int
            get() = when {
                isAutoDub -> if (isDefault) -1 else -2
                trackName.contains("original", true) -> 10
                isDefault -> 5
                else -> 0
            }
    }

    class Info(
        val id: String,
        val title: String,
        val uploader: String,
        val seconds: Long,
        val thumb: String,
        val streams: List<Stream>,
        val client: String,
        val ua: String,
        val note: String,
        val at: Long,
        /** The tallest picture the video has in any codec, including the VP9 and AV1 streams this read leaves out.
         *  It is what the video really offers, so a download can tell "the site has nothing taller" apart from
         *  "the streams kept here are not tall enough" and let the yt-dlp path reach the taller one. */
        val topHeight: Int = 0,
        /** The video-plus-sound single files the response offered ("itag 22 720p 41.2MB"), one per line. Kept only so a
         *  real run can report whether such a stream exists for the video: the download path merges video and audio,
         *  so it does not use them yet. */
        val progNote: String = "",
    )

    /** A player client: name, X-YouTube-Client-Name/Version and the context object sent in the body. */
    private class Client(val name: String, val num: String, val ver: String, val ctx: JSONObject, val ua: String)

    /** Name of the client that last answered with a stream list, tried first on the next read. */
    @Volatile private var lastGood: String? = null

    /** Clients whose media links this network has refused (HTTP 403) during a download. A client can answer the read
     *  and still hand out links that are refused: that is what 1.6.64 did on every download of the day, and it is why
     *  the read kept landing on the same client. Skipping them lets the next read reach one whose links do work. Held
     *  for the life of the process, so a restart starts clean. */
    private val refusedClients = java.util.Collections.synchronizedSet(HashSet<String>())

    /** A download got HTTP 403 from this client's links: do not choose it again in this session. */
    fun markRefused(client: String?) {
        val name = client?.substringBefore('/') ?: return
        if (name.isEmpty()) return
        refusedClients.add(name)
        if (lastGood == name) lastGood = null
    }

    private fun ctx(name: String, ver: String, vararg extra: Pair<String, Any>): JSONObject {
        val o = JSONObject().put("clientName", name).put("clientVersion", ver).put("hl", "en")
        for ((k, v) in extra) o.put(k, v)
        return o
    }

    /** Tried in order. The first one that returns playable formats wins; a client that answers "sign in" is retried
     *  once with a visitor id, then the next one is asked. Which client works changes over time, so the list is long
     *  and every entry is cheap to try (one request, a short timeout).
     *
     *  The two token-free clients come first. yt-dlp 2026.12.12's client table (extractor/youtube/_base.py) gives
     *  visionos and ios_producer no GVS PO token requirement on their media links; every other client here requires
     *  one, and a URL without it is answered with 403 however alive the read looked. The read still walks the rest
     *  when those two refuse, and its one byte probe drops a client whose stream does not answer. */
    private val clients: List<Client> by lazy {
        listOf(
            Client("visionos", "101", "1.02",
                ctx("VISIONOS", "1.02", "deviceMake" to "Apple", "deviceModel" to "RealityDevice17,1",
                    "osName" to "visionOS", "osVersion" to "26.5.23O471"),
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"),
            Client("ios_producer", "92", "0.147.945",
                ctx("IOS_PRODUCER", "0.147.945", "deviceMake" to "Apple", "deviceModel" to "iPhone16,2",
                    "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
                "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"),
            Client("android_vr", "28", "1.60.19",
                ctx("ANDROID_VR", "1.60.19", "deviceMake" to "Oculus", "deviceModel" to "Quest 3",
                    "osName" to "Android", "osVersion" to "12L", "androidSdkVersion" to 32),
                "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"),
            Client("ios", "5", "20.10.4",
                ctx("IOS", "20.10.4", "deviceMake" to "Apple", "deviceModel" to "iPhone16,2",
                    "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
                "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"),
            Client("android", "3", "20.10.38",
                ctx("ANDROID", "20.10.38", "androidSdkVersion" to 30, "osName" to "Android", "osVersion" to "11"),
                "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip"),
            Client("mweb", "2", "2.20250312.01.00", ctx("MWEB", "2.20250312.01.00"),
                "Mozilla/5.0 (iPhone; CPU iPhone OS 16_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"),
        )
    }

    private const val ORIGIN = "https://www.youtube.com"

    @Volatile private var visitorId: String? = null
    @Volatile private var visitorTried = false

    private val memo = ConcurrentHashMap<String, Info>()

    /** Links are IP bound and expire, so a remembered answer is used only for a short while. */
    private const val TTL_MS = 20L * 60 * 1000

    /** How long the whole client walk may take. Every client that refuses costs a full round trip and the visitor
     *  fetch costs another, so an unresponsive network used to keep this read running for forty five seconds after
     *  the screen had already stopped waiting for it. Past this the read gives up and the caller uses yt-dlp, which
     *  is bounded too. */
    private const val DEADLINE_MS = 10_000L

    /** The 11 character video id in a YouTube link, or null. */
    fun videoId(url: String): String? =
        Regex("(?:youtu\\.be/|[?&]v=|/shorts/|/embed/|/live/|/v/)([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(1)

    /** The last answer for this link while it is fresh, without any network use. */
    fun cached(url: String): Info? {
        val id = videoId(url) ?: return null
        val i = memo[id] ?: return null
        if (System.currentTimeMillis() - i.at > TTL_MS) { memo.remove(id); return null }
        return i
    }

    private fun read(url: String, method: String, body: String?, headers: Map<String, String>, timeoutMs: Int): String? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            if (code !in 200..299) null
            else c.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    /** A visitor id makes the "sign in to confirm you are not a bot" answer go away for a plain client. Fetched once. */
    private fun visitor(): String? {
        if (visitorId != null) return visitorId
        if (visitorTried) return null
        synchronized(this) {
            if (visitorId != null || visitorTried) return visitorId
            visitorTried = true
            val html = read("$ORIGIN/", "GET", null, mapOf(
                "User-Agent" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Safari/605.1.15",
                "Accept-Language" to "en-US,en;q=0.9"), 4000) ?: return null
            val v = Regex("\"visitorData\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1)
            if (!v.isNullOrEmpty()) visitorId = v
            return visitorId
        }
    }

    private fun player(id: String, c: Client, vd: String?, timeoutMs: Int = 9000): JSONObject? {
        val client = JSONObject(c.ctx.toString())
        if (vd != null) client.put("visitorData", vd)
        val body = JSONObject()
            .put("context", JSONObject().put("client", client))
            .put("videoId", id)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .toString()
        val h = HashMap<String, String>()
        h["Content-Type"] = "application/json"
        h["User-Agent"] = c.ua
        h["X-YouTube-Client-Name"] = c.num
        h["X-YouTube-Client-Version"] = c.ver
        h["Origin"] = ORIGIN
        h["Accept-Language"] = "en-US,en;q=0.9"
        if (vd != null) h["X-Goog-Visitor-Id"] = vd
        val text = read("$ORIGIN/youtubei/v1/player?prettyPrint=false", "POST", body, h, timeoutMs) ?: return null
        return try { JSONObject(text) } catch (_: Exception) { null }
    }

    /** True when the stream host answers a one byte range request, i.e. the link is usable from this network. */
    /** How many player clients the last read tried before one was accepted, for the timing file. */
    @Volatile var clientsTried = 0

    /** The same one-byte probe the read uses, so a caller can check the exact URL it is about to download from. */
    fun aliveFor(url: String, ua: String): Boolean = alive(url, ua)

    /** Bytes per second one connection actually gets from this URL, measured over a short slice.
     *  A 206 only proves the URL is alive: his log had one answering 206 and delivering 0.16 MB/s while another URL on
     *  the same video gave 0.36-0.69. This reads up to 256 KB with a 2.5 s cap and returns the rate, or -1 when the URL
     *  does not answer. */
    /** Bytes per second from this URL, or -1 when it refuses the request. The headers are the ones the download itself
     *  sends, so the probe proves what the transfer will get: a probe that asked differently once passed at 3.4 MB/s and
     *  the first real range request 39 ms later was refused with 403. [from] asks for a slice in the middle of the file
     *  rather than the start, because a link that only answers for offset 0 is not a link the download can use. */
    fun rateOf(url: String, ua: String, slice: Int = 262_144, capMs: Int = 2500, from: Long = 0L): Double = try {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 2500; c.readTimeout = 2500
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept-Encoding", "identity")
            c.setRequestProperty("Range", "bytes=" + from + "-" + (from + slice - 1))
            val code = c.responseCode
            if (code != 200 && code != 206) -1.0 else {
                val t0 = System.currentTimeMillis()
                var got = 0L
                val buf = ByteArray(32 * 1024)
                c.inputStream.use { i ->
                    while (got < slice) {
                        val n = i.read(buf)
                        if (n < 0) break
                        got += n
                        if (System.currentTimeMillis() - t0 > capMs) break
                    }
                }
                val ms = (System.currentTimeMillis() - t0).coerceAtLeast(1)
                if (got <= 0) -1.0 else got * 1000.0 / ms
            }
        } finally { c.disconnect() }
    } catch (_: Exception) { -1.0 }

    private fun alive(url: String, ua: String): Boolean = try {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 4000; c.readTimeout = 4000
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Range", "bytes=0-1")
            c.responseCode == 200 || c.responseCode == 206
        } finally { c.disconnect() }
    } catch (_: Exception) { false }

    /** The same host Google uses when the per video cache host refuses the connection. */
    private fun viaRedirector(u: String): String =
        u.replaceFirst(Regex("^https://[^/]+"), "https://redirector.googlevideo.com")

    /**
     * Reads the formats of a public video. Blocking: call from a background thread.
     * Returns null when YouTube answers with no playable stream for this network, so the caller uses yt-dlp.
     */
    /** Why the last [info] call gave nothing, in the app's own words ("no client worked", "stream refused", …).
     *  It was built and thrown away until now, which is why a failed read left no trace in the timing file. */
    @Volatile var lastNote = ""

    fun info(url: String, force: Boolean = false): Info? {
        // A link this reader cannot handle at all. Say so: leaving the field alone made the caller print whatever the
        // previous read had left there, which was either "no note" (reads like a failure) or a reason from a different
        // video (reads like a lie).
        val id = videoId(url) ?: run { lastNote = "not a YouTube link"; return null }
        if (!force) cached(url)?.let { return it }
        lastNote = ""
        var lastNote = ""
        // The client that answered last time goes first. A phone network can refuse the first few clients outright
        // (each refusal costs a full round trip), so remembering the winner turns a slow read into a fast one.
        val good = lastGood
        // A client whose links this session already had refused is passed over; when every one of them has been
        // refused the full list is used again, because YouTube's answer changes and a read is better than none.
        val usable = clients.filter { !refusedClients.contains(it.name) }.ifEmpty { clients }
        val order = if (good == null) usable else usable.sortedBy { if (it.name == good) 0 else 1 }
        val started = System.currentTimeMillis()
        for ((n, c) in order.withIndex()) {
            // The remembered client gets one quick try. After that the walk is bounded as a whole: a network that
            // refuses client after client must not keep this read alive past the point where the caller gave up.
            if (n > 0 && System.currentTimeMillis() - started > DEADLINE_MS) { lastNote = "read took too long"; break }
            // The remembered client gets one quick try: if it has gone stale, the read must not sit on it, and the
            // rest of the list follows immediately.
            val budget = if (n == 0 && good != null) 4000 else 9000
            var j = player(id, c, null, budget)
            var status = j?.optJSONObject("playabilityStatus")?.optString("status", "") ?: ""
            if (status == "LOGIN_REQUIRED") {
                val vd = visitor()
                if (vd != null) {
                    j = player(id, c, vd, budget)
                    status = j?.optJSONObject("playabilityStatus")?.optString("status", "") ?: ""
                }
            }
            if (status != "OK" || j == null) {
                lastNote = j?.optJSONObject("playabilityStatus")?.optString("reason", "") ?: "HTTP"
                // A remembered client that stops working is forgotten, so the next read starts from the plain order
                // instead of paying for it again.
                if (c.name == good) lastGood = null
                continue
            }
            val sd = j.optJSONObject("streamingData") ?: continue
            lastGood = c.name
            val all = ArrayList<JSONObject>()
            sd.optJSONArray("adaptiveFormats")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { all += it } }
            sd.optJSONArray("formats")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { all += it } }
            val withUrl = all.filter { it.optString("url", "").isNotEmpty() }
            if (withUrl.isEmpty()) { lastNote = "no stream url"; continue }
            // A direct link that this network cannot open is worse than no answer: one small range request decides.
            val probe = withUrl.firstOrNull { it.optString("mimeType", "").startsWith("audio/mp4") } ?: withUrl.first()
            val base = probe.optString("url")
            val ua = c.ua
            if (!alive(base, ua)) {
                val alt = viaRedirector(base)
                if (alive(alt, ua)) {
                    // The per video host refused but Google's own host answers: rewrite every stream to it.
                    val fixed = ArrayList<JSONObject>()
                    for (f in withUrl) {
                        val copy = JSONObject(f.toString())
                        copy.put("url", viaRedirector(f.optString("url")))
                        fixed += copy
                    }
                    return finish(id, j, fixed, c.name, "redirector", ua)
                }
                lastNote = "stream refused"
                continue
            }
            return finish(id, j, withUrl, c.name, "", ua)
        }
        if (lastNote.isEmpty()) lastNote = "no client worked"
        this.lastNote = lastNote
        return null
    }

    /** Builds the stream list from one player response: H.264 video and AAC audio only, so every device plays it and
     *  the video and audio parts merge cleanly. Higher qualities in VP9 or AV1 exist on many videos; they are not
     *  offered here, and the note says so instead of silently capping. */
    private fun finish(id: String, j: JSONObject, formats: List<JSONObject>, client: String, via: String, ua: String): Info? {
        val vd = j.optJSONObject("videoDetails")
        val out = ArrayList<Stream>()
        val prog = ArrayList<String>()
        var maxHeight = 0
        var topAny = 0
        for (f in formats) {
            val mime = f.optString("mimeType", "")
            val url = f.optString("url", "")
            if (url.isEmpty()) continue
            val h = f.optInt("height", 0)
            val codec = mime.substringAfter("codecs=\"", "").substringBefore("\"").ifEmpty { mime.substringAfter("codecs=", "").trim('"') }
            val isVideo = mime.startsWith("video/")
            val isAudio = mime.startsWith("audio/")
            if (!isVideo && !isAudio) continue
            if (isVideo) {
                // Recorded before the codec filter: a 720p or 1080p picture that only exists in VP9 or AV1 still
                // counts as what the video offers, and the download path that can merge it must know it is there.
                if (h > topAny) topAny = h
                if (!mime.startsWith("video/mp4") || !codec.startsWith("avc1")) continue
                // A stream that already carries sound (the old 360p/720p single files) is left out on purpose: mixing
                // "with sound" and "without sound" entries would let the size sum count the audio twice.
                if (codec.contains(",")) {
                    prog += "itag" + f.optInt("itag", 0) + " " + h + "p " + (f.optString("contentLength", "").toLongOrNull()?.let { it / 1048576 } ?: 0) + "MB"
                    continue
                }
                if (h > maxHeight) maxHeight = h
            } else {
                if (!mime.startsWith("audio/mp4")) continue
            }
            val size = f.optString("contentLength", "").toLongOrNull() ?: 0L
            val track = if (isAudio) f.optJSONObject("audioTrack") else null
            out += Stream(
                itag = f.optInt("itag", 0),
                url = url,
                size = size,
                height = h,
                fps = f.optInt("fps", 0),
                mime = mime,
                codec = codec,
                bitrateKbps = (f.optInt("bitrate", 0) / 1000),
                ext = if (isAudio) "m4a" else "mp4",
                lang = track?.optString("id", "")?.substringBefore(".")?.trim() ?: "",
                trackName = track?.optString("displayName", "")?.trim() ?: "",
                isDefault = track?.optBoolean("audioIsDefault", false) == true,
                isAutoDub = track?.optBoolean("isAutoDubbed", false) == true,
            )
        }
        if (out.none { it.height > 0 }) return null
        if (out.none { it.height == 0 }) return null
        val thumbs = vd?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumb = if (thumbs != null && thumbs.length() > 0)
            thumbs.optJSONObject(thumbs.length() - 1)?.optString("url", "") ?: "" else ""
        val note = if (maxHeight in 1..1079) "Video has higher qualities than the ones listed here, in formats this app cannot merge reliably." else ""
        val info = Info(
            id = id,
            title = vd?.optString("title", "") ?: "",
            uploader = vd?.optString("author", "") ?: "",
            seconds = (vd?.optString("lengthSeconds", "0") ?: "0").toLongOrNull() ?: 0L,
            thumb = thumb,
            streams = out,
            client = if (via.isEmpty()) client else "$client/$via",
            ua = ua,
            note = note,
            at = System.currentTimeMillis(),
            topHeight = topAny,
            progNote = prog.joinToString(", "),
        )
        memo[id] = info
        return info
    }

    /** The stream list in the shape the size picker already understands, so the same selection code runs on it. */
    fun fmts(i: Info): List<Fmt> = i.streams.map { s ->
        val video = s.height > 0
        Fmt(
            height = s.height,
            hasVideo = video,
            hasAudio = !video,
            size = s.size,
            tbrKbps = s.bitrateKbps,
            id = s.itag.toString(),
            fps = s.fps,
            vcodec = if (video) s.codec else "none",
            acodec = if (video) "none" else s.codec,
            ext = s.ext,
            langPref = if (video) 0 else s.trackPref,
            lang = s.lang,
        )
    }

    /** A yt-dlp info document for these streams, so the download can run with --load-info-json and no extraction. */
    fun infoJson(i: Info): String {
        val arr = JSONArray()
        for (s in i.streams) {
            val video = s.height > 0
            val o = JSONObject()
                .put("format_id", s.itag.toString())
                .put("ext", s.ext)
                .put("url", s.url)
                .put("protocol", "https")
                .put("vcodec", if (video) s.codec else "none")
                .put("acodec", if (video) "none" else s.codec)
                .put("tbr", s.bitrateKbps.toDouble())
                .put("filesize", s.size)
                .put("http_headers", JSONObject().put("User-Agent", i.ua))
            if (video) o.put("height", s.height).put("fps", s.fps)
            else o.put("abr", s.bitrateKbps.toDouble())
                .put("language", s.lang)
                .put("format_note", s.trackName)
                .put("language_preference", s.trackPref)
            arr.put(o)
        }
        return JSONObject()
            .put("id", i.id)
            .put("title", i.title.ifEmpty { i.id })
            .put("uploader", i.uploader)
            .put("duration", i.seconds)
            .put("thumbnail", i.thumb)
            .put("ext", "mp4")
            .put("webpage_url", "https://www.youtube.com/watch?v=${i.id}")
            .put("extractor", "youtube")
            .put("extractor_key", "Youtube")
            .put("_type", "video")
            .put("_wagha_fast", true)
            .put("http_headers", JSONObject().put("User-Agent", i.ua))
            .put("formats", arr)
            .toString()
    }

    /** Forgets the remembered answer for this link: a refused or expired direct link must not be handed out again. */
    /** Why the links in this read can no longer work, or null when nothing says they are dead. Pure arithmetic on
     *  what the URLs already carry and on when the read was taken: no request, so it can run before the first byte.
     *
     *  googlevideo links carry expire= and are bound to the address that asked for them, so a read taken long enough
     *  ago mints links that every client is refused (his 1.6.34 log: four ways of asking, all 403, then yt-dlp refused
     *  the same saved links too and only a fresh read worked). */
    fun stale(info: Info, nowMs: Long = System.currentTimeMillis()): String? {
        val expire = info.streams.mapNotNull { expireOf(it.url) }.minOrNull() ?: 0L
        if (expire > 0 && nowMs / 1000 >= expire - 30) return "links expire at " + expire
        val ageMin = (nowMs - info.at) / 60_000L
        if (info.at > 0 && ageMin >= 60) return "read is " + ageMin + " min old"
        return null
    }

    private fun expireOf(url: String): Long? = try {
        Regex("[?&]expire=(\\d{9,12})").find(url)?.groupValues?.get(1)?.toLongOrNull()
    } catch (_: Throwable) { null }

    fun forget(url: String) {
        val id = videoId(url) ?: return
        memo.remove(id)
    }

    /** True when this saved read came from here and so carries no subtitle list. */
    fun isFastJson(text: String): Boolean = text.contains("\"_wagha_fast\":true")
}
