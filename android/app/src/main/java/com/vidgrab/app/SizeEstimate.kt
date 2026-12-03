package com.vidgrab.app

import com.yausername.youtubedl_android.mapper.VideoFormat

/** One stream, reduced to what the size estimate needs. size is 0 when unknown. */
data class Fmt(
    val height: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val size: Long,
    val tbrKbps: Int,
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
        return Fmt(
            height = height,
            hasVideo = v != "none" && v != "null" && v.isNotEmpty() && height > 0,
            hasAudio = a != "none" && a != "null" && a.isNotEmpty(),
            size = size,
            tbrKbps = f.optDouble("tbr", 0.0).let { if (it.isNaN()) 0 else it.toInt() },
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

    fun format(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> "~%.1f GB".format(bytes / 1e9)
        bytes >= 1_000_000L -> "~%d MB".format((bytes / 1e6).toLong().coerceAtLeast(1))
        else -> "~%d KB".format((bytes / 1e3).toLong().coerceAtLeast(1))
    }
}
