package com.vidgrab.app

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject

/**
 * The direct stream URLs for the quality he picked, taken from the extractor's own JSON.
 *
 * Until now the multi-connection downloader could only run when the fast player read happened to know the streams:
 * if that read was missing or topped out below the picked height, the whole file went through yt-dlp, which moves the
 * bytes over one connection. On a 32 Mbit line that is the difference between 190 KB/s and the line rate. This reads
 * the same JSON yt-dlp already produces for the download (`--dump-json`) and hands the chosen video and audio URLs,
 * their sizes and the extractor's user agent to [FastDl], so extraction stays yt-dlp's job and moving the bytes stops
 * being one connection's job. Nothing here is used for an audio-only pick: that path keeps yt-dlp.
 */
object DirectParts {
    class Chosen(val video: FastDl.Part, val audio: FastDl.Part, val title: String, val note: String)

    private fun uaOf(o: JSONObject): String =
        try { o.optJSONObject("http_headers")?.optString("User-Agent").orEmpty() } catch (_: Throwable) { "" }

    private fun sizeOf(o: JSONObject): Long {
        val a = o.optLong("filesize", 0L)
        if (a > 0) return a
        val b = o.optLong("filesize_approx", 0L)
        if (b > 0) return b
        // No size at all: estimate it from the bitrate and the length. Dropping these silently capped the picture at
        // whatever stream happened to carry a size, which is one way a 1080 pick ends up as 720 with no sign of why.
        val tbr = o.optLong("tbr", 0L).toDouble().let { if (it > 0) it else o.optDouble("vbr", 0.0) + o.optDouble("abr", 0.0) }
        val dur = o.optDouble("duration", 0.0)
        return if (tbr > 0 && dur > 0) (tbr * 1000.0 / 8.0 * dur).toLong() else 0L
    }

    /** Null when the extractor gave nothing this can use, and the caller then keeps the normal yt-dlp download. */
    fun read(ctx: Context, url: String, format: String, audioOnly: Boolean): Chosen? {
        if (audioOnly) return null
        val json = try {
            Engine.ensureInit(ctx)
            if (!Engine.ready) return null
            val req = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
            Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
            req.addOption("--no-playlist")
            req.addOption("--dump-json")
            req.addOption("--socket-timeout", "10")
            req.addOption("--retries", "2")
            req.addOption("--extractor-retries", "2")
            YoutubeDL.getInstance().execute(req, null, null).out.lineSequence().firstOrNull { it.trimStart().startsWith("{") } ?: return null
        } catch (_: Throwable) { return null }
        return try {
            val o = JSONObject(json)
            val arr = o.optJSONArray("formats") ?: return null
            val asked = SizeEstimate.maxHeightOf(format) ?: 0
            val cap = Regex("height\\s*<=?\\s*(\\d{3,4})").find(format)?.groupValues?.get(1)?.toIntOrNull()
            val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            val videos = all.filter { it.optString("vcodec", "none") != "none" && it.optString("acodec", "none") == "none" }
            val audios = all.filter { it.optString("acodec", "none") != "none" && it.optString("vcodec", "none") == "none" }
            val limit = cap ?: asked
            val v = videos.filter { it.optString("url").isNotBlank() && sizeOf(it) > 0 }
                .filter { limit <= 0 || it.optInt("height", 0) <= limit }
                .maxWithOrNull(compareBy({ it.optInt("height", 0) }, { it.optLong("tbr", 0L).toDouble() }))
                ?: return null
            val a = audios.filter { it.optString("url").isNotBlank() && sizeOf(it) > 0 }
                .maxByOrNull { it.optDouble("abr", 0.0) + it.optLong("tbr", 0L) / 1000.0 }
                ?: return null
            val title = o.optString("title").ifBlank { o.optString("id") }
            Chosen(
                FastDl.Part(v.optString("url"), uaOf(v).ifBlank { uaOf(o) }, sizeOf(v), v.optString("ext", "mp4")),
                FastDl.Part(a.optString("url"), uaOf(a).ifBlank { uaOf(o) }, sizeOf(a), a.optString("ext", "m4a")),
                title,
                "v=" + v.optInt("height", 0) + "p " + sizeOf(v) + "B a=" + sizeOf(a) + "B",
            )
        } catch (_: Throwable) { null }
    }
}
