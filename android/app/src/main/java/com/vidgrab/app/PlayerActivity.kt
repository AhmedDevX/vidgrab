package com.vidgrab.app

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject

/** In-app player (Media3 ExoPlayer) for downloaded video and audio, and an
 *  image viewer. Nothing is handed to another app unless the user taps the
 *  fallback button after a playback error. Audio gets a custom control panel;
 *  video uses the standard Media3 controller. */
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_NAME = "name"
        const val EXTRA_MIME = "mime"
        const val EXTRA_QUEUE_URIS = "queue_uris"
        const val EXTRA_QUEUE_NAMES = "queue_names"
        const val EXTRA_QUEUE_INDEX = "queue_index"
        const val EXTRA_SEEK_MS = "seek_ms"
        val SPEEDS = floatArrayOf(1f, 1.25f, 1.5f, 2f, 0.75f)
        fun clock(ms: Long): String {
            val s = (ms.coerceAtLeast(0) / 1000).toInt()
            return "%d:%02d".format(s / 60, s % 60)
        }
    }

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null
    private var nameView: TextView? = null
    private var lyricLines: List<Covers.Line> = emptyList()
    private var lyricViews: List<TextView> = emptyList()
    private var lyricScroll: android.widget.ScrollView? = null
    private var lyricBox: LinearLayout? = null
    private var lyricIdx = -1
    private var queueUris: List<String> = emptyList()
    private var queueNames: List<String> = emptyList()
    private var queueIdx = -1

    private fun px(n: Int) = (n * resources.displayMetrics.density).toInt()

    private var panelRef: View? = null
    private var navRefresh: () -> Unit = {}
    private val history = mutableListOf<Int>()

    /** Switch to another video of the queue (next / previous / auto-advance). */
    private fun playAt(idx: Int, remember: Boolean) {
        val p = player ?: return
        if (idx < 0 || idx >= queueUris.size) return
        if (remember && queueIdx >= 0) history.add(queueIdx)
        queueIdx = idx
        val label = queueNames.getOrNull(idx) ?: ""
        nameView?.text = label
        PlaybackBridge.title = label
        PlaybackBridge.uri = queueUris[idx]
        PlaybackBridge.queueIdx = idx
        autoCaps = false
        p.setMediaItem(if (kindNow == FileKind.VIDEO) SubFiles.mediaItem(this, Uri.parse(queueUris[idx]), label)
            else MediaItem.fromUri(Uri.parse(queueUris[idx])))
        p.prepare()
        p.playWhenReady = true
        navRefresh()
    }

    private fun manualNext(): Int {
        if (queueIdx < 0) return -1
        if (playMode() == MODE_SHUFFLE) return nextIndex()
        return if (queueIdx + 1 < queueUris.size) queueIdx + 1 else -1
    }

    private fun manualPrev(): Int {
        if (queueIdx < 0) return -1
        if (history.isNotEmpty()) return history.removeAt(history.size - 1)
        return if (queueIdx - 1 >= 0) queueIdx - 1 else -1
    }

    /** Keeps the control panel compact: on a wide (landscape) screen it is a narrow bar in the middle, not the full width. */
    private fun fitPanel() {
        val v = panelRef ?: return
        val land = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val lp = v.layoutParams as FrameLayout.LayoutParams
        lp.width = if (land) px(460) else ViewGroup.LayoutParams.MATCH_PARENT
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.bottomMargin = if (land) px(10) else px(28)
        v.layoutParams = lp
    }

    private var kindNow = FileKind.VIDEO
    private var audioOnlyMode = false

    private fun backgroundAudio() = kindNow == FileKind.AUDIO || audioOnlyMode

    /** Audio (a song, or a video in audio-only mode) keeps playing in the background through a foreground service. */
    private fun syncService() {
        val p = player ?: return
        val svc = Intent(this, PlaybackService::class.java)
        if (backgroundAudio()) {
            if (p.isPlaying) try { androidx.core.content.ContextCompat.startForegroundService(this, svc) } catch (_: Exception) {}
        } else {
            stopService(svc)
        }
    }

    private val prefs by lazy { getSharedPreferences("vidgrab_settings", MODE_PRIVATE) }

    // ---- fullscreen: landscape + hidden system bars, back to portrait on exit

    private fun applyBars(landscape: Boolean) {
        if (playerView == null) return   // only the video screen goes immersive
        val c = androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
        if (landscape) {
            c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun toggleFullscreen() {
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (landscape) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            // Give the rotation time to finish, then hand control back to the phone's auto-rotate setting.
            handler.postDelayed({ requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }, 1200)
        } else {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyBars(newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        fitPanel()
    }

    // ---- play mode (video): repeat this one / in order / shuffle / play once

    private val MODE_REPEAT = 0
    private val MODE_ORDER = 1
    private val MODE_SHUFFLE = 2
    private val MODE_ONCE = 3
    private val shuffleLeft = mutableListOf<Int>()

    private fun playMode(): Int = when {
        prefs.getBoolean("loop_video", false) -> MODE_REPEAT
        !prefs.getBoolean("autoplay_next", true) -> MODE_ONCE
        prefs.getBoolean("play_shuffle", false) -> MODE_SHUFFLE
        else -> MODE_ORDER
    }

    private fun savePlayMode(m: Int) {
        prefs.edit()
            .putBoolean("loop_video", m == MODE_REPEAT)
            .putBoolean("autoplay_next", m == MODE_ORDER || m == MODE_SHUFFLE)
            .putBoolean("play_shuffle", m == MODE_SHUFFLE)
            .apply()
        shuffleLeft.clear()
    }

    /** The next queue index for the current mode, or -1 to stop. */
    private fun nextIndex(): Int {
        if (queueIdx < 0) return -1
        return when (playMode()) {
            MODE_ORDER -> if (queueIdx + 1 < queueUris.size) queueIdx + 1 else -1
            MODE_SHUFFLE -> {
                if (queueUris.size < 2) return -1
                if (shuffleLeft.isEmpty()) shuffleLeft.addAll((queueUris.indices).filter { it != queueIdx }.shuffled())
                shuffleLeft.removeAt(0)
            }
            else -> -1
        }
    }

    private fun glass(radius: Int) = GradientDrawable().apply {
        cornerRadius = radius * resources.displayMetrics.density
        setColor(0x24FFFFFF)
        setStroke(px(1), 0x44FFFFFF)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A track left playing in the mini-player is replaced by whatever this screen opens.
        PlaybackBridge.player?.let { try { it.pause(); it.release() } catch (_: Exception) { } }
        PlaybackBridge.player = null
        stopService(Intent(this, PlaybackService::class.java))
        val uri: Uri = intent.data ?: run { finish(); return }
        val kind = FileKind.valueOf(intent.getStringExtra(EXTRA_KIND) ?: "VIDEO")
        val name = intent.getStringExtra(EXTRA_NAME) ?: ""
        val mime = intent.getStringExtra(EXTRA_MIME)
        title = name
        val root = FrameLayout(this).apply { background = Ui.background(this@PlayerActivity) }
        setContentView(root)

        if (kind == FileKind.IMAGE) {
            root.setBackgroundColor(Color.BLACK)
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                try { setImageURI(uri) } catch (_: Exception) {}
            }
            root.addView(iv, FrameLayout.LayoutParams(-1, -1))
            root.addView(topBar(name), topBarParams())
            return
        }

        // Audio focus (pauses for calls), pause when headphones are unplugged, and keep the CPU awake for local playback.
        val p = ExoPlayer.Builder(this)
            .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder()
                .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .setContentType(if (kind == FileKind.AUDIO) androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC
                    else androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_LOCAL)
            .build()
        player = p
        kindNow = kind
        PlaybackBridge.player = p
        PlaybackBridge.title = name
        PlaybackBridge.uri = uri.toString()
        PlaybackBridge.kind = kind.name
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { syncService() }
        })
        val err = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(24), 0, px(24), 0)
            visibility = View.GONE
        }
        val msg = TextView(this).apply { setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        val open = Button(this).apply {
            text = getString(R.string.player_open_other)
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime ?: "*/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (_: Exception) {}
            }
        }
        err.addView(msg); err.addView(open)

        if (kind == FileKind.VIDEO) {
            root.setBackgroundColor(Color.BLACK)
            val pv = PlayerView(this).apply { useController = false; this.player = p }
            playerView = pv
            root.addView(pv, FrameLayout.LayoutParams(-1, -1))
            buildControls(root, p, name, video = true, pv = pv)
        } else {
            buildControls(root, p, name, video = false, pv = null)
        }
        root.addView(err, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val settings = getSharedPreferences("vidgrab_settings", MODE_PRIVATE)
        if (kind == FileKind.VIDEO || (kind == FileKind.AUDIO && intent.getStringArrayListExtra(EXTRA_QUEUE_URIS)?.isNotEmpty() == true)) {
            queueUris = intent.getStringArrayListExtra(EXTRA_QUEUE_URIS) ?: emptyList()
            queueNames = intent.getStringArrayListExtra(EXTRA_QUEUE_NAMES) ?: emptyList()
            queueIdx = intent.getIntExtra(EXTRA_QUEUE_INDEX, -1)
            PlaybackBridge.queueUris = queueUris
            PlaybackBridge.queueNames = queueNames
            PlaybackBridge.queueIdx = queueIdx
            // Repeat mode comes from the play mode (Settings > Player switches and the player's mode button).
            p.repeatMode = if (playMode() == MODE_REPEAT) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            navRefresh()
        }
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                // Auto-play next (Settings > Player). On by default; only videos opened from the Files list have a queue.
                val next = if (state == Player.STATE_ENDED && (kind == FileKind.VIDEO || kind == FileKind.AUDIO)) nextIndex() else -1
                if (next >= 0) playAt(next, true)
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // A skip from the playback notification moves the shared queue state; follow it here.
                if (PlaybackBridge.queueIdx != queueIdx && PlaybackBridge.queueUris.isNotEmpty()) {
                    queueUris = PlaybackBridge.queueUris
                    queueNames = PlaybackBridge.queueNames
                    queueIdx = PlaybackBridge.queueIdx
                    nameView?.text = PlaybackBridge.title
                    navRefresh()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                msg.text = getString(R.string.player_error, error.errorCodeName)
                err.visibility = View.VISIBLE
            }
        })
        p.setMediaItem(if (kind == FileKind.VIDEO) SubFiles.mediaItem(this, uri, name) else MediaItem.fromUri(uri))
        p.prepare()
        val seekMs = intent.getLongExtra(EXTRA_SEEK_MS, 0)
        if (seekMs > 0) p.seekTo(seekMs)
        p.playWhenReady = true
    }

    private var autoCaps = false

    /** Glass list of the caption tracks (the .srt files saved next to the video and any embedded ones), plus Off,
     *  fetch-on-demand (from the link remembered at download time), translation, and word lookup. */
    private fun showCaptionChooser(p: ExoPlayer) {
        val groups = p.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.length > 0 }
        val videoName = queueNames.getOrNull(queueIdx) ?: intent.getStringExtra(EXTRA_NAME)
        val noSaved = videoName != null && SubFiles.find(this, videoName).isEmpty()
        val canFetch = noSaved && videoName != null && !OrganizeStore.sourceUrl(this, videoName).isNullOrBlank()
        val msg = if (groups.isEmpty())
            getString(if (noSaved && !canFetch) R.string.cap_no_link else R.string.cap_none_yet) else null
        val parts = GlassDialog.build(this, getString(R.string.player_captions), msg, null, null, null, null)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun row(label: String, selected: Boolean, action: () -> Unit) {
            val r = QualityPicker.glassRow(this, R.drawable.ic_file, label, null)
            QualityPicker.setRowStyle(this, r, selected)
            r.setOnClickListener { parts.dialog.dismiss(); action() }
            col.addView(r)
        }
        row(getString(R.string.player_captions_off), groups.none { it.isSelected }) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true).build()
        }
        groups.forEachIndexed { i, g ->
            val f = g.getTrackFormat(0)
            val label = f.label ?: f.language?.let { Subs.languageName(it) } ?: getString(R.string.player_captions_n, i + 1)
            row(label, g.isSelected) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, 0)).build()
            }
        }
        // Translate the saved captions into any language, on the phone.
        val tr = QualityPicker.glassRow(this, R.drawable.ic_globe, getString(R.string.cap_translate), getString(R.string.cap_translate_sub))
        QualityPicker.setRowStyle(this, tr, true)
        tr.setOnClickListener { parts.dialog.dismiss(); startTranslate(p) }
        col.addView(tr)
        // No captions saved: fetch them once from the video's remembered link (internet needed this one time).
        if (canFetch) {
            val fr = QualityPicker.glassRow(this, R.drawable.ic_download, getString(R.string.cap_fetch), getString(R.string.cap_fetch_sub))
            QualityPicker.setRowStyle(this, fr, true)
            fr.setOnClickListener { parts.dialog.dismiss(); startFetch(p) }
            col.addView(fr)
        }
        // Offline word dictionary (Arabic, Egyptian and English).
        val dr = QualityPicker.glassRow(this, R.drawable.ic_search, getString(R.string.dict_title), getString(R.string.dict_hint_short))
        dr.setOnClickListener { parts.dialog.dismiss(); DictUi.show(this) }
        col.addView(dr)
        parts.body.addView(col)
        parts.dialog.show()
    }

    private var capFetchCancelled = false
    @Volatile private var capProcId: String? = null

    private fun cancelCapFetch() {
        capFetchCancelled = true
        capProcId?.let { try { YoutubeDL.getInstance().destroyProcessById(it) } catch (_: Exception) {} }
    }

    /** Captions on demand for a video with no saved .srt: read its remembered link, pick a language, fetch and save. */
    private fun startFetch(p: ExoPlayer) {
        val videoName = (queueNames.getOrNull(queueIdx) ?: intent.getStringExtra(EXTRA_NAME)) ?: return
        val uri = if (queueIdx >= 0 && queueIdx < queueUris.size) Uri.parse(queueUris[queueIdx]) else (intent.data ?: return)
        val url = OrganizeStore.sourceUrl(this, videoName)
        if (url.isNullOrBlank()) {
            GlassDialog.build(this, getString(R.string.cap_fetch), getString(R.string.cap_no_link),
                getString(android.R.string.ok), null, null, null, positiveIcon = R.drawable.ic_check).dialog.show()
            return
        }
        capFetchCancelled = false
        val parts = GlassDialog.build(this, getString(R.string.cap_working_title), getString(R.string.cap_fetch_reading),
            null, null, getString(android.R.string.cancel), { cancelCapFetch() }, cancelable = false)
        parts.dialog.show()
        Thread {
            val jsonLine = dumpJson(url)
            val info = jsonLine?.let { try { Subs.parse(JSONObject(it)) } catch (_: Exception) { null } }
            handler.post {
                try { parts.dialog.dismiss() } catch (_: Exception) {}
                if (isFinishing || isDestroyed || capFetchCancelled) return@post
                when {
                    info == null || jsonLine == null ->
                        android.widget.Toast.makeText(this, R.string.cap_fetch_fail, android.widget.Toast.LENGTH_LONG).show()
                    !info.any ->
                        GlassDialog.build(this, getString(R.string.cap_fetch), getString(R.string.cap_none_platform),
                            getString(android.R.string.ok), null, null, null, positiveIcon = R.drawable.ic_check).dialog.show()
                    else -> pickFetchLanguage(p, videoName, uri, url, jsonLine, info)
                }
            }
        }.start()
    }

    /** What to fetch, by the video's language: Arabic videos get their Arabic captions at once, English videos
     *  ask English or Arabic, and everything else gets the full chooser. */
    private fun pickFetchLanguage(p: ExoPlayer, videoName: String, uri: Uri, url: String, jsonLine: String, info: SubInfo) {
        val base = info.videoLang?.let { Subs.base(it) }
        val orig = Subs.originalFor(info)
        fun start(sel: SubSel, translateTo: String?) = fetchAndSave(p, videoName, uri, url, jsonLine, sel, translateTo)
        when {
            base == "ar" && orig != null -> start(orig, null)
            base == "en" && orig != null -> GlassMenu.show(this, getString(R.string.cap_fetch_title), listOf(
                GlassMenu.Entry(R.drawable.ic_file, Subs.languageName("en")) { start(orig, null) },
                GlassMenu.Entry(R.drawable.ic_globe, Subs.languageName("ar")) { start(orig, "ar") }))
            else -> {
                val entries = mutableListOf<GlassMenu.Entry>()
                if (orig != null) entries += GlassMenu.Entry(R.drawable.ic_file,
                    getString(R.string.cap_fetch_original, Subs.languageName(Subs.base(orig.lang)))) { start(orig, null) }
                entries += GlassMenu.Entry(R.drawable.ic_globe, Subs.languageName("ar")) {
                    val sel = resolveSel(info, "ar")
                    if (sel != null) start(sel, null) else if (orig != null) start(orig, "ar")
                }
                entries += GlassMenu.Entry(R.drawable.ic_globe, getString(R.string.cap_fetch_other)) {
                    GlassMenu.show(this, getString(R.string.cap_pick_lang), CaptionMaker.LANGS.map { code ->
                        GlassMenu.Entry(R.drawable.ic_globe, Subs.languageName(code)) {
                            val sel = resolveSel(info, code)
                            if (sel != null) start(sel, null) else if (orig != null) start(orig, code)
                        }
                    })
                }
                GlassMenu.show(this, getString(R.string.cap_fetch_title), entries)
            }
        }
    }

    /** A track the site really has for [target] (real first, then auto), or null. */
    private fun resolveSel(info: SubInfo, target: String): SubSel? {
        val t = Subs.base(target)
        info.real.firstOrNull { it.equals(target, true) || Subs.base(it) == t }?.let { return SubSel(SubKind.REAL, it) }
        info.autoOrig.firstOrNull { Subs.base(it) == t }?.let { return SubSel(SubKind.AUTO, it) }
        info.autoTranslated.firstOrNull { it.equals(target, true) || Subs.base(it) == t }?.let { return SubSel(SubKind.AUTO, it) }
        return null
    }

    /** Reads the video page with yt-dlp (no download) and returns the info JSON line. */
    private fun dumpJson(url: String): String? {
        fun read(fast: Boolean): String {
            val req = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
            if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
            req.addOption("--no-playlist")
            req.addOption("--socket-timeout", "20")
            req.addOption("--retries", "2")
            req.addOption("--extractor-retries", "1")
            req.addOption("--dump-json")
            val id = "caps-info-" + System.currentTimeMillis()
            capProcId = id
            return YoutubeDL.getInstance().execute(req, id) { _, _, _ -> }.out
        }
        return try {
            Engine.ensureInit(this)
            if (!Engine.ready) return null
            val fast = Engine.fastModeEnabled(this)
            val raw = try { read(fast) } catch (e: Exception) { if (fast) read(false) else throw e }
            raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                ?.also { try { InfoCache.save(this, url, it) } catch (_: Exception) {} }
        } catch (_: Exception) { null } finally { capProcId = null }
    }

    /** Fetches one caption track: direct from the info JSON (one small request), else a yt-dlp subs-only run. */
    private fun fetchTrackText(url: String, jsonLine: String, sel: SubSel): String? {
        try {
            CaptionMaker.fromInfoJson(JSONObject(jsonLine), sel.lang)?.let { return it }
        } catch (_: Exception) {}
        if (capFetchCancelled) return null
        val dir = java.io.File(cacheDir, "caps").apply { deleteRecursively(); mkdirs() }
        return try {
            val req = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(this)?.let { req.addOption(it.first, it.second) }
            req.addOption("--no-playlist")
            req.addOption("--skip-download")
            req.addOption("--socket-timeout", "20")
            req.addOption("--retries", "2")
            req.addOption("--extractor-retries", "1")
            for ((flag, value) in Subs.options(sel, false)) {
                if (value == null) req.addOption(flag) else req.addOption(flag, value)
            }
            req.addOption("-o", "${dir.absolutePath}/%(title).64B.%(ext)s")
            val id = "caps-" + System.currentTimeMillis()
            capProcId = id
            YoutubeDL.getInstance().execute(req, id) { _, _, _ -> }
            dir.listFiles()?.firstOrNull { it.extension.equals("srt", true) }?.readText()
        } catch (_: Exception) { null } finally {
            capProcId = null
            dir.deleteRecursively()
        }
    }

    /** Fetches [sel], translates it on the phone when [translateTo] is set, saves next to the video and shows it. */
    private fun fetchAndSave(p: ExoPlayer, videoName: String, uri: Uri, url: String, jsonLine: String, sel: SubSel, translateTo: String?) {
        capFetchCancelled = false
        val parts = GlassDialog.build(this, getString(R.string.cap_working_title), getString(R.string.cap_fetch_msg),
            null, null, getString(android.R.string.cancel), { cancelCapFetch() }, cancelable = false)
        parts.dialog.show()
        Thread {
            var srt = fetchTrackText(url, jsonLine, sel)
            var outLang = sel.lang
            var keptOriginal = false
            if (srt != null && translateTo != null && Subs.base(sel.lang) != translateTo) {
                val cues = CaptionMaker.parseSrt(srt)
                if (cues.isNotEmpty()) {
                    when (val res = CaptionMaker.translate(cues, Subs.base(sel.lang), translateTo) { capFetchCancelled }) {
                        is CaptionMaker.Result.Ok -> { srt = res.srt; outLang = translateTo }
                        else -> keptOriginal = true // translation failed: keep the original captions rather than nothing
                    }
                }
            }
            val safeLang = outLang.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val saved = srt?.let { CaptionMaker.save(this, videoName, safeLang, it) } ?: false
            val finalLang = outLang
            handler.post {
                try { parts.dialog.dismiss() } catch (_: Exception) {}
                if (isFinishing || isDestroyed || capFetchCancelled) return@post
                when {
                    saved && keptOriginal -> {
                        android.widget.Toast.makeText(this, R.string.cap_fetch_kept_original, android.widget.Toast.LENGTH_LONG).show()
                        reloadCaptions(p, videoName, uri, Subs.base(finalLang))
                    }
                    saved -> {
                        android.widget.Toast.makeText(this, getString(R.string.cap_done, Subs.languageName(finalLang)), android.widget.Toast.LENGTH_LONG).show()
                        reloadCaptions(p, videoName, uri, Subs.base(finalLang))
                    }
                    else -> android.widget.Toast.makeText(this, R.string.cap_fetch_fail, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private var translateCancelled = false

    /** Captions on demand: pick a language, translate the saved .srt on the phone, save it next to the video and show it. */
    private fun startTranslate(p: ExoPlayer) {
        val videoName = (queueNames.getOrNull(queueIdx) ?: intent.getStringExtra(EXTRA_NAME)) ?: return
        val uri = if (queueIdx >= 0 && queueIdx < queueUris.size) Uri.parse(queueUris[queueIdx]) else (intent.data ?: return)
        val found = SubFiles.find(this, videoName)
        if (found.isEmpty()) {
            GlassDialog.build(this, getString(R.string.cap_translate), getString(R.string.cap_no_source),
                getString(android.R.string.ok), null, null, null, positiveIcon = R.drawable.ic_check).dialog.show()
            return
        }
        // The caption file to translate: the original (auto) one when there is one, else the first.
        val src = found.firstOrNull { it.lang?.endsWith("-orig", true) == true } ?: found.first()
        val srcLangFile = src.lang?.let { Subs.base(it) }
        val have = found.mapNotNull { it.lang?.let { l -> Subs.base(l) } }.toSet()
        GlassMenu.show(this, getString(R.string.cap_pick_lang), CaptionMaker.LANGS.filter { it != srcLangFile }.map { code ->
            GlassMenu.Entry(R.drawable.ic_globe, Subs.languageName(code) + if (code in have) "  \u2713" else "") {
                if (code in have) reloadCaptions(p, videoName, uri, code)
                else runTranslate(p, videoName, uri, src, srcLangFile, code)
            }
        })
    }

    private fun runTranslate(p: ExoPlayer, videoName: String, uri: Uri, src: SubFiles.Found, srcLangFile: String?, target: String) {
        translateCancelled = false
        val parts = GlassDialog.build(this, getString(R.string.cap_working_title), getString(R.string.cap_working_msg),
            null, null, getString(android.R.string.cancel), { translateCancelled = true }, cancelable = false)
        parts.dialog.show()
        Thread {
            val raw = CaptionMaker.readText(this, src.uri)
            val cues = raw?.let { CaptionMaker.parseSrt(it) }.orEmpty()
            val result = if (cues.isEmpty()) CaptionMaker.Result.Failed else {
                val from = srcLangFile ?: CaptionMaker.guessLang(cues.take(30).joinToString(" ") { it.text })
                CaptionMaker.translate(cues, from, target) { translateCancelled }
            }
            val saved = (result as? CaptionMaker.Result.Ok)?.let { CaptionMaker.save(this, videoName, target, it.srt) } ?: false
            handler.post {
                try { parts.dialog.dismiss() } catch (_: Exception) {}
                if (isFinishing || isDestroyed || translateCancelled) return@post
                if (saved) {
                    android.widget.Toast.makeText(this, getString(R.string.cap_done, Subs.languageName(target)), android.widget.Toast.LENGTH_LONG).show()
                    reloadCaptions(p, videoName, uri, target)
                } else if (result is CaptionMaker.Result.NoNetwork) {
                    android.widget.Toast.makeText(this, R.string.cap_fail_net, android.widget.Toast.LENGTH_LONG).show()
                } else {
                    android.widget.Toast.makeText(this, R.string.cap_fail, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Puts the video back on screen at the same second, with the chosen caption language on. */
    private fun reloadCaptions(p: ExoPlayer, videoName: String, uri: Uri, lang: String) {
        val pos = p.currentPosition
        val wasPlaying = p.playWhenReady
        autoCaps = true
        p.setMediaItem(SubFiles.mediaItem(this, uri, videoName, lang), pos)
        p.prepare()
        p.playWhenReady = wasPlaying
    }

    private fun topBarParams() = FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        .apply { setMargins(px(14), px(40), px(14), 0) }

    private fun topBar(name: String): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glass(26)
            setPadding(px(8), px(6), px(8), px(6))
        }
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Color.WHITE)
            contentDescription = getString(android.R.string.cancel)
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(px(44), px(44)))
        bar.addView(TextView(this).apply {
            nameView = this
            text = name; maxLines = 1; textSize = 15f; paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            textDirection = View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(6); marginEnd = px(12) })
        return bar
    }

    private fun buildControls(root: FrameLayout, p: ExoPlayer, name: String, video: Boolean, pv: PlayerView?) {
        val top = topBar(name)
        root.addView(top, topBarParams())
        if (video && pv != null) {
            (top as LinearLayout).addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_expand); setColorFilter(Color.WHITE)
                setPadding(px(10), px(10), px(10), px(10))
                contentDescription = getString(R.string.player_fullscreen)
                setOnClickListener { toggleFullscreen() }
            }, LinearLayout.LayoutParams(px(44), px(44)))
        }
        if (video && pv != null) {
            // "Audio only": the same file keeps playing, the picture is switched off and the audio look is shown.
            val overlay = FrameLayout(this).apply {
                setBackgroundColor(0xFF1A1512.toInt()); visibility = View.GONE
            }
            overlay.addView(FrameLayout(this).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xFFD8BC92.toInt(), 0xFF8A6D4F.toInt(), 0xFFB98F6A.toInt())).apply { cornerRadius = px(40).toFloat() }
                addView(ImageView(this@PlayerActivity).apply { setImageResource(R.drawable.ic_note); setColorFilter(0xE6FFFFFF.toInt()) },
                    FrameLayout.LayoutParams(px(110), px(110), Gravity.CENTER))
            }, FrameLayout.LayoutParams(px(220), px(220), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = px(150) })
            overlay.addView(TextView(this).apply {
                text = name; textSize = 18f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
                setTextColor(Color.WHITE); maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                textDirection = View.TEXT_DIRECTION_LTR
            }, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { setMargins(px(28), px(390), px(28), 0) })
            root.addView(overlay, root.indexOfChild(pv) + 1, FrameLayout.LayoutParams(-1, -1))
            val toggle = ImageView(this).apply {
                setImageResource(R.drawable.ic_note); setColorFilter(Color.WHITE)
                setPadding(px(10), px(10), px(10), px(10))
                contentDescription = getString(R.string.player_audio_only)
                setOnClickListener {
                    audioOnlyMode = !audioOnlyMode
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, audioOnlyMode).build()
                    overlay.visibility = if (audioOnlyMode) View.VISIBLE else View.GONE
                    setColorFilter(if (audioOnlyMode) 0xFFD9BC90.toInt() else Color.WHITE)
                    syncService()
                }
            }
            (top as LinearLayout).addView(toggle, LinearLayout.LayoutParams(px(44), px(44)))
            // Captions: the .srt saved next to the video shows by itself; CC lets the user switch or turn them off.
            val cc = TextView(this).apply {
                text = "CC"; textSize = 13f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
                setTextColor(Color.WHITE); contentDescription = getString(R.string.player_captions)
                setOnClickListener { showCaptionChooser(p) }
            }
            top.addView(cc, LinearLayout.LayoutParams(px(44), px(44)))
            pv.subtitleView?.setFractionalTextSize(0.055f)
            p.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    val text = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.length > 0 }
                    // A video with embedded captions but no default flag: turn the first on once, the user can switch off.
                    if (!autoCaps && text.isNotEmpty()) {
                        autoCaps = true
                        if (text.none { it.isSelected }) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(text[0].mediaTrackGroup, 0)).build()
                    }
                    cc.setTextColor(if (text.any { it.isSelected }) 0xFFD9BC90.toInt() else Color.WHITE)
                    cc.alpha = if (text.isEmpty()) 0.45f else 1f
                }
            })
        }
        if (!video) buildCover(root, name)
        buildPanel(root, p, video, pv, top)
    }

    private fun buildCover(root: FrameLayout, name: String) {
        // Cover: our own artwork (rounded gradient tile with a note), no album-art extraction.
        val cover = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFD8BC92.toInt(), 0xFF8A6D4F.toInt(), 0xFFB98F6A.toInt())).apply { cornerRadius = px(40).toFloat() }
        }
        val uri = intent.data
        val art = if (uri != null) Covers.loadCover(this, uri, name, 900) else null
        if (art != null) {
            cover.clipToOutline = true
            cover.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(art) },
                FrameLayout.LayoutParams(-1, -1))
        } else {
            cover.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_note); setColorFilter(0xE6FFFFFF.toInt())
            }, FrameLayout.LayoutParams(px(120), px(120), Gravity.CENTER))
        }
        root.addView(cover, FrameLayout.LayoutParams(px(240), px(240), Gravity.CENTER_HORIZONTAL or Gravity.TOP)
            .apply { topMargin = px(150) })
        val title = TextView(this).apply {
            text = name; textSize = 18f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            textDirection = View.TEXT_DIRECTION_LTR
        }
        root.addView(title, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            .apply { setMargins(px(28), px(420), px(28), 0) })

        // Lyrics: synced if the text has [mm:ss] stamps, otherwise plain scrolling text.
        val text = if (uri != null) Covers.lyricsText(this, uri, name) else null
        lyricLines = if (text != null) Covers.parseLrc(text) else emptyList()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), px(8), px(8), px(8)) }
        fun lyricText(s: String, big: Boolean) = TextView(this).apply {
            this.text = s; textSize = if (big) 20f else 16f; gravity = Gravity.CENTER
            setTextColor(0x99FFFFFF.toInt()); setPadding(0, px(6), 0, px(6))
        }
        lyricViews = if (text == null) {
            box.addView(lyricText(getString(R.string.lyrics_none), false)); emptyList()
        } else if (lyricLines.isNotEmpty()) {
            lyricLines.map { l -> lyricText(l.text.ifEmpty { "..." }, true).also { box.addView(it) } }
        } else {
            box.addView(lyricText(text.trim(), false).apply { setTextColor(Color.WHITE) }); emptyList()
        }
        val scroll = android.widget.ScrollView(this).apply { visibility = View.GONE; addView(box) }
        lyricScroll = scroll; lyricBox = box
        root.addView(scroll, FrameLayout.LayoutParams(-1, px(340), Gravity.TOP).apply { setMargins(px(24), px(110), px(24), 0) })
        val pill = TextView(this).apply {
            this.text = getString(R.string.lyrics_btn); textSize = 14f; paint.isFakeBoldText = true
            setTextColor(Color.WHITE); background = glass(20)
            setPadding(px(22), px(8), px(22), px(8))
            setOnClickListener {
                val show = scroll.visibility != View.VISIBLE
                scroll.visibility = if (show) View.VISIBLE else View.GONE
                cover.visibility = if (show) View.GONE else View.VISIBLE
                title.visibility = if (show) View.GONE else View.VISIBLE
                this.text = getString(if (show) R.string.lyrics_cover else R.string.lyrics_btn)
                lyricIdx = -1
            }
        }
        root.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP)
            .apply { topMargin = px(480) })
    }

    /** Highlights the current synced line and keeps it in view. */
    private fun updateLyrics(posMs: Long) {
        if (lyricLines.isEmpty() || lyricScroll?.visibility != View.VISIBLE) return
        var idx = -1
        for (i in lyricLines.indices) if (lyricLines[i].ms <= posMs) idx = i else break
        if (idx == lyricIdx) return
        lyricIdx = idx
        lyricViews.forEachIndexed { i, v ->
            v.setTextColor(if (i == idx) Color.WHITE else 0x88FFFFFF.toInt())
            v.paint.isFakeBoldText = i == idx
        }
        if (idx >= 0) {
            val v = lyricViews[idx]
            lyricScroll?.smoothScrollTo(0, (v.top - px(120)).coerceAtLeast(0))
        }
    }

    private fun buildPanel(root: FrameLayout, p: ExoPlayer, video: Boolean, pv: PlayerView?, top: View) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = if (video) GradientDrawable().apply { cornerRadius = 30 * resources.displayMetrics.density; setColor(0xCC1A1512.toInt()); setStroke(px(1), 0x44FFFFFF) } else glass(30)
            setPadding(px(14), px(8), px(14), px(8))
        }
        // A thin seek bar with a small thumb.
        fun trackBar(c: Int) = GradientDrawable().apply { cornerRadius = px(2).toFloat(); setColor(c); setSize(0, px(3)) }
        val seek = SeekBar(this).apply {
            max = 1000
            val ld = android.graphics.drawable.LayerDrawable(arrayOf(
                trackBar(0x55FFFFFF),
                android.graphics.drawable.ClipDrawable(trackBar(0xFFD9BC90.toInt()), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)))
            ld.setId(0, android.R.id.background); ld.setId(1, android.R.id.progress)
            progressDrawable = ld
            thumb = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setSize(px(12), px(12)) }
            splitTrack = false
            setPadding(px(8), px(2), px(8), px(2))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        panel.addView(seek, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        val times = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        val cur = TextView(this).apply { setTextColor(0xFFE9DDD0.toInt()); textSize = 11f; text = "0:00" }
        val rem = TextView(this).apply { setTextColor(0xFFE9DDD0.toInt()); textSize = 11f; gravity = Gravity.END; text = "-0:00" }
        times.addView(cur, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(rem, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(times)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        var speedIdx = 0
        val speed = TextView(this).apply {
            text = "1x"; textSize = 13f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; contentDescription = getString(R.string.player_speed)
            setOnClickListener {
                speedIdx = (speedIdx + 1) % SPEEDS.size
                p.setPlaybackSpeed(SPEEDS[speedIdx])
                text = SPEEDS[speedIdx].toString().removeSuffix(".0") + "x"
            }
        }
        fun skip(dir: Int): View {
            val f = FrameLayout(this).apply {
                setOnClickListener { p.seekTo((p.currentPosition + dir * 10_000L).coerceIn(0, p.duration.coerceAtLeast(0))) }
            }
            f.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_replay); setColorFilter(Color.WHITE)
                scaleX = if (dir > 0) -1f else 1f
            }, FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER))
            f.addView(TextView(this).apply {
                text = "10"; textSize = 8f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { topMargin = px(2) })
            return f
        }
        val play = ImageView(this).apply {
            setImageResource(R.drawable.ic_pause); setColorFilter(0xFF2A1F14.toInt())
            setPadding(px(13), px(13), px(13), px(13))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFD9BC90.toInt(), 0xFFB98F6A.toInt())).apply { shape = GradientDrawable.OVAL }
            setOnClickListener { if (p.isPlaying) p.pause() else p.play() }
        }
        var repeat = p.repeatMode == Player.REPEAT_MODE_ONE
        val rep = ImageView(this).apply {
            setImageResource(R.drawable.ic_repeat)
            setColorFilter(if (repeat) 0xFFD9BC90.toInt() else 0x88FFFFFF.toInt())
            setPadding(px(6), px(6), px(6), px(6))
            setOnClickListener {
                repeat = !repeat
                p.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                setColorFilter(if (repeat) 0xFFD9BC90.toInt() else 0x88FFFFFF.toInt())
            }
        }
        fun navBtn(res: Int, desc: Int, pick: () -> Int): ImageView = ImageView(this).apply {
            setImageResource(res); setColorFilter(Color.WHITE)
            setPadding(px(7), px(7), px(7), px(7))
            contentDescription = getString(desc)
            setOnClickListener { val i = pick(); if (i >= 0) playAt(i, res == R.drawable.ic_next) }
        }
        controls.addView(speed, LinearLayout.LayoutParams(0, px(40), 1f))
        var prevBtn: ImageView? = null
        var nextBtn: ImageView? = null
        if (video) {
            prevBtn = navBtn(R.drawable.ic_prev, R.string.player_prev) { manualPrev() }
            controls.addView(prevBtn, LinearLayout.LayoutParams(0, px(40), 1f))
        }
        controls.addView(skip(-1), LinearLayout.LayoutParams(0, px(40), 1f))
        controls.addView(play, LinearLayout.LayoutParams(px(54), px(54)))
        controls.addView(skip(1), LinearLayout.LayoutParams(0, px(40), 1f))
        if (video) {
            nextBtn = navBtn(R.drawable.ic_next, R.string.player_next) { manualNext() }
            controls.addView(nextBtn, LinearLayout.LayoutParams(0, px(40), 1f))
            val pb = prevBtn!!; val nb = nextBtn!!
            navRefresh = {
                // Dimmed when there is nothing before / after in the list the video was opened from.
                pb.alpha = if (queueIdx > 0 || history.isNotEmpty()) 1f else 0.35f
                nb.alpha = if (queueIdx >= 0 && (queueIdx + 1 < queueUris.size || (playMode() == MODE_SHUFFLE && queueUris.size > 1))) 1f else 0.35f
            }
            navRefresh()
        }
        if (video) {
            val icons = intArrayOf(R.drawable.ic_repeat, R.drawable.ic_order, R.drawable.ic_shuffle, R.drawable.ic_once)
            val labels = intArrayOf(R.string.mode_repeat, R.string.mode_order, R.string.mode_shuffle, R.string.mode_once)
            val icon = ImageView(this).apply { setColorFilter(0xFFD9BC90.toInt()) }
            val label = TextView(this).apply { textSize = 8f; gravity = Gravity.CENTER; setTextColor(0xFFE9DDD0.toInt()); maxLines = 1 }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                isClickable = true; isFocusable = true
            }
            box.addView(icon, LinearLayout.LayoutParams(px(20), px(20)))
            box.addView(label, LinearLayout.LayoutParams(-2, -2))
            fun refreshMode() {
                val m = playMode()
                icon.setImageResource(icons[m]); label.setText(labels[m])
                box.contentDescription = getString(labels[m])
                p.repeatMode = if (m == MODE_REPEAT) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
            refreshMode()
            box.setOnClickListener { savePlayMode((playMode() + 1) % 4); refreshMode() }
            controls.addView(box, LinearLayout.LayoutParams(0, px(40), 1f))
        } else {
            controls.addView(rep, LinearLayout.LayoutParams(0, px(40), 1f))
        }
        panel.addView(controls, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
        root.addView(panel, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
            .apply { setMargins(px(14), 0, px(14), px(28)) })
        panelRef = panel
        fitPanel()

        var dragging = false
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                if (fromUser && p.duration > 0) p.seekTo(p.duration * v / 1000)
            }
            override fun onStartTrackingTouch(s: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar?) { dragging = false }
        })
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                play.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            }
        })
        val t = object : Runnable {
            override fun run() {
                val d = p.duration
                if (d > 0 && !dragging) {
                    seek.progress = (p.currentPosition * 1000 / d).toInt()
                    cur.text = clock(p.currentPosition)
                    rem.text = "-" + clock(d - p.currentPosition)
                }
                updateLyrics(p.currentPosition)
                handler.postDelayed(this, 500)
            }
        }
        ticker = t
        handler.post(t)
        if (video && pv != null) {
            val hide = Runnable { if (p.isPlaying) { panel.visibility = View.GONE; top.visibility = View.GONE } }
            fun show() {
                panel.visibility = View.VISIBLE; top.visibility = View.VISIBLE
                handler.removeCallbacks(hide); handler.postDelayed(hide, 3500)
            }
            // Double-tap the right half to skip forward 10 s, the left half to skip back 10 s (single tap still shows/hides the controls).
            fun indicator(side: Int, label: String): TextView = TextView(this).apply {
                text = label; textSize = 18f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(0x66000000); setStroke(px(1), 0x55FFFFFF)
                }
                alpha = 0f
                root.addView(this, FrameLayout.LayoutParams(px(96), px(96), side or Gravity.CENTER_VERTICAL).apply {
                    marginStart = px(40); marginEnd = px(40)
                })
            }
            val leftInd = indicator(Gravity.START, "")
            val rightInd = indicator(Gravity.END, "")
            var accum = 0
            var lastSkip = 0L
            fun flash(v: TextView, forward: Boolean) {
                val now = System.currentTimeMillis()
                accum = if (now - lastSkip < 900) accum + 10 else 10
                lastSkip = now
                v.text = if (forward) "$accum s \u25B6\u25B6" else "\u25C0\u25C0 $accum s"
                v.animate().cancel()
                v.scaleX = 0.8f; v.scaleY = 0.8f; v.alpha = 1f
                v.animate().scaleX(1f).scaleY(1f).setDuration(160).withEndAction {
                    v.animate().alpha(0f).setStartDelay(450).setDuration(250).start()
                }.start()
            }
            // Press and hold: play at 2x while the finger is down, back to the previous speed on release.
            val holdInd = TextView(this).apply {
                text = "2x \u25B6\u25B6"; textSize = 14f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
                setPadding(px(14), px(6), px(14), px(6)); background = glass(18)
                visibility = View.GONE
            }
            root.addView(holdInd, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(112) })
            var holding = false
            var holdPrev = 1f
            fun endHold() {
                if (!holding) return
                holding = false
                p.setPlaybackSpeed(holdPrev)
                holdInd.visibility = View.GONE
            }
            val gestures = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: android.view.MotionEvent) = true
                override fun onLongPress(e: android.view.MotionEvent) {
                    if (holding) return
                    holding = true
                    holdPrev = p.playbackParameters.speed
                    p.setPlaybackSpeed(2f)
                    holdInd.visibility = View.VISIBLE
                }
                // YouTube style: after a double-tap, every further single tap in quick succession skips again.
                override fun onSingleTapUp(e: android.view.MotionEvent): Boolean {
                    if (System.currentTimeMillis() - lastSkip < 700 && lastSkip != 0L) {
                        val forward = e.x > pv.width / 2f
                        val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                        p.seekTo((p.currentPosition + (if (forward) 10_000L else -10_000L)).coerceIn(0L, dur))
                        flash(if (forward) rightInd else leftInd, forward)
                        return true
                    }
                    return false
                }
                override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                    if (System.currentTimeMillis() - lastSkip < 900) return true
                    if (panel.visibility == View.VISIBLE) { panel.visibility = View.GONE; top.visibility = View.GONE } else show()
                    return true
                }
                override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                    val forward = e.x > pv.width / 2f
                    val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    p.seekTo((p.currentPosition + (if (forward) 10_000L else -10_000L)).coerceIn(0L, dur))
                    flash(if (forward) rightInd else leftInd, forward)
                    return true
                }
            })
            pv.setOnTouchListener { v, ev ->
                val handled = gestures.onTouchEvent(ev)
                if (ev.action == android.view.MotionEvent.ACTION_UP || ev.action == android.view.MotionEvent.ACTION_CANCEL) endHold()
                if (ev.action == android.view.MotionEvent.ACTION_UP) v.performClick()
                handled
            }
            p.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) show() else { panel.visibility = View.VISIBLE; top.visibility = View.VISIBLE } }
            })
            show()
        }
    }

    override fun onStart() {
        super.onStart()
        // Back on screen: the in-app controls take over from the notification.
        stopService(Intent(this, PlaybackService::class.java))
        AppLock.onStart(this)
    }

    override fun onBackPressed() {
        if (AppLock.locked()) { moveTaskToBack(true); return }
        super.onBackPressed()
    }

    override fun onStop() {
        super.onStop()
        AppLock.onStop(this)
        // Songs and audio-only video keep playing in the background (the service shows the notification); video pauses.
        if (!(backgroundAudio() && player?.isPlaying == true)) player?.pause()
    }

    override fun onDestroy() {
        ticker?.let { handler.removeCallbacks(it) }
        playerView?.player = null
        // Music (and audio-only video) keeps playing when the screen closes: the mini-player in the Player tab
        // and the background notification take over. Video stops with the screen as before.
        val keepPlaying = backgroundAudio() && player?.isPlaying == true
        if (!keepPlaying) {
            stopService(Intent(this, PlaybackService::class.java))
            PlaybackBridge.player = null
            player?.release()
        }
        player = null
        super.onDestroy()
    }
}
