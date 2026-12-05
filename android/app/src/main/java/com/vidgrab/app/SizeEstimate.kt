package com.vidgrab.app

import com.yausername.youtubedl_android.mapper.VideoFormat

/** One stream, reduced to what the size estimate needs. size is 0 when unknown. */
data class Fmt(
    val height: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val size: Long,
    val tbrKbps: Int,
    val id: String = "",
    val fps: Int = 0,
    val vcodec: String = "",
    val acodec: String = "",
    val ext: String = "",
    val langPref: Int = 0,
    val skip: Boolean = false,
    /** Audio language from yt-dlp ("ar", "en-US"), empty when the site gave none. */
    val lang: String = "",
)

/** Estimated download size per quality choice, from yt-dlp's own format list
 *  (filesize, else filesize_approx, else bitrate x duration). Always an
 *  estimate: the final file can differ (merging overhead, MP3 conversion). */
object SizeEstimate {

    fun fromVideoFormat(f: VideoFormat): Fmt {
        val v = f.vcodec
        val a = f.acodec
        val size = if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate
        return Fmt(
            height = f.height,
            hasVideo = v != null && v != "none" && f.height > 0,
            hasAudio = a != null && a != "none",
            size = size,
            tbrKbps = f.tbr,
        )
    }

    /** Same reduction, from the raw yt-dlp JSON of one format. */
    fun fromJson(f: org.json.JSONObject): Fmt {
        val v = f.optString("vcodec", "none")
        val a = f.optString("acodec", "none")
        val height = f.optInt("height", 0)
        val size = f.optLong("filesize", 0L).takeIf { it > 0 } ?: f.optLong("filesize_approx", 0L)
        val id = f.optString("format_id", "")
        val note = f.optString("format_note", "")
        val proto = f.optString("protocol", "")
        val tbr = f.optDouble("tbr", 0.0).let { if (it.isNaN()) 0.0 else it }
        val abr = f.optDouble("abr", 0.0).let { if (it.isNaN()) 0.0 else it }
        val asr = f.optDouble("asr", 0.0).let { if (it.isNaN()) 0.0 else it }
        val res = f.optString("resolution", "")
        return Fmt(
            height = height,
            hasVideo = v != "none" && v != "null" && v.isNotEmpty() && height > 0,
            hasAudio = (a != "none" && a != "null" && a.isNotEmpty()) ||
                // An HLS audio rendition comes back without a codec yt-dlp could probe: acodec is none or missing and the
                // stream is marked audio only. The shape of the stream decides, or a Pinterest read looks like a video
                // with no sound anywhere in it, and the saved-info selector then asks for the picture alone.
                (v == "none" && height <= 0 && (res == "audio only" || abr > 0 || asr > 0)),
            size = size,
            tbrKbps = (if (tbr > 0) tbr else abr).toInt(),
            id = id,
            fps = f.optDouble("fps", 0.0).let { if (it.isNaN()) 0 else it.toInt() },
            vcodec = v,
            acodec = a,
            ext = f.optString("ext", ""),
            langPref = f.optInt("language_preference", 0),
            lang = f.optString("language", "").let { if (it == "null") "" else it },
            // Premium streams, DRC copies of an audio track, playlists and storyboards are never what yt-dlp picks first.
            skip = note.contains("Premium", true) || id.contains("drc", true) || proto.startsWith("m3u8") ||
                proto.contains("mhtml") || f.optString("ext", "") == "mhtml",
        )
    }

    private fun sizeOf(f: Fmt, durationSec: Long): Long = when {
        f.size > 0 -> f.size
        f.tbrKbps > 0 && durationSec > 0 -> f.tbrKbps * 1000L / 8 * durationSec
        else -> 0L
    }

    /** maxHeight null = best available. Returns null when it cannot be known. */
    fun estimate(formats: List<Fmt>, maxHeight: Int?, audioOnly: Boolean, durationSec: Long): Long? {
        val audioOnlyFmts = formats.filter { it.hasAudio && !it.hasVideo }
        fun bestAudio(): Long? = audioOnlyFmts
            .map { sizeOf(it, durationSec) }.filter { it > 0 }.maxOrNull()
        if (audioOnly) {
            // Only from audio-only streams. The size of a combined video+audio stream says nothing about the audio file,
            // so without an audio-only stream the size stays unknown (hidden) instead of a wrong number.
            return bestAudio()
        }
        val videos = formats.filter { it.hasVideo && (maxHeight == null || it.height <= maxHeight) }
        if (videos.isEmpty()) return null
        val top = videos.maxOf { it.height }
        // The list has no stream near the asked quality (for example only 360p exists but 720p was asked):
        // showing that stream's size under the higher quality would be a wrong number, so it stays unknown.
        if (maxHeight != null && top * 100 < maxHeight * 70) return null
        val v = videos.filter { it.height == top }
            .maxByOrNull { sizeOf(it, durationSec) } ?: return null
        val vs = sizeOf(v, durationSec)
        if (vs <= 0) return null
        if (v.hasAudio) return vs
        val a = bestAudio() ?: return null
        return vs + a
    }


    /** The exact streams a quality choice will download, and their total size. [video]/[audio] are format ids, and
     *  [audioLang] is the language of the audio track, which is what names it: every audio track of one video
     *  shares the same format id. */
    class Pick(val video: String?, val audio: String?, val bytes: Long?, val audioLang: String? = null)

    private fun vcodecRank(v: String): Int {
        val c = v.lowercase()
        return when {
            c.startsWith("av01") -> 9
            c.startsWith("vp9.2") -> 8
            c.startsWith("vp9") || c.startsWith("vp09") -> 7
            c.startsWith("hev") || c.startsWith("hvc") || c.startsWith("h265") -> 6
            c.startsWith("avc") || c.startsWith("h264") -> 5
            c.startsWith("vp8") -> 4
            else -> 1
        }
    }

    private fun acodecRank(a: String): Int {
        val c = a.lowercase()
        return when {
            c.startsWith("flac") || c.startsWith("alac") -> 9
            c.startsWith("opus") -> 7
            c.startsWith("vorbis") -> 6
            c.startsWith("mp4a") || c.startsWith("aac") -> 5
            c.startsWith("mp3") -> 3
            else -> 1
        }
    }

    /** A typical average bitrate of ffmpeg's MP3 encoder at yt-dlp's default quality. A hypothesis, shown with ~. */
    const val MP3_KBPS = 130

    /** Chooses the streams the way yt-dlp's own default ranking would (largest height under the limit, then frame rate,
     *  then codec, then bitrate; audio by language, codec, bitrate). The download is then started with these exact ids,
     *  so the size shown is the size of what is downloaded. Null when the list has nothing for the choice. */
    fun pick(formats: List<Fmt>, maxHeight: Int?, audioOnly: Boolean, audioExt: String?, durationSec: Long): Pick? {
        fun usable(l: List<Fmt>): List<Fmt> = l.filter { it.id.isNotEmpty() }.let { all -> all.filter { !it.skip }.ifEmpty { all } }
        fun audioPick(): Fmt? {
            val a = usable(formats.filter { it.hasAudio && !it.hasVideo })
            val pool = if (audioExt != null) a.filter { it.ext == audioExt }.ifEmpty { a } else a
            return pool.maxWithOrNull(compareBy<Fmt>({ it.langPref }, { acodecRank(it.acodec) }, { it.tbrKbps }, { it.size }))
        }
        if (audioOnly) {
            val a = audioPick() ?: return null
            val src = sizeOf(a, durationSec)
            val bytes = if (audioExt == null && durationSec > 0) MP3_KBPS * 1000L / 8 * durationSec else src
            return Pick(null, a.id, bytes.takeIf { it > 0 }, a.lang.ifBlank { null })
        }
        val vids = usable(formats.filter { it.hasVideo && (maxHeight == null || it.height <= maxHeight) })
        if (vids.isEmpty()) return null
        val top = vids.maxOf { it.height }
        if (maxHeight != null && top * 100 < maxHeight * 70) return null
        val v = vids.filter { it.height == top }
            .maxWithOrNull(compareBy<Fmt>({ it.fps }, { vcodecRank(it.vcodec) }, { if (it.hasAudio) 0 else 1 }, { it.tbrKbps }, { it.size }))
            ?: return null
        val vs = sizeOf(v, durationSec)
        if (v.hasAudio) return Pick(v.id, null, vs.takeIf { it > 0 })
        val a = audioPick()
        val asz = a?.let { sizeOf(it, durationSec) } ?: 0L
        val total = if (vs > 0 && (a == null || asz > 0)) vs + asz else 0L
        // A picture that carries no sound of its own needs one asked for. The stream is named when the read lists it;
        // otherwise ask for the best audio stream rather than download the picture alone and save a silent file.
        val audioId = a?.id ?: if (formats.any { !it.hasVideo && it.vcodec == "none" }) "ba" else null
        return Pick(v.id, audioId, total.takeIf { it > 0 }, a?.lang?.ifBlank { null })
    }

    /** The yt-dlp selector for one pick, with the quality's own selector as the fallback if an id has vanished.
     *  An audio track is named by its language, never by its id alone: a video with several tracks repeats one itag
     *  for all of them, yt-dlp renames the repeats (140-0, 140-1, ...), and a bare id then matches nothing, so the
     *  download silently ran on the fallback and took whichever track yt-dlp ranked first. */
    fun selector(p: Pick, fallback: String): String {
        val ids = listOfNotNull(p.video, p.audio)
        if (ids.isEmpty()) return fallback
        val lang = p.audioLang?.takeIf { it.isNotBlank() }
        if (p.audio != null && lang != null) {
            val v = p.video ?: return "ba[language=" + lang + "]/" + fallback
            return v + "+ba[language=" + lang + "]/" + fallback
        }
        return ids.joinToString("+") + "/" + fallback
    }

    /** Exact selector from a saved yt-dlp info file, or null when it cannot be worked out. */
    fun selectorFromInfo(json: String, maxHeight: Int?, audioOnly: Boolean, audioExt: String?, fallback: String): String? = try {
        val o = org.json.JSONObject(json)
        val dur = o.optDouble("duration", 0.0).let { if (it.isNaN()) 0L else it.toLong() }
        val arr = o.optJSONArray("formats")
        val fmts = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }.map { fromJson(it) }
        pick(fmts, maxHeight, audioOnly, audioExt, dur)?.let { selector(it, fallback) }
    } catch (_: Exception) { null }

    /** The audio-only stream of a saved read, when the link keeps the sound of a video in its own stream.
     *  Null when the read lists none. */
    fun audioIdFromInfo(json: String): String? = try {
        val o = org.json.JSONObject(json)
        val arr = o.optJSONArray("formats")
        val fmts = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }.map { fromJson(it) }
        val dur = o.optDouble("duration", 0.0).let { if (it.isNaN()) 0L else it.toLong() }
        pick(fmts, null, false, null, dur)?.audio
    } catch (_: Exception) { null }

    fun maxHeightOf(format: String): Int? = Regex("height<=(\\d+)").find(format)?.groupValues?.get(1)?.toInt()

    private fun extFor(audioOnly: Boolean, audioFmt: String): String? = if (audioOnly && audioFmt == "m4a") "m4a" else null

    /** The pick for one quality choice from a format list. */
    fun pickFor(formats: List<Fmt>, format: String, audioOnly: Boolean, audioFmt: String, durationSec: Long): Pick? =
        pick(formats, maxHeightOf(format), audioOnly, extFor(audioOnly, audioFmt), durationSec)

    /** Exact selector for a download, from the saved info of that link. Null when it cannot be worked out. */
    fun selectorFor(json: String, format: String, audioOnly: Boolean, audioFmt: String): String? =
        selectorFromInfo(json, maxHeightOf(format), audioOnly, extFor(audioOnly, audioFmt), format)

    /** Rough size when yt-dlp reports none for that quality: a typical bitrate for the height, plus a typical audio
     *  track, times the duration. A guess, not a measurement, and it is shown with the same ~ as the rest. */
    fun preset(maxHeight: Int?, audioOnly: Boolean, durationSec: Long): Long? {
        if (durationSec <= 0) return null
        if (audioOnly) return 128_000L / 8 * durationSec
        val kbps = when {
            maxHeight == null -> 4_500L
            maxHeight >= 1080 -> 4_500L
            maxHeight >= 720 -> 2_500L
            maxHeight >= 480 -> 900L
            maxHeight >= 360 -> 500L
            maxHeight >= 240 -> 200L
            else -> 100L
        }
        return (kbps * 1000L / 8 + 128_000L / 8) * durationSec
    }

    fun format(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> "~%.1f GB".format(bytes / 1e9)
        bytes >= 1_000_000L -> "~%d MB".format((bytes / 1e6).toLong().coerceAtLeast(1))
        else -> "~%d KB".format((bytes / 1e3).toLong().coerceAtLeast(1))
    }
}
