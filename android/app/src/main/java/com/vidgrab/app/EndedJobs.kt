package com.vidgrab.app

import android.content.Context
import android.content.Intent

/** Downloads that ended and are still worth showing in the list: a failure and a cancellation stay as a row with
 *  their reason and a Retry, instead of vanishing the moment the service stops.
 *
 *  In memory only, on purpose. A job that dies with the process leaves no row behind, which is the honest version:
 *  nothing about a link, a cookie or a header is written to disk to be resurrected later. A retry starts the link
 *  again from scratch, so it re-resolves everything it needs.
 */
object EndedJobs {
    class Row(
        val id: Int,
        val name: String,
        val ok: Boolean,
        val reason: String?,
        val cancelled: Boolean,
        val url: String,
        val format: String,
        val audioOnly: Boolean,
        val audioFmt: String,
        val at: Long = System.currentTimeMillis(),
    )

    /** Newest first, capped: a long session cannot grow without bound. */
    private const val MAX = 40
    private val rows = ArrayList<Row>()

    @Synchronized
    fun add(r: Row) {
        rows.add(0, r)
        while (rows.size > MAX) rows.removeAt(rows.size - 1)
    }

    /** The rows to draw, newest first. A finished job is not one of them: its file is in the list already. */
    @Synchronized
    fun problems(): List<Row> = rows.filter { !it.ok }

    @Synchronized
    fun all(): List<Row> = ArrayList(rows)

    @Synchronized
    fun clear() = rows.clear()

    @Synchronized
    fun remove(id: Int) { rows.removeAll { it.id == id } }

    /** Starts the same link again, from scratch: the same quality, the same audio choice, a fresh read of everything. */
    fun retry(ctx: Context, r: Row) {
        remove(r.id)
        val i = Intent(ctx, DownloadService::class.java)
            .putExtra(DownloadService.EXTRA_URL, r.url)
            .putExtra(DownloadService.EXTRA_URLS, arrayOf(r.url))
            .putExtra(DownloadService.EXTRA_FORMAT, r.format)
            .putExtra(DownloadService.EXTRA_AUDIO_ONLY, r.audioOnly)
            .putExtra(DownloadService.EXTRA_AUDIO_FORMAT, r.audioFmt)
            .putExtra(DownloadService.EXTRA_LABEL, r.name)
        try { ctx.startService(i) } catch (_: Exception) {}
    }
}
