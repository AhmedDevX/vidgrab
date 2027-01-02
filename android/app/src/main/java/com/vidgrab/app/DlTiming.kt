package com.vidgrab.app

import android.content.Context

/** A small timeline of one download's start, kept so a slow start can be explained from facts instead of guesses.
 *  It lists yt-dlp's own lines with the milliseconds since the download was accepted, and is written to
 *  Download/VidGrab/wagha-timing.txt when the download ends. Nothing is uploaded: the file only leaves the phone when the user sends it. */
object DlTiming {
    private const val NAME = "wagha-timing.txt"

    /** Lines kept from the start of the run: the setup, the probe, the mode the ladder picked. */
    private const val HEAD = 45
    /** Lines kept from the end of the run, rolling: the merge, the save, the end and the summary. */
    private const val TAIL = 45

    internal fun mark(job: DownloadService.Job, text: String) {
        synchronized(job.timeline) {
            val ms = android.os.SystemClock.elapsedRealtime() - job.tCreated
            val line = "+" + ms + "ms  " + text + '\n'
            job.timelineLines++
            // The head and the end are both needed: the head says how the run was set up, the end says where the time
            // went. 1.6.23 kept only the first 90 lines, so eighty-three slice lines filled it and the merge, the end
            // and the summary were never written at all. Past the head, lines go into a rolling tail instead.
            if (job.timelineLines <= HEAD) {
                job.timeline.append(line)
            } else {
                job.timelineTail.append(line)
                job.tailLines++
                while (job.tailLines > TAIL) {
                    val nl = job.timelineTail.indexOf("\n")
                    if (nl < 0) break
                    job.timelineTail.delete(0, nl + 1)
                    job.tailLines--
                    job.droppedLines++
                }
            }
        }
    }

    /** What is written out: the head, one line saying how many were dropped, then the rolling tail. */
    internal fun body(job: DownloadService.Job): String = synchronized(job.timeline) {
        val b = StringBuilder(job.timeline)
        if (job.droppedLines > 0) b.append("... ").append(job.droppedLines).append(" lines dropped ...\n")
        b.append(job.timelineTail)
        b.toString()
    }

    fun save(ctx: Context, body: String) {
        try {
            // This file is only rewritten when a download ends, so a file sent before that still belongs to the build
            // that ran the previous download. The first line therefore says which build wrote it and when, in the
            // phone's own words: a log that names an older build is then visibly old instead of looking like a lie
            // about the build the user is on.
            CrashLog.saveNamed(ctx, NAME,
                "written " + CrashLog.now() + " by WAGHA " + CrashLog.appVersion(ctx) + "\n" +
                    body + "\n" + CrashLog.deviceInfo(ctx))
        } catch (_: Throwable) {}
    }
}
