package com.vidgrab.app

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Downloads with the embedded yt-dlp engine (several at once, up to the limit set in Settings > Downloads),
 * then saves each result into the chosen folder (default Downloads/VidGrab).
 */
class DownloadService : Service() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_URLS = "urls"

        /** The title the picker already knows for this link, so the live card and the row are named from the first
         *  frame instead of showing a number until the engine reads the page. */
        const val EXTRA_LABEL = "label"
        /** elapsedRealtime when the user tapped download, so the timing file can report first byte from the tap. */
        const val EXTRA_TAP_MS = "tap_ms"
        const val EXTRA_FORMAT = "format"
        const val EXTRA_AUDIO_ONLY = "audioOnly"
        const val EXTRA_AUDIO_FORMAT = "audioFormat"
        const val EXTRA_DIRECT = "direct"
        const val EXTRA_USER_AGENT = "userAgent"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_REFERER = "referer"
        /** Optional file names for a direct download, one per link (same order as EXTRA_URLS). */
        const val EXTRA_NAMES = "names"
        /** Subtitles for a video already on the phone: the name of that video, used to name the .srt files. */
        const val EXTRA_SUBS_FOR = "subsFor"
        const val EXTRA_SUB_KIND = "subKind"
        const val EXTRA_SUB_LANG = "subLang"
        const val EXTRA_SUB_SAVE = "subSave"   // 0 embed in the video, 1 separate .srt file, 2 both
        /** The picker started the download before its own read finished: the subtitles are chosen here, from the
         *  read the download needs anyway, instead of holding the download back until the sheet knows. */
        const val EXTRA_SUBS_AUTO = "subsAuto"
        const val ACTION_CANCEL = "com.vidgrab.app.CANCEL_DOWNLOAD"
        /** Cancels one download (EXTRA_JOB_ID) and deletes its partial files. */
        const val ACTION_CANCEL_ONE = "com.vidgrab.app.CANCEL_ONE_DOWNLOAD"
        /** Pauses a running download, or resumes a paused one (EXTRA_JOB_ID). The partial files are kept. */
        const val ACTION_TOGGLE_PAUSE = "com.vidgrab.app.TOGGLE_PAUSE_DOWNLOAD"
        const val EXTRA_JOB_ID = "jobId"
        private const val NOTIF_ID = 1
        /** Raised by Cancel: every job started before it counts as cancelled. */
        private val cancelGen = AtomicInteger(0)
    }

    /** One queued or running download request, with all of its own state (so several can run together). */
    internal class Job(
        val id: Int, val gen: Int,
        val urls: List<String>, val url: String, val format: String, val audioOnly: Boolean, val audioFmt: String,
        val subs: SubSel?, val subSave: Int, val direct: Boolean,
        val userAgent: String?, val cookie: String?, val referer: String?,
        /** Set for a subtitles-only job: the video file the .srt files belong to. */
        val subsFor: String? = null,
        /** Choose the subtitle language inside the service (the picker started before its read finished). */
        val subsAuto: Boolean = false,
    ) {
        @Volatile var batchLabel = ""
        @Volatile var forcedName: String? = null
        @Volatile var nightlyTried = false
        @Volatile var subsNote = ""
        /** Set when a video was saved with no sound: shown with the finished download, never hidden. */
        @Volatile var soundNote = ""
        /** Set when the saved picture is smaller than the quality that was picked: said with the finished download. */
        @Volatile var qualityNote = ""

        /** Set when the download is running on the plain extractor path, which can be far slower than the fast one. */
        @Volatile var slowNote = ""
        /** When yt-dlp last printed a line: the per-attempt watchdog measures silence from here, not elapsed time. */
        @Volatile var lastLineAt = 0L
        /** Set when the watchdog killed an attempt for silence. A killed attempt is a failed client, never a cancel. */
        @Volatile var budgetKilled = false
        @Volatile var curPhase = 0
        @Volatile var percent = 0f
        /** Highest percentage shown in the current yt-dlp file pass: an estimated HLS total must not walk the bar back. */
        @Volatile var pctFloor = 0f
        @Volatile var detail = ""
        /** Set while the link is being read: the row's detail line then counts the seconds instead of freezing on one. */
        @Volatile var readingAt = 0L
        /** Smoothed live speed (bytes/s) and time left, from [SpeedMeter]: one figure for every screen that shows it. */
        @Volatile var bps = 0.0
        @Volatile var etaSec = -1L
        @Volatile var doneBytes = 0L
        /** The size of the finished file, which is what the timing summary reports: the byte counter is a running
         *  estimate and said 261690 for a 6 MB file. */
        @Volatile var outBytes = 0L
        /** Set when the fast path wrote the finished file straight into the destination: the name to report, and no
         *  copy is needed afterwards. */
        @Volatile var fastSavedName: String? = null
        /** Set when the fast path's own probe measured nothing, so the stream links it was given are refused or dead.
         *  The fallback then drops that saved read instead of handing the same refused links to yt-dlp. */
        @Volatile var fastReadRefused = false
        @Volatile var totalBytes = 0L
        @Volatile var perKbps = 0
        @Volatile var paused = false
        /** Timing aid: when the job was accepted and when the first real progress arrived (elapsedRealtime, ms). */
        val tCreated = android.os.SystemClock.elapsedRealtime()
        /** The tap that started this job, when the caller passed one: first byte is measured from there. */
        @Volatile var tapMs = 0L
        @Volatile var tFirst = 0L
        @Volatile var thumb: String? = null
        @Volatile var thumbTried = false
        @Volatile var cancelOne = false
        /** Set only when pausing really stopped a yt-dlp process, so the stop is not mistaken for a failure. */
        @Volatile var pauseKill = false
        @Volatile var tmpPath: File? = null
        val ytLog = StringBuilder()
        /** Which transfer actually ran: "range" (the fast range downloader) or "ytdlp". Written to the timing file. */
        @Volatile var path = ""
        /** Per-connection facts of the fast downloader, one line per stream, written to the timing file at the end. */
        @Volatile var vStatsNote = ""
        @Volatile var aStatsNote = ""
        /** Where the time went before the first bytes: yt-dlp's own lines with the milliseconds since the job was accepted. */
        val timeline = StringBuilder()
        /** Marks after the head, kept as a rolling window so the end of a run is never lost. */
        val timelineTail = StringBuilder()
        @Volatile var timelineLines = 0
        @Volatile var tailLines = 0
        @Volatile var droppedLines = 0
        val procId get() = "vidgrab-$id"
        /** Set when the user resumes a paused job while every download slot is taken: it starts when one frees. */
        @Volatile var wantResume = false

        fun cancelled() = cancelOne || gen != cancelGen.get()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val pending = java.util.ArrayDeque<Job>()
    private val activeJobs = ConcurrentHashMap<Int, Job>()
    private val nextId = AtomicInteger(1)
    private var fgStarted = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Partial downloads of failed or paused jobs are kept so the same link can continue; very old ones are removed.
        val limit = System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000
        File(cacheDir, "dl").listFiles()?.forEach { if (it.lastModified() < limit || !it.name.startsWith("k")) it.deleteRecursively() }
    }

    /** Stops the yt-dlp processes of one job. Returns true when the main download process was running. */
    private fun stopProcs(j: Job): Boolean {
        var hit = false
        try { hit = YoutubeDL.getInstance().destroyProcessById(j.procId) } catch (_: Throwable) {}
        try { YoutubeDL.getInstance().destroyProcessById(j.procId + "-subs") } catch (_: Throwable) {}
        // The repair's own run for the sound is a separate process: cancelling has to reach it too.
        try { YoutubeDL.getInstance().destroyProcessById(j.procId + "-audio") } catch (_: Throwable) {}
        return hit
    }

    /** Short stable folder name for a download: SHA-256 of what decides its content, first 24 hex characters. */
    private fun sha8(s: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(24)

    /** Blocks (on the download thread) while the job is paused. Throws when it is cancelled meanwhile. */
    private fun awaitResume(job: Job) {
        while (job.paused) {
            if (job.cancelled()) throw IllegalStateException("cancelled")
            Thread.sleep(300)
        }
    }

    private fun idle() = synchronized(lock) { activeJobs.isEmpty() && pending.isEmpty() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            if (idle()) { stopSelf(); return START_NOT_STICKY }
            cancelGen.incrementAndGet()
            synchronized(lock) { pending.clear() }
            // stopProcs, not the main process alone: the subtitle run and the repair's sound run are separate
            // processes and used to keep running after a cancel-all.
            activeJobs.values.forEach { try { stopProcs(it) } catch (_: Throwable) {} }
            return START_STICKY
        }
        if (intent?.action == ACTION_CANCEL_ONE || intent?.action == ACTION_TOGGLE_PAUSE) {
            val id = intent.getIntExtra(EXTRA_JOB_ID, -1)
            val j = activeJobs[id]
            if (j == null) {
                if (intent.action == ACTION_CANCEL_ONE) synchronized(lock) { pending.removeAll { it.id == id } }
                // A job that is still in the queue can be paused as well: it stays queued, and pump skips it until
                // it is resumed. Pausing it used to do nothing at all.
                if (intent.action == ACTION_TOGGLE_PAUSE) {
                    synchronized(lock) { pending.firstOrNull { it.id == id }?.let { it.paused = !it.paused } }
                    publish()
                    return START_STICKY
                }
                if (idle()) { stopSelf(); return START_NOT_STICKY }
                return START_STICKY
            }
            if (intent.action == ACTION_CANCEL_ONE) {
                j.cancelOne = true
                j.paused = false
                stopProcs(j)
            } else if (j.direct) {
                j.paused = !j.paused
            } else if (!j.paused) {
                j.paused = true
                j.detail = ""
                if (stopProcs(j)) j.pauseKill = true
            } else {
                // A paused job holds no download slot, so resuming it while every slot is taken would push the
                // number of running downloads past the limit the user set. It waits for a free slot instead.
                val running = synchronized(lock) { activeJobs.values.count { !it.paused } }
                if (running >= DlPrefs.maxNow(this)) j.wantResume = true else j.paused = false
            }
            publish()
            pump()
            return START_STICKY
        }
        val url = intent?.getStringExtra(EXTRA_URL)?.let { Drive.normalise(it) }
        val urls = intent?.getStringArrayExtra(EXTRA_URLS)?.toList()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(url)
        val format = intent?.getStringExtra(EXTRA_FORMAT) ?: "bv*+ba/b"
        val audioOnly = intent?.getBooleanExtra(EXTRA_AUDIO_ONLY, false) ?: false
        val audioFmt = intent?.getStringExtra(EXTRA_AUDIO_FORMAT) ?: "mp3"
        val subs: SubSel? = intent?.getStringExtra(EXTRA_SUB_LANG)?.let { lang ->
            val kind = try { SubKind.valueOf(intent.getStringExtra(EXTRA_SUB_KIND) ?: "") } catch (_: Exception) { null }
            if (kind != null && !audioOnly) SubSel(kind, lang) else null
        }
        if (url == null || intent == null) {
            if (idle()) stopSelf()
            return START_NOT_STICKY
        }
        if (DlPrefs.blockedByWifiOnly(this)) {
            // "Allow downloads on mobile data" is off and there is no Wi-Fi: nothing is started.
            ProgressBus.post(ProgressBus.State(false, 0f, getString(R.string.dl_wifi_only)))
            main.post { Toast.makeText(this, R.string.dl_wifi_only, Toast.LENGTH_LONG).show() }
            if (idle()) stopSelf()
            return START_NOT_STICKY
        }
        // A list (a playlist, a channel selection) becomes one job per link, so its links download together up to the
        // "at once" limit in Settings instead of waiting for each other. The label keeps the 3/12 count on screen.
        val gen = cancelGen.get()
        val subSave = intent.getIntExtra(EXTRA_SUB_SAVE, 2)
        val direct = intent.getBooleanExtra(EXTRA_DIRECT, false)
        val ua = intent.getStringExtra(EXTRA_USER_AGENT)
        val cookie = intent.getStringExtra(EXTRA_COOKIE)
        val referer = intent.getStringExtra(EXTRA_REFERER)
        val names = intent.getStringArrayExtra(EXTRA_NAMES)
        val subsFor = intent.getStringExtra(EXTRA_SUBS_FOR)?.takeIf { it.isNotBlank() }
        val subsAuto = intent.getBooleanExtra(EXTRA_SUBS_AUTO, false)
        val knownLabel = intent.getStringExtra(EXTRA_LABEL)?.trim().orEmpty()
        val tapMs = intent.getLongExtra(EXTRA_TAP_MS, 0L)
        val jobs = urls.mapIndexed { i, u ->
            Job(nextId.getAndIncrement(), gen, listOf(u), u, format, audioOnly, audioFmt, subs, subSave, direct, ua, cookie, referer, subsFor, subsAuto)
                .also { j ->
                    if (urls.size > 1) j.batchLabel = "[${i + 1}/${urls.size}] "
                    else if (knownLabel.isNotEmpty()) j.batchLabel = knownLabel
                    if (direct) j.forcedName = names?.getOrNull(i)
                    if (tapMs > 0) j.tapMs = tapMs
                }
        }
        synchronized(lock) { pending.addAll(jobs) }
        if (!fgStarted) {
            Notifs.ensureChannel(this)
            startForeground(NOTIF_ID, Notifs.progressBuilder(this).setContentTitle("WAGHA downloading").build())
            fgStarted = true
        }
        if (wakeLock?.isHeld != true) acquireWakeLock()
        publish()
        pump()
        return START_STICKY
    }

    /** Starts waiting jobs while fewer than the allowed number are running (Wi-Fi and mobile data have their own limit). */
    private fun pump() {
        while (true) {
            if (DlPrefs.blockedByWifiOnly(this)) {
                val dropped = synchronized(lock) { val n = pending.size; pending.clear(); n }
                if (dropped > 0) ProgressBus.post(ProgressBus.State(false, 0f, getString(R.string.dl_wifi_only)))
                return
            }
            val job: Job = synchronized(lock) {
                val max = DlPrefs.maxNow(this@DownloadService)
                // A resume that was waiting for a slot takes it first.
                if (activeJobs.values.count { !it.paused } < max) {
                    activeJobs.values.firstOrNull { it.paused && it.wantResume }
                        ?.let { it.wantResume = false; it.paused = false }
                }
                if (pending.isEmpty() || activeJobs.values.count { !it.paused } >= max) null
                else {
                    // Paused entries stay in the queue.
                    val next = pending.firstOrNull { !it.paused }
                    if (next == null) null else { pending.remove(next); next.also { activeJobs[it.id] = it } }
                }
            } ?: return
            val parallel = minOf(DlPrefs.maxNow(this), activeJobs.size + synchronized(lock) { pending.size })
            job.perKbps = DlPrefs.perDownloadKbps(DlPrefs.limitKbps(this), parallel)
            scope.launch {
                // The outcome is carried to jobFinished so the terminal event says finished, failed or cancelled
                // instead of leaving the screens to infer it from a row that stopped moving.
                var ok = false
                var why: String? = null
                try {
                    if (job.direct) doDirectDownload(job) else doDownload(job)
                    ok = true
                } catch (t: Throwable) {
                    if (!job.cancelled()) why = (t.message ?: t.toString()).take(200)
                } finally {
                    val failed = why
                    main.post { jobFinished(job, ok, failed) }
                }
            }
        }
    }

    private fun jobFinished(job: Job, ok: Boolean = true, reason: String? = null) {
        activeJobs.remove(job.id)
        SpeedMeter.clear(job.id)
        pushItems()
        val label = job.batchLabel.trim().ifEmpty { "#" + job.id }
        val cancelled = job.cancelled()
        ProgressBus.postEnded(ProgressBus.Ended(job.id, label, ok, reason, cancelled = cancelled,
            url = job.url, format = job.format, audioOnly = job.audioOnly, audioFmt = job.audioFmt))
        // A failure and a cancellation stay in the list as a row with a Retry; a finished job is a file already.
        if (!ok) EndedJobs.add(EndedJobs.Row(job.id, label, ok = false, reason = reason, cancelled = cancelled,
            url = job.url, format = job.format, audioOnly = job.audioOnly, audioFmt = job.audioFmt))
        if (idle()) {
            wakeLock?.let { if (it.isHeld) it.release() }
            fgStarted = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            pump()
            // Give the "finished" state a moment to be shown, then go back to the running state.
            main.postDelayed({ if (!idle()) publish() }, 1500)
        }
    }

    private fun aggPercent(): Float {
        val a = activeJobs.values.toList()
        return if (a.isEmpty()) 0f else a.map { it.percent }.average().toFloat()
    }

    private fun multiLine(): String =
        getString(R.string.dl_multi, activeJobs.size, synchronized(lock) { pending.size })

    /** The progress shown in the app: one download shows its own steps, several show a summary. */
    /** One Running-view row per active download (percent + the detail line that carries the speed). */
    private fun pushItems() {
        val a = activeJobs.values.toList().sortedBy { it.id }
        val q = synchronized(lock) { pending.toList() }.sortedBy { it.id }
        ProgressBus.postItems(a.map {
            val lbl = it.batchLabel.trim()
            if (!it.thumbTried && !it.direct) {
                it.thumbTried = true
                try {
                    InfoCache.fresh(this, it.url, Engine.fastModeEnabled(this))?.let { f ->
                        val t = org.json.JSONObject(f.readText()).optString("thumbnail")
                        if (t.startsWith("http")) it.thumb = t
                    }
                } catch (_: Exception) {}
            }
            ProgressBus.Item(it.id, if (lbl.isNotEmpty()) lbl else "#" + it.id, it.percent, it.detail, it.curPhase, it.paused,
                it.thumb, if (it.tFirst > 0) it.tFirst - it.tCreated else -1L, false, it.bps, it.etaSec)
        } + q.mapIndexed { i, it ->
            val lbl = it.batchLabel.trim()
            ProgressBus.Item(it.id, if (lbl.isNotEmpty()) lbl else "#" + it.id, 0f, "", 0, false, null, -1L, true,
                0.0, -1L, i + 1, q.size)
        })
    }

    private fun publish() {
        val a = activeJobs.values.toList()
        val waiting = synchronized(lock) { pending.size }
        if (a.size + waiting <= 1) {
            val j = a.firstOrNull()
            ProgressBus.post(ProgressBus.State(true, j?.percent ?: 0f, "", phase = j?.curPhase ?: 0))
        } else {
            ProgressBus.post(ProgressBus.State(true, aggPercent(), multiLine(), phase = -1))
        }
        pushItems()
    }

    /** A line that is alive: while the link is being read it says how long, and it stops the moment the transfer
     *  starts, so percent and speed take over without the row changing shape. */
    private fun startReadingTicker(job: Job) {
        if (job.readingAt != 0L) return
        job.readingAt = android.os.SystemClock.elapsedRealtime()
        Thread {
            while (job.readingAt != 0L) {
                val s = ((android.os.SystemClock.elapsedRealtime() - job.readingAt) / 1000).toInt()
                if (s >= 1) { job.detail = getString(R.string.dl_detail_reading_secs, s); publish() }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
            }
        }.apply { isDaemon = true; name = "read-tick-${job.id}"; start() }
    }

    private fun stopReadingTicker(job: Job) { job.readingAt = 0L }

    private fun notifyProgress(job: Job, pct: Int, indeterminate: Boolean) {
        val multi = activeJobs.size + synchronized(lock) { pending.size } > 1
        val shown = if (multi) aggPercent().toInt() else pct
        val title = if (multi) getString(R.string.notif_dl_title_many, activeJobs.size + synchronized(lock) { pending.size })
            else getString(R.string.notif_dl_title)
        val detail = if (multi) multiLine() else (job.detail + job.slowNote)
        val rv = android.widget.RemoteViews(packageName, R.layout.notif_download)
        rv.setTextViewText(R.id.notif_title, title)
        rv.setTextViewText(R.id.notif_pct, if (indeterminate) "" else "$shown%")
        rv.setProgressBar(R.id.notif_bar, 100, shown, indeterminate)
        rv.setTextViewText(R.id.notif_detail, detail)
        rv.setViewVisibility(R.id.notif_detail, if (detail.isBlank()) android.view.View.GONE else android.view.View.VISIBLE)
        val open = android.app.PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notifs.progressBuilder(this)
            .setContentTitle(title)
            .setContentText(if (detail.isBlank()) "$shown%" else "$shown%  \u00b7  $detail")
            .setStyle(androidx.core.app.NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(rv)
            .setProgress(100, shown, indeterminate)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
        try { startForeground(NOTIF_ID, n) } catch (_: Exception) {}
    }

    /** "12.3 MB / 27 MB  ·  1.2 MB/s  ·  00:12 left" from yt-dlp's progress line; empty when the line has no numbers. */
    private fun detailFrom(st: DlStats.Stats?): String? {
        if (st == null) return null
        val bytes = if (st.done != null && st.total != null) "${st.done} / ${st.total}" else null
        val s = listOfNotNull(
            bytes,
            st.speed ?: if (bytes != null) getString(R.string.dl_speed_unknown) else null,
            st.eta?.let { getString(R.string.notif_left, it) }).joinToString("  \u00b7  ")
        return s.ifBlank { null }
    }

    /** Plain direct file link: stream into the chosen folder (a PENDING Downloads entry stays invisible until
     *  complete; a half file is deleted on failure). */
    private fun doDirectDownload(job: Job) {
        try {
            val conn = DirectFetch.openFollowing(job.url, job.userAgent, job.cookie, job.referer)
            val ctype = (conn.contentType ?: "").substringBefore(';').trim().lowercase()
            if (conn.responseCode !in 200..299 || ctype.startsWith("text/html")) {
                conn.disconnect()
                throw IllegalStateException("Not a direct file link")
            }
            val total = conn.contentLengthLong
            val name = job.forcedName ?: DirectFetch.fileName(
                conn.headerFields["Content-Disposition"]?.firstOrNull(),
                conn.url.toString())
            val out = SaveTarget.open(this, name, guessMime(name))
            var received = 0L
            val t0 = System.nanoTime()
            val bps = job.perKbps * 1024L
            try {
                out.stream.use { o ->
                    conn.inputStream.use { ins ->
                        val buf = ByteArray(if (bps > 0) 32 * 1024 else 1024 * 1024)
                        while (true) {
                            if (job.cancelled()) throw IllegalStateException("cancelled")
                            if (job.paused) { awaitResume(job); continue }
                            val n = ins.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            received += n
                            if (bps > 0) {
                                // Speed limit: wait until the bytes written so far match the allowed rate.
                                val due = received * 1000L / bps
                                val spent = (System.nanoTime() - t0) / 1_000_000L
                                if (due > spent) Thread.sleep(due - spent)
                            }
                            val pct = if (total > 0) received * 100f / total else 0f
                            job.percent = pct
                            job.curPhase = 1
                            val secs = ((System.nanoTime() - t0) / 1e9).coerceAtLeast(0.5)
                            job.detail = (if (total > 0) DlStats.bytes(received) + " / " + DlStats.bytes(total) else DlStats.bytes(received)) +
                                "  \u00b7  " + DlStats.bytes((received / secs).toLong()) + "/s"
                            if (activeJobs.size + synchronized(lock) { pending.size } > 1) publish()
                            else ProgressBus.post(ProgressBus.State(
                                true, pct,
                                ProgressText.line(
                                    this@DownloadService, name, received, total, t0
                                ).take(90)))
                            notifyProgress(job, pct.toInt(), total <= 0)
                        }
                    }
                }
                if (total > 0 && received != total) {
                    throw IllegalStateException("download incomplete ($received != $total)")
                }
                out.commit()
            } catch (e: Exception) {
                out.abort()
                throw e
            } finally {
                conn.disconnect()
            }
            ProgressBus.post(ProgressBus.State(
                false, 100f, getString(R.string.dl_done_named, name), done = true))
            notifyDone(getString(R.string.dl_complete_title), name)
        } catch (e: Exception) {
            if (job.cancelled()) {
                ProgressBus.post(ProgressBus.State(false, 0f, "Download cancelled"))
            } else {
                ProgressBus.post(ProgressBus.State(
                    false, 0f, "", error = e.message ?: e.toString()))
                notifyDone(getString(R.string.dl_failed_title), getString(R.string.dl_failed_short))
            }
        }
    }

    /** Downloads each URL of the job in turn (one URL = a normal single download). */
    private fun doDownload(job: Job) {
        if (job.subsFor != null) { fetchSubs(job); return }
        val urls = job.urls
        try {
            Engine.ensureInit(this)
            if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
            job.nightlyTried = false
            // Started before the picker's read finished: the subtitle choice is made here, from the same read the
            // download needs anyway, so nothing waits on the sheet.
            val autoSubs = if (job.subsAuto && job.subs == null && !job.audioOnly) {
                job.detail = getString(R.string.dl_detail_reading)
                startReadingTicker(job)
                publish()
                resolveAutoSubs(job.url)
            } else null
            var ok = 0
            var failed = 0
            var lastName = ""
            var lastErr: Exception? = null
            for ((i, u) in urls.withIndex()) {
                if (urls.size > 1) job.batchLabel = "[${i + 1}/${urls.size}] "
                try {
                    lastName = downloadOne(job, u, if (urls.size == 1) (autoSubs ?: job.subs) else null)
                    ok++
                } catch (e: Exception) {
                    if (job.cancelled() || urls.size == 1) throw e
                    failed++
                    lastErr = e
                }
            }
            if (urls.size > 1) job.batchLabel = ""
            if (ok == 0) throw (lastErr ?: IllegalStateException("No output file produced"))
            val summary = if (urls.size == 1) getString(R.string.dl_done_named, lastName) + job.subsNote + job.soundNote + job.qualityNote
            else getString(R.string.dl_done_many, ok, urls.size) +
                (if (failed > 0) " " + getString(R.string.dl_n_failed, failed) else "")
            ProgressBus.post(ProgressBus.State(false, 100f, summary, done = true))
            if (urls.size == 1 && (job.subsNote.isNotBlank() || job.soundNote.isNotBlank() || job.qualityNote.isNotBlank())) {
                val note = (job.subsNote + job.soundNote + job.qualityNote).trim()
                // The note travels with the file, so the row still shows it after the toast is gone.
                FileNotes.put(this, lastName, note)
                Handler(Looper.getMainLooper()).post { Toast.makeText(applicationContext, note, Toast.LENGTH_LONG).show() }
            }
            notifyDone(getString(R.string.dl_complete_title), (if (urls.size == 1) lastName else summary) + job.soundNote + job.qualityNote)
        } catch (e: Exception) {
            if (job.cancelled()) {
                // Stopped by the user: remove the partial files and say so, no error.
                job.tmpPath?.deleteRecursively()
                ProgressBus.post(ProgressBus.State(false, 0f, "Download cancelled"))
            } else {
                val raw = e.message ?: e.toString()
                val msg = "[yt-dlp ${Engine.version(this)}] phase=${job.curPhase} " + raw
                val kept = job.tmpPath?.listFiles()?.isNotEmpty() == true
                val reason = getString(failReason(job.curPhase, raw)) +
                    if (kept) " " + getString(R.string.fail_kept) else ""
                ProgressBus.post(ProgressBus.State(false, 0f, "", error = msg, reason = reason))
                notifyDone(getString(R.string.dl_failed_title), reason)
            }
        }
    }


    /** The subtitle choice the picker would have made, made here instead: a saved read of this link is used as it is,
     *  otherwise the link is read once and saved for the download itself, so this never costs a second extraction. */
    private fun resolveAutoSubs(url: String): SubSel? {
        return try {
            fun lineOf(t: String) = t.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
            fun parseOf(line: String?): SubInfo? = try {
                line?.let { Subs.parse(org.json.JSONObject(it)) }
            } catch (_: Exception) { null }
            val fast = Engine.fastModeEnabled(this)
            // A cached entry can be a moment old or half written by the sheet's own read: anything that does not
            // parse is dropped and the link read again, never a silent "no subtitles".
            var line = try { InfoCache.fresh(this, url, fast)?.readText()?.let { lineOf(it) } } catch (_: Exception) { null }
            var info = parseOf(line)
            if (info == null) {
                if (line != null) InfoCache.drop(this, url)
                Engine.ensureInit(this)
                if (Engine.ready) {
                    fun read(f: Boolean, ipv4: Boolean = false): String {
                        val req = YoutubeDLRequest(url)
                        Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
                        Engine.cacheDirOption(this).let { req.addOption(it.first, it.second) }
                        if (f) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                        req.addOption("--no-playlist")
                        req.addOption("--dump-json")
                        if (ipv4) req.addOption("--force-ipv4")
                        return YoutubeDL.getInstance().execute(req, null, null).out
                    }
                    var usedFast = fast
                    // A name lookup that fails inside the engine is retried once with the IPv4 lookup only.
                    val raw = try { Engine.dnsRetry(this, url) { ipv4 -> read(fast, ipv4) } }
                        catch (e: Exception) {
                            if (fast) { usedFast = false; Engine.dnsRetry(this, url) { ipv4 -> read(false, ipv4) } } else throw e
                        }
                    line = lineOf(raw)
                    if (line != null) InfoCache.save(this, url, line, usedFast)
                    info = parseOf(line)
                }
            }
            info ?: return null
            val p = getSharedPreferences("vidgrab_settings", MODE_PRIVATE)
            Subs.autoChoice(info, p.getBoolean("sub_auto", true), p.getString("sub_lang", "ar") ?: "ar",
                p.getBoolean("sub_allow_auto", true), p.getBoolean("sub_save_always", true))
        } catch (_: Exception) {
            null
        }
    }

    /** One yt-dlp download into the temp folder, then copy to Downloads. Returns the saved name. */
    private fun downloadOne(job: Job, url: String, subs: SubSel? = null): String {
        if (job.urls.size == 1) {
            job.timeline.setLength(0); job.timelineTail.setLength(0)
            job.timelineLines = 0; job.tailLines = 0; job.droppedLines = 0
            DlTiming.mark(job, "start url=" + (try { java.net.URI(url).host } catch (_: Exception) { "?" }))
            DlTiming.mark(job, "space free=" + freeSpaceText())
        }
        var outcome = "ok"
        try {
            return downloadOneInner(job, url, subs)
        } catch (e: Exception) {
            outcome = if (job.cancelled()) "cancelled" else "failed: " + (e.message ?: e.toString()).take(160).replace('\n', ' ')
            throw e
        } finally {
            if (job.urls.size == 1) {
                DlTiming.mark(job, "end $outcome")
                // One line that answers "which path, how many connections, how fast" without reading the whole timeline.
                val totalMs = android.os.SystemClock.elapsedRealtime() - job.tCreated
                // First byte from the tap, which is what the user feels, not from the end of extraction.
                val firstMs = if (job.tFirst > 0) job.tFirst - (if (job.tapMs > 0) job.tapMs else job.tCreated) else -1L
                DlTiming.mark(job, "SUMMARY path=" + job.path.ifEmpty { "unknown" } + " totalMs=" + totalMs +
                    " firstByteMs=" + firstMs + " bytes=" + (if (job.outBytes > 0) job.outBytes else job.doneBytes) +
                    " v[" + job.vStatsNote + "] a[" + job.aStatsNote + "]")
                DlTiming.save(this, DlTiming.body(job))
            }
        }
    }

    private fun downloadOneInner(job: Job, url: String, subSel: SubSel? = null): String {
            // A TikTok link has no subtitle list at all, and a subtitle request would put the whole extractor back in
            // front of the download (the sheet offers an automatic subtitle choice before its own read ends): the
            // native read is the only path that knows that site's streams, so a TikTok job never carries subtitles.
            val subs: SubSel? = if (TikTok.isTikTok(url)) null else subSel
            val format = job.format; val audioOnly = job.audioOnly; val audioFmt = job.audioFmt
            job.subsNote = ""
            job.soundNote = ""
            job.qualityNote = ""
            job.slowNote = ""
            // The temp folder is named after the link and format (not the job number), so downloading the same link again
            // after a failure continues the partial files instead of starting from zero.
            // SHA-256 of everything that decides what this folder holds, the subtitle choice included: two links
            // can no longer share a folder, and the same link with a different subtitle language gets its own.
            val keySource = url + "|" + format + "|" + audioOnly + "|" + audioFmt + "|" + (subs?.let { it.kind.name + ":" + it.lang } ?: "")
            var key = "k" + sha8(keySource)
            if (activeJobs.values.any { it.id != job.id && it.tmpPath?.name == key }) key += "-" + job.id
            val tmpDir = File(cacheDir, "dl/$key").apply { mkdirs() }
            // Finished files from an earlier attempt are removed before this one starts, so a file left by a failed
            // run can never be picked up as this run's output. The partials yt-dlp resumes from are kept.
            tmpDir.listFiles()?.forEach { f ->
                val n = f.name
                val partial = n.endsWith(".part") || n.contains(".part-Frag") || n.endsWith(".ytdl") || n.endsWith(".temp")
                if (!partial && !Covers.isSidecar(f)) f.delete()
            }
            tmpDir.setLastModified(System.currentTimeMillis())
            job.tmpPath = tmpDir
            val request = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(this)?.let { request.addOption(it.first, it.second) }
            request.addOption("--no-playlist")
            request.addOption("-f", format)
            request.addOption("-o", "${tmpDir.absolutePath}/%(title).120s.%(ext)s")
            if (audioOnly) {
                request.addOption("-x")
                request.addOption("--audio-format", audioFmt)
            }
            job.curPhase = 0
            job.ytLog.setLength(0)
            var lastUiAt = 0L
            var lastUiPhase = -1
            // Set once an attempt has a usable format and has started moving bytes. A failure after that point is not
            // a format problem, and retrying it pays for the whole extraction again (46 s of QuickJS in his log).
            val gotFormat = java.util.concurrent.atomic.AtomicBoolean(false)
            val onProg: (Float, Long, String) -> Unit = { progress, _, line ->
                // Any line at all means the attempt is alive: the watchdog below kills on silence, so a slow but
                // working extraction is never touched and a JS challenge that prints nothing is cut short.
                job.lastLineAt = System.currentTimeMillis()
                // The bundled reader only recognises a percentage on a line that carries a real ETA ("ETA 00:12").
                // An HLS download prints "ETA Unknown" instead, so it reports -1 for the whole run and the bar would
                // sit at 0.0% while the bytes arrive. Fall back to our own parse of the same line.
                val stats = DlStats.parse(line)
                val ownPct = stats?.pct?.toFloat()
                val raw = when {
                    progress >= 0f -> progress
                    ownPct != null -> ownPct
                    else -> job.percent
                }
                // A new "Destination:" line means yt-dlp started the next file (the audio pass after the video one),
                // so the bar starts again from zero there; inside one pass it only moves forward, because an
                // estimated HLS total makes yt-dlp's own percentage jump backwards.
                if (line.contains("Destination:")) job.pctFloor = 0f
                val pct = if (raw > job.pctFloor) raw.also { job.pctFloor = raw } else job.pctFloor
                // Raw yt-dlp lines are never shown: they only pick a friendly phase and feed the subtitle result.
                if (job.ytLog.length < 6000 && line.isNotBlank()) job.ytLog.append(line.take(300)).append('\n')
                // Timeline: every line until the bytes start, plus a few after; the progress counter is not logged line by line.
                if (line.isNotBlank() && job.timelineLines < 70 && (job.tFirst == 0L || job.timelineLines < 70) && !(job.tFirst != 0L && line.contains("%"))) {
                    DlTiming.mark(job, line.take(150))
                }
                ProgressText.phaseOf(line, pct, job.curPhase)?.let { job.curPhase = it }
                val phaseBefore = lastUiPhase
                job.percent = pct
                // Only a percentage above zero means bytes are actually moving. "Destination:" and "Downloading 1
                // format" are printed before the first byte is asked for, and a 403 on that first request used to set
                // this flag and skip the whole retry chain below: one refused link ended the download instead of the
                // app dropping the read it came from and asking again with a fresh one.
                if (pct > 0f) {
                    gotFormat.set(true)
                    if (job.tFirst == 0L) { job.tFirst = android.os.SystemClock.elapsedRealtime(); DlTiming.mark(job, "FIRST BYTES (progress above 0%)") }
                }
                detailFrom(stats)?.let { job.detail = it }
                // The raw figure jumps between ticks; the meter turns it into one steady number, and the ETA is
                // computed from that number rather than from yt-dlp's own estimate so the two always agree.
                if (stats != null) {
                    if (stats.bps > 0.0) job.bps = SpeedMeter.feed(job.id, stats.bps)
                    if (stats.totalBytes > 0L) job.totalBytes = stats.totalBytes
                    if (stats.doneBytes > 0L) job.doneBytes = stats.doneBytes
                    job.etaSec = SpeedMeter.etaSeconds(job.doneBytes, job.totalBytes, job.bps)
                }
                // yt-dlp prints many progress lines per second. Rebuilding the notification for each one (and posting to the
                // screen) slows the reader that yt-dlp's output waits on, so the display is refreshed about 4 times a second.
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastUiAt >= 250 || pct >= 100f || job.curPhase != phaseBefore) {
                    lastUiAt = now; lastUiPhase = job.curPhase
                    publish()
                    notifyProgress(job, pct.toInt(), false)
                }
            }
            // Format fallback chain: chosen selector -> yt-dlp default (no -f)
            // -> "best*" (any single stream). Only for "format not available".
            // Reuse the info read when the link was checked (no second page read / JS challenge) while it is fresh.
            val fastPref = Engine.fastModeEnabled(this)
            // The picker may have saved its read under the other mode (it falls back from fast to normal when fast fails),
            // so both keys are checked before paying for a second read of the same link.
            // The direct player read (YtFast) already holds every stream with its exact byte size and a direct link,
            // so the media can start from it with nothing left to extract: no page read, no JS challenge, no format
            // search. It carries no subtitle list, so a run that has to fetch subtitles keeps the normal read.
            // The app's own player read is the primary source of formats: it costs one small request and skips the
            // whole extraction, including YouTube's JS challenge, which on his phone took 47 seconds of a 60 second
            // read. Only when it gives nothing does the extraction run, and then its own note says why.
            var playerFile: File? = if (subs == null) try {
                YtFast.cached(url)?.let { i ->
                    // A read that cannot reach the picked height is not handed to yt-dlp either: with only its
                    // H.264/AAC list, yt-dlp would fetch the same lower stream. A full read can still get the taller
                    // VP9 or AV1 one, which its own ffmpeg merges.
                    if (fastTooLow(i, format, audioOnly)) {
                        DlTiming.mark(job, "fast read not used: h264=" + (i.streams.filter { it.height > 0 }.maxOfOrNull { it.height } ?: 0) +
                            "p any=" + i.topHeight + "p asked=" + (SizeEstimate.maxHeightOf(format) ?: 0) + "p")
                        null
                    } else {
                        val d = File(cacheDir, "fast").apply { mkdirs() }
                        d.listFiles()?.sortedByDescending { it.lastModified() }?.drop(13)?.forEach { it.delete() }
                        File(d, i.id + "-" + i.at + ".json").apply { writeText(YtFast.infoJson(i)) }
                    }
                }
            } catch (_: Exception) { null } else null
            if (playerFile == null && subs == null) {
                val fresh = try { YtFast.info(url) } catch (_: Throwable) { null }
                if (fresh != null) {
                    val d = File(cacheDir, "fast").apply { mkdirs() }
                    playerFile = File(d, fresh.id + "-" + System.currentTimeMillis() + ".json")
                        .apply { try { writeText(YtFast.infoJson(fresh)) } catch (_: Throwable) { } }
                    DlTiming.mark(job, "fast read used: v=" + fresh.topHeight + "p client=" + fresh.client)
                } else {
                    // "not a YouTube link" is a skip, not a failure: this reader only knows YouTube, and a link from
                    // anywhere else goes straight to the extractor by design.
                    DlTiming.mark(job, if (YtFast.lastNote == "not a YouTube link")
                        "fast read: not a YouTube link, the fast path does not apply"
                    else "fast read failed: " + YtFast.lastNote.ifBlank { "no reason given" })
                }
            }
            var infoFile: File? = playerFile ?: InfoCache.fresh(this, url, fastPref) ?: InfoCache.fresh(this, url, !fastPref)
            var fast = infoFile == null && fastPref
            var useSubs = true
            // When YouTube refuses the stream (403) the same link is asked again with another player client; its links
            // only play/download with that client, so the client name is kept for the request that succeeds.
            // The challenge-free client first: its links need no JavaScript challenge, and that challenge is the most
            // expensive thing in a fallback (his 1.6.34 log: 248 s inside quickjs before the first media request). The
            // clients in FALLBACK_CLIENTS come after it, and the default set is the last resort.
            var client: String? = Engine.CHALLENGE_FREE_CLIENT
            var clientIdx = 0
            // Every client this job has already asked with, so none is asked twice: on his 1.6.44 log android_vr ran
            // twice in a row and the second run came back with the muxed 360p stream only, which is how a 720p ask
            // ended as a 360p file.
            val triedClients = mutableSetOf<String?>(Engine.CHALLENGE_FREE_CLIENT)
            /** Move to the next client that has not been tried. False when the whole list has been walked. */
            fun advanceClient(): Boolean {
                while (clientIdx < Engine.FALLBACK_CLIENTS.size) {
                    val c = Engine.FALLBACK_CLIENTS[clientIdx]
                    clientIdx++
                    if (!triedClients.contains(c)) { triedClients.add(c); client = c; return true }
                }
                if (!triedClients.contains(null)) { triedClients.add(null); client = null; return true }
                return false
            }
            var attempts = 0
            // A name the bundled Python could not look up is asked once more with the IPv4 lookup only, before the
            // normal fallbacks: the same question to the same resolver a third time only spends attempts.
            var dnsRetry = false
            // Set once when a failure that says nothing about the read was answered by retrying on the same read.
            var readRetried = false
            // Set when a host refused the range requests: the run is repeated once without --http-chunk-size.
            var noChunk = false
            job.detail = getString(R.string.dl_detail_reading)
            if (job.path.isEmpty()) job.path = "ytdlp"
            // Which engine, which clients and which silence budget this run uses: the first thing to look at in a
            // log, and the thing neither of his 1.6.64 logs said.
            DlTiming.mark(job, "engine app=" + CrashLog.appVersion(this) + " yt-dlp=" + Engine.version(this) + " ready=" + Engine.ready +
                " clients=" + Engine.FALLBACK_CLIENTS.joinToString(",") + " silenceMs=" + ATTEMPT_SILENCE_MS)
            publish()
            fun runWithFormatFallback() {
                // Facebook reels, fb.watch and share/r links are served by one progressive stream, and a YouTube-shaped
                // selector makes their extractor fail on every attempt: six attempts and 110 seconds before the default
                // finally ran and downloaded at once. On a host that is not YouTube the default goes first.
                val nonYouTube = !fastEligible(url)
                // An audio job gets one selector and no fallbacks: "no format" and "best*" both mean "best video plus
                // audio", which is how an audio-only download ended up fetching format 18 (360p video) and extracting
                // its sound. If no audio-only stream exists the job fails and says so, instead of downloading video.
                val selectors = when {
                    audioOnly -> listOf(format)
                    nonYouTube -> listOf(null, format, "best*")
                    else -> listOf(format, null, "best*")
                }
                var last: Exception? = null
                // One budget for the whole ladder, across selectors. A refusal that repeats on every client is
                // YouTube's answer, and paying for a seventh extraction to hear it again is what made a failure take
                // 199 seconds on his phone.
                val ladderStart = android.os.SystemClock.elapsedRealtime()
                var lastError = ""
                for (sel in selectors) {
                    var formatMissing = false
                    while (true) {
                        // YouTube only: another site's slow attempt says nothing about the next one, and its ladder
                        // is left as long as it was. On YouTube every client answers or refuses on its own.
                        if (fastEligible(url) && attempts > 0 &&
                            android.os.SystemClock.elapsedRealtime() - ladderStart > LADDER_BUDGET_MS) {
                            DlTiming.mark(job, "client ladder out of time after " + attempts + " attempts; last error: " + lastError)
                            throw IllegalStateException("every client refused (" +
                                triedClients.joinToString(",") + "): " + lastError)
                        }
                        val req = YoutubeDLRequest(url)
                        Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
                        req.addOption("--no-playlist")
                        // Startup/speed: keep yt-dlp's player/signature cache between runs, and fetch fragments in parallel.
                        Engine.cacheDirOption(this).let { req.addOption(it.first, it.second) }
                        req.addOption("--concurrent-fragments", DlPrefs.fragments(this).toString())
                        // A plain HTTP download is one connection, and one connection is easy to throttle. Asking for the
                        // file in ranges gets several at once; yt-dlp documents --http-chunk-size for exactly this.
                        // Only for YouTube's own links: they are plain https files. An HLS (m3u8) download from any other
                        // site gets its fragments read in ranges too, and a site that answers those inconsistently fails
                        // every fragment ("Conflicting range") and the run ends with an empty file.
                        // Ranges from any host that answers them, not only YouTube: one connection is exactly what a
                        // phone network throttles. A site that refuses ranges fails the run ("Conflicting range") and
                        // the retry below runs the same request without the option, so nothing is lost by trying.
                        if (!noChunk) DlPrefs.chunk(this).let { if (it != "0") req.addOption("--http-chunk-size", it) }
                        req.addOption(DlPrefs.BUFFER_ARG.first, DlPrefs.BUFFER_ARG.second)
                        req.addOption("--continue")   // keep and continue partial files (also yt-dlp's default)
                        // Bounded retries: yt-dlp's default of 10 per fragment turns one refused link into minutes of waiting.
                        req.addOption("--retries", "3")
                        req.addOption("--fragment-retries", "3")
                        req.addOption("--extractor-retries", "2")
                        req.addOption("--socket-timeout", "20")
                        // IPv4 from the first attempt for a host that already needed it once: asking again the same
                        // question that failed spent a hundred seconds of his run before the retry could help.
                        if (dnsRetry || Engine.needsIpv4(this, url)) req.addOption("--force-ipv4")
                        DlPrefs.rateArg(job.perKbps)?.let { req.addOption("--limit-rate", it) }
                        infoFile?.let { req.addOption("--load-info-json", it.absolutePath) }
                        if (client != null) req.addOption("--extractor-args", "youtube:player_client=$client")
                        else if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                        // With the saved read, the streams are chosen here and passed by id: the same ones whose size the
                        // quality sheet showed, and yt-dlp has no format ranking to do. The quality's own selector stays as fallback.
                        val exact = if (sel == format && infoFile != null && client == null) {
                            try { SizeEstimate.selectorFor(infoFile!!.readText().lineSequence().map { it.trim() }.first { it.startsWith("{") }, format, audioOnly, audioFmt) } catch (_: Exception) { null }
                        } else null
                        if (sel != null) req.addOption("-f", exact ?: sel)
                        // The cap has to bind where the format is chosen: a 720 ask came back as 398, a 1080p av01
                        // stream, because the selector string alone did not settle it. res:N makes yt-dlp prefer the
                        // closest resolution at or below the cap, and the selector's own filter still applies.
                        (SizeEstimate.maxHeightOf(format) ?: 0).let { cap ->
                            if (cap > 0) req.addOption("-S", "res:" + cap)
                        }
                        // Direct http streams ahead of any m3u8 variant: on his phone a 720 ask came back as 398,
                        // a 1080p HLS rendition, because the m3u8 family won the selection and its height did not bind.
                        req.addOption("-S", "proto,res")
                        stopReadingTicker(job)
                        DlTiming.mark(job, "run attempt=$attempts player_info=${playerFile != null} saved_info=${infoFile != null} fast=$fast client=${client ?: "-"} -f=${exact ?: sel ?: "(default)"}")
                        if (sel == null || sel == "best*") DlTiming.mark(job, "selector fallback: picked quality not available, using " + (sel ?: "yt-dlp default"))
                        req.addOption("-o", "${tmpDir.absolutePath}/%(title).120s.%(ext)s")
                        if (audioOnly) {
                            req.addOption("-x")
                            req.addOption("--audio-format", audioFmt)
                            // Cover art and lyrics are fetched in a second step AFTER the song is saved, so they never delay the start.
                            req.addOption("--embed-metadata")   // artist and album tags, used by the Artist and Album views
                        } else if (subs != null && useSubs) {
                            // Video subtitles: written as .srt (kept), and embedded when the user chose that.
                            for ((flag, value) in Subs.options(subs, job.subSave != 1)) {
                                if (value == null) req.addOption(flag) else req.addOption(flag, value)
                            }
                        }
                        try {
                            awaitResume(job)
                            // A hard budget on one attempt. The JS challenge runs inside yt-dlp with no interrupt hook,
                            // so the process is the only thing that can be stopped: on his 1.6.44 log the tv client sat
                            // in quickjs from +60.5 s to +228 s without printing a line, 167 seconds of a 353 second
                            // download. Silence is the trigger, so a slow extraction that keeps printing is never cut.
                            job.lastLineAt = System.currentTimeMillis()
                            job.budgetKilled = false
                            val attemptOver = java.util.concurrent.atomic.AtomicBoolean(false)
                            val watchdog = Thread {
                                while (!attemptOver.get() && !job.cancelled()) {
                                    try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                                    val silent = System.currentTimeMillis() - job.lastLineAt
                                    if (silent >= ATTEMPT_SILENCE_MS) {
                                        job.budgetKilled = true
                                        DlTiming.mark(job, "attempt silent for " + (silent / 1000) + "s: killing client=" +
                                            (client ?: "default"))
                                        try { YoutubeDL.getInstance().destroyProcessById(job.procId) } catch (_: Throwable) {}
                                        return@Thread
                                    }
                                }
                            }
                            watchdog.isDaemon = true
                            watchdog.start()
                            try {
                                YoutubeDL.getInstance().execute(req, job.procId, onProg)
                            } finally {
                                attemptOver.set(true)
                            }
                            // A stopped yt-dlp can return normally; never treat that as a finished download.
                            if (job.cancelled()) throw IllegalStateException("cancelled")
                            if (job.pauseKill) { job.pauseKill = false; continue }
                            if (job.budgetKilled) {
                                // Killed for silence: the client failed, the job did not. Fall through to the catch so
                                // the ladder moves to the next client instead of losing the download.
                                job.budgetKilled = false
                                throw IllegalStateException("attempt killed: no output for " + (ATTEMPT_SILENCE_MS / 1000) + "s")
                            }
                            job.paused = false
                            return
                        } catch (e: Exception) {
                            if (job.cancelled()) throw e
                            if (job.pauseKill) {
                                // Stopped by the Pause button: wait, then run the same request again; the partial files continue.
                                job.pauseKill = false
                                continue
                            }
                            attempts++
                            // The reason for each attempt, in the timeline. Without it a 200 second failure said
                            // nothing about why it failed, and two logs of the same wall could not be told apart.
                            lastError = (e.message ?: e.toString()).lineSequence().firstOrNull()?.take(180) ?: ""
                            DlTiming.mark(job, "attempt " + attempts + " failed: " + lastError)
                            val room = attempts <= 9
                            if (gotFormat.get()) {
                                // A usable format was already chosen and the bytes had started: another extraction cannot
                                // help, it only repeats the same work. Keep the read it used, so a later attempt in this
                                // job does not pay for it again, and stop here.
                                if (infoFile == null && playerFile != null) infoFile = playerFile
                                DlTiming.mark(job, "no retry: a usable format was already chosen, keeping the read")
                                throw e
                            }
                            // A refused or rate limited answer needs a moment before the next ask: retrying in the
                            // same instant spends every player client in a second and the download ends on 403/429.
                            val low = (e.message ?: e.toString()).lowercase()
                            val pauseMs0 = when {
                                low.contains("429") || low.contains("too many requests") -> 3000L * minOf(attempts, 2)
                                low.contains("403") || low.contains("forbidden") -> 1500L * minOf(attempts, 2)
                                else -> 0L
                            }
                            // Nothing is gained by the long pause on a host that ignores the selector anyway.
                            val pauseMs = if (nonYouTube) minOf(pauseMs0, 800L) else pauseMs0
                            if (pauseMs > 0 && room) {
                                DlTiming.mark(job, "run wait-before-retry ms=$pauseMs attempt=$attempts")
                                try { Thread.sleep(pauseMs) } catch (_: InterruptedException) {}
                            }
                            // The site's name could not be looked up inside the bundled Python. The run is asked again
                            // with the IPv4 lookup only, and the phone's own resolver is asked the same question so the
                            // timeline says which side failed: a VPN or a Private DNS setting fails both, the bundled
                            // runtime alone fails only the first.
                            // A host that answers ranges inconsistently fails every fragment; the same request
                            // without --http-chunk-size is one connection, which is what such a host wants.
                            if (!noChunk && room && (low.contains("conflicting range") || low.contains("no output file") ||
                                    low.contains("downloaded file is empty"))) {
                                noChunk = true
                                DlTiming.mark(job, "ranges refused by the host; retrying without --http-chunk-size")
                                continue
                            }
                            if (Engine.isDnsFailure(e.message) && !dnsRetry && room) {
                                dnsRetry = true
                                Engine.rememberNeedsIpv4(this, url)
                                DlTiming.mark(job, "name lookup failed; retrying with --force-ipv4; phone resolver=" + Engine.probeHost(url))
                                continue
                            }
                            // Whether this failure indicts the read itself. A read that was refused, that has expired,
                            // or that simply has no such format cannot help the next attempt; a timeout, a dropped
                            // connection or a busy host says nothing about it, and paying for a fresh extraction to
                            // answer those is what turned his 1.6.43 log into 192 seconds and zero bytes.
                            val readGuilty = low.contains("403") || low.contains("forbidden") ||
                                low.contains("410") || low.contains("expired") ||
                                low.contains("unavailable") || low.contains("requested format") ||
                                low.contains("format not available") || low.contains("signature") ||
                                low.contains("nsig") || low.contains("no video formats")
                            if (infoFile != null && room && !readGuilty && !readRetried) {
                                // One retry on the same read. A second failure of the same kind means the read is not
                                // the transient part, and the ladder below takes over.
                                readRetried = true
                                DlTiming.mark(job, "failure does not name the read; retrying on it instead of re-reading")
                                job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f; publish()
                                continue
                            }
                            // The saved info or the fast client may not work for this link (expired stream links,
                            // missing formats): fall back to the normal full read and retry the same selector.
                            if (infoFile != null && room) {
                                // A direct link that was refused or has expired is dropped so it is never handed out again.
                                if (playerFile != null) { YtFast.forget(url); playerFile = null }
                                infoFile = null; InfoCache.drop(this, url)
                                readRetried = false
                                // The read is gone, so this attempt's client name describes nothing any more: move on
                                // to the next client now rather than asking the same one a second time.
                                advanceClient()
                                job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f; publish()
                                continue
                            }
                            if (fast && room) {
                                fast = false
                                continue
                            }
                            // The other clients in turn, each at most once, then the default set once: each client's
                            // links only work with that client, so the list is walked instead of guessed at.
                            if (room && advanceClient()) {
                                fast = false
                                job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f
                                job.detail = getString(R.string.dl_detail_client, client ?: "default")
                                publish()
                                continue
                            }
                            if (subs != null && useSubs && room) {
                                // Maybe the subtitle step broke the run (for example embedding): get the video without it,
                                // the subtitles are fetched on their own afterwards.
                                useSubs = false
                                continue
                            }
                            last = e
                            formatMissing = e.message?.contains("Requested format is not available") == true
                            if (!formatMissing) throw e
                            tmpDir.deleteRecursively(); tmpDir.mkdirs()
                            break
                        }
                    }
                }
                throw last!!
            }
            // The fast path first: the streams the player read already knows are fetched over several range
            // connections at once and joined into one MP4, so a download is not held by one throttled connection.
            // It runs only when no subtitles were asked for (that read carries no subtitle list) and when it is on
            // in Settings; anything it cannot do falls back to yt-dlp below, with the reason in the timeline.
            var fastFile: File? = null
            // Video only: an audio download (MP3) keeps the yt-dlp path, which extracts the sound. The fast path
            // joins a video stream with an audio stream, so on an audio job it would save an MP4 instead.
            // A setting must not force a single-connection download when the stream URLs are already in hand: his phone
            // had the player read (player_info=true) and still spent 19 minutes on one yt-dlp connection at 229 KB/s,
            // because the fast-mode toggle was off. Known streams now win over the toggle; it only decides the case
            // where nothing is known yet.
            val knownStreams = playerFile != null || YtFast.cached(url) != null
            // An audio job whose sound is already an m4a stream needs no conversion, so the extractor adds nothing but
            // its own start-up: 6.95 s before the first byte on his phone, measured in three separate logs. The range
            // downloader fetches that stream itself instead. MP3 still needs the extractor, which does the converting.
            val audioFast = audioOnly && audioFmt == "m4a" && YtFast.cached(url) != null
            // A TikTok link is read by the app itself (one page request), so its streams are in hand before any
            // extractor starts: that is the whole point of the native read, and it does not depend on the fast-mode
            // setting, which only ever decided the case where nothing was known yet.
            val tikTok = TikTok.isTikTok(url)
            val fastWanted = when {
                tikTok -> !audioOnly
                audioOnly -> audioFast
                else -> knownStreams || DlPrefs.fastDl(this)
            }
            DlTiming.mark(job, "range downloader: " + when {
                tikTok -> if (audioOnly) "skipped, audio-only job" else "used, TikTok streams read by the app itself"
                !fastEligible(url) -> "skipped, not a single-video link"
                subs != null -> "skipped, this job also fetches subtitles"
                audioOnly && audioFast -> "used, the sound is an m4a stream the read already holds"
                audioOnly -> "skipped, audio-only job"
                knownStreams -> "used, streams already known (fast-mode setting ignored)"
                DlPrefs.fastDl(this) -> "used, fast mode on"
                else -> "skipped, fast mode off and no streams known"
            })
            if (subs == null && fastWanted && (fastEligible(url) || tikTok)) {
                // The links in a saved read are bound to the address that minted them and carry their own expiry, so a
                // read that is old enough, or whose links have expired, can only be refused. That is arithmetic on what
                // is already in hand, so it costs nothing before the first byte; the re-read it causes is the only way
                // to get links that work.
                YtFast.cached(url)?.let { known ->
                    YtFast.stale(known)?.let { why ->
                        DlTiming.mark(job, "fastdl saved read stale ($why): reading the link again")
                        YtFast.forget(url); InfoCache.drop(this, url)
                        if (playerFile != null) playerFile = null
                        infoFile = null
                    }
                }
                var reread = false
                try {
                    fastFile = tryFast(job, url, tmpDir)
                    // Refused on a read we did not just take? One fresh read is what rescued yt-dlp in the 1.6.34 log,
                    // so try it once before paying for the fallback. Once only per job: a refusal after a fresh read
                    // means the address really is refused, and then the extractor runs as it always did.
                    if (fastFile == null && job.fastReadRefused && !reread) {
                        reread = true
                        DlTiming.mark(job, "fastdl refused on the first read: reading the link once more")
                        YtFast.forget(url); InfoCache.drop(this, url)
                        if (playerFile != null) playerFile = null
                        infoFile = null
                        fastFile = tryFast(job, url, tmpDir)
                    }
                    if (job.fastReadRefused && fastFile == null) {
                        // The links this read produced were refused before a byte was asked for, so yt-dlp would be
                        // handed the same refused links and fail on them identically (his 1.6.22 log: probe measured
                        // nothing, then 403 on the media request 50 s later). Forget the read so the extractor makes
                        // its own links with its own client.
                        if (playerFile != null) playerFile = null
                        infoFile = null
                        YtFast.forget(url); InfoCache.drop(this, url)
                        DlTiming.mark(job, "fastdl read refused: dropping the saved read, the extractor makes its own")
                    }
                    // The fast path saved the file itself: nothing left to produce, repair or copy.
                    job.fastSavedName?.let { return it }
                } catch (t: Throwable) {
                    if (job.cancelled()) throw IllegalStateException("cancelled")
                    if (t !is FastDl.Fail) DlTiming.mark(job, "fastdl fell back: " + (t.message ?: t.toString()).take(120))
                    // The site just refused these requests. Give the next attempt (yt-dlp, with its own fresh link) a
                    // moment instead of asking again in the same instant, which is what turns a limit into a failure.
                    val m = t.message ?: ""
                    // A refused link is this client's answer, not a bad moment: remember it so the next download
                    // starts from a client whose links are not refused.
                    if (m.contains("403")) try { YtFast.markRefused(YtFast.cached(url)?.client) } catch (_: Throwable) {}
                    val waitMs = when {
                        m.contains("429") -> 4000L
                        m.contains("403") -> 1500L
                        else -> 0L
                    }
                    if (waitMs > 0) {
                        DlTiming.mark(job, "fastdl wait-before-ytdlp ms=$waitMs why=" + m.take(40))
                        try { Thread.sleep(waitMs) } catch (_: InterruptedException) {}
                    }
                }
            }
            if (fastFile == null) try {
                runWithFormatFallback()
            } catch (first: Exception) {
                if (job.cancelled()) throw first
                // One retry on the nightly yt-dlp channel (YouTube changes fast), at most once every few hours for
                // the whole app: a refused link must not download yt-dlp again for every song of a list.
                if (job.nightlyTried || !Engine.mayTryNightly(this)) throw first
                val raw0 = first.message ?: first.toString()
                // A dropped connection, a full phone or a refused stream (403) is not fixed by a new yt-dlp: do not
                // spend time and data on it.
                val why = failReason(job.curPhase, raw0)
                if (why == R.string.fail_r_network || why == R.string.fail_r_space || why == R.string.fail_r_merge ||
                    raw0.contains("403")) throw first
                job.nightlyTried = true
                Engine.markNightlyTried(this)
                job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f
                job.detail = getString(R.string.dl_detail_update)
                publish()
                // A new yt-dlp must not be swapped in under a download that is already running: if anything else is
                // active or queued, skip the update for this attempt and fail as before. The nightly mark is already
                // set, so it is not retried in a loop; the next download that needs it tries again.
                val othersBusy = synchronized(lock) { activeJobs.size > 1 || pending.isNotEmpty() }
                if (othersBusy) throw first
                try {
                    Engine.update(this, nightly = true)
                } catch (_: Exception) {
                    throw first
                }
                runWithFormatFallback()
            }

            var produced0 = fastFile ?: (tmpDir.listFiles()?.filter {
                !Covers.isSidecar(it) && it.length() > 0 &&
                    !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".temp") && !it.name.contains(".part-Frag")
            }?.maxByOrNull { it.lastModified() }
                ?: throw IllegalStateException("No output file produced"))
            // A link that keeps the sound of a video in its own stream can end with a silent file, and that file comes
            // as a fragmented MP4 with no index, so seeking snaps back to 0:00. Check what was made and repair it; a
            // file that already has sound and an index comes back untouched.
            // The fast path's file is a fresh mux of one video track and one audio track, so the repair normally has
            // nothing to find. Rather than betting on that, check it: two tracks and a duration the extractor can read
            // (an index). Only a file that passes skips the repair; anything else goes through it as before.
            val fastComplete = fastFile != null && !audioOnly && looksComplete(fastFile)
            if (!audioOnly && !fastComplete) {
                try {
                    produced0 = AudioFix.repair(
                        this, url, produced0, tmpDir, infoFile ?: playerFile, job.procId + "-audio"
                    ) { job.cancelled() }
                    DlTiming.mark(job, "produced audio=" + AudioFix.audioTracks(produced0) +
                        " video=" + AudioFix.videoTracks(produced0) +
                        " fragmented=" + AudioFix.fragmented(produced0) + " bytes=" + produced0.length())
                    if (AudioFix.audioTracks(produced0) == 0) job.soundNote = " " + getString(R.string.dl_silent_note)
                } catch (t: Throwable) {
                    // The repair is best effort, but a throw here used to leave the unrepaired file saved with the job
                    // reporting success and nothing in the log to say why. Now the log names the failure and the
                    // download carries a note, so a bad output can be traced back to this line.
                    DlTiming.mark(job, "repair failed: " + (t.message ?: t.toString()).take(160))
                    job.soundNote = " " + getString(R.string.dl_repair_note)
                }
            }
            // A video request that produced sound but no picture is not a finished download. Only the audio count used
            // to be checked here, so such a file passed as a success and was saved and played that way.
            //
            // Narrow on purpose: it fires only when the container was read AND it holds sound AND it holds no picture
            // track. -1 means the file could not be read at all (an avi or flv, or a damaged file), and 0/0 means the
            // container opened empty; neither is this defect, and both stay exactly as they were.
            if (!audioOnly) {
                val vTracks = AudioFix.videoTracks(produced0)
                val aTracks = AudioFix.audioTracks(produced0)
                if (vTracks == 0 && aTracks > 0) {
                    DlTiming.mark(job, "the produced file has sound and no picture track (v=0 a=" + aTracks + "); refusing it")
                    throw IllegalStateException("no video track in the produced file")
                }
            }
            // A cancel that arrived while yt-dlp or the repair was running must not end with a file in Downloads.
            if (job.cancelled()) throw IllegalStateException("cancelled")
            if (!audioOnly) job.qualityNote = qualityNoteFor(job, produced0, bestKnownHeight(url))
            val siteTitle = produced0.nameWithoutExtension
            val produced = shortenName(produced0, tmpDir, !audioOnly, url)
            job.outBytes = produced.length()
            // The cover goes into the file itself before it is copied, so the song in Downloads already has it. The
            // thumbnail run further down happens after the copy and can only leave a picture next to the file.
            if (audioOnly) embedCover(job, url, produced)
            val savedName = copyToDownloads(produced)
            // The site's own title is kept with the file, because the saved name is now only a couple of words.
            try { OrganizeStore.remember(this, savedName, url, InfoCache.fresh(this, url, fastPref), siteTitle) } catch (_: Exception) {}
            // The height this file was saved at, so a second tap on the same link can say what is already there
            // (OrganizeStore already keys the file on the video id, which is what survives a rename or a move).
            try { Dupes.remember(this, savedName, SizeEstimate.maxHeightOf(format) ?: 0) } catch (_: Throwable) {}
            if (!audioOnly && subs != null) {
                var srts = tmpDir.listFiles()?.filter { it.extension.equals("srt", true) } ?: emptyList()
                var secondPass = false
                if (srts.isEmpty() && !job.cancelled()) {
                    // The video came without subtitles. Try once more for the subtitles alone, with a fresh read of the link
                    // (the saved read may have old subtitle links), and keep what yt-dlp says about why it failed.
                    job.curPhase = 3; job.percent = 0f; job.pctFloor = 0f; publish()
                    // Step 1: read the subtitle straight from the saved link info (one small request, short timeouts).
                    // Step 2: only when that was not a rate limit, a second yt-dlp run for the subtitles alone.
                    var directCode = 0
                    InfoCache.fresh(this, url, fastPref)?.let { cached ->
                        val (f, code) = directSubtitle(cached, subs, produced.nameWithoutExtension, tmpDir)
                        directCode = code
                        if (f != null) srts = listOf(f)
                        else if (job.ytLog.length < 6000) job.ytLog.append("direct subtitle fetch failed: $code\n")
                    }
                    if (srts.isEmpty() && directCode != 429) try {
                        val req = YoutubeDLRequest(url)
                        req.addOption("--socket-timeout", "20")
                        req.addOption("--retries", "3")
                        req.addOption("--extractor-retries", "1")
                        Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
                        Engine.cacheDirOption(this).let { req.addOption(it.first, it.second) }
                        req.addOption("--no-playlist")
                        req.addOption("--skip-download")
                        for ((flag, value) in Subs.options(subs, false)) {
                            if (value == null) req.addOption(flag) else req.addOption(flag, value)
                        }
                        req.addOption("--sleep-subtitles", "2")
                        req.addOption("-o", "${tmpDir.absolutePath}/%(title).120s.%(ext)s")
                        YoutubeDL.getInstance().execute(req, "${job.procId}-subs") { _, _, line ->
                            if (job.ytLog.length < 6000 && line.isNotBlank()) job.ytLog.append(line.take(300)).append('\n')
                        }
                    } catch (e: Exception) {
                        if (job.ytLog.length < 6000) job.ytLog.append(e.message?.take(300) ?: "").append('\n')
                    }
                    awaitResume(job)
                    if (srts.isEmpty()) srts = tmpDir.listFiles()?.filter { it.extension.equals("srt", true) } ?: emptyList()
                    secondPass = srts.isNotEmpty()
                }
                val langName = Subs.languageName(subs.lang)
                if (srts.isEmpty()) {
                    job.subsNote = " " + getString(subsFailReason(job.ytLog.toString()), langName)
                } else {
                    // Always keep the .srt when it was fetched alone, when the user wants a file, or when the container
                    // (webm) cannot hold the embedded track.
                    val keepSeparate = secondPass || job.subSave != 0 || produced.extension.equals("webm", true)
                    if (keepSeparate) srts.forEach { try { copyToDownloads(it) } catch (_: Exception) {} }
                    job.subsNote = " " + getString(R.string.subs_saved, langName)
                }
            }
            if (audioOnly && !job.cancelled()) {
                // Cover picture and lyrics are best effort and happen after the song is in Downloads, on their own
                // thread, so the next song starts at once instead of waiting for them. They own the temp folder.
                job.tmpPath = null
                scope.launch {
                    try { coverAndLyrics(job, url, produced0, produced, savedName, tmpDir, fastPref) } catch (_: Exception) {}
                    finally { tmpDir.deleteRecursively() }
                }
            } else {
                tmpDir.deleteRecursively()
                job.tmpPath = null
            }
            return savedName
    }

    /** Which streams a quality choice means in the fast read: the itags when the selector names them, else the
     *  best video up to the selector's height limit, with the best audio. Null when nothing fits. */
    /** How long one yt-dlp attempt may print nothing before it is killed. The JS challenge is the thing that sits
     *  silent: 167 s on his 1.6.44 log, and 45 s on 1.6.64 before the watchdog cut it, while a working extraction
     *  prints every second or two. Fifteen seconds is still many times a working extraction's silence, and it keeps
     *  one dead client from spending a minute of the run. */
    private val ATTEMPT_SILENCE_MS = 15_000L

    /** The whole client ladder may not run longer than this. Every client answers or refuses on its own, and when all
     *  of them refuse, another attempt cannot change the answer: his 1.6.64 log spent 199 s finding that out. Past
     *  this the run ends with the last real error and the failure message says every client was refused. */
    private val LADDER_BUDGET_MS = 45_000L

    /** The fast downloader reads its streams from YouTube's player answer, so it only ever runs on a YouTube link.
     *  A link from anywhere else (Pinterest, Instagram, X, Facebook) goes to yt-dlp from the first byte: those sites
     *  refuse a direct range request with 403, and yt-dlp is the only thing that knows how to ask them. */
    private fun fastEligible(u: String): Boolean {
        val h = try { android.net.Uri.parse(u).host?.lowercase() ?: "" } catch (_: Throwable) { "" }
        if (h.isEmpty()) return false
        val youtube = h == "youtu.be" || h == "youtube.com" || h.endsWith(".youtube.com") ||
            h == "youtube-nocookie.com" || h.endsWith(".youtube-nocookie.com")
        return youtube && YtFast.videoId(u) != null
    }

    /** True when the fast read's best picture is below the best one the source has for this quality. The fast read
     *  keeps H.264 and AAC only, so on a video whose 720p, 1080p or 2160p is VP9 or AV1 it can only reach the lower
     *  H.264 height. That must not decide the download, because the yt-dlp path reads the whole list and its ffmpeg
     *  merges those streams, so the quality that was picked is still reachable.
     *  "Best quality" carries no height in its selector, so its target is the tallest the source has; an audio job has
     *  no picture to compare and is left to the caller's own flag rather than to a missing height. */
    private fun fastTooLow(info: YtFast.Info, format: String, audioOnly: Boolean): Boolean {
        if (audioOnly) return false
        // Auto (no height asked) has nothing to fall short of. The player read's list is H.264/AAC only, so its best is
        // below the VP9/AV1 top the extractor could reach, and comparing the two refused the fast path on the default
        // quality: 76 seconds of extraction before a byte moved, on a setting most people never touch.
        val cap = SizeEstimate.maxHeightOf(format) ?: return false
        val target = minOf(cap, info.topHeight)
        val best = info.streams.filter { it.height > 0 }.maxOfOrNull { it.height } ?: 0
        return best in 1 until target
    }

    private fun pickStreams(info: YtFast.Info, format: String, job: Job? = null): Pair<YtFast.Stream, YtFast.Stream>? {
        val video = info.streams.filter { it.height > 0 && it.size > 0 }
        val audioAll = info.streams.filter { it.height <= 0 && it.size > 0 }
        // A video can carry more than one audio track: YouTube adds automatic dubs of the original. The download
        // takes the video's own audio, so a track that is not a dub comes first, then the phone's language, then the
        // track the site marks default, and the highest bitrate only as the last resort.
        val audio = audioAll.filter { !it.isAutoDub }.ifEmpty { audioAll }
        val ids = Regex("(?:^|[^0-9])(\\d{2,3})\\+").findAll(format).map { it.groupValues[1].toInt() }.toSet()
        val cap = Regex("height\\s*<=?\\s*(\\d{3,4})").find(format)?.groupValues?.get(1)?.toIntOrNull()
        // Tallest first, then the highest bitrate, then the higher frame rate. YouTube offers more than one stream at
        // the same height (a 1080 at a low bitrate and a 1080 at a high one), and maxByOrNull on height alone kept
        // whichever came first in the player's list, which is not necessarily the better picture. The bytes are copied,
        // never re-encoded, so the bitrate that is picked is the quality that arrives.
        val best = compareBy<YtFast.Stream>({ it.height }, { it.bitrateKbps }, { it.fps })
        // What the read actually offers, so a list that is missing the asked height can be seen instead of guessed at.
        job?.let { j -> DlTiming.mark(j, "fastdl read video=" + video.joinToString(",") { it.itag.toString() + "@" + it.height + "p/" + (it.size / 1048576) + "MB" }.take(240) +
            " cap=" + (cap?.toString() ?: "-") + " top=" + info.topHeight) }
        val v = video.filter { it.itag in ids }.maxWithOrNull(best)
            ?: video.filter { cap == null || it.height <= cap }.maxWithOrNull(best)
        // Never quietly deliver a lower picture than the one that was asked for, but compare with the CAP and not with the
        // tallest stream in the video. A 480 cap on a video that has 1080, 720, 360 and 144 has no 480 at all, so 360 is
        // the right answer and this path must take it. The old rule compared with the video's 1080 and handed the job to
        // the extractor, which then fetched the very same 360 over one slow connection: his 1.6.49 log shows 20 minutes,
        // 56 MB and a cancel. The extractor is only worth it when a stream inside the cap exists that this read did not
        // pick, which is the incomplete-list case it was written for.
        val bestUnderCap = video.filter { cap == null || it.height <= cap }.maxWithOrNull(best)
        if (v != null && ids.isEmpty() && bestUnderCap != null && fastPathMissesTheCap(v.height, bestUnderCap.height)) {
            job?.let { j -> DlTiming.mark(j, "fastdl picked " + v.height + "p but " + bestUnderCap.height + "p fits the cap: leaving the choice to the extractor") }
            return null
        }
        if (v != null && cap != null && v.height < cap) job?.let { j ->
            DlTiming.mark(j, "fastdl " + v.height + "p is the best the source has inside a " + cap + "p cap")
        }
        val want = java.util.Locale.getDefault().language
        val a = audio.filter { it.trackName.contains("original", true) }.maxByOrNull { it.bitrateKbps }
            ?: audio.filter { it.lang.equals(want, true) }.maxByOrNull { it.bitrateKbps }
            ?: audio.filter { it.isDefault }.maxByOrNull { it.bitrateKbps }
            ?: audio.maxByOrNull { it.bitrateKbps }
        return if (v != null && a != null) v to a else null
    }

    /** Two tracks (one video, one audio) and a readable duration, i.e. an indexed MP4 that does not need repairing. */
    private fun looksComplete(f: File): Boolean = try {
        val ex = android.media.MediaExtractor()
        try {
            ex.setDataSource(f.absolutePath)
            var video = 0
            var audio = 0
            for (i in 0 until ex.trackCount) {
                val m = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) ?: ""
                if (m.startsWith("video/")) video++
                if (m.startsWith("audio/")) audio++
            }
            // Duration from the first track's format: an MP4 with no index reports none.
            var dur = 0L
            for (i in 0 until ex.trackCount) {
                val f2 = ex.getTrackFormat(i)
                if (f2.containsKey(android.media.MediaFormat.KEY_DURATION)) dur = maxOf(dur, f2.getLong(android.media.MediaFormat.KEY_DURATION))
            }
            video >= 1 && audio >= 1 && dur > 0
        } finally { try { ex.release() } catch (_: Throwable) {} }
    } catch (_: Throwable) { false }

    private fun speedText(bps: Double): String = when {
        bps <= 0 -> getString(R.string.dl_speed_unknown)
        bps >= 1_000_000 -> getString(R.string.speed_mbps, bps / 1_000_000.0)
        else -> getString(R.string.speed_kbps, bps / 1_000.0)
    }

    /** The multi-connection path: the video and the audio streams the player read already knows are fetched over
     *  several range connections at once and joined into one MP4. Returns the finished file, or null when anything
     *  does not fit (an expired link, a refused range, a join the phone cannot do): the caller then runs yt-dlp and
     *  the reason is written to wagha-timing.txt. */
    /** The same multi-connection download, on the URLs the extractor itself chose: used when the player read is
     *  missing or tops out below the picked height. The extractor's user agent goes on every range request, the sizes
     *  it reports are the totals the progress bar and the smoothed speed use, and any refusal falls back to yt-dlp
     *  with a line in the timing file that says so. */
    private fun extractorFast(job: Job, url: String, tmpDir: File): File? {
        // The extractor read has no deadline of its own: yt-dlp bounds one socket wait and one retry, and nothing
        // bounds the sum. On his phone that chain took 26 minutes 24 seconds before a single byte moved. It runs on its
        // own thread now and is abandoned after 45 seconds, and the job goes on to the plain download, which is what it
        // would have done anyway. The abandoned process is left to finish on its own; the thread is a daemon.
        DlTiming.mark(job, "extractor read start -f=" + job.format)
        val readAt = System.currentTimeMillis()
        val holder = java.util.concurrent.atomic.AtomicReference<DirectParts.Chosen?>(null)
        val reader = Thread { holder.set(try { DirectParts.read(this, url, job.format, job.audioOnly) } catch (_: Throwable) { null }) }
        reader.isDaemon = true
        reader.start()
        try { reader.join(45_000) } catch (_: InterruptedException) { }
        if (reader.isAlive) {
            DlTiming.mark(job, "extractor read gave up after " + (System.currentTimeMillis() - readAt) + "ms: going to the plain download")
            reader.interrupt()
            return null
        }
        val chosen = holder.get()
        DlTiming.mark(job, "extractor read done ms=" + (System.currentTimeMillis() - readAt))
        if (chosen == null) {
            DlTiming.mark(job, "extractor fast: no direct url")
            return null
        }
        DlTiming.mark(job, "extractor fast start " + chosen.note)
        val total = chosen.video.size + chosen.audio.size
        // A ceiling, not the whole budget: sixteen connections from one phone address is what a host answers with
        // 429/403, and a refused range stops every other slice with it. Eight still saturates a 32 Mbps line (measured
        // at 4 MB/s aggregate) and leaves the limited fallback room to work when a host starts refusing.
        val conns = DlPrefs.fastConns(this)
        val maxConns = DlPrefs.fastMaxConns(this)
        val chunk = FastDl.chunkBytes(DlPrefs.fastChunk(this))
        val dir = File(tmpDir, "fast").apply { mkdirs() }
        val done = java.util.concurrent.atomic.AtomicLong(0)
        val lastUi = java.util.concurrent.atomic.AtomicLong(0)
        val lastAt = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val lastBytes = java.util.concurrent.atomic.AtomicLong(0)
        job.path = "range"
        job.curPhase = 1; job.percent = 0f; job.pctFloor = 0f
        job.totalBytes = total
        job.detail = getString(R.string.fast_dl_start)
        publish()
        val onBytes: (Long) -> Unit = { n ->
            val d = done.addAndGet(n)
            if (job.tFirst == 0L) job.tFirst = android.os.SystemClock.elapsedRealtime()
            val now = System.currentTimeMillis()
            val prev = lastUi.get()
            if (now - prev >= 250 && lastUi.compareAndSet(prev, now)) {
                val dt = (now - lastAt.getAndSet(now)).coerceAtLeast(50)
                val bps = (d - lastBytes.getAndSet(d)) * 1000.0 / dt
                job.percent = (d * 100.0 / total).toFloat().coerceIn(0f, 99.9f)
                job.doneBytes = d
                job.detail = getString(R.string.fast_dl_detail, DlStats.bytes(d), DlStats.bytes(total), speedText(bps))
                publish(); notifyProgress(job, job.percent.toInt(), false)
            }
        }
        val stats = FastDl.Stats()
        val retry = { msg: String, wait: Long, attempt: Int -> DlTiming.mark(job, "extractor fast retry after=$msg wait=${wait}ms attempt=$attempt") }
        val gate = { while (job.paused) { if (job.cancelled()) throw FastDl.Fail("cancelled"); Thread.sleep(200) } }
        val cancelled = { job.cancelled() }
        val budget = if (job.perKbps > 0) FastDl.Budget(job.perKbps * 1024L) else null
        val started = System.currentTimeMillis()
        val vf = File(dir, "v." + chosen.video.ext.ifBlank { "mp4" })
        val af = File(dir, "a." + chosen.audio.ext.ifBlank { "m4a" })
        val fail = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val t1 = Thread { try {
            FastDl.fetch(chosen.video, vf, conns, chunk, onBytes, gate = gate, cancelled = cancelled, budget = budget, stats = stats, onRetry = retry, maxWorkers = if (budget != null) conns else maxConns)
        } catch (t: Throwable) { fail.compareAndSet(null, t) } }
        val t2 = Thread { try {
            FastDl.fetch(chosen.audio, af, (conns / 2).coerceIn(2, conns), chunk, onBytes, gate = gate, cancelled = cancelled, budget = budget, startDelayMs = 200, stats = stats, onRetry = retry,
                maxWorkers = if (budget != null) conns else (maxConns / 2).coerceIn(2, maxConns))
        } catch (t: Throwable) { fail.compareAndSet(null, t) } }
        t1.start(); t2.start()
        try { t1.join(); t2.join() } catch (_: InterruptedException) {}
        job.vStatsNote = stats.summary(started)
        DlTiming.mark(job, "extractor fast " + job.vStatsNote)
        val bad = fail.get()
        if (bad != null) {
            dir.deleteRecursively()
            job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f; job.detail = ""
            if (job.cancelled()) throw FastDl.Fail("cancelled")
            DlTiming.mark(job, "extractor fast fell back: " + (bad.message ?: bad.toString()).take(140))
            return null
        }
        job.curPhase = 2; job.percent = 100f
        job.detail = getString(R.string.fast_dl_join); publish()
        val title = chosen.title.ifBlank { "video" }.replace(Regex("[\\\\/:*?\"<>|\n\r\t]"), " ").trim().take(64).ifBlank { "video" }
        val out = File(tmpDir, title + ".mp4")
        val ok = FastDl.mux(vf, af, out)
        dir.deleteRecursively()
        if (!ok || out.length() <= 0) {
            out.delete()
            job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f; job.detail = ""
            DlTiming.mark(job, "extractor fast fell back: join failed")
            return null
        }
        DlTiming.mark(job, "extractor fast done " + out.length() + "B in " + (System.currentTimeMillis() - started) + "ms")
        job.detail = ""
        return out
    }

    /** The one sound track an audio job takes: the video's own audio before an automatic dub, then the phone's
     *  language, then the track the site marks default, and the highest bitrate last. The same order pickStreams uses
     *  for the sound half of a video download. */
    private fun pickAudio(info: YtFast.Info, job: Job?): YtFast.Stream? {
        val all = info.streams.filter { it.height <= 0 && it.size > 0 }
        val audio = all.filter { !it.isAutoDub }.ifEmpty { all }
        val want = java.util.Locale.getDefault().language
        val pick = audio.filter { it.trackName.contains("original", true) }.maxByOrNull { it.bitrateKbps }
            ?: audio.filter { it.lang.equals(want, true) }.maxByOrNull { it.bitrateKbps }
            ?: audio.filter { it.isDefault }.maxByOrNull { it.bitrateKbps }
            ?: audio.maxByOrNull { it.bitrateKbps }
        job?.let { j -> DlTiming.mark(j, "fastdl read audio=" + all.joinToString(",") { it.itag.toString() + "/" + it.bitrateKbps + "k/" + (it.lang.ifEmpty { "-" }) }.take(200) +
            " picked=" + (pick?.itag?.toString() ?: "-")) }
        return pick
    }

    /** An m4a download with no extractor in front of it. The read already holds the stream's URL, so the bytes come
     *  over the same range pool the video path uses, in the same ladder of ways to ask, and nothing is remuxed or
     *  converted: the one thing this removes is the extractor's start-up, which was 6.95 s before the first byte on
     *  his phone and 0.15 s of work on a desktop. Every failure returns null so the caller runs yt-dlp exactly as it
     *  did before, with the reason in the timeline. */
    private fun tryFastAudio(job: Job, url: String, tmpDir: File, info: YtFast.Info): File? {
        val a = pickAudio(info, job) ?: run {
            DlTiming.mark(job, "fastdl audio: no m4a stream in the read")
            return null
        }
        val conns = DlPrefs.fastConns(this)
        val maxConns = DlPrefs.fastMaxConns(this)
        val chunkName = DlPrefs.fastChunk(this)
        val chunk = FastDl.chunkBytes(chunkName)
        val dir = File(tmpDir, "fast").apply { mkdirs() }
        // The file is named from the read's own title, the way the video path names its own. 1.6.55 handed the
        // download on as "a.m4a" (the temp name), the shortening step will not rename a one-letter stem, and the
        // song landed in Downloads as "a". A blank title falls back to the video id, never to an empty name, and the
        // extension always comes from the stream the bytes actually came from.
        val ext = a.ext.ifBlank { "m4a" }
        val audioName = info.title.ifBlank { info.id }
            .replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").trim().take(64)
            .ifBlank { info.id.trim() }.ifBlank { "audio" }
        val out = File(dir, audioName + "." + ext)
        val done = java.util.concurrent.atomic.AtomicLong(0)
        val lastBytes = java.util.concurrent.atomic.AtomicLong(0)
        val lastSampleAt = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val lastUiAt = java.util.concurrent.atomic.AtomicLong(0)
        val onBytes: (Long) -> Unit = { n ->
            val d = done.addAndGet(n)
            if (job.tFirst == 0L) job.tFirst = android.os.SystemClock.elapsedRealtime()
            val now = System.currentTimeMillis()
            val prev = lastUiAt.get()
            if (now - prev >= 250 && lastUiAt.compareAndSet(prev, now)) {
                val dt = (now - lastSampleAt.getAndSet(now)).coerceAtLeast(50)
                val bps = (d - lastBytes.getAndSet(d)) * 1000.0 / dt
                job.percent = (d * 100.0 / a.size).toFloat().coerceIn(0f, 99.9f)
                job.detail = getString(R.string.fast_dl_detail, DlStats.bytes(d), DlStats.bytes(a.size), speedText(bps))
                publish()
                notifyProgress(job, job.percent.toInt(), false)
            }
        }
        val gate: () -> Unit = {
            while (job.paused) {
                if (job.cancelled()) throw FastDl.Fail("cancelled")
                Thread.sleep(200)
            }
        }
        val cancelled: () -> Boolean = { job.cancelled() }
        val budget = if (job.perKbps > 0) FastDl.Budget(job.perKbps * 1024L) else null
        val stats = FastDl.Stats()
        val onRetry = { msg: String, wait: Long, attempt: Int ->
            DlTiming.mark(job, "fastdl retry after=$msg wait=${wait}ms attempt=$attempt")
        }
        val seenCodes = java.util.Collections.synchronizedSet(HashSet<Int>())
        val onCode: (Int) -> Unit = { c -> if (seenCodes.add(c)) DlTiming.mark(job, "fastdl range code=$c") }
        job.path = "range"
        job.curPhase = 1
        job.percent = 0f
        job.pctFloor = 0f
        job.detail = getString(R.string.fast_dl_start)
        publish()
        DlTiming.mark(job, "fastdl audio start a=" + a.itag + " " + a.size + "B conns=" + conns + " chunk=" + chunkName)
        val started = System.currentTimeMillis()
        var err: Throwable? = null
        for (mode in FastDl.Mode.values()) {
            try {
                FastDl.fetch(FastDl.Part(a.url, info.ua, a.size, a.ext), out, conns, chunk, onBytes, onCode, gate, cancelled, budget,
                    stats = stats, onRetry = onRetry, mode = mode,
                    maxWorkers = if (budget != null) conns else maxConns)
                err = null
                break
            } catch (t: Throwable) {
                err = t
                if (job.cancelled()) throw FastDl.Fail("cancelled")
                DlTiming.mark(job, "fastdl audio mode " + mode.name + " failed: " + (t.message ?: t.toString()).take(120))
                out.delete()
                done.set(0); lastBytes.set(0); lastSampleAt.set(System.currentTimeMillis())
                job.doneBytes = 0L; job.percent = 0f; job.pctFloor = 0f
            }
        }
        if (err != null) {
            dir.deleteRecursively()
            job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f
            job.detail = ""; job.totalBytes = 0L; job.doneBytes = 0L
            DlTiming.mark(job, "fastdl audio fell back: " + (err.message ?: err.toString()).take(200))
            return null
        }
        job.doneBytes = done.get()
        job.totalBytes = a.size
        job.aStatsNote = stats.summary(started)
        DlTiming.mark(job, "fastdl a " + job.aStatsNote)
        DlTiming.mark(job, "fastdl audio fetched ms=" + (System.currentTimeMillis() - started).coerceAtLeast(1) + " bytes=" + out.length())
        job.percent = 100f
        return out
    }

    private fun tryFast(job: Job, url: String, tmpDir: File): File? {
        // TikTok has its own reader: one page request, no Python, and the streams in hand before anything starts.
        if (TikTok.isTikTok(url)) return tryFastTikTok(job, url, tmpDir)
        val info = try { YtFast.cached(url) ?: YtFast.info(url) } catch (_: Exception) { null }
        if (info == null) {
            DlTiming.mark(job, "fastdl no-read")
            return extractorFast(job, url, tmpDir)
        }
        if (fastTooLow(info, job.format, job.audioOnly)) {
            DlTiming.mark(job, "fastdl skipped: any=" + info.topHeight + "p asked=" + (SizeEstimate.maxHeightOf(job.format) ?: 0) + "p")
            // The player read cannot reach the height he picked, but the extractor can: take its own URLs and let the
            // range downloader move the bytes instead of handing the whole file to one yt-dlp connection.
            return extractorFast(job, url, tmpDir)
        }
        // An audio job takes one stream and stops: there is nothing to join, so the whole pool goes to that stream.
        if (job.audioOnly) return tryFastAudio(job, url, tmpDir, info)
        val pair = pickStreams(info, job.format, job)
        if (pair == null) {
            DlTiming.mark(job, "fastdl no-stream -f=" + job.format)
            job.slowNote = " \u00b7 " + getString(R.string.dl_slow_path)
            return null
        }
        val v = pair.first
        val a = pair.second
        val total = v.size + a.size
        // The same ceiling the extractor path has: sixteen connections from one phone address is what a host answers
        // with 403, and his 1.6.44 log shows the cost of asking anyway (6 video and 4 audio connections, only two of
        // which ever moved a byte).
        val conns = DlPrefs.fastConns(this)
        val maxConns = DlPrefs.fastMaxConns(this)
        val chunkName = DlPrefs.fastChunk(this)
        val chunk = FastDl.chunkBytes(chunkName)
        val aConns = (conns / 2).coerceIn(2, conns)
        // Nothing is asked for before the transfer: the two probes that used to run here cost up to five seconds
        // before a byte moved (his 1.6.30 log: 3.5 s, and the video probe came back failed, so it changed no
        // decision), and the same judgement is made for real by the first slices and by the ladder below. The rate of
        // every connection is still written to the timing file by the stats, so the evidence is not lost.
        DlTiming.mark(job, "fastdl start v=${v.itag}@${v.height}p ${v.size}B a=${a.itag} ${a.size}B conns=$conns+$aConns max=$maxConns+${(maxConns / 2).coerceIn(2, maxConns)} chunk=$chunkName")
        if (info.progNote.isNotEmpty()) DlTiming.mark(job, "fastdl single-file streams offered: " + info.progNote)
        // Which host served the streams and whether the URL carries the throttling parameter YouTube adds (n). A
        // connection whose n is missing or not solved is what makes a single range crawl. No token or value is written.
        fun urlNote(tag: String, u: String) {
            try {
                val uri = android.net.Uri.parse(u)
                // Parameter NAMES only, never values: which parameters a working link carries and a refused one does
                // not is the difference that explains a 403, and the values are the signature.
                val names = (uri.queryParameterNames ?: emptySet<String>()).sorted().joinToString(",")
                DlTiming.mark(job, "fastdl url $tag host=" + (uri.host ?: "?") +
                    " n=" + (uri.getQueryParameter("n")?.length ?: 0) +
                    " params=" + (uri.queryParameterNames?.size ?: 0) + " names=" + names.take(300))
            } catch (_: Throwable) {}
        }
        urlNote("v", v.url)
        urlNote("a", a.url)
        val dir = File(tmpDir, "fast").apply { mkdirs() }
        val done = java.util.concurrent.atomic.AtomicLong(0)
        val lastBytes = java.util.concurrent.atomic.AtomicLong(0)
        val lastSampleAt = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val lastUiAt = java.util.concurrent.atomic.AtomicLong(0)
        job.curPhase = 1
        job.percent = 0f
        job.pctFloor = 0f
        job.detail = getString(R.string.fast_dl_start)
        publish()
        // One update per 250 ms for all the connections together. The byte count comes from several threads, so the
        // window is taken once (compareAndSet): two threads reading the same old value measured the speed over a
        // millisecond and the number jumped around.
        val onBytes: (Long) -> Unit = { n ->
            val d = done.addAndGet(n)
            if (job.tFirst == 0L) job.tFirst = android.os.SystemClock.elapsedRealtime()
            val now = System.currentTimeMillis()
            val prev = lastUiAt.get()
            if (now - prev >= 250 && lastUiAt.compareAndSet(prev, now)) {
                val dt = (now - lastSampleAt.getAndSet(now)).coerceAtLeast(50)
                val bps = (d - lastBytes.getAndSet(d)) * 1000.0 / dt
                job.percent = (d * 100.0 / total).toFloat().coerceIn(0f, 99.9f)
                job.detail = getString(R.string.fast_dl_detail, DlStats.bytes(d), DlStats.bytes(total), speedText(bps))
                publish()
                notifyProgress(job, job.percent.toInt(), false)
            }
        }
        // The reply code of each kind of answer, written once: 206 means the server honoured Range, 200 means it sent
        // the whole file and every range then costs the traffic before its offset.
        job.path = "range"
        val vStats = FastDl.Stats()
        val aStats = FastDl.Stats()
        val onRetry = { msg: String, wait: Long, attempt: Int ->
            DlTiming.mark(job, "fastdl retry after=$msg wait=${wait}ms attempt=$attempt")
        }
        val seenCodes = java.util.Collections.synchronizedSet(HashSet<Int>())
        val onCode: (Int) -> Unit = { c -> if (seenCodes.add(c)) DlTiming.mark(job, "fastdl range code=$c") }
        // Paused: the connections wait instead of being dropped, so the same ranges continue afterwards.
        val gate: () -> Unit = {
            while (job.paused) {
                if (job.cancelled()) throw FastDl.Fail("cancelled")
                Thread.sleep(200)
            }
        }
        val cancelled: () -> Boolean = { job.cancelled() }
        val started = System.currentTimeMillis()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        // One byte budget for both streams, so a speed limit set in Settings is respected by the whole download
        // (the yt-dlp path gets the same limit through --limit-rate).
        val budget = if (job.perKbps > 0) FastDl.Budget(job.perKbps * 1024L) else null
        val vf = File(dir, "v." + v.ext.ifBlank { "mp4" })
        val af = File(dir, "a." + a.ext.ifBlank { "m4a" })
        // One way of asking at a time, in the ported order: ranged header, ranged query, one plain connection, one
        // lean plain connection. A refusal or a stall moves one step down instead of failing the job or resolving the
        // link again. Their ladder also ends with a googlevideo redirector host; ours stops one rung earlier, and the
        // order and the trigger are theirs.
        // How many ways of asking have been tried, so a restart can say so instead of looking like a fresh start.
        var rungs = 0
        // Counted down by the video pool's first byte, waited on by the audio pool.
        //
        // It used to wait for a completed video slice, and a slice is 4 MB: at the 0.09 MB/s a single connection got on
        // his phone that is forty seconds, so the wait always timed out and the audio started 5,069 ms after the video
        // with "video_proved=false" (his 1.6.58 log). The first byte of the video is the proof that the link works, and
        // it arrives in a few hundred milliseconds, so that is what the audio waits for now.
        val vFirstByte = java.util.concurrent.CountDownLatch(1)
        // The rate line every 1.5 s is a lot of lines for a 45-line head: one in eight is kept, plus every decision
        // the pool makes (a growth step and the stop), which is the part that says where a ceiling came from.
        val rateTick = java.util.concurrent.atomic.AtomicInteger(0)
        val rateLine: (String, String) -> Unit = { tag, m ->
            val n = rateTick.incrementAndGet()
            if (m.startsWith("grow") || m.contains("growth stopped") || n % 8 == 0) DlTiming.mark(job, "fastdl $tag $m")
        }
        fun attempt(mode: FastDl.Mode): Throwable? {
            failure.set(null)
            // A rung starts the file again: the partial files are deleted before the next attempt, so the count and
            // the bar go back to zero at that same moment. Without this the count kept climbing across rungs, and
            // the row read "88.3 MB / 47.7 MB" at 99% for the whole of the second attempt.
            rungs++
            done.set(0); lastBytes.set(0); lastSampleAt.set(System.currentTimeMillis())
            job.doneBytes = 0L; job.percent = 0f; job.pctFloor = 0f
            job.detail = getString(if (rungs > 1) R.string.fast_dl_restart else R.string.fast_dl_start)
            publish()
            val t1 = Thread {
                try {
                    FastDl.fetch(FastDl.Part(v.url, info.ua, v.size, v.ext), vf, conns, chunk,
                        { n -> vFirstByte.countDown(); onBytes(n) }, onCode, gate, cancelled, budget, onSlice = { i, ms ->
                        if (i % 10 == 0) DlTiming.mark(job, "fastdl v slice$i ms=$ms")
                    }, stats = vStats, onRetry = onRetry, mode = mode,
                        maxWorkers = if (budget != null) conns else maxConns,
                        onRate = { m -> rateLine("v", m) })
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
            val t2 = Thread {
                // The audio pool waits until the video pool has actually moved a byte. In his 1.6.44 log the four
                // audio connections all came back with no first byte while the video pool was still being refused, so
                // they were pure noise; a refused link now costs one pool, not two. The wait is short: the sound is
                // usually a tenth of the file, and making it wait on a whole 4 MB video slice cost five seconds of
                // every download.
                val proved = try { vFirstByte.await(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: InterruptedException) { false }
                DlTiming.mark(job, "fastdl a start video_proved=" + proved)
                try {
                    FastDl.fetch(FastDl.Part(a.url, info.ua, a.size, a.ext), af, aConns, chunk, onBytes, onCode, gate, cancelled, budget, startDelayMs = 200, onSlice = { i, ms ->
                        if (i % 10 == 0) DlTiming.mark(job, "fastdl a slice$i ms=$ms")
                    }, stats = aStats, onRetry = onRetry, mode = mode,
                        maxWorkers = if (budget != null) aConns else (maxConns / 2).coerceIn(2, maxConns),
                        onRate = { m -> rateLine("a", m) })
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
            t1.start()
            t2.start()
            try { t1.join(); t2.join() } catch (_: InterruptedException) {}
            return failure.get()
        }
        var ladderErr: Throwable? = attempt(FastDl.Mode.RANGED_HEADER)
        var rung = 1
        // The ladder was written for a stall: bytes moved, then nothing for 20 s, so the way of asking is wrong and the
        // next one may work. When the very first asks are refused before a single slice completes, the link itself is
        // refused and walking five ways of asking the same URL only spends seconds and re-asks a refused link. Straight
        // to the plain download, which is the path that works on a link like that.
        if (ladderErr is FastDl.Refused) {
            // The links this read produced were refused before a slice completed, which is the fact the old probe was
            // guessing at: remember it, so a fast path that ends up failing hands the extractor a fresh read instead
            // of the same refused links.
            job.fastReadRefused = true
            DlTiming.mark(job, "fastdl refused before any slice: skipping the ladder, straight to the plain download")
            rung = FastDl.Mode.values().size
        }
        while (ladderErr != null && !job.cancelled() && rung < FastDl.Mode.values().size) {
            val mode = FastDl.Mode.values()[rung]
            DlTiming.mark(job, "fastdl mode " + FastDl.Mode.RANGED_HEADER.name + " refused: " +
                (ladderErr.message ?: "").take(120) + ": trying " + mode.name)
            vf.delete(); af.delete()
            ladderErr = attempt(mode)
            rung++
        }
        job.doneBytes = done.get()
        job.totalBytes = total
        job.vStatsNote = vStats.summary(started)
        job.aStatsNote = aStats.summary(started)
        DlTiming.mark(job, "fastdl v " + job.vStatsNote)
        DlTiming.mark(job, "fastdl a " + job.aStatsNote)
        val bad = ladderErr
        if (bad != null) {
            dir.deleteRecursively()
            // The size and the progress belong to one decision per job: this stream is abandoned, so its size is not
            // left on screen for the next one to contradict (his log showed ~400 MB and then ~800 MB for one job).
            job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f; job.detail = ""
            job.totalBytes = 0L; job.doneBytes = 0L
            if (job.cancelled()) throw FastDl.Fail("cancelled")
            val why = (bad.message ?: bad.toString()).take(200)
            DlTiming.mark(job, "fastdl fell back: " + why)
            // A refused URL is not resolved a second time. googlevideo answers 403 when the n-param was not solved on
            // the client that produced the link, and the plain download resolves the link itself and starts streaming;
            // a second resolve in front of it only adds waiting, which on his phone was 26 minutes. Anything else (a
            // slice that died mid-flight, a join that failed) still gets the extractor's own URLs, which is where the
            // parallel path usually wins.
            if (why.contains("HTTP 403") || why.contains("no data for 20 s")) {
                // Every way of asking the same link was refused, so the plain download takes it. Still no second
                // resolve in front of it: yt-dlp resolves and streams in one process.
                DlTiming.mark(job, "fastdl every way of asking refused: straight to the plain download, no second resolve")
                return null
            }
            return extractorFast(job, url, tmpDir)
        }
        if (job.cancelled()) {
            dir.deleteRecursively()
            throw FastDl.Fail("cancelled")
        }
        job.percent = 100f
        job.curPhase = 2
        job.detail = getString(R.string.fast_dl_join)
        publish()
        val fetchedMs = (System.currentTimeMillis() - started).coerceAtLeast(1)
        DlTiming.mark(job, "fastdl fetched ms=$fetchedMs bytes=${done.get()} avg=" + speedText(done.get() * 1000.0 / fetchedMs))
        val title = info.title.ifBlank { info.id }.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").trim().take(64).ifBlank { info.id }
        val out = File(tmpDir, title + ".mp4")
        // Muxed into a plain file in the cache and then copied once to the destination. Writing the muxer straight into
        // the destination's MediaStore descriptor measured 1372 s for 412 MB (about 300 KB/s) on a real phone, while
        // the same 412 MB came off the network and into cache in 212 s: the destination descriptor is not a writer the
        // muxer can drive at speed. The cache file plus one copy is the path that is fast, and the copy is sequential.
        // Where each downloaded file's own track ends, and whether it is fragmented. This reads every sample of both
        // files with MediaExtractor: on his 513 MB download that was 22,436 ms, all of it after the bytes had arrived,
        // and nothing used the answer. It now runs only when both merges have failed, which is the one moment its
        // answer is worth the cost: it says whether the input file was short or the merge lost the samples.
        fun inputScan(): String = "fastdl inputs video " + FastDl.trackEnd(vf, "video/") +
            " fragmented=" + AudioFix.fragmented(vf) + " | audio " + FastDl.trackEnd(af, "audio/") +
            " fragmented=" + AudioFix.fragmented(af)
        // The platform muxer costs about a millisecond per sample on his phone, so minutes on a long video, while the
        // fast merge copies the two payloads and rewrites the sample tables in seconds. The platform muxer is still
        // the one that runs first: see below.
        // The merge runs the platform muxer first, every time.
        //
        // 1.6.55 shipped the fast merge as the default and his phone still played a stuttering picture, while ffmpeg
        // decoded the same file without a complaint. The difference is layout, not counts: the fast merge writes one
        // input's payload after the other (219 MB of video and then 30 MB of audio on a 250 MB pair), so a player that
        // reads both tracks in time order jumps between the two ends of the file for every sample, while a desktop
        // decoder reads one track at a time and never sees it. MediaMuxer writes the interleaved file the platform's
        // own player is built around, which is the property that matters here, so it is the default from now on. The
        // fast merge stays only as the fallback for a file the platform muxer refuses: a slow correct file beats a
        // fast broken one.
        val muxReport = FastDl.MuxReport()
        var ok = false
        // The bulk remux runs first, not the platform muxer. His 1.6.58 log put 58,602 ms of a 135,548 ms download
        // inside MediaMuxer for 240 MB: 271 us per sample, 43% of the whole job spent after the bytes were already on
        // disk. The remux copies the two payloads in time order and rewrites the tables, which is two sequential reads
        // and one sequential write. MediaMuxer stays as the fallback for a file the remux refuses, because a correct
        // file written slowly still beats no file.
        if (Mp4Remux.ENABLED) {
            val remuxAt = System.currentTimeMillis()
            try {
                val r = Mp4Remux.merge(vf, af, out)
                // The remux's own counts are the guard: a file whose last fragments never arrived merges into a short
                // file that looks fine, because the movie duration is built from the tracks' own ends. Compared with
                // the duration the source declares, which costs nothing: it is already in the player info.
                val declaredMs = info.seconds * 1000L
                if (Mp4Remux.shortOf(r.vEndUs, declaredMs) || Mp4Remux.shortOf(r.aEndUs, declaredMs)) {
                    DlTiming.mark(job, "fastdl remux short: video to " + (r.vEndUs / 1000) + "ms audio to " +
                        (r.aEndUs / 1000) + "ms of " + declaredMs + "ms declared (no merge left)")
                    try { out.delete() } catch (_: Throwable) {}
                } else {
                    // A merged file whose tables add up can still open to sound only: that is what 1.6.52 shipped. So
                    // the first samples of each track are actually decoded before the file is kept, and a file that
                    // will not show a picture is refused instead of going to the Downloads folder.
                    val undecodable = FastDl.decodeCheck(out)
                    if (undecodable.isNotEmpty()) {
                        DlTiming.mark(job, "fastdl remux would not decode (" + undecodable.take(120) + ")")
                        try { out.delete() } catch (_: Throwable) {}
                    } else {
                        ok = true
                        DlTiming.mark(job, "fastdl remux ms=" + (System.currentTimeMillis() - remuxAt) +
                            " v=" + r.vSamples + " samples to " + (r.vEndUs / 1000) + "ms a=" + r.aSamples +
                            " samples to " + (r.aEndUs / 1000) + "ms of " + declaredMs + "ms declared bytes=" + r.bytes +
                            // Where each stream says it starts: equal numbers mean they began together, a difference
                            // is the offset the merge now writes as an empty edit instead of dropping.
                            " startV=" + (r.vStartUs / 1000) + "ms startA=" + (r.aStartUs / 1000) + "ms" +
                            // What each stream's own init segment said about starting late, and how far each track is
                            // actually held back in the file that was written: a stream that asks for a delay and a
                            // file that carries it say the same number here, and a zero next to a real edit is the
                            // merge having thrown the delay away.
                            " vEdit=" + r.vEdit + " aEdit=" + r.aEdit +
                            " holdV=" + (r.vHoldUs / 1000) + "ms holdA=" + (r.aHoldUs / 1000) + "ms")
                    }
                }
            } catch (e: Throwable) {
                DlTiming.mark(job, "fastdl remux refused: " + (e.message ?: e.toString()).take(160))
                try { out.delete() } catch (_: Throwable) {}
            }
        }
        if (!ok) {
            val muxAt2 = System.currentTimeMillis()
            DlTiming.mark(job, "fastdl merge: the remux did not take it, using the platform muxer")
            ok = FastDl.mux(vf, af, out, muxReport)
            DlTiming.mark(job, "fastdl mux ms=" + (System.currentTimeMillis() - muxAt2) + " " + muxReport.text())
            if (!ok && muxReport.inBytes > 0) DlTiming.mark(job, "fastdl mux rejected: " + muxReport.text())
        }
        // Both merges are gone, so now the scan is worth its cost.
        if (!ok) DlTiming.mark(job, inputScan())
        dir.deleteRecursively()
        if (!ok || out.length() <= 0) {
            out.delete()
            job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f; job.detail = ""
            DlTiming.mark(job, "fastdl fell back: join failed")
            return null
        }
        DlTiming.mark(job, "fastdl done " + out.length() + "B in " + (System.currentTimeMillis() - started) + "ms")
        job.detail = ""
        return out
    }

    /** A TikTok download with no extractor in front of it. The read holds the file's own URL, so the bytes come over
     *  the same range pool the video path uses, with the cookies the URL was minted for, and nothing is remuxed: a
     *  TikTok stream is the picture and the sound in one file. On his 1.6.58 log the extractor spent 8,835 ms before
     *  the first byte on a 980 KiB file, all of it its own start-up; this path is one page request and then the
     *  media. Every failure returns null, so the caller runs yt-dlp exactly as it did before, with the reason in the
     *  timeline. */
    private fun tryFastTikTok(job: Job, url: String, tmpDir: File): File? {
        val readAt = System.currentTimeMillis()
        var info = try { TikTok.cached(url) } catch (_: Throwable) { null }
        if (info != null) {
            val why = TikTok.stale(info)
            if (why != null) {
                DlTiming.mark(job, "tiktok saved read stale (" + why + "): reading the link again")
                TikTok.forget(url); info = null
            }
        }
        if (info == null) info = try { TikTok.read(this, url) } catch (_: Throwable) { null }
        val read = info ?: run {
            DlTiming.mark(job, "tiktok read failed in " + (System.currentTimeMillis() - readAt) + "ms: " + TikTok.lastNote)
            return null
        }
        DlTiming.mark(job, "tiktok read ms=" + (System.currentTimeMillis() - readAt) + " in_read=" + read.readMs +
            " streams=" + read.streams.joinToString(",") { it.height.toString() + "p/" + it.codec + "/" + it.size } +
            " top=" + read.topHeight + "p title=" + read.title.take(40))
        val s = TikTok.pick(read, SizeEstimate.maxHeightOf(job.format)) ?: run {
            DlTiming.mark(job, "tiktok: no stream to take")
            return null
        }
        val conns = DlPrefs.fastConns(this)
        val maxConns = DlPrefs.fastMaxConns(this)
        val chunkName = DlPrefs.fastChunk(this)
        val chunk = FastDl.chunkBytes(chunkName)
        val dir = File(tmpDir, "fast").apply { mkdirs() }
        val base = read.title.ifBlank { read.id }
            .replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").trim().take(64).ifBlank { "tiktok" }
        val out = File(dir, base + ".mp4")
        val total = if (s.size > 0) s.size else 0L
        val done = java.util.concurrent.atomic.AtomicLong(0)
        val lastBytes = java.util.concurrent.atomic.AtomicLong(0)
        val lastSampleAt = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val lastUiAt = java.util.concurrent.atomic.AtomicLong(0)
        val onBytes: (Long) -> Unit = { n ->
            val d = done.addAndGet(n)
            if (job.tFirst == 0L) job.tFirst = android.os.SystemClock.elapsedRealtime()
            val now = System.currentTimeMillis()
            val prev = lastUiAt.get()
            if (now - prev >= 250 && lastUiAt.compareAndSet(prev, now)) {
                val dt = (now - lastSampleAt.getAndSet(now)).coerceAtLeast(50)
                val bps = (d - lastBytes.getAndSet(d)) * 1000.0 / dt
                job.percent = if (total > 0) (d * 100.0 / total).toFloat().coerceIn(0f, 99.9f) else 0f
                job.detail = if (total > 0)
                    getString(R.string.fast_dl_detail, DlStats.bytes(d), DlStats.bytes(total), speedText(bps))
                else getString(R.string.fast_dl_detail_unknown, DlStats.bytes(d), speedText(bps))
                publish()
                notifyProgress(job, job.percent.toInt(), false)
            }
        }
        val gate: () -> Unit = {
            while (job.paused) {
                if (job.cancelled()) throw FastDl.Fail("cancelled")
                Thread.sleep(200)
            }
        }
        val cancelled: () -> Boolean = { job.cancelled() }
        val budget = if (job.perKbps > 0) FastDl.Budget(job.perKbps * 1024L) else null
        val stats = FastDl.Stats()
        val onRetry = { msg: String, wait: Long, attempt: Int ->
            DlTiming.mark(job, "tiktok retry after=$msg wait=${wait}ms attempt=$attempt")
        }
        val seenCodes = java.util.Collections.synchronizedSet(HashSet<Int>())
        val onCode: (Int) -> Unit = { c -> if (seenCodes.add(c)) DlTiming.mark(job, "tiktok range code=$c") }
        job.path = "range"
        job.curPhase = 1
        job.percent = 0f
        job.pctFloor = 0f
        job.totalBytes = total
        job.detail = getString(R.string.fast_dl_start)
        publish()
        DlTiming.mark(job, "tiktok start h=" + s.height + "p codec=" + s.codec + " " + s.size + "B conns=" + conns +
            " max=" + maxConns + " chunk=" + chunkName)
        val started = System.currentTimeMillis()
        var err: Throwable? = null
        for (mode in FastDl.Mode.values()) {
            try {
                FastDl.fetch(FastDl.Part(s.url, TikTok.UA, s.size, "mp4", TikTok.REFERER, read.cookie),
                    out, conns, chunk, onBytes, onCode, gate, cancelled, budget,
                    stats = stats, onRetry = onRetry, mode = mode,
                    maxWorkers = if (budget != null) conns else maxConns)
                err = null
                break
            } catch (t: Throwable) {
                err = t
                if (job.cancelled()) throw FastDl.Fail("cancelled")
                DlTiming.mark(job, "tiktok mode " + mode.name + " failed: " + (t.message ?: t.toString()).take(120))
                out.delete()
                done.set(0); lastBytes.set(0); lastSampleAt.set(System.currentTimeMillis())
                job.doneBytes = 0L; job.percent = 0f; job.pctFloor = 0f
            }
        }
        if (err != null || out.length() <= 0) {
            dir.deleteRecursively()
            job.curPhase = 0; job.percent = 0f; job.pctFloor = 0f
            job.detail = ""; job.totalBytes = 0L; job.doneBytes = 0L
            DlTiming.mark(job, "tiktok fell back: " + ((err?.message ?: "empty file")).take(160))
            return null
        }
        job.doneBytes = done.get()
        if (total <= 0) job.totalBytes = out.length()
        job.vStatsNote = stats.summary(started)
        DlTiming.mark(job, "tiktok fetched ms=" + (System.currentTimeMillis() - started) + " bytes=" + out.length() + " " + job.vStatsNote)
        job.percent = 100f
        job.detail = ""
        return out
    }

    /** Subtitles for a video that is already on the phone: one small yt-dlp run that writes only the .srt files,
     *  named after the video, into the same folder. The video itself is not downloaded or changed again. */
    private fun fetchSubs(job: Job) {
        val video = job.subsFor ?: return
        val stem = video.substringBeforeLast('.', video)
        val tmpDir = File(cacheDir, "subs/" + job.id).apply { mkdirs() }
        job.tmpPath = tmpDir
        try {
            Engine.ensureInit(this)
            if (!Engine.ready) throw IllegalStateException("Engine failed: " + Engine.error)
            job.curPhase = 3
            job.detail = getString(R.string.sub_fetch_working)
            publish()
            val req = YoutubeDLRequest(job.url)
            Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
            Engine.cacheDirOption(this).let { req.addOption(it.first, it.second) }
            req.addOption("--no-playlist")
            req.addOption("--skip-download")
            req.addOption("--write-subs")
            req.addOption("--write-auto-subs")
            req.addOption("--sub-langs", "ar.*,en.*")
            req.addOption("--convert-subs", "srt")
            req.addOption("--socket-timeout", "20")
            req.addOption("--retries", "3")
            req.addOption("-o", tmpDir.absolutePath + "/" + stem.replace("%", "%%") + ".%(ext)s")
            YoutubeDL.getInstance().execute(req, job.procId) { _, _, line ->
                if (line.isNotBlank() && job.ytLog.length < 4000) job.ytLog.append(line.take(200)).append('\n')
            }
            if (job.cancelled()) throw IllegalStateException("cancelled")
            val srts = tmpDir.listFiles()?.filter { it.extension.equals("srt", true) } ?: emptyList()
            if (srts.isEmpty()) throw IllegalStateException("no subtitles")
            var saved = 0
            for (f in srts) { try { copyToDownloads(f); saved++ } catch (_: Exception) {} }
            if (saved == 0) throw IllegalStateException("could not save the files")
            ProgressBus.post(ProgressBus.State(false, 100f, getString(R.string.sub_fetch_done, stem), done = true))
            notifyDone(getString(R.string.dl_complete_title), getString(R.string.sub_fetch_done, stem))
        } catch (e: Exception) {
            val reason = getString(if (job.cancelled()) R.string.sub_fetch_none else R.string.sub_fetch_fail)
            ProgressBus.post(ProgressBus.State(false, 0f, "", error = "[subs] " + (e.message ?: e.toString()), reason = reason))
            notifyDone(getString(R.string.dl_failed_title), reason)
        } finally {
            tmpDir.deleteRecursively()
            job.tmpPath = null
        }
    }

    /** Fetches the video's own thumbnail and writes it into [audio] as the cover picture. Best effort: any failure
     *  leaves the song exactly as it was, because a missing cover must never cost a download. */
    private fun embedCover(job: Job, url: String, audio: File) {
        try {
            val id = Regex("(?:v=|youtu\\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(1) ?: return
            val tmp = File(audio.parentFile, "cover-" + id + ".jpg")
            if (!tmp.exists() || tmp.length() <= 0) {
                val c = java.net.URL("https://i.ytimg.com/vi/" + id + "/mqdefault.jpg").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                if (c.responseCode != 200) {
                    // No picture is no reason to leave the song without its tags: the cover step carries on without it.
                    c.disconnect()
                } else {
                    c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    c.disconnect()
                }
            }
            // The extractor's --embed-metadata used to write the song's tags for us, and the Artists and Albums pages
            // read them. This path has no extractor, so the same two fields are written beside the picture.
            val info = try { YtFast.cached(url) } catch (_: Throwable) { null }
            val tags = LinkedHashMap<String, String>()
            info?.title?.takeIf { it.isNotBlank() }?.let { tags["\u00a9nam"] = it }
            info?.uploader?.takeIf { it.isNotBlank() }?.let { tags["\u00a9ART"] = it }
            val why = CoverArt.embed(audio, tmp, tags)
            DlTiming.mark(job, "cover embed " + (if (why.isEmpty()) (if (tmp.exists()) "ok " + tmp.length() + "B" else "tags only") else "skipped: " + why) +
                (if (tags.isEmpty()) "" else " tags=" + tags.size))
        } catch (_: Throwable) {}
    }

    /** The second yt-dlp run of an audio download: thumbnail and lyrics into the temp folder, then the copies the
     *  player reads. Runs in the background, so it never holds up the queue. */
    private fun coverAndLyrics(job: Job, url: String, produced0: File, produced: File, savedName: String, tmpDir: File, fastPref: Boolean) {
                try {
                    val r2 = YoutubeDLRequest(url)
                    Engine.jsRuntimeOption(this)?.let { r2.addOption(it.first, it.second) }
                    Engine.cacheDirOption(this).let { r2.addOption(it.first, it.second) }
                    r2.addOption("--no-playlist")
                    r2.addOption("--skip-download")
                    r2.addOption("--socket-timeout", "15")
                    r2.addOption("--retries", "2")
                    (InfoCache.fresh(this, url, fastPref) ?: InfoCache.fresh(this, url, !fastPref))?.let { r2.addOption("--load-info-json", it.absolutePath) }
                    r2.addOption("--write-thumbnail")
                    r2.addOption("--convert-thumbnails", "jpg")
                    r2.addOption("--write-subs")
                    r2.addOption("--sub-langs", "en.*,ar.*")
                    r2.addOption("--convert-subs", "lrc")
                    r2.addOption("-o", "${tmpDir.absolutePath}/${produced0.nameWithoutExtension.replace("%", "%%")}.%(ext)s")
                    YoutubeDL.getInstance().execute(r2, "${job.procId}-subs") { _, _, _ -> }
                    // Sidecars were named after the original title: give them the shortened name the song has.
                    if (produced.nameWithoutExtension != produced0.nameWithoutExtension) {
                        val oldStem = produced0.nameWithoutExtension
                        tmpDir.listFiles()?.filter { it.name.startsWith(oldStem) && it != produced }?.forEach {
                            val t = File(tmpDir, produced.nameWithoutExtension + it.name.substring(oldStem.length))
                            if (!t.exists()) it.renameTo(t)
                        }
                    }
                } catch (_: Exception) {}
                Covers.saveSidecars(this, produced, savedName, tmpDir)
    }

    /** Reads the chosen subtitle from the saved link info and writes it as .srt. Returns the file, or null with
     *  a code: the HTTP status (429 = rate limited), -1 network error, -2 no such track in the info, -3 unreadable. */
    private fun directSubtitle(info: File, sel: SubSel, baseName: String, dir: File): Pair<File?, Int> {
        try {
            val json = org.json.JSONObject(info.readText())
            val arr = json.optJSONObject("subtitles")?.optJSONArray(sel.lang)
                ?: json.optJSONObject("automatic_captions")?.optJSONArray(sel.lang)
                ?: return null to -2
            var link: String? = null
            for (want in listOf("vtt", "srt")) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("ext") == want && o.optString("url").isNotBlank()) { link = o.optString("url"); break }
                }
                if (link != null) break
            }
            if (link == null) return null to -2
            val conn = java.net.URL(link).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 10_000; conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            val code = conn.responseCode
            if (code != 200) { conn.disconnect(); return null to code }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()
            if (!body.trimStart('\uFEFF', ' ', '\n').startsWith("WEBVTT")) return null to -3
            val srt = SubConvert.vttToSrt(body)
            if (srt.isBlank()) return null to -3
            val safeLang = sel.lang.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val f = File(dir, "$baseName.$safeLang.srt")
            f.writeText(srt)
            return f to 200
        } catch (e: Exception) {
            return null to -1
        }
    }

    /** A plain reason for the subtitle result, from what yt-dlp printed. */
    /** Gives the finished file (and the cover, subtitle and lyrics files made with it) a short, readable name: the two
     *  or three words that say what it is, with the site name and the jammed characters gone. The site's own title is
     *  kept with the file (see OrganizeStore.remember), so nothing is lost. Already downloaded files are not touched.
     *  If anything fails the original name is kept. */
    private fun shortenName(file: File, dir: File, video: Boolean, url: String): File {
        try {
            val oldStem = file.nameWithoutExtension
            // A video's title from a site (Facebook above all) is not a title at all but the post's metadata block,
            // so the page's own title is read first and that is what gets shortened. Songs usually arrive short and
            // often carry "Artist - Title", so they keep the old cleanup and are not looked up at all.
            var title = oldStem
            if (video) {
                val host = try { android.net.Uri.parse(url).host?.lowercase() ?: "" } catch (_: Throwable) { "" }
                val youtube = host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
                if (!youtube) try { PageTitle.of(url)?.let { title = it } } catch (_: Throwable) {}
            }
            var newStem = if (video) FileNames.fromBlob(title) else FileNames.smart(oldStem)
            // Whatever came back, it is about to become a file name: no path separators, no "..", no control
            // characters, and never empty. A title is text from a page, so it is treated as such.
            newStem = newStem.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").replace(Regex("\\s+"), " ").trim()
            if (newStem == "." || newStem == ".." || newStem.isEmpty()) return file
            // Two different videos can reduce to the same few words, and a title made only of hashtags and emojis can
            // reduce to nothing: keep the original name in both cases rather than let one file take the other's name.
            if (newStem.length < 3 || newStem == oldStem) return file
            val ext = file.name.substring(oldStem.length)
            // The name is reserved by creating the file, so two downloads finishing at the same instant cannot take
            // the same one; the real file is then renamed over that placeholder, and the sidecars follow it.
            val reserved = FileNames.reserve(dir, newStem, ext) ?: return file
            val reservedStem = reserved.name.substring(0, reserved.name.length - ext.length)
            if (!file.renameTo(reserved)) {
                try { reserved.delete() } catch (_: Throwable) {}
                return file
            }
            for (f in dir.listFiles() ?: emptyArray()) {
                if (f == reserved) continue
                if (!f.name.startsWith(oldStem)) continue
                val target = File(dir, reservedStem + f.name.substring(oldStem.length))
                if (target.exists()) continue
                f.renameTo(target)
            }
            return reserved
        } catch (_: Exception) { return file }
    }

    /** A short plain reason for a failed download, from the phase it was in and what yt-dlp said. */
    private fun failReason(phase: Int, msg: String): Int {
        val l = msg.lowercase()
        return when {
            l.startsWith("every client refused") -> R.string.fail_r_all_refused
            "no video track" in l -> R.string.fail_r_novideo
            "no space left" in l || "enospc" in l -> R.string.fail_r_space
            phase == 2 || "ffmpeg" in l || "postprocess" in l || "merger" in l -> R.string.fail_r_merge
            "sign in" in l || "not a bot" in l || "login required" in l || "cookies" in l -> R.string.fail_r_signin
            "requested format" in l -> R.string.fail_r_format
            "video unavailable" in l || "private video" in l || "been removed" in l || "your country" in l || "not available in" in l -> R.string.fail_r_unavail
            "403" in l || "429" in l || "forbidden" in l || "too many requests" in l -> R.string.fail_r_blocked
            "no output file" in l || "conflicting range" in l || "downloaded file is empty" in l -> R.string.fail_r_empty
            Engine.isDnsFailure(msg) -> R.string.fail_r_dns
            "timed out" in l || "timeout" in l || "connection" in l || "network" in l || "resolve" in l || "ssl" in l ||
                "unreachable" in l || "reset" in l || "eof" in l || "incomplete" in l || "urlopen" in l || "unable to download" in l -> R.string.fail_r_network
            else -> R.string.fail_r_unknown
        }
    }

    private fun subsFailReason(log: String): Int {
        val l = log.lowercase()
        return when {
            "429" in l || "too many requests" in l -> R.string.subs_fail_429
            "no subtitles" in l || "no automatic captions" in l -> R.string.subs_fail_none
            "subtitle" in l || "caption" in l || "unable to download" in l -> R.string.subs_fail_blocked
            else -> R.string.subs_fail_generic
        }
    }

    /** The height of the picture in [f] as it plays, in the same scale the quality heights use: the frame's own
     *  height, or the width when a 90 or 270 degree rotation turns the frame upright. 0 when unreadable. */
    private fun videoHeight(f: File): Int {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(f.absolutePath)
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val turn = ((rot % 360) + 360) % 360
            when {
                w <= 0 || h <= 0 -> 0
                turn == 90 || turn == 270 -> w
                else -> h
            }
        } catch (_: Throwable) {
            0
        } finally {
            try { r.release() } catch (_: Throwable) {}
        }
    }

    /** Says so when the saved picture is smaller than the quality that was picked, so a download never ends below the
     *  choice without a word. "Best quality" has no height in its selector, so its target is the tallest picture the
     *  source was seen to have ([bestKnown], 0 when no read said). Empty when the file matches, or when nothing tells. */
    private fun qualityNoteFor(job: Job, f: File, bestKnown: Int): String {
        val target = SizeEstimate.maxHeightOf(job.format) ?: bestKnown
        if (target <= 0) return ""
        val h = videoHeight(f)
        if (h <= 0 || h >= target) return ""
        DlTiming.mark(job, "saved height=" + h + "p asked=" + target + "p")
        return " " + getString(R.string.dl_lower_quality, h, target)
    }

    /** The tallest picture this link is known to have, from a read that is still fresh. 0 when nothing says. */
    private fun bestKnownHeight(url: String): Int = try { YtFast.cached(url)?.topHeight ?: 0 } catch (_: Throwable) { 0 }

    /** Length and picture size straight from the finished file, so the media index is told instead of guessing. */
    private fun mediaMeta(file: File): LongArray {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            val d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            longArrayOf(d, w.toLong(), h.toLong())
        } catch (_: Throwable) { longArrayOf(0L, 0L, 0L) } finally { try { r.release() } catch (_: Throwable) {} }
    }

    private fun copyToDownloads(file: File): String {
        val name = FileNames.limit(file.name)
        val meta = mediaMeta(file)
        val out = SaveTarget.open(this, name, guessMime(name)).meta(meta[0], meta[1].toInt(), meta[2].toInt())
        try {
            // A megabyte at a time through a buffered stream: the destination is a ContentResolver stream over the media
            // store, and Kotlin's default copyTo writes 8 KB at a time, which is about 52,800 writes for a 412 MB file.
            out.stream.use { raw ->
                java.io.BufferedOutputStream(raw, 1 shl 20).use { o ->
                    file.inputStream().use { i ->
                        val buf = ByteArray(1 shl 20)
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                        }
                        o.flush()
                    }
                }
            }
            out.commit()
        } catch (e: Exception) {
            out.abort()
            throw e
        }
        return name
    }

    /** Free space where the temp files and the finished file land, so a slow run can be told apart from a full disk. */
    private fun freeSpaceText(): String = try {
        val st = android.os.StatFs(cacheDir.absolutePath)
        val mb = st.availableBytes / (1024L * 1024L)
        val totalMb = st.totalBytes / (1024L * 1024L)
        mb.toString() + "MB of " + totalMb + "MB"
    } catch (_: Throwable) { "?" }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "srt" -> "application/x-subrip"
        else -> "application/octet-stream"
    }

    private fun notifyDone(title: String, text: String) {
        if (!Notifs.enabled(this, Notifs.KEY_DONE)) return
        val n = Notifs.builder(this)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager)
            .notify(NOTIF_ID + 100, n)
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vidgrab:download").apply {
            acquire(4 * 60 * 60 * 1000L) // 4 hours max (was 1 hour: a long download in the background could lose the wake lock)
        }
    }
}

/**
 * True when the fast path's own pick is worse than the best stream that fits the cap the user chose, which means its list
 * is incomplete and the extractor can do better. Equal or better means the fast path already has the right stream and must
 * keep the job: comparing with the tallest stream in the video instead is what sent a 480 cap on a video with no 480
 * stream to a single slow connection for twenty minutes.
 */
internal fun fastPathMissesTheCap(picked: Int, bestUnderCap: Int): Boolean = picked < bestUnderCap
