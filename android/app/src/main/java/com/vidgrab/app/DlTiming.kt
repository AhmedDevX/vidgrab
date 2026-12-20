package com.vidgrab.app

import android.content.Context

/** A small timeline of one download's start, kept so a slow start can be explained from facts instead of guesses.
 *  It lists yt-dlp's own lines with the milliseconds since the download was accepted, and is written to
 *  Download/SamaGrab/samagrab-timing.txt when the download ends. Nothing is uploaded: the file only leaves the phone when the user sends it. */
object DlTiming {
    private const val NAME = "samagrab-timing.txt"

    internal fun mark(job: DownloadService.Job, text: String) {
        synchronized(job.timeline) {
            if (job.timelineLines >= 90) return
            job.timelineLines++
            val ms = android.os.SystemClock.elapsedRealtime() - job.tCreated
            job.timeline.append('+').append(ms).append("ms  ").append(text).append('\n')
        }
    }

    fun save(ctx: Context, body: String) {
        try {
            CrashLog.saveNamed(ctx, NAME, body + "\n" + CrashLog.deviceInfo(ctx))
        } catch (_: Throwable) {}
    }
}
