package com.vidgrab.app

import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads one video at a time with the embedded yt-dlp engine,
 * then moves the result into Downloads/VidGrab via MediaStore.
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
        @Volatile var cancelRequested = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var running = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            if (!running) { stopSelf(); return START_NOT_STICKY }
            cancelRequested = true
            try { YoutubeDL.getInstance().destroyProcessById("vidgrab") } catch (_: Throwable) {}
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
        subSaveMode = intent?.getIntExtra(EXTRA_SUB_SAVE, 2) ?: 2
        if (url == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) {
            ProgressBus.post(ProgressBus.State(true, 0f, "", phase = 0))
            return START_STICKY
        }
        running = true
        Notifs.ensureChannel(this)
        startForeground(NOTIF_ID, Notifs.progressBuilder(this).setContentTitle("VidGrab downloading").build())
        acquireWakeLock()
        val direct = intent.getBooleanExtra(EXTRA_DIRECT, false)
        cancelRequested = false
        scope.launch {
            if (direct) doDirectDownload(
                url,
                intent.getStringExtra(EXTRA_USER_AGENT),
                intent.getStringExtra(EXTRA_COOKIE),
                intent.getStringExtra(EXTRA_REFERER),
            ) else doDownload(urls, format, audioOnly, audioFmt, subs)
        }
        return START_STICKY
    }

    /** Plain direct file link: stream into a PENDING Downloads/VidGrab entry
     *  (invisible until complete, deleted on failure, single copy on disk). */
    private fun doDirectDownload(
        url: String, userAgent: String?, cookie: String?, referer: String?,
    ) {
        try {
            val conn = DirectFetch.openFollowing(url, userAgent, cookie, referer)
            val ctype = (conn.contentType ?: "").substringBefore(';').trim().lowercase()
            if (conn.responseCode !in 200..299 || ctype.startsWith("text/html")) {
                conn.disconnect()
                throw IllegalStateException("Not a direct file link")
            }
            val total = conn.contentLengthLong
            val name = DirectFetch.fileName(
                conn.headerFields["Content-Disposition"]?.firstOrNull(),
                conn.url.toString())
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, guessMime(name))
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/VidGrab")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create download entry")
            var received = 0L
            val t0 = System.nanoTime()
            try {
                resolver.openOutputStream(uri)!!.use { out ->
                    conn.inputStream.use { ins ->
                        val buf = ByteArray(1024 * 1024)
                        while (true) {
                            if (cancelRequested) throw IllegalStateException("cancelled")
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            received += n
                            val pct = if (total > 0) received * 100f / total else 0f
                            ProgressBus.post(ProgressBus.State(
                                true, pct,
                                ProgressText.line(
                                    this@DownloadService, name, received, total, t0
                                ).take(90)))
                            startForeground(NOTIF_ID, Notifs.progressBuilder(this@DownloadService)
                                .setContentTitle("VidGrab downloading")
                                .setContentText(batchLabel + "${pct.toInt()}%")
                                .setProgress(100, pct.toInt(), total <= 0)
                                .setOngoing(true)
                                .build())
                        }
                    }
                }
                if (total > 0 && received != total) {
                    throw IllegalStateException("download incomplete ($received != $total)")
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            } finally {
                conn.disconnect()
            }
            ProgressBus.post(ProgressBus.State(
                false, 100f, getString(R.string.dl_done_named, name), done = true))
            notifyDone(getString(R.string.dl_complete_title), name)
        } catch (e: Exception) {
            if (cancelRequested) {
                ProgressBus.post(ProgressBus.State(false, 0f, "Download cancelled"))
            } else {
                ProgressBus.post(ProgressBus.State(
                    false, 0f, "", error = e.message ?: e.toString()))
                notifyDone(getString(R.string.dl_failed_title), getString(R.string.dl_failed_short))
            }
        } finally {
            cancelRequested = false
            running = false
            wakeLock?.let { if (it.isHeld) it.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    @Volatile private var batchLabel: String = ""
    @Volatile private var nightlyTried = false
    @Volatile private var subSaveMode = 2
    @Volatile private var subsNote = ""
    @Volatile private var curPhase = 0
    private val ytLog = StringBuilder()

    /** Downloads each URL in turn (one URL = a normal single download). */
    private fun doDownload(urls: List<String>, format: String, audioOnly: Boolean, audioFmt: String, subs: SubSel? = null) {
        try {
            Engine.ensureInit(this)
            if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
            nightlyTried = false
            var ok = 0
            var failed = 0
            var lastName = ""
            var lastErr: Exception? = null
            for ((i, u) in urls.withIndex()) {
                batchLabel = if (urls.size > 1) "[${i + 1}/${urls.size}] " else ""
                try {
                    lastName = downloadOne(u, format, audioOnly, audioFmt, if (urls.size == 1) subs else null)
                    ok++
                } catch (e: Exception) {
                    if (cancelRequested || urls.size == 1) throw e
                    failed++
                    lastErr = e
                }
            }
            batchLabel = ""
            if (ok == 0) throw (lastErr ?: IllegalStateException("No output file produced"))
            val summary = if (urls.size == 1) getString(R.string.dl_done_named, lastName) + subsNote
            else getString(R.string.dl_done_many, ok, urls.size) +
                (if (failed > 0) " " + getString(R.string.dl_n_failed, failed) else "")
            ProgressBus.post(ProgressBus.State(false, 100f, summary, done = true))
            notifyDone(getString(R.string.dl_complete_title), if (urls.size == 1) lastName else summary)
        } catch (e: Exception) {
            if (cancelRequested) {
                // Stopped by the user: remove the partial files and say so, no error.
                File(cacheDir, "dl").deleteRecursively()
                ProgressBus.post(ProgressBus.State(false, 0f, "Download cancelled"))
            } else {
                val msg = "[yt-dlp ${Engine.version(this)}] " + (e.message ?: e.toString())
                ProgressBus.post(ProgressBus.State(false, 0f, "", error = msg))
                notifyDone(getString(R.string.dl_failed_title), getString(R.string.dl_failed_short))
            }
        } finally {
            cancelRequested = false
            batchLabel = ""
            running = false
            wakeLock?.let { if (it.isHeld) it.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** One yt-dlp download into the temp folder, then copy to Downloads. Returns the saved name. */
    private fun downloadOne(url: String, format: String, audioOnly: Boolean, audioFmt: String, subs: SubSel? = null): String {
            subsNote = ""
            val tmpDir = File(cacheDir, "dl").apply { deleteRecursively(); mkdirs() }
            val request = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(this)?.let { request.addOption(it.first, it.second) }
            request.addOption("--no-playlist")
            request.addOption("-f", format)
            request.addOption("-o", "${tmpDir.absolutePath}/%(title)s.%(ext)s")
            if (audioOnly) {
                request.addOption("-x")
                request.addOption("--audio-format", audioFmt)
            }
            curPhase = 0
            ytLog.setLength(0)
            val onProg: (Float, Long, String) -> Unit = { progress, _, line ->
                val pct = if (progress < 0) 0f else progress
                // Raw yt-dlp lines are never shown: they only pick a friendly phase and feed the subtitle result.
                if (ytLog.length < 6000 && line.isNotBlank()) ytLog.append(line.take(300)).append('\n')
                ProgressText.phaseOf(line, pct, curPhase)?.let { curPhase = it }
                ProgressBus.post(ProgressBus.State(true, pct, "", phase = curPhase))
                val n = Notifs.progressBuilder(this)
                    .setContentTitle("VidGrab downloading")
                    .setContentText(batchLabel + "${pct.toInt()}%")
                    .setProgress(100, pct.toInt(), false)
                    .setOngoing(true)
                    .build()
                startForeground(NOTIF_ID, n)
            }
            // Format fallback chain: chosen selector -> yt-dlp default (no -f)
            // -> "best*" (any single stream). Only for "format not available".
            // Reuse the info read when the link was checked (no second page read / JS challenge) while it is fresh.
            var infoFile: File? = InfoCache.fresh(this, url)
            var fast = infoFile == null && Engine.fastModeEnabled(this)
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
                        req.addOption("--cache-dir", File(cacheDir, "ytdlp-cache").apply { mkdirs() }.absolutePath)
                        req.addOption("--concurrent-fragments", "4")
                        infoFile?.let { req.addOption("--load-info-json", it.absolutePath) }
                        if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                        if (sel != null) req.addOption("-f", sel)
                        req.addOption("-o", "${tmpDir.absolutePath}/%(title)s.%(ext)s")
                        if (audioOnly) {
                            req.addOption("-x")
                            req.addOption("--audio-format", audioFmt)
                            // Cover art and uploaded lyrics/subtitles are saved next to the audio; failures are warnings only.
                            req.addOption("--write-thumbnail")
                            req.addOption("--convert-thumbnails", "jpg")
                            req.addOption("--write-subs")
                            req.addOption("--sub-langs", "en.*,ar.*")
                            req.addOption("--convert-subs", "lrc")
                        } else if (subs != null && useSubs) {
                            // Video subtitles: written as .srt (kept), and embedded when the user chose that.
                            for ((flag, value) in Subs.options(subs, subSaveMode != 1)) {
                                if (value == null) req.addOption(flag) else req.addOption(flag, value)
                            }
                        }
                        try {
                            YoutubeDL.getInstance().execute(req, "vidgrab", onProg)
                            return
                        } catch (e: Exception) {
                            if (cancelRequested) throw e
                            // The saved info or the fast client may not work for this link (expired stream links,
                            // missing formats): fall back to the normal full read and retry the same selector.
                            if (infoFile != null) {
                                infoFile = null; InfoCache.drop(this, url)
                                tmpDir.deleteRecursively(); tmpDir.mkdirs()
                                ProgressBus.post(ProgressBus.State(true, 0f, "", phase = 0))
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
                if (cancelRequested) throw first
                // One retry on the nightly yt-dlp channel (YouTube changes fast).
                if (nightlyTried) throw first
                nightlyTried = true
                ProgressBus.post(ProgressBus.State(true, 0f, "", phase = 0))
                try {
                    Engine.update(this, nightly = true)
                } catch (_: Exception) {
                    throw first
                }
                tmpDir.deleteRecursively(); tmpDir.mkdirs()
                runWithFormatFallback()
            }

            val produced = tmpDir.listFiles()?.filter { !Covers.isSidecar(it) }?.maxByOrNull { it.lastModified() }
                ?: throw IllegalStateException("No output file produced")
            val savedName = copyToDownloads(produced)
            if (!audioOnly && subs != null) {
                var srts = tmpDir.listFiles()?.filter { it.extension.equals("srt", true) } ?: emptyList()
                var secondPass = false
                if (srts.isEmpty() && !cancelRequested) {
                    // The video came without subtitles. Try once more for the subtitles alone, with a fresh read of the link
                    // (the saved read may have old subtitle links), and keep what yt-dlp says about why it failed.
                    ProgressBus.post(ProgressBus.State(true, 0f, "", phase = 3))
                    try {
                        val req = YoutubeDLRequest(url)
                        Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
                        req.addOption("--no-playlist")
                        req.addOption("--skip-download")
                        for ((flag, value) in Subs.options(subs, false)) {
                            if (value == null) req.addOption(flag) else req.addOption(flag, value)
                        }
                        req.addOption("--sleep-subtitles", "2")
                        req.addOption("-o", "${tmpDir.absolutePath}/%(title)s.%(ext)s")
                        YoutubeDL.getInstance().execute(req, "vidgrab-subs") { _, _, line ->
                            if (ytLog.length < 6000 && line.isNotBlank()) ytLog.append(line.take(300)).append('\n')
                        }
                    } catch (e: Exception) {
                        if (ytLog.length < 6000) ytLog.append(e.message?.take(300) ?: "").append('\n')
                    }
                    srts = tmpDir.listFiles()?.filter { it.extension.equals("srt", true) } ?: emptyList()
                    secondPass = srts.isNotEmpty()
                }
                val langName = Subs.languageName(subs.lang)
                if (srts.isEmpty()) {
                    subsNote = " " + getString(subsFailReason(ytLog.toString()), langName)
                } else {
                    // Always keep the .srt when it was fetched alone, when the user wants a file, or when the container
                    // (webm) cannot hold the embedded track.
                    val keepSeparate = secondPass || subSaveMode != 0 || produced.extension.equals("webm", true)
                    if (keepSeparate) srts.forEach { try { copyToDownloads(it) } catch (_: Exception) {} }
                    subsNote = " " + getString(R.string.subs_saved, langName)
                }
            }
            if (audioOnly) Covers.saveSidecars(this, produced, savedName, tmpDir)
            tmpDir.deleteRecursively()
            return savedName
    }

    /** A plain reason for the subtitle result, from what yt-dlp printed. */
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
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, guessMime(file.name))
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/VidGrab")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create download entry")
        resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
        } ?: throw IllegalStateException("Could not write download")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return file.name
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
            acquire(60 * 60 * 1000L) // 1 hour max
        }
    }
}
