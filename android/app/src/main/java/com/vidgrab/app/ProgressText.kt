package com.vidgrab.app

import android.content.Context

/** Formats one transfer progress line: percent, speed and ETA, localized. */
object ProgressText {
    /** What the progress card shows. Never raw yt-dlp output, paths or error text. */
    fun friendly(ctx: Context, s: ProgressBus.State): String = when {
        s.error != null -> ctx.getString(R.string.dl_failed_short)
        s.done -> s.line
        !s.running -> s.line
        s.phase < 0 -> s.line
        else -> when (s.phase) {
            0 -> ctx.getString(R.string.phase_preparing)
            1 -> ctx.getString(R.string.phase_downloading, s.percent.toInt())
            2 -> ctx.getString(R.string.phase_merging)
            3 -> ctx.getString(R.string.phase_subtitles)
            else -> ctx.getString(R.string.phase_finishing)
        }
    }

    /** Maps one raw yt-dlp output line to a phase (or null when the line says nothing new). */
    fun phaseOf(line: String, percent: Float, current: Int): Int? {
        val l = line.lowercase()
        return when {
            "[merger]" in l || "merging formats" in l -> 2
            // Only when the user asked for subtitles; a normal download no longer writes any.
            "[embedsubtitle]" in l || "[subtitlesconvertor]" in l -> 3
            "[extractaudio]" in l || "[fixup" in l || "[metadata]" in l || "[movefiles]" in l || "[thumbnailsconvertor]" in l -> 4
            // "Downloading" from the first byte written, not "Preparing" until a percentage shows up.
            "[download]" in l || percent > 0f -> if (current < 2) 1 else null
            else -> null
        }
    }

    fun line(ctx: Context, name: String, received: Long, total: Long, startedNanos: Long): String {
        val pct = if (total > 0) (received * 100 / total).toInt() else 0
        val elapsedSec = ((System.nanoTime() - startedNanos) / 1_000_000_000.0)
            .coerceAtLeast(0.001)
        val bps = received / elapsedSec
        val speed = if (bps >= 1_000_000) {
            ctx.getString(R.string.speed_mbps, bps / 1_000_000.0)
        } else {
            ctx.getString(R.string.speed_kbps, bps / 1_000.0)
        }
        val etaSec = if (bps > 1) ((total - received) / bps).toLong().coerceAtLeast(0) else 0
        val eta = "%d:%02d".format(etaSec / 60, etaSec % 60)
        return ctx.getString(R.string.transfer_progress, name, pct, speed, eta)
    }
}
