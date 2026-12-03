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
        const val EXTRA_FORMAT = "format"
        const val EXTRA_AUDIO_ONLY = "audioOnly"
        const val EXTRA_AUDIO_FORMAT = "audioFormat"
        const val EXTRA_DIRECT = "direct"
        const val EXTRA_USER_AGENT = "userAgent"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_SUB_KIND = "subKind"
        const val EXTRA_SUB_LANG = "subLang"
        const val EXTRA_SUB_SAVE = "subSave"   // 0 embed in the video, 1 separate .srt file, 2 both
        const val ACTION_CANCEL = "com.vidgrab.app.CANCEL_DOWNLOAD"
        private const val NOTIF_ID = 1
        /** Raised by Cancel: every job started before it counts as cancelled. */
        private val cancelGen = AtomicInteger(0)
    }

    /** One queued or running download request, with all of its own state (so several can run together). */
    private class Job(
        val id: Int, val gen: Int,
        val urls: List<String>, val url: String, val format: String, val audioOnly: Boolean, val audioFmt: String,
        val subs: SubSel?, val subSave: Int, val direct: Boolean,
        val userAgent: String?, val cookie: String?, val referer: String?,
    ) {
        @Volatile var batchLabel = ""
        @Volatile var nightlyTried = false
        @Volatile var subsNote = ""
        @Volatile var curPhase = 0
        @Volatile var percent = 0f
        @Volatile var detail = ""
        @Volatile var perKbps = 0
        val ytLog = StringBuilder()
        val procId get() = "vidgrab-$id"
        fun cancelled() = gen != cancelGen.get()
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
        File(cacheDir, "dl").deleteRecursively()
    }

    private fun idle() = synchronized(lock) { activeJobs.isEmpty() && pending.isEmpty() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            if (idle()) { stopSelf(); return START_NOT_STICKY }
            cancelGen.incrementAndGet()
            synchronized(lock) { pending.clear() }
            activeJobs.values.forEach { try { YoutubeDL.getInstance().destroyProcessById(it.procId) } catch (_: Throwable) {} }
            return START_STICKY
        }
        val url = intent?.getStringExtra(EXTRA_URL)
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
        val job = Job(
            nextId.getAndIncrement(), cancelGen.get(), urls, url, format, audioOnly, audioFmt, subs,
            intent.getIntExtra(EXTRA_SUB_SAVE, 2), intent.getBooleanExtra(EXTRA_DIRECT, false),
            intent.getStringExtra(EXTRA_USER_AGENT), intent.getStringExtra(EXTRA_COOKIE), intent.getStringExtra(EXTRA_REFERER),
        )
        synchronized(lock) { pending.add(job) }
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
                if (pending.isEmpty() || activeJobs.size >= DlPrefs.maxNow(this@DownloadService)) null
                else pending.poll()?.also { activeJobs[it.id] = it }
            } ?: return
            val parallel = minOf(DlPrefs.maxNow(this), activeJobs.size + synchronized(lock) { pending.size })
            job.perKbps = DlPrefs.perDownloadKbps(DlPrefs.limitKbps(this), parallel)
            scope.launch {
                try {
                    if (job.direct) doDirectDownload(job) else doDownload(job)
                } finally {
                    main.post { jobFinished(job) }
                }
            }
        }
    }

    private fun jobFinished(job: Job) {
        activeJobs.remove(job.id)
        pushItems()
        File(cacheDir, "dl/${job.id}").deleteRecursively()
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
        ProgressBus.postItems(a.map {
            val lbl = it.batchLabel.trim()
            ProgressBus.Item(it.id, if (lbl.isNotEmpty()) lbl else "#" + it.id, it.percent, it.detail, it.curPhase)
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

    private fun notifyProgress(job: Job, pct: Int, indeterminate: Boolean) {
        val multi = activeJobs.size + synchronized(lock) { pending.size } > 1
        val shown = if (multi) aggPercent().toInt() else pct
        val title = if (multi) getString(R.string.notif_dl_title_many, activeJobs.size + synchronized(lock) { pending.size })
            else getString(R.string.notif_dl_title)
        val detail = if (multi) multiLine() else job.detail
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
    private fun detailFrom(line: String): String? {
        val st = DlStats.parse(line) ?: return null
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
            val name = DirectFetch.fileName(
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
        val urls = job.urls
        try {
            Engine.ensureInit(this)
            if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
            job.nightlyTried = false
            var ok = 0
            var failed = 0
            var lastName = ""
            var lastErr: Exception? = null
            for ((i, u) in urls.withIndex()) {
                job.batchLabel = if (urls.size > 1) "[${i + 1}/${urls.size}] " else ""
                try {
                    lastName = downloadOne(job, u, if (urls.size == 1) job.subs else null)
                    ok++
                } catch (e: Exception) {
                    if (job.cancelled() || urls.size == 1) throw e
                    failed++
                    lastErr = e
                }
            }
            job.batchLabel = ""
            if (ok == 0) throw (lastErr ?: IllegalStateException("No output file produced"))
            val summary = if (urls.size == 1) getString(R.string.dl_done_named, lastName) + job.subsNote
            else getString(R.string.dl_done_many, ok, urls.size) +
                (if (failed > 0) " " + getString(R.string.dl_n_failed, failed) else "")
            ProgressBus.post(ProgressBus.State(false, 100f, summary, done = true))
            if (urls.size == 1 && job.subsNote.isNotBlank()) {
                val note = job.subsNote.trim()
                Handler(Looper.getMainLooper()).post { Toast.makeText(applicationContext, note, Toast.LENGTH_LONG).show() }
            }
            notifyDone(getString(R.string.dl_complete_title), if (urls.size == 1) lastName else summary)
        } catch (e: Exception) {
            if (job.cancelled()) {
                // Stopped by the user: remove the partial files and say so, no error.
                File(cacheDir, "dl/${job.id}").deleteRecursively()
                ProgressBus.post(ProgressBus.State(false, 0f, "Download cancelled"))
            } else {
                val msg = "[yt-dlp ${Engine.version(this)}] " + (e.message ?: e.toString())
                ProgressBus.post(ProgressBus.State(false, 0f, "", error = msg))
                notifyDone(getString(R.string.dl_failed_title), getString(R.string.dl_failed_short))
            }
        }
    }

    /** One yt-dlp download into the temp folder, then copy to Downloads. Returns the saved name. */
    private fun downloadOne(job: Job, url: String, subs: SubSel? = null): String {
            val format = job.format; val audioOnly = job.audioOnly; val audioFmt = job.audioFmt
            job.subsNote = ""
            val tmpDir = File(cacheDir, "dl/${job.id}").apply { deleteRecursively(); mkdirs() }
            val request = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(this)?.let { request.addOption(it.first, it.second) }
            request.addOption("--no-playlist")
            request.addOption("-f", format)
            request.addOption("-o", "${tmpDir.absolutePath}/%(title).64B.%(ext)s")
            if (audioOnly) {
                request.addOption("-x")
                request.addOption("--audio-format", audioFmt)
            }
            job.curPhase = 0
            job.ytLog.setLength(0)
            var lastUiAt = 0L
            var lastUiPhase = -1
            val onProg: (Float, Long, String) -> Unit = { progress, _, line ->
                val pct = if (progress < 0) 0f else progress
                // Raw yt-dlp lines are never shown: they only pick a friendly phase and feed the subtitle result.
                if (job.ytLog.length < 6000 && line.isNotBlank()) job.ytLog.append(line.take(300)).append('\n')
                ProgressText.phaseOf(line, pct, job.curPhase)?.let { job.curPhase = it }
                val phaseBefore = lastUiPhase
                job.percent = pct
                detailFrom(line)?.let { job.detail = it }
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
            var infoFile: File? = InfoCache.fresh(this, url, fastPref)
            var fast = infoFile == null && fastPref
            var useSubs = true
            fun runWithFormatFallback() {
                val selectors = listOf(format, null, "best*")
                var last: Exception? = null
                for (sel in selectors) {
                    var formatMissing = false
                    while (true) {
                        val req = YoutubeDLRequest(url)
                        Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
                        req.addOption("--no-playlist")
                        // Startup/speed: keep yt-dlp's player/signature cache between runs, and fetch fragments in parallel.
                        Engine.cacheDirOption(this).let { req.addOption(it.first, it.second) }
                        req.addOption("--concurrent-fragments", "4")
                        DlPrefs.rateArg(job.perKbps)?.let { req.addOption("--limit-rate", it) }
                        infoFile?.let { req.addOption("--load-info-json", it.absolutePath) }
                        if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                        if (sel != null) req.addOption("-f", sel)
                        req.addOption("-o", "${tmpDir.absolutePath}/%(title).64B.%(ext)s")
                        if (audioOnly) {
                            req.addOption("-x")
                            req.addOption("--audio-format", audioFmt)
                            // Cover art and uploaded lyrics/subtitles are saved next to the audio; failures are warnings only.
                            req.addOption("--embed-metadata")   // artist and album tags, used by the Artist and Album views
                            req.addOption("--write-thumbnail")
                            req.addOption("--convert-thumbnails", "jpg")
                            req.addOption("--write-subs")
                            req.addOption("--sub-langs", "en.*,ar.*")
                            req.addOption("--convert-subs", "lrc")
                        } else if (subs != null && useSubs) {
                            // Video subtitles: written as .srt (kept), and embedded when the user chose that.
                            for ((flag, value) in Subs.options(subs, job.subSave != 1)) {
                                if (value == null) req.addOption(flag) else req.addOption(flag, value)
                            }
                        }
                        try {
                            YoutubeDL.getInstance().execute(req, job.procId, onProg)
                            return
                        } catch (e: Exception) {
                            if (job.cancelled()) throw e
                            // The saved info or the fast client may not work for this link (expired stream links,
                            // missing formats): fall back to the normal full read and retry the same selector.
                            if (infoFile != null) {
                                infoFile = null; InfoCache.drop(this, url)
                                tmpDir.deleteRecursively(); tmpDir.mkdirs()
                                job.curPhase = 0; job.percent = 0f; publish()
                                continue
                            }
                            if (fast) {
                                fast = false
                                tmpDir.deleteRecursively(); tmpDir.mkdirs()
                                continue
                            }
                            if (subs != null && useSubs) {
                                // Maybe the subtitle step broke the run (for example embedding): get the video without it,
                                // the subtitles are fetched on their own afterwards.
                                useSubs = false
                                tmpDir.deleteRecursively(); tmpDir.mkdirs()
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
            try {
                runWithFormatFallback()
            } catch (first: Exception) {
                if (job.cancelled()) throw first
                // One retry on the nightly yt-dlp channel (YouTube changes fast).
                if (job.nightlyTried) throw first
                job.nightlyTried = true
                job.curPhase = 0; job.percent = 0f; publish()
                try {
                    Engine.update(this, nightly = true)
                } catch (_: Exception) {
                    throw first
                }
                tmpDir.deleteRecursively(); tmpDir.mkdirs()
                runWithFormatFallback()
            }

            val produced0 = tmpDir.listFiles()?.filter { !Covers.isSidecar(it) }?.maxByOrNull { it.lastModified() }
                ?: throw IllegalStateException("No output file produced")
            val produced = shortenName(produced0, tmpDir)
            val savedName = copyToDownloads(produced)
            try { OrganizeStore.remember(this, savedName, url, InfoCache.fresh(this, url, fastPref)) } catch (_: Exception) {}
            if (!audioOnly && subs != null) {
                var srts = tmpDir.listFiles()?.filter { it.extension.equals("srt", true) } ?: emptyList()
                var secondPass = false
                if (srts.isEmpty() && !job.cancelled()) {
                    // The video came without subtitles. Try once more for the subtitles alone, with a fresh read of the link
                    // (the saved read may have old subtitle links), and keep what yt-dlp says about why it failed.
                    job.curPhase = 3; job.percent = 0f; publish()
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
                        req.addOption("-o", "${tmpDir.absolutePath}/%(title).64B.%(ext)s")
                        YoutubeDL.getInstance().execute(req, "${job.procId}-subs") { _, _, line ->
                            if (job.ytLog.length < 6000 && line.isNotBlank()) job.ytLog.append(line.take(300)).append('\n')
                        }
                    } catch (e: Exception) {
                        if (job.ytLog.length < 6000) job.ytLog.append(e.message?.take(300) ?: "").append('\n')
                    }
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
            if (audioOnly) Covers.saveSidecars(this, produced, savedName, tmpDir)
            tmpDir.deleteRecursively()
            return savedName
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
    /** Gives the finished file (and the cover, subtitle and lyrics files made with it) a short, readable name.
     *  Already downloaded files are not touched. If anything fails the original name is kept. */
    private fun shortenName(file: File, dir: File): File {
        try {
            val oldStem = file.nameWithoutExtension
            val newStem = FileNames.smart(oldStem)
            if (newStem == oldStem || newStem.isEmpty()) return file
            var result = file
            for (f in dir.listFiles() ?: emptyArray()) {
                if (!f.name.startsWith(oldStem)) continue
                val target = File(dir, newStem + f.name.substring(oldStem.length))
                if (target.exists()) continue
                if (f.renameTo(target) && f == file) result = target
            }
            return result
        } catch (_: Exception) { return file }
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

    private fun copyToDownloads(file: File): String {
        val name = FileNames.limit(file.name)
        val out = SaveTarget.open(this, name, guessMime(name))
        try {
            out.stream.use { o -> file.inputStream().use { it.copyTo(o) } }
            out.commit()
        } catch (e: Exception) {
            out.abort()
            throw e
        }
        return name
    }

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
