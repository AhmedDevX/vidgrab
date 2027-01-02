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
import android.widget.Toast
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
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
        if (kindNow == FileKind.AUDIO) showTrack(Uri.parse(queueUris[idx]), label)
        refreshHeart()
        queueAdapter?.notifyDataSetChanged()
        p.setMediaItem(if (kindNow == FileKind.VIDEO) SubFiles.mediaItem(this, Uri.parse(queueUris[idx]), label)
            else MediaItem.fromUri(Uri.parse(queueUris[idx])))
        captionsOffByDefault(p)
        p.prepare()
        beginPlayback(p, queueUris[idx])
        navRefresh()
    }

    private var resumeDialog: android.app.Dialog? = null

    /** Starts playback. A video that was left part-way asks first: continue from that spot or start over. Songs just start. */
    private fun beginPlayback(p: ExoPlayer, uri: String) {
        PlayCounts.bump(this, uri)
        val pos = if (kindNow == FileKind.VIDEO) savedPos(uri) else 0L
        if (pos <= 5000L || isFinishing || isDestroyed) { p.playWhenReady = true; return }
        p.playWhenReady = false
        resumeDialog?.dismiss()
        val parts = GlassDialog.build(this, getString(R.string.resume_title), getString(R.string.resume_msg, clock(pos)),
            getString(R.string.resume_continue), { p.seekTo(pos); p.playWhenReady = true },
            getString(R.string.resume_restart), {
                try { prefs.edit().remove(posKey(uri)).apply() } catch (_: Exception) {}
                p.seekTo(0); p.playWhenReady = true
            },
            cancelable = false, positiveIcon = R.drawable.ic_play, negativeIcon = R.drawable.ic_replay)
        resumeDialog = parts.dialog
        parts.dialog.show()
    }

    // ---- video resume: the last spot of each video, kept between openings (songs keep starting from the top)
    private fun posKey(uri: String) = "vpos_" + Integer.toHexString(uri.hashCode())

    private fun currentUri(): String = queueUris.getOrNull(queueIdx) ?: ""

    private fun savedPos(uri: String): Long =
        prefs.getString(posKey(uri), null)?.substringBefore('|')?.toLongOrNull() ?: 0L

    private var lastPosUri = ""
    private var lastPosSave = 0L

    /** Keeps the current spot of the video being watched; the oldest entries are dropped when the list grows. */
    private fun rememberPos(p: ExoPlayer) {
        val uri = currentUri()
        if (uri.isEmpty()) return
        val pos = p.currentPosition
        val d = p.duration
        if (pos <= 5000L) return
        if (d > 0 && pos >= d - 5000L) {
            // Watched to the end: the next opening starts from the beginning.
            try { prefs.edit().remove(posKey(uri)).apply() } catch (_: Exception) {}
            return
        }
        if (uri == lastPosUri && Math.abs(pos - lastPosSave) < 2000L) return
        lastPosUri = uri; lastPosSave = pos
        try {
            val e = prefs.edit().putString(posKey(uri), "$pos|${System.currentTimeMillis()}")
            val mine = prefs.all.filterKeys { it.startsWith("vpos_") }
            if (mine.size > 40) mine.entries
                .sortedBy { (it.value as? String)?.substringAfter('|')?.toLongOrNull() ?: 0L }
                .take(mine.size - 40).forEach { e.remove(it.key) }
            e.apply()
        } catch (_: Exception) {}
    }

    private fun manualNext(): Int {
        if (queueIdx < 0) return -1
        if (playMode() == MODE_SHUFFLE) return nextIndex()
        return if (queueIdx + 1 < queueUris.size) queueIdx + 1 else if (playMode() == MODE_ALL && queueUris.isNotEmpty()) 0 else -1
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
    /** Playing, or about to (loading the next song): the background service must stay up through that gap. */
    private fun wantsToPlay(p: ExoPlayer) = p.isPlaying ||
        (p.playWhenReady && (p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_READY))

    private fun syncService() {
        val p = player ?: return
        val svc = Intent(this, PlaybackService::class.java)
        if (backgroundAudio()) {
            // Already running: it follows the player by itself. Starting it again from the background can be refused by Android.
            if (wantsToPlay(p) && !PlaybackBridge.serviceUp) try { androidx.core.content.ContextCompat.startForegroundService(this, svc) } catch (_: Exception) {}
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
    private val MODE_ALL = 4
    private val shuffleLeft = mutableListOf<Int>()

    private fun playMode(): Int = when {
        prefs.getBoolean("loop_video", false) -> MODE_REPEAT
        !prefs.getBoolean("autoplay_next", true) -> MODE_ONCE
        prefs.getBoolean("play_shuffle", false) -> MODE_SHUFFLE
        prefs.getBoolean("loop_all", false) -> MODE_ALL
        else -> MODE_ORDER
    }

    private fun savePlayMode(m: Int) {
        prefs.edit()
            .putBoolean("loop_video", m == MODE_REPEAT)
            .putBoolean("autoplay_next", m == MODE_ORDER || m == MODE_SHUFFLE || m == MODE_ALL)
            .putBoolean("play_shuffle", m == MODE_SHUFFLE)
            .putBoolean("loop_all", m == MODE_ALL)
            .apply()
        shuffleLeft.clear()
        // Shuffle really mixes the queue: the song playing now goes first, everything else in a fresh random order.
        if (m == MODE_SHUFFLE) shuffleQueue()
        // Any other mode puts the queue back in its list order (the song playing stays the current one).
        else if (PlaybackBridge.restoreNatural()) adoptBridgeQueue(true)
    }

    /** Take over the shared queue when it changed outside this screen (songs added to the queue, shuffle undone elsewhere). */
    private fun adoptBridgeQueue(force: Boolean = false) {
        if (player == null || PlaybackBridge.player !== player) return
        val u = PlaybackBridge.queueUris
        if (u.isEmpty()) return
        if (!force && u.size == queueUris.size && u == queueUris) return
        queueUris = u; queueNames = PlaybackBridge.queueNames; queueIdx = PlaybackBridge.queueIdx
        shuffleLeft.clear(); history.clear()
        queueAdapter?.notifyDataSetChanged()
        navRefresh()
    }

    private fun shuffleQueue() {
        if (queueIdx !in queueUris.indices || queueUris.size < 2) return
        PlaybackBridge.markNatural(queueUris, queueNames)
        val order = queueUris.indices.filter { it != queueIdx }.shuffled()
        val u = ArrayList<String>(); val n = ArrayList<String>()
        u.add(queueUris[queueIdx]); n.add(queueNames.getOrNull(queueIdx) ?: "")
        for (i in order) { u.add(queueUris[i]); n.add(queueNames.getOrNull(i) ?: "") }
        queueUris = u; queueNames = n; queueIdx = 0
        syncQueue()
        queueAdapter?.notifyDataSetChanged()
    }

    /** The next queue index for the current mode, or -1 to stop. */
    private fun nextIndex(): Int {
        if (queueIdx < 0) return -1
        return when (playMode()) {
            MODE_ORDER -> if (queueIdx + 1 < queueUris.size) queueIdx + 1 else -1
            MODE_ALL -> if (queueIdx + 1 < queueUris.size) queueIdx + 1 else 0
            MODE_SHUFFLE -> {
                if (queueUris.size < 2) return -1
                // The queue itself is already in random order: play it from top to bottom, then mix it again.
                if (queueIdx + 1 < queueUris.size) queueIdx + 1 else { shuffleQueue(); 1 }
            }
            else -> -1
        }
    }

    private fun glass(radius: Int) = GradientDrawable().apply {
        cornerRadius = radius * resources.displayMetrics.density
        setColor(0x24FFFFFF)
        setStroke(px(1), Ui.strokeMid(this@PlayerActivity))
    }

    /** The name the content provider reports for [uri], or null. Never throws: a foreign provider can refuse. */
    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Throwable) { null }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlaybackBridge.screenOpen = true
        PlaybackBridge.screenOwner = this
        getSharedPreferences("vidgrab_settings", MODE_PRIVATE).edit().putInt("boost_step", 0).putInt("fade_ms", 0).apply()
        val uri: Uri = intent.data ?: run { finish(); return }
        // Opened from inside the app the kind is passed explicitly. Opened by ANOTHER app (a file manager, a gallery,
        // "open with") there is no extra at all, so the kind comes from what the intent says the file is; without
        // this the screen would treat a song or a picture as a video.
        val kind = intent.getStringExtra(EXTRA_KIND)
            ?.let { runCatching { FileKind.valueOf(it) }.getOrNull() }
            ?: FileKind.of(uri.lastPathSegment ?: uri.toString(), intent.type)
        // Reopen from the mini-player of the same track: keep the playing instance, so the song never
        // pauses or re-buffers. Anything else replaces what is playing, as before.
        val reuse = kind != FileKind.IMAGE && intent.hasExtra(EXTRA_SEEK_MS) &&
            PlaybackBridge.player != null && PlaybackBridge.uri == uri.toString() && PlaybackBridge.kind == kind.name
        if (reuse) {
            // The previous screen's listeners are still on this shared player; swap them for this screen's.
            PlaybackBridge.screenListeners.forEach { l -> try { PlaybackBridge.player?.removeListener(l) } catch (_: Exception) { } }
            PlaybackBridge.screenListeners.clear()
            // The boost display starts at zero each time the screen opens; drop last session's gain with it.
            try { PlaybackBridge.loud?.release() } catch (_: Exception) { }
            PlaybackBridge.loud = null
        } else {
            // A track left playing in the mini-player is replaced by whatever this screen opens.
            PlaybackBridge.player?.let { try { it.pause(); it.release() } catch (_: Exception) { } }
            PlaybackBridge.player = null
            PlaybackBridge.screenListeners.clear()
            stopService(Intent(this, PlaybackService::class.java))
        }
        // A file handed over by another app has no name extra: take the one the provider reports, or the last
        // path segment, so the title and the queue are not blank.
        val name = intent.getStringExtra(EXTRA_NAME)
            ?: displayName(uri)?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: ""
        val mime = intent.getStringExtra(EXTRA_MIME)
        title = name
        val root = FrameLayout(this).apply { background = Ui.background(this@PlayerActivity) }
        setContentView(root)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC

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
        val p = PlaybackBridge.player.takeIf { reuse } ?: ExoPlayer.Builder(this)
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
        val screenL1 = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { syncService(); applyKeepScreen() }
            override fun onAudioSessionIdChanged(audioSessionId: Int) { applyEffects(p); if (viz != null) { stopViz(); startViz() } }
        }
        p.addListener(screenL1)
        PlaybackBridge.screenListeners += screenL1
        applyEffects(p)
        startFade()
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
            startPlayLog(p)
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
            if (!intent.hasExtra(EXTRA_SEEK_MS)) { PlaybackBridge.naturalUris = null; PlaybackBridge.naturalNames = null }
            // Reopened from the mini-player while shuffle is off: the queue goes back to its list order.
            else if (playMode() != MODE_SHUFFLE && PlaybackBridge.restoreNatural()) adoptBridgeQueue(true)
            // Shuffle already on when a list is opened: mix it now (a reopen from the mini-player keeps its queue as it was).
            if (playMode() == MODE_SHUFFLE && !intent.hasExtra(EXTRA_SEEK_MS)) shuffleQueue()
            // Repeat mode comes from the play mode (Settings > Player switches and the player's mode button).
            p.repeatMode = if (playMode() == MODE_REPEAT) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            navRefresh()
        }
        val screenL2 = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                applyKeepScreen()
                // Auto-play next (Settings > Player). On by default; only videos opened from the Files list have a queue.
                if (state == Player.STATE_ENDED) adoptBridgeQueue()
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
                    if (kindNow == FileKind.AUDIO) showTrack(Uri.parse(queueUris[queueIdx]), PlaybackBridge.title)
                    face?.setQueue(queueNames, queueIdx)
                    refreshHeart()
                    queueAdapter?.notifyDataSetChanged()
                    navRefresh()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                msg.text = getString(R.string.player_error, error.errorCodeName)
                err.visibility = View.VISIBLE
            }
        }
        p.addListener(screenL2)
        PlaybackBridge.screenListeners += screenL2
        if (!reuse) {
            p.setMediaItem(if (kind == FileKind.VIDEO) SubFiles.mediaItem(this, uri, name) else MediaItem.fromUri(uri))
            captionsOffByDefault(p)
            p.prepare()
            val seekMs = intent.getLongExtra(EXTRA_SEEK_MS, 0)
            if (seekMs > 0) { p.seekTo(seekMs); p.playWhenReady = true }
            else beginPlayback(p, uri.toString())
        }
    }

    private var autoCaps = false

    // ---- play diagnostics --------------------------------------------------------------------------------------
    /** One line every ten seconds of video playback, in Download/VidGrab/wagha-play.txt next to the download log:
     *  where the player is, the frames it dropped, and how far behind its own presentation time the video renderer
     *  is (media3 reports that as a running total). A picture held back by a fixed pipeline delay keeps that number
     *  flat; a renderer that cannot keep up makes it climb with the position, and a sound that runs away from the
     *  picture shows up as dropped frames and a climbing offset rather than as lag. Which of the two it is decides
     *  whether the fix belongs in the app or on the device, so it is measured instead of argued about. */
    private val playLog = StringBuilder()
    private var playDropped = 0L
    private var playOffsetUs = 0L
    private var playOffsetFrames = 0L
    private var playLogging = false
    private val playHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun startPlayLog(p: ExoPlayer) {
        if (playLogging) return
        playLogging = true
        try {
            p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onDroppedVideoFrames(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    droppedFrames: Int, elapsedMs: Long,
                ) { playDropped += droppedFrames }

                override fun onVideoFrameProcessingOffset(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    totalProcessingOffsetUs: Long, frameCount: Int,
                ) { playOffsetUs = totalProcessingOffsetUs; playOffsetFrames += frameCount }
            })
        } catch (_: Throwable) {}
        playLog.setLength(0)
        playLog.append("written ").append(CrashLog.now()).append(" by WAGHA ")
            .append(CrashLog.appVersion(this)).append('\n')
        val tick = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                try {
                    if (p.isPlaying) {
                        val formats = p.currentTracks.groups.mapNotNull { g ->
                            if (g.length <= 0) return@mapNotNull null
                            val f = g.getTrackFormat(0)
                            when (g.type) {
                                androidx.media3.common.C.TRACK_TYPE_VIDEO ->
                                    "v=" + f.codecs + " " + f.width + "x" + f.height + " " + f.frameRate + "fps"
                                androidx.media3.common.C.TRACK_TYPE_AUDIO ->
                                    "a=" + f.codecs + " " + f.sampleRate + "Hz/" + f.channelCount + "ch"
                                else -> null
                            }
                        }.joinToString(" ")
                        val avg = if (playOffsetFrames > 0) playOffsetUs / playOffsetFrames / 1000 else 0L
                        playLog.append("pos=").append(p.currentPosition / 1000).append('s')
                            .append(" dropped=").append(playDropped)
                            .append(" behind=").append(playOffsetUs / 1000).append("ms")
                            .append(" frames=").append(playOffsetFrames)
                            .append(" avgBehind=").append(avg).append("ms")
                            .append(" speed=").append(p.playbackParameters.speed)
                            .append(' ').append(formats).append('\n')
                        savePlayLog()
                    }
                } catch (_: Throwable) {}
                playHandler.postDelayed(this, 10_000)
            }
        }
        playHandler.postDelayed(tick, 10_000)
    }

    private fun savePlayLog() {
        try {
            if (playLog.length < 16) return
            CrashLog.saveNamed(this, "wagha-play.txt", playLog.toString() + "\n" + CrashLog.deviceInfo(this))
        } catch (_: Throwable) {}
    }

    /** Saved captions stay attached to the video but are not shown until the user picks one with CC. */
    private fun captionsOffByDefault(p: ExoPlayer) {
        if (SubFiles.showAuto(this)) return   // the user chose "Show subtitles automatically"
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true).build()
    }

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
            Engine.cacheDirOption(this).let { req.addOption(it.first, it.second) }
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
            var usedFast = fast
            val raw = try { read(fast) } catch (e: Exception) { if (fast) { usedFast = false; read(false) } else throw e }
            raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                ?.also { try { InfoCache.save(this, url, it, usedFast) } catch (_: Exception) {} }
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
        // The user just asked for these captions, so they are shown (the chosen language is marked default).
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false).build()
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
        val pill = topBar(name)
        val top: View = if (video && pv != null) LinearLayout(this).apply {
            // Reference layout: a pill with the back chevron and the title, and a separate round three-dots button.
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(pill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageView(this@PlayerActivity).apply {
                setImageResource(R.drawable.ic_more); setColorFilter(Color.WHITE)
                setPadding(px(14), px(14), px(14), px(14))
                background = glass(28)
                contentDescription = getString(R.string.video_more)
                setOnClickListener { showVideoSheet(p) }
            }, LinearLayout.LayoutParams(px(56), px(56)).apply { marginStart = px(10) })
        } else pill
        root.addView(top, topBarParams())
        topRef = top   // songs too: the lyrics motion and guard hide this bar through topRef
        if (video && pv != null) {
            // "Audio only": the same file keeps playing, the picture is switched off and the audio look is shown.
            val overlay = FrameLayout(this).apply {
                setBackgroundColor(Ui.deepBg(this@PlayerActivity)); visibility = View.GONE
            }
            overlay.addView(FrameLayout(this).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Ui.goldTop(this@PlayerActivity), Ui.goldDeeper(this@PlayerActivity), Ui.goldDeep(this@PlayerActivity))).apply { cornerRadius = px(40).toFloat() }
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
            audioOnlyAction = {
                audioOnlyMode = !audioOnlyMode
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, audioOnlyMode).build()
                overlay.visibility = if (audioOnlyMode) View.VISIBLE else View.GONE
                audioOnlyBtn?.setColorFilter(if (audioOnlyMode) Ui.gold(this@PlayerActivity) else Color.WHITE)
                syncService()
            }
            pv.subtitleView?.setFractionalTextSize(0.055f)
            topRef = top
            p.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    val text = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.length > 0 }
                    // Captions are only switched on here when "Show subtitles automatically" is on; otherwise the user uses CC.
                    if (!autoCaps && text.isNotEmpty()) {
                        autoCaps = true
                        if (SubFiles.showAuto(this@PlayerActivity) && text.none { it.isSelected }) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(text[0].mediaTrackGroup, 0)).build()
                    }
                }
            })
        }
        if (!video) {
            buildCover(root, name)
            // Shape 0 is the built-in layout: it is left exactly as it was, so a phone that never picked a
            // shape sees the player it already knows.
            if (Skin.shape(this) >= 1) addFace(root, name)
        }
        buildPanel(root, p, video, pv, top)
        if (face != null) hideClassicForFace()
    }

    private var face: PlayerFace? = null

    /** The chosen shape, laid over the player. Playback stays with the activity and the service. */
    private fun addFace(root: FrameLayout, name: String) {
        val f = PlayerFace(this, Skin.shape(this), name)
        f.onBack = { if (!f.closeLyricsIfOpen()) finish() }
        f.onPlayPause = { PlaybackBridge.player?.let { if (it.isPlaying) it.pause() else it.play() } }
        f.onSeek = { frac ->
            PlaybackBridge.player?.let { p -> if (p.duration > 0) p.seekTo((p.duration * frac).toLong()) }
        }
        f.onNext = { manualNext() }
        f.onPrev = { manualPrev() }
        f.onMore = { showSongMenu() }
        f.onQueue = { showQueue() }
        f.onPlayAt = { i -> playAt(i, true) }
        f.onShuffle = { toggleShuffleFromFace() }
        f.onCycleMode = { cycleModeFromFace() }
        face = f
        f.setModes(playMode() == MODE_SHUFFLE, playMode())
        f.setQueue(queueNames, queueIdx)
        f.setLyrics(lyricLines)
        root.addView(f.view, FrameLayout.LayoutParams(-1, -1))
    }

    /** The face is the whole screen for songs: the built-in cover, title, icons and panel would draw over it. */
    private fun hideClassicForFace() {
        for (v in listOfNotNull(coverBox, titleTv, iconRowView, topRef, panelRef)) v.visibility = View.GONE
    }

    /** The face's shuffle button runs the panel's own switch, so the two can never disagree. */
    private fun toggleShuffleFromFace() {
        val on = playMode() != MODE_SHUFFLE
        savePlayMode(if (on) MODE_SHUFFLE else MODE_ORDER)
        modeRefresh()
        face?.setModes(playMode() == MODE_SHUFFLE, playMode())
    }

    /** The face's mode button runs the same five-way cycle the panel's button does. */
    private fun cycleModeFromFace() {
        val cycle = intArrayOf(MODE_ORDER, MODE_ALL, MODE_REPEAT, MODE_SHUFFLE, MODE_ONCE)
        savePlayMode(cycle[(cycle.indexOf(playMode()) + 1) % cycle.size])
        modeRefresh()
        face?.setModes(playMode() == MODE_SHUFFLE, playMode())
    }

    private fun buildCover(root: FrameLayout, name: String) {
        // Cover: our own artwork (rounded gradient tile with a note), no album-art extraction.
        val cover = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Ui.goldTop(this@PlayerActivity), Ui.goldDeeper(this@PlayerActivity), Ui.goldDeep(this@PlayerActivity))).apply { cornerRadius = px(40).toFloat() }
        }
        coverBox = cover
        rootView = root
        root.addView(cover, FrameLayout.LayoutParams(-1, px(224), Gravity.TOP).apply { setMargins(px(64), px(84), px(64), 0) })
        val title = TextView(this).apply {
            text = name; textSize = 22f; paint.isFakeBoldText = true; gravity = Gravity.START
            setTextColor(Ui.gold(this@PlayerActivity)); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_LTR
        }
        root.addView(title, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            .apply { setMargins(px(36), px(324), px(36), 0) })

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, pu(60f)) }
        titleTv = title
        title.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitLyrics() }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitLyrics() }
        // Lyrics open and no motion running: the big player (top bar, cover, title, controls) must never show over the lyrics header.
        root.viewTreeObserver.addOnPreDrawListener {
            if (lyricsOn && !morphBusy && (topRef?.visibility == View.VISIBLE || panelRef?.visibility == View.VISIBLE ||
                    coverBox?.visibility == View.VISIBLE || titleTv?.visibility == View.VISIBLE)) { morphViews(View.GONE); false } else true
        }
        // Lyrics view, laid out like the reference: a compact header (small cover, title, subtitle, thin progress,
        // play button) above a rounded-top sheet with a grabber, the words in the middle and two round actions below.
        // Every size below is measured from the reference photo (575 px wide) and scaled by the screen width: pu(n) = n photo px.
        val head = FrameLayout(this).apply { visibility = View.GONE }
        val miniCover = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Ui.goldTop(this@PlayerActivity), Ui.goldDeeper(this@PlayerActivity))).apply { cornerRadius = pu(25f).toFloat() }
            clipToOutline = true
            addView(ImageView(this@PlayerActivity).apply { setImageResource(R.drawable.ic_note); setColorFilter(0xCCFFFFFF.toInt()) },
                FrameLayout.LayoutParams(pu(40f), pu(40f), Gravity.CENTER))
        }
        // The song's real cover, drawn square (centre crop) at the small size, over the gold tile. Never a squeezed copy of the big cover.
        val miniArt = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        miniCover.addView(miniArt, FrameLayout.LayoutParams(-1, -1))
        lyricMiniArt = miniArt
        head.addView(miniCover, FrameLayout.LayoutParams(pu(103f), pu(102f), Gravity.TOP or Gravity.LEFT).apply { leftMargin = pu(25f) })
        lyricHeadTitle = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pu(25.3f).toFloat()); paint.isFakeBoldText = true; setTextColor(Color.WHITE); maxLines = 1
            includeFontPadding = false; gravity = Gravity.CENTER_VERTICAL or Gravity.START
            ellipsize = android.text.TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG; textAlignment = View.TEXT_ALIGNMENT_TEXT_START
        }
        head.addView(lyricHeadTitle, FrameLayout.LayoutParams(pu(303f), pu(38f), Gravity.TOP or Gravity.LEFT).apply { leftMargin = pu(153f) })
        lyricHeadSub = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pu(17.7f).toFloat()); setTextColor(Ui.lyricSub(this@PlayerActivity)); maxLines = 1
            includeFontPadding = false; gravity = Gravity.CENTER_VERTICAL or Gravity.START
            ellipsize = android.text.TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG; textAlignment = View.TEXT_ALIGNMENT_TEXT_START
        }
        head.addView(lyricHeadSub, FrameLayout.LayoutParams(pu(303f), pu(24f), Gravity.TOP or Gravity.LEFT).apply { leftMargin = pu(153f); topMargin = pu(38f) })
        lyricHeadBar = GlowProgress(this)
        head.addView(lyricHeadBar, FrameLayout.LayoutParams(pu(384f), pu(5f), Gravity.TOP or Gravity.LEFT).apply { leftMargin = pu(153f); topMargin = pu(84f) })
        lyricHeadPlay = ImageView(this).apply {
            setImageResource(R.drawable.ic_pause); setColorFilter(Ui.playerInk(this@PlayerActivity))
            contentDescription = getString(R.string.player_fullscreen)
            setOnClickListener { val pl = player ?: return@setOnClickListener; if (pl.isPlaying) pl.pause() else pl.play() }
        }
        head.addView(lyricHeadPlay, FrameLayout.LayoutParams(pu(46f), pu(46f), Gravity.TOP or Gravity.LEFT).apply { leftMargin = pu(503f); topMargin = pu(4f) })
        // Lyrics view: this compact header sits on top (the top bar is hidden then) and tapping it goes back to the cover.
        lyricHead = head
        head.setOnClickListener { lyricsToggle() }
        root.addView(head, FrameLayout.LayoutParams(-1, pu(102f), Gravity.TOP).apply { topMargin = ph(88f) })

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(pu(36f).toFloat(), pu(36f).toFloat(), pu(36f).toFloat(), pu(36f).toFloat(), 0f, 0f, 0f, 0f)
                setColor(Ui.coverOverlay(this@PlayerActivity)); setStroke(px(1), Ui.surfaceSoft(this@PlayerActivity))
            }
            setPadding(px(12), px(8), px(12), px(14))
        }
        // The small grabber at the top centre.
        // In the reference the grabber is a shallow chevron (57 x 12 photo px).
        val chevron = object : View(this) {
            private val pt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND; color = Ui.strokeMid(this@PlayerActivity)
            }
            override fun onDraw(c: android.graphics.Canvas) {
                pt.strokeWidth = pu(4f).toFloat()
                val w = width.toFloat(); val h = height.toFloat(); val m = pt.strokeWidth / 2
                c.drawLine(m, m, w / 2, h - m, pt); c.drawLine(w / 2, h - m, w - m, m, pt)
            }
        }
        sheet.addView(chevron, LinearLayout.LayoutParams(pu(57f), pu(13f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = pu(23f) })
        // Title row: "Lyrics" on the left, edit and delete on the right.
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(TextView(this).apply {
            text = getString(R.string.lyrics_btn); setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pu(31.4f).toFloat())
            paint.isFakeBoldText = true; setTextColor(Color.WHITE); includeFontPadding = false
            textDirection = View.TEXT_DIRECTION_LTR; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, -2, 1f))
        fun titleIcon(res: Int, desc: Int, go: () -> Unit) = ImageView(this).apply {
            setImageResource(res); setColorFilter(Ui.playerIcon(this@PlayerActivity)); setPadding(0, 0, 0, 0)
            contentDescription = getString(desc); setOnClickListener { go() }; Press.apply(this, true)
        }
        // Auto-scroll for plain lyrics: a small play icon, gold when on.
        val autoBtn = titleIcon(R.drawable.ic_play, R.string.lyrics_autoscroll) {
            val on = !prefs.getBoolean("lyrics_autoscroll", true)
            prefs.edit().putBoolean("lyrics_autoscroll", on).apply()
            lyricAutoBtn?.let { (it as ImageView).setColorFilter(if (on) Ui.gold(this) else Ui.dimWhite(this@PlayerActivity)) }
        }
        lyricAutoBtn = autoBtn
        titleRow.addView(autoBtn, LinearLayout.LayoutParams(pu(30f), pu(30f)).apply { marginEnd = pu(30f) })
        titleRow.addView(titleIcon(R.drawable.ic_edit, R.string.lyrics_edit) { editLyricsHere(null) },
            LinearLayout.LayoutParams(pu(34f), pu(34f)).apply { marginEnd = pu(34f) })
        val trash = titleIcon(R.drawable.ic_trash, R.string.lyrics_delete) { confirmDeleteLyrics() }
        lyricTrashBtn = trash
        titleRow.addView(trash, LinearLayout.LayoutParams(pu(36f), pu(34f)).apply { marginEnd = -pu(5f) })
        // Title row centre 304 photo px; the sheet top is at 214 and the chevron ends at about 250.
        sheet.addView(titleRow, LinearLayout.LayoutParams(-1, pu(48f)).apply { topMargin = pu(30f) })
        val scroll = android.widget.ScrollView(this).apply {
            clipToOutline = true; addView(box)
            // Dragging the lyrics pauses the automatic follow for a few seconds so the reader is not pulled away.
            setOnTouchListener { _, _ -> lyricTouchUntil = android.os.SystemClock.uptimeMillis() + 4000L; false }
        }
        lyricScroll = scroll; lyricBox = box
        val emptyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            addView(ImageView(this@PlayerActivity).apply { setImageResource(R.drawable.ic_note); setColorFilter(Ui.strokeSoft(this@PlayerActivity)) },
                LinearLayout.LayoutParams(px(68), px(68)))
            addView(TextView(this@PlayerActivity).apply {
                text = getString(R.string.lyrics_none); textSize = 14f; setTextColor(Ui.dimWhite(this@PlayerActivity)); gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(14) })
        }
        lyricEmpty = emptyBox
        val middle = FrameLayout(this)
        middle.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        middle.addView(emptyBox, FrameLayout.LayoutParams(-1, -1))
        sheet.addView(middle, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = pu(39f) })
        // Round actions at the bottom: add or edit (outlined) and search (filled).
        fun roundBtn(icon: Int, filled: Boolean, desc: Int, go: () -> Unit) = FrameLayout(this).apply {
            isClickable = true; isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (filled) setColor(Ui.playerInk(this@PlayerActivity)) else { setColor(0x00000000); setStroke(px(1), Ui.strokeDim(this@PlayerActivity)) }
            }
            contentDescription = getString(desc)
            addView(ImageView(this@PlayerActivity).apply {
                setImageResource(icon); setColorFilter(if (filled) Ui.deepBg(this@PlayerActivity) else Color.WHITE)
                setPadding(px(13), px(13), px(13), px(13))
            }, FrameLayout.LayoutParams(-1, -1))
            setOnClickListener { go() }
            Press.apply(this)
        }
        val addBtn = roundBtn(R.drawable.ic_note, false, R.string.lyrics_edit) { editLyricsHere(null) }
        val findBtn = roundBtn(R.drawable.ic_search, true, R.string.lyrics_search_btn) { searchLyricsWeb() }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        lyricActions = actions
        actions.addView(addBtn, LinearLayout.LayoutParams(px(54), px(54)).apply { marginEnd = px(18) })
        actions.addView(findBtn, LinearLayout.LayoutParams(px(54), px(54)).apply { marginEnd = px(18) })
        actions.addView(roundBtn(R.drawable.ic_download, true, R.string.lyrics_online_btn) { fetchLyricsOnline(false) }, LinearLayout.LayoutParams(px(54), px(54)))
        sheet.addView(actions, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(10) })
        lyricSheetBox = sheet
        showTrack(intent.data, name)
        root.addView(sheet, FrameLayout.LayoutParams(-1, -1).apply { setMargins(px(14), px(112), px(14), px(96)) })
        val heart = ImageView(this).apply {
            setImageResource(R.drawable.ic_heart); setPadding(px(9), px(9), px(9), px(9))
            contentDescription = getString(R.string.fav_add)
            setOnClickListener { toggleHeart() }
        }
        heartView = heart
        Press.apply(heart, true)
        val heartFx = com.vidgrab.app.motion.LiquidHeart(this, Ui.gold(this))
        heartFxView = heartFx
        val heartBox = FrameLayout(this).apply {
            clipChildren = false
            addView(heart, FrameLayout.LayoutParams(px(42), px(42)))
            addView(heartFx, FrameLayout.LayoutParams(px(42), px(42)))
        }
        val more = ImageView(this).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(Color.WHITE); setPadding(px(9), px(9), px(9), px(9))
            contentDescription = getString(R.string.song_options)
            setOnClickListener { showSongMenu() }
        }
        Press.apply(more, true)
        val iconRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        iconRow.addView(heartBox, LinearLayout.LayoutParams(px(42), px(42)))
        iconRow.addView(more, LinearLayout.LayoutParams(px(42), px(42)))
        root.addView(iconRow, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply { topMargin = px(392); marginEnd = px(28) })
        iconRowView = iconRow
        refreshHeart()
    }

    private var iconRowView: View? = null
    /** One reference-photo pixel (the photo is 575 px wide) in real pixels on this screen. */
    private fun pu(n: Float) = (n * resources.displayMetrics.widthPixels / 575f).toInt()
    /** A vertical position in the photo, measured from the bottom of its status bar (about 70 photo px). */
    private fun ph(y: Float) = pu(y - 70f)
    private var lyricTrashBtn: View? = null
    private var lyricAutoBtn: View? = null
    private var lyricActions: View? = null
    private var lyricsOn = false

    /** Keeps the lyrics sheet (and heart / more, which sit on its bottom edge) above the real height of the controls panel. */
    private fun fitLyrics() {
        val panel = panelRef ?: return
        val sh = lyricSheetBox ?: return
        if (panel.height <= 0) return
        // In lyrics view the big player is hidden and the sheet uses the whole page.
        val bottom = if (lyricsOn) px(20) else panel.height + px(28) + px(10)
        // Lyrics view: the sheet runs edge to edge and down to the bottom of the screen (rounded only at the top).
        (sh.layoutParams as? FrameLayout.LayoutParams)?.let {
            val side = if (lyricsOn) 0 else px(14)
            val sb = if (lyricsOn) 0 else bottom
            val st = if (lyricsOn) ph(214f) else px(112)   // the reference's sheet top is at 214 photo px
            if (it.bottomMargin != sb || it.leftMargin != side || it.rightMargin != side || it.topMargin != st) {
                it.bottomMargin = sb; it.leftMargin = side; it.rightMargin = side; it.topMargin = st; sh.layoutParams = it
            }
            if (lyricsOn) sh.setPadding(pu(27f), 0, pu(27f), 0) else sh.setPadding(px(12), px(8), px(12), px(14))
        }
        val row = iconRowView ?: return
        row.visibility = if (lyricsOn) View.GONE else View.VISIBLE   // the reference's lyrics page has no heart / more on it
        // Cover screen: the cover, the title and the heart / more row form one block, centred in the space above the controls.
        val rootH = rootView?.height ?: 0
        val cov = coverBox
        val ttl = titleTv
        var coverTm = 0; var titleTm = 0
        if (!lyricsOn && cov != null && ttl != null && rootH > 0) {
            val top = px(84)
            val avail = rootH - bottom - top
            val ch = (avail * 0.52f).toInt().coerceIn(px(224), px(300))
            val th = maxOf(ttl.height, px(30))
            val gap = px(18)
            val lead = ((avail - (ch + gap + th)) / 2).coerceAtLeast(0)
            coverTm = top + lead
            titleTm = coverTm + ch + gap
            (cov.layoutParams as? FrameLayout.LayoutParams)?.let {
                if (it.height != ch || it.topMargin != coverTm) { it.height = ch; it.topMargin = coverTm; cov.layoutParams = it }
            }
            (ttl.layoutParams as? FrameLayout.LayoutParams)?.let {
                val rm = px(36) + px(88)
                if (it.topMargin != titleTm || it.rightMargin != rm) { it.topMargin = titleTm; it.rightMargin = rm; ttl.layoutParams = it }
            }
        }
        (row.layoutParams as? FrameLayout.LayoutParams)?.let {
            val lyr = lyricsOn
            val g = if (lyr) Gravity.END or Gravity.BOTTOM else Gravity.END or Gravity.TOP
            val bm = if (lyr) bottom + px(18) else 0
            val tm = if (lyr) 0 else (if (titleTm > 0) titleTm else px(392))
            val me = if (lyr) px(28) else px(30)
            if (it.gravity != g || it.bottomMargin != bm || it.topMargin != tm || it.marginEnd != me) {
                it.gravity = g; it.bottomMargin = bm; it.topMargin = tm; it.marginEnd = me; row.layoutParams = it
            }
        }
    }

    private var lyricHead: View? = null
    private var lyricMiniArt: ImageView? = null
    private var lyricMorphP = 0f          // 0 = lyrics open, 1 = cover screen
    private var morphAnim: android.animation.ValueAnimator? = null
    private var morphDragActive = false
    private var morphBusy = false         // true from the first moment of a morph until its end
    private fun morphDist() = ((rootView?.height ?: resources.displayMetrics.heightPixels) * 0.45f).coerceAtLeast(1f)
    private fun morphViews(vis: Int) { coverBox?.visibility = vis; titleTv?.visibility = vis; topRef?.visibility = vis; panelRef?.visibility = vis }

    /** One value p (0 = lyrics, 1 = cover screen) drives everything: the header cover grows into the big cover, the header and the
     *  lyrics sheet leave, and the title, controls and top bar come in. */
    private fun applyMorph(p: Float) {
        lyricMorphP = p
        val cover = coverBox ?: return
        val lp = cover.layoutParams as? FrameLayout.LayoutParams ?: return
        val rw = rootView?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val bigW = (rw - lp.leftMargin - lp.rightMargin).coerceAtLeast(1).toFloat()
        val bigH = lp.height.coerceAtLeast(1).toFloat()
        val sx = pu(103f) / bigW; val sy = pu(102f) / bigH
        cover.pivotX = 0f; cover.pivotY = 0f
        cover.scaleX = sx + (1f - sx) * p; cover.scaleY = sy + (1f - sy) * p
        cover.translationX = (pu(25f) - lp.leftMargin) * (1f - p)
        cover.translationY = (ph(88f) - lp.topMargin) * (1f - p)
        cover.alpha = (p * 4f).coerceIn(0f, 1f)
        val inA = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)
        titleTv?.alpha = inA; topRef?.alpha = inA; panelRef?.alpha = inA; iconRowView?.alpha = inA
        panelRef?.translationY = (1f - inA) * px(24)
        lyricHead?.alpha = (1f - p * 1.6f).coerceIn(0f, 1f)
        lyricSheetBox?.let { it.translationY = p * morphDist(); it.alpha = (1f - p * 1.2f).coerceIn(0f, 1f) }
    }

    private fun animateMorph(to: Float, ms: Long, end: () -> Unit) {
        morphAnim?.cancel()
        val anim = android.animation.ValueAnimator.ofFloat(lyricMorphP, to)
        anim.duration = ms; anim.interpolator = android.view.animation.DecelerateInterpolator(1.4f)
        anim.addUpdateListener { applyMorph(it.animatedValue as Float) }
        anim.addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) end() }
        })
        morphAnim = anim
        anim.start()
    }

    private fun endMorph(showLyrics: Boolean) {
        coverBox?.let { it.scaleX = 1f; it.scaleY = 1f; it.translationX = 0f; it.translationY = 0f; it.alpha = 1f }
        titleTv?.alpha = 1f; topRef?.alpha = 1f; panelRef?.let { it.alpha = 1f; it.translationY = 0f }; iconRowView?.alpha = 1f
        lyricHead?.alpha = 1f
        lyricSheetBox?.let { it.translationY = 0f; it.alpha = 1f }
        if (showLyrics) morphViews(View.GONE)
        else { lyricHead?.visibility = View.GONE; lyricSheetBox?.visibility = View.GONE }
        lyricMorphP = if (showLyrics) 0f else 1f
        morphBusy = false
    }
    private var lyricsToggle: () -> Unit = {}
    private var lyricHeadTitle: TextView? = null
    private var lyricHeadSub: TextView? = null
    private var lyricHeadBar: GlowProgress? = null
    private var lyricHeadPlay: ImageView? = null
    private var lyricSheetBox: LinearLayout? = null
    private var lyricEmpty: View? = null

    private var coverBox: FrameLayout? = null
    private var titleTv: TextView? = null
    private var rootView: FrameLayout? = null
    private var heartView: ImageView? = null
    /** The liquid fill and ripple drawn over the heart image. */
    private var heartFxView: com.vidgrab.app.motion.LiquidHeart? = null
    private var queueSheet: View? = null
    private var queueAdapter: RecyclerView.Adapter<*>? = null
    private var modeRefresh: () -> Unit = {}
    private var queueIconRef: ImageView? = null
    private var speedAction: () -> String = { "" }
    private val artExec = java.util.concurrent.Executors.newFixedThreadPool(2)

    private fun curUri(): String = queueUris.getOrNull(queueIdx) ?: intent.data?.toString() ?: ""
    private fun curName(): String = queueNames.getOrNull(queueIdx) ?: intent.getStringExtra(EXTRA_NAME) ?: ""

    /** Shows the cover, title and lyrics of one track (also used when the song changes). */
    private var songPal: Skin.Pal? = null

    /** The screen wears the song: derived from the same bitmap the cover view shows. */
    private fun applySongPal(cover: Int) {
        val pal = Skin.fromCover(cover, Skin.dark(this))
        songPal = pal
        Ui.accentOverride = pal.accent
        rootView?.background = Skin.background(pal)
    }

    private fun showTrack(uri: Uri?, name: String) {
        val cover = coverBox ?: return
        titleTv?.text = name
        rootView?.background = Ui.background(this)
        cover.removeAllViews()
        cover.clipToOutline = false
        lyricMiniArt?.let { it.setImageDrawable(null); it.visibility = View.GONE }
        cover.addView(ImageView(this).apply { setImageResource(R.drawable.ic_note); setColorFilter(0xE6FFFFFF.toInt()) },
            FrameLayout.LayoutParams(px(120), px(120), Gravity.CENTER))
        if (uri != null) artExec.execute {
            val art = try { Covers.loadCover(this, uri, name, 900) } catch (_: Exception) { null }
            art?.let { b ->
                val c = Skin.dominant(b)
                runOnUiThread {
                    if (c != null) applySongPal(c)
                    face?.setCover(b, songPal ?: Skin.themeFallback(this@PlayerActivity))
                }
            }
            if (art != null) runOnUiThread {
                if (curUri() != uri.toString() && intent.data != uri) return@runOnUiThread
                // Cover-matched colours: the screen takes a dark tint of the artwork's average colour.
                try {
                    val c = android.graphics.Bitmap.createScaledBitmap(art, 1, 1, true).getPixel(0, 0)
                    fun mix(a: Int, b: Int) = (a * 0.4f + b * 0.6f).toInt()
                    val base = Ui.deepBg(this@PlayerActivity)
                    val tint = Color.rgb(mix(Color.red(c), Color.red(base)), mix(Color.green(c), Color.green(base)), mix(Color.blue(c), Color.blue(base)))
                    rootView?.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(tint, base))
                } catch (_: Exception) {}
                lyricMiniArt?.let { it.setImageBitmap(art); it.visibility = View.VISIBLE }
                cover.removeAllViews()
                cover.clipToOutline = true
                cover.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(art) }, FrameLayout.LayoutParams(-1, -1))
            }
        }
        val box = lyricBox ?: return
        val text = if (uri != null) Covers.lyricsText(this, uri, name) else null
        lyricLines = if (text != null) Covers.parseLrc(text) else emptyList()
        face?.setLyrics(lyricLines)
        face?.setSong(name)
        // No words on the phone: try the online lookup once per song, on Wi-Fi (unmetered) only.
        if (text == null && uri != null && prefs.getBoolean("lyrics_online_auto", true) && !onlineTried.contains(name)) fetchLyricsOnline(true)
        fun lyricText(s: String, big: Boolean) = TextView(this).apply {
            this.text = s; textSize = if (big) 20f else 17f; gravity = Gravity.CENTER
            setTextColor(Ui.hintText(this@PlayerActivity)); setPadding(0, px(6), 0, px(6))
            if (!big) {
                // Pasted words arrive in any shape; the app presents them clean: steady font and open line spacing.
                typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pu(26.9f).toFloat())
                gravity = Gravity.START; textAlignment = View.TEXT_ALIGNMENT_TEXT_START
                setLineHeight(pu(65f))   // line pitch measured in the reference photo: 65 photo px
                includeFontPadding = false
                setPadding(0, 0, 0, 0)
            }
        }
        fun lyBtn(label: Int, icon: Int, primary: Boolean, go: () -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; isClickable = true; isFocusable = true
            background = GradientDrawable().apply {
                cornerRadius = px(26).toFloat()
                if (primary) setColor(Ui.goldSoft(this@PlayerActivity)) else { setColor(Ui.surface(this@PlayerActivity)); setStroke(px(1), Ui.strokeStrong(this@PlayerActivity)) }
            }
            val fg = if (primary) Ui.ink(this@PlayerActivity) else Color.WHITE
            addView(ImageView(this@PlayerActivity).apply { setImageResource(icon); setColorFilter(fg) }, LinearLayout.LayoutParams(px(20), px(20)))
            addView(TextView(this@PlayerActivity).apply { this.text = getString(label); textSize = 14f; paint.isFakeBoldText = true; setTextColor(fg) },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
            setOnClickListener { go() }
            Press.apply(this)
        }
        box.removeAllViews()
        // The compact header repeats what is playing, so the lyrics panel reads on its own.
        lyricHeadTitle?.text = name
        lyricHeadSub?.text = AudioMeta.artistFromName(name) ?: getString(R.string.app_name)
        // Untimed words: the auto-scroll icon in the title row is shown and tinted by its state.
        lyricAutoBtn?.let {
            it.visibility = if (text != null && lyricLines.isEmpty()) View.VISIBLE else View.GONE
            (it as ImageView).setColorFilter(if (prefs.getBoolean("lyrics_autoscroll", true)) Ui.gold(this) else Ui.dimWhite(this@PlayerActivity))
        }
        // With lyrics the sheet runs to the bottom of the screen like the reference; the round add / search buttons are for the empty state.
        lyricActions?.visibility = if (text == null) View.VISIBLE else View.GONE
        // No words: the sheet shows the quiet empty state, with add and search as the round actions below.
        lyricTrashBtn?.visibility = if (text == null) View.GONE else View.VISIBLE
        lyricEmpty?.visibility = if (text == null) View.VISIBLE else View.GONE
        lyricScroll?.visibility = if (text == null) View.GONE else View.VISIBLE
        lyricViews = if (text == null) {
            emptyList()
        } else if (lyricLines.isNotEmpty()) {
            lyricLines.map { l -> lyricText(l.text.ifEmpty { "..." }, true).also { box.addView(it) } }
        } else {
            box.addView(lyricText(text.trim(), false).apply { setTextColor(Ui.lyricText(this@PlayerActivity)) }); emptyList()
        }
        lyricIdx = -1
    }

    // ---- sound: equalizer presets, bass boost, volume booster (Android audio effects on the player's session)

    /** Volume boost: with the phone volume already at maximum, one more press of the volume button raises a gain (up to 3 steps, about +9.5 dB). */
    private val boostMb = intArrayOf(0, 440, 740, 950)   // gain for 167%, 233% and 300% of the amplitude (20*log10(1.67) = 4.4 dB ...)

    private fun applyEffects(p: ExoPlayer) {
        val sid = p.audioSessionId
        if (sid == 0) return
        PlaybackBridge.releaseEffects()
        val step = prefs.getInt("boost_step", 0).coerceIn(0, 3)
        if (step == 0) return   // default: the sound is left untouched
        try {
            val le = android.media.audiofx.LoudnessEnhancer(sid)
            le.setTargetGain(boostMb[step]); le.enabled = true; PlaybackBridge.loud = le
        } catch (_: Exception) {}
    }

    // ---- swipe down on the song screen: the whole screen follows the finger, then slides away to the page below
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragDy = 0f
    private var dragging = false
    private var swipedAway = false
    private var dragTracker: android.view.VelocityTracker? = null

    private fun canStartDrag(): Boolean {
        // While the queue sheet is open a downward pull belongs to the song rows, not to the screen.
        if (queueSheet != null) return false
        // The same for a face: its words and its next-up list scroll under the finger.
        if (face?.blocksPull(dragStartX, dragStartY) == true) return false
        // The lyrics search page: dragging inside it (selecting text, scrolling the page) never moves the screen.
        // Only a drag that starts on its header strip (title, hint) can still pull the screen down.
        lyricsSheet?.let { sh ->
            val r = android.graphics.Rect()
            if (!sh.getGlobalVisibleRect(r)) return false
            return dragStartY < r.top + px(76) && r.contains(dragStartX.toInt(), dragStartY.toInt())
        }
        val sc = lyricScroll
        if (sc != null && sc.visibility == View.VISIBLE && sc.scrollY > 0) {
            val r = android.graphics.Rect()
            if (sc.getGlobalVisibleRect(r) && r.contains(dragStartX.toInt(), dragStartY.toInt())) return false
        }
        return true
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (kindNow != FileKind.AUDIO) return super.dispatchTouchEvent(ev)
        val dv = window.decorView
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                dragStartX = ev.rawX; dragStartY = ev.rawY; dragDy = 0f; dragging = false
                dragTracker?.recycle(); dragTracker = android.view.VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                dragTracker?.addMovement(ev)
                val dy = ev.rawY - dragStartY; val dx = ev.rawX - dragStartX
                val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                if (!dragging && dy > slop * 2 && dy > Math.abs(dx) * 1.5f && canStartDrag()) {
                    dragging = true
                    val c = android.view.MotionEvent.obtain(ev); c.action = android.view.MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(c); c.recycle()
                }
                if (dragging) {
                    dragDy = dy.coerceAtLeast(0f)
                    // Lyrics open: the sheet follows the finger and the small header cover turns into the big cover.
                    if (lyricsOn && lyricsSheet == null && lyricSheetBox != null) {
                        if (!morphDragActive) { morphDragActive = true; morphBusy = true; morphAnim?.cancel(); morphViews(View.VISIBLE); applyMorph(0f) }
                        applyMorph((dragDy / morphDist()).coerceIn(0f, 1f))
                        return true
                    }
                    val lyr = lyricsSheet
                    if (lyr != null) {
                        val lf = (dragDy / dv.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                        lyr.translationY = dragDy; lyr.alpha = 1f - 0.6f * lf
                        return true
                    }
                    // The screen follows the finger and shrinks a little as it goes down.
                    val f = (dragDy / dv.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    dv.pivotX = dv.width / 2f; dv.pivotY = 0f
                    dv.translationY = dragDy
                    dv.scaleX = 1f - 0.08f * f; dv.scaleY = 1f - 0.08f * f
                    dv.alpha = 1f - 0.5f * f
                    return true
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    dragTracker?.addMovement(ev); dragTracker?.computeCurrentVelocity(1000)
                    val vy = dragTracker?.yVelocity ?: 0f
                    dragTracker?.recycle(); dragTracker = null
                    val h = dv.height.toFloat().coerceAtLeast(1f)
                    val pulled = ev.actionMasked == android.view.MotionEvent.ACTION_UP && (dragDy > h * 0.25f || vy > 1200f)
                    if (lyricsOn && lyricsSheet == null && lyricSheetBox != null) {
                        val go = ev.actionMasked == android.view.MotionEvent.ACTION_UP && (dragDy > morphDist() * 0.3f || vy > 1200f)
                        if (go) lyricsToggle() else { morphDragActive = false; animateMorph(0f, 260) { endMorph(true) } }
                        return true
                    }
                    if (pulled && (lyricsSheet != null || lyricsOn)) {
                        // Pulling down on the lyrics only closes the lyrics and shows the normal full player;
                        // it never drops the player to the mini-player.
                        if (lyricsSheet != null) closeLyricsSheet() else lyricsToggle()
                    } else if (!pulled && (lyricsSheet != null || lyricsOn)) {
                        // Not far enough: only the lyrics panel springs back.
                        (lyricsSheet ?: lyricSheetBox)?.animate()?.translationY(0f)?.alpha(1f)?.setDuration(280)
                            ?.setInterpolator(android.view.animation.OvershootInterpolator(1.2f))?.start()
                    } else if (pulled) {
                        // Carries on in the direction of the finger; a faster flick takes less time.
                        swipedAway = true
                        val ms = (260f - (vy / 40f)).coerceIn(140f, 260f).toLong()
                        dv.animate().translationY(h).scaleX(0.9f).scaleY(0.9f).alpha(0f).setDuration(ms)
                            .setInterpolator(android.view.animation.AccelerateInterpolator(1.3f)).withEndAction {
                                finish(); overridePendingTransition(0, 0)
                            }.start()
                    } else {
                        // Not far enough: springs back with a small bounce.
                        dv.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
                            .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
                    }
                    return true
                }
                dragTracker?.recycle(); dragTracker = null
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---- volume keys: the app's own vertical volume bar on the side instead of the system one.
    // 0-100 is the phone's normal music volume. Above 100 are three extra steps (167, 233, 300), each a louder gain.
    private val boostPct = intArrayOf(100, 167, 233, 300)
    private var volPill: VolPill? = null
    private var lastVolPct = -1
    private val hideVol = Runnable {
        volPill?.animate()?.alpha(0f)?.translationX(px(20).toFloat())?.setDuration(220)?.start()
    }

    private inner class VolPill(ctx: android.content.Context) : View(ctx) {
        var shown = 0f      // animated value, 0..300
        var target = 0f
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val icon = androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.ic_volume)!!.mutate()
        private var anim: android.animation.ValueAnimator? = null
        var flash = 0f                  // 1 -> 0 on every key step: the visible bump
        var flashUp = true
        private var flashAnim: android.animation.ValueAnimator? = null
        // A clear motion beat on every single volume key step (up or down), not just a smooth slide.
        fun pulse(up: Boolean) {
            flashUp = up
            flashAnim?.cancel()
            flashAnim = android.animation.ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 240; interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { flash = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        fun animateTo(v: Float) {
            target = v
            anim?.cancel()
            anim = android.animation.ValueAnimator.ofFloat(shown, v).apply {
                duration = 220; interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val accent = Ui.themeAccent(context)
            c.save()
            val sc = 1f + 0.06f * flash
            c.scale(sc, sc, w / 2f, h / 2f)
            val r = w / 2
            p.style = android.graphics.Paint.Style.FILL
            p.color = 0xE61A1512.toInt()
            c.drawRoundRect(0f, 0f, w, h, r, r, p)
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = px(1).toFloat(); p.color = Ui.alpha(accent, 0x88)
            c.drawRoundRect(px(1).toFloat() / 2, px(1).toFloat() / 2, w - px(1).toFloat() / 2, h - px(1).toFloat() / 2, r, r, p)
            // The number sits at the top of the pill.
            p.style = android.graphics.Paint.Style.FILL
            p.color = if (shown > 100.5f) Ui.goldLight(context) else Color.WHITE
            p.textSize = px(13).toFloat(); p.isFakeBoldText = true; p.textAlign = android.graphics.Paint.Align.CENTER
            c.drawText(Math.round(shown).toString(), w / 2, px(22).toFloat(), p)
            // The vertical track; the level rises from the bottom and falls back down.
            val tx = w / 2; val tw = px(10).toFloat()
            val y0 = px(36).toFloat(); val y1 = h - px(36).toFloat()
            p.color = Ui.stroke(this@PlayerActivity)
            c.drawRoundRect(tx - tw / 2, y0, tx + tw / 2, y1, tw / 2, tw / 2, p)
            val fh = (y1 - y0) * (shown / 300f).coerceIn(0f, 1f)
            val grad = android.graphics.LinearGradient(0f, y1, 0f, y0, accent, Ui.goldLight(context), android.graphics.Shader.TileMode.CLAMP)
            p.shader = grad
            if (fh > 0f) c.drawRoundRect(tx - tw / 2, y1 - fh, tx + tw / 2, y1, tw / 2, tw / 2, p)
            p.shader = null
            // Marks at 100 (end of the normal volume) and the three boost steps.
            p.color = Ui.subText(this@PlayerActivity); p.strokeWidth = px(2).toFloat(); p.style = android.graphics.Paint.Style.STROKE
            for (m in intArrayOf(100, 167, 233)) { val my = y1 - (y1 - y0) * m / 300f; c.drawLine(tx - tw, my, tx + tw, my, p) }
            p.style = android.graphics.Paint.Style.FILL
            // A soft glow at the head of the fill that flares on each step.
            if (flash > 0.01f && fh > 0f) {
                p.color = Ui.alpha(Ui.goldLight(context), (0x99 * flash).toInt())
                c.drawCircle(tx, y1 - fh, tw * (1.1f + 0.9f * flash), p)
            }
            val ic = px(18)
            icon.setBounds((tx - ic / 2).toInt(), (h - px(30)).toInt(), (tx + ic / 2).toInt(), (h - px(30) + ic).toInt())
            icon.setTint(accent); icon.draw(c)
            c.restore()
        }
    }

    /** A short vibration tick; the system haptic path is unreliable on many phones, so use the vibrator directly. */
    private fun volTick() {
        try {
            val vib = getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 26) vib.vibrate(android.os.VibrationEffect.createOneShot(24, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") vib.vibrate(24)
        } catch (_: Exception) { }
    }

    private fun showVolume(pct: Int) {
        val root = rootView ?: return
        var v = volPill
        if (v == null) {
            v = VolPill(this)
            root.addView(v, FrameLayout.LayoutParams(px(64), px(280), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = px(14) })
            volPill = v; v.alpha = 0f; v.translationX = px(20).toFloat()
            v.shown = pct.toFloat()
        }
        v.bringToFront()
        v.animate().cancel()
        handler.removeCallbacks(hideVol)
        v.animate().alpha(1f).translationX(0f).setDuration(180).setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
        v.animateTo(pct.toFloat())
        handler.postDelayed(hideVol, 1500)
    }

    /** The video PlayerView handles the volume keys itself and shows the system panel; taking them here first
     *  gives the video screen the same volume bar the song screen already has. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (volumeKey(event.keyCode)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun volumeKey(keyCode: Int): Boolean {
        val p = player ?: return false
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
            val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val up = keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
            var step = prefs.getInt("boost_step", 0).coerceIn(0, 3)
            if (up) {
                if (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) >= max) { if (step < 3) step++ }
                else am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, 0)
            } else {
                if (step > 0) step--
                else am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, 0)
            }
            if (step != prefs.getInt("boost_step", 0)) { prefs.edit().putInt("boost_step", step).apply(); applyEffects(p) }
            val vol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val pct = if (step > 0) boostPct[step] else Math.round(vol * 100f / max)
            // A small tick when the level lands on 100 or on one of the three boost steps.
            if (pct != lastVolPct && (pct == 100 || pct == 167 || pct == 233 || pct == 300)) volTick()
            lastVolPct = pct
            showVolume(pct)
            volPill?.pulse(up)
            return true
        }
        return false
    }

    // ---- fade out / fade in around the change of song (not an overlap: the old song fades out, the next fades in)

    private fun canAdvanceAfterEnd(): Boolean {
        if (queueIdx < 0) return false
        val m = playMode()
        return when (m) {
            MODE_ORDER -> queueIdx + 1 < queueUris.size
            MODE_ALL, MODE_SHUFFLE -> queueUris.size > 1
            else -> false
        }
    }

    private val fadeRun = object : Runnable {
        override fun run() {
            val p = player ?: return
            val f = prefs.getInt("fade_ms", 0)
            if (f <= 0 || kindNow != FileKind.AUDIO) { p.volume = 1f; return }
            val d = p.duration
            var v = 1f
            if (d > 3L * f) {
                v = minOf(1f, p.currentPosition.toFloat() / f)
                if (canAdvanceAfterEnd()) v = minOf(v, (d - p.currentPosition).toFloat() / f)
            }
            p.volume = v.coerceIn(0f, 1f)
            handler.postDelayed(this, 100)
        }
    }

    private fun startFade() { handler.removeCallbacks(fadeRun); handler.post(fadeRun) }

    private fun showFadeMenu() {
        val cur = prefs.getInt("fade_ms", 0)
        val list = mutableListOf(GlassMenu.Entry(R.drawable.ic_close, getString(R.string.fade_off), false, cur == 0) {
            prefs.edit().putInt("fade_ms", 0).apply(); startFade() })
        for (sec in intArrayOf(2, 4, 6)) list.add(GlassMenu.Entry(R.drawable.ic_note, getString(R.string.fade_s, sec), false, cur == sec * 1000) {
            prefs.edit().putInt("fade_ms", sec * 1000).apply(); startFade() })
        GlassMenu.show(this, getString(R.string.fade_title), list)
    }

    // ---- music visualizer (Android's Visualizer on the player's audio session; Android requires the microphone permission for it)

    private var viz: android.media.audiofx.Visualizer? = null
    private var vizView: VizView? = null

    private class VizView(ctx: android.content.Context, private val dp: Float) : View(ctx) {
        val mags = FloatArray(24)
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Ui.alpha(Ui.gold(ctx), 0xE6) }
        override fun onDraw(c: android.graphics.Canvas) {
            val n = mags.size
            val w = width.toFloat() / n
            for (i in 0 until n) {
                val h = (mags[i].coerceIn(0f, 1f) * height).coerceAtLeast(3 * dp)
                c.drawRoundRect(i * w + w * 0.2f, height - h, (i + 1) * w - w * 0.2f, height.toFloat(), w * 0.3f, w * 0.3f, paint)
            }
        }
    }

    private fun toggleViz() {
        if (viz != null) { stopViz(); prefs.edit().putBoolean("viz_on", false).apply(); return }
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.viz_perm, Toast.LENGTH_LONG).show()
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 77)
            return
        }
        prefs.edit().putBoolean("viz_on", true).apply()
        startViz()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 77 && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("viz_on", true).apply(); startViz()
        }
    }

    private fun startViz() {
        val p = player ?: return
        val root = rootView ?: return
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val sid = p.audioSessionId
        if (sid == 0) return
        try {
            val v = android.media.audiofx.Visualizer(sid)
            v.captureSize = android.media.audiofx.Visualizer.getCaptureSizeRange()[0].coerceAtLeast(256)
            val view = vizView ?: VizView(this, resources.displayMetrics.density).also {
                vizView = it
                root.addView(it, FrameLayout.LayoutParams(px(240), px(80), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = px(150 + 160) })
            }
            view.visibility = View.VISIBLE
            v.setDataCaptureListener(object : android.media.audiofx.Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vis: android.media.audiofx.Visualizer?, waveform: ByteArray?, samplingRate: Int) {}
                override fun onFftDataCapture(vis: android.media.audiofx.Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    if (fft == null) return
                    val n = view.mags.size
                    for (i in 0 until n) {
                        val k = 1 + i * 2
                        if (2 * k + 1 >= fft.size) break
                        val re = fft[2 * k].toFloat(); val im = fft[2 * k + 1].toFloat()
                        val m = Math.sqrt((re * re + im * im).toDouble()).toFloat() / 90f
                        view.mags[i] = maxOf(m, view.mags[i] * 0.8f)
                    }
                    view.postInvalidate()
                }
            }, android.media.audiofx.Visualizer.getMaxCaptureRate() / 2, false, true)
            v.enabled = true
            viz = v
        } catch (_: Exception) {
            Toast.makeText(this, R.string.viz_fail, Toast.LENGTH_LONG).show()
            viz = null
        }
    }

    private fun stopViz() {
        try { viz?.enabled = false; viz?.release() } catch (_: Exception) {}
        viz = null
        vizView?.visibility = View.GONE
    }

    private fun refreshHeart() {
        val h = heartView ?: return
        val on = curUri().isNotEmpty() && Favs.has(this, Uri.parse(curUri()))
        h.setColorFilter(if (on) Ui.gold(this@PlayerActivity) else Color.WHITE)
        h.alpha = if (on) 1f else 0.85f
        h.contentDescription = getString(if (on) R.string.fav_remove else R.string.fav_add)
    }

    private fun toggleHeart() {
        val u = curUri(); if (u.isEmpty()) return
        val now = Favs.toggle(this, Uri.parse(u))
        // The ripple is the new confirmation, but the same short message he had before stays: if the
        // animation ever fails to run, liking still says what happened.
        heartFxView?.pop(now)
        Toast.makeText(this, if (now) R.string.fav_add else R.string.fav_remove, Toast.LENGTH_SHORT).show()
        refreshHeart()
    }

    /** The three-dot menu of the now-playing screen: everything that can be done to this song. */
    /** Repeat choices for songs: in order, repeat all, repeat one, play once (shuffle has its own button). */
    private fun cycleRepeat() {
        val order = intArrayOf(MODE_ORDER, MODE_ALL, MODE_REPEAT, MODE_ONCE)
        val i = order.indexOf(playMode())
        val next = order[(i + 1) % order.size]
        savePlayMode(next); modeRefresh()
        val lab = when (next) { MODE_ALL -> R.string.mode_repeat_all; MODE_REPEAT -> R.string.mode_repeat; MODE_ONCE -> R.string.mode_once; else -> R.string.mode_order }
        Toast.makeText(this, getString(lab), Toast.LENGTH_SHORT).show()
    }

    private fun lyricsKeyName(): String = curName()

    private val onlineTried = HashSet<String>()
    /** Looks the song up on LRCLIB and saves what it finds as this song's lyrics. [auto] = quiet, Wi-Fi only; the button works on any network. */
    private fun fetchLyricsOnline(auto: Boolean) {
        val uri = curUri(); val name = curName()
        if (name.isEmpty()) return
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val net = cm.activeNetwork; val caps = if (net != null) cm.getNetworkCapabilities(net) else null
        if (caps == null || !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            if (!auto) Toast.makeText(this, R.string.lyrics_online_offline, Toast.LENGTH_SHORT).show()
            return
        }
        if (auto && !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return
        if (auto) onlineTried.add(name)
        if (!auto) Toast.makeText(this, R.string.lyrics_online_searching, Toast.LENGTH_SHORT).show()
        val dur = ((player?.duration ?: 0L).takeIf { it > 0 } ?: 0L) / 1000
        artExec.execute {
            val found = Lrclib.find(name, dur.toInt())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (found == null) { if (!auto) Toast.makeText(this, R.string.lyrics_online_none, Toast.LENGTH_SHORT).show(); return@runOnUiThread }
                if (curName() != name) return@runOnUiThread   // the song changed meanwhile
                val f = Covers.lyricsFile(this, name)
                if (f.exists() && f.readText().isNotBlank()) return@runOnUiThread   // the user added words meanwhile
                Covers.saveLyrics(this, name, found)
                showTrack(if (uri.isNotEmpty()) Uri.parse(uri) else null, name)
                Toast.makeText(this, R.string.lyrics_online_found, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Add or edit this song's lyrics by typing or pasting; [prefill] is used for text taken from the clipboard. */
    private fun confirmDeleteLyrics() {
        val uri = curUri(); val name = lyricsKeyName()
        val parts = GlassDialog.build(this, getString(R.string.lyrics_delete), getString(R.string.lyrics_delete_msg),
            getString(android.R.string.ok), {
                Covers.deleteLyrics(this, name)
                val still = try { uri.isNotEmpty() && Covers.lyricsText(this, Uri.parse(uri), name) != null } catch (_: Exception) { false }
                Toast.makeText(this, if (still) R.string.lyrics_embedded else R.string.lyrics_deleted, Toast.LENGTH_SHORT).show()
                showTrack(if (uri.isNotEmpty()) Uri.parse(uri) else null, curName())
            }, getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.dialog.show()
    }

    private fun editLyricsHere(prefill: String?) {
        val uri = curUri(); val name = lyricsKeyName()
        val field = android.widget.EditText(this).apply {
            setText(prefill ?: (if (uri.isNotEmpty()) Covers.lyricsText(this@PlayerActivity, Uri.parse(uri), name) else null) ?: "")
            hint = getString(R.string.lyrics_hint); minLines = 8; maxLines = 14
            gravity = Gravity.TOP or Gravity.START; textSize = 15f
            setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(this@PlayerActivity))
            background = GradientDrawable().apply { cornerRadius = px(16).toFloat(); setColor(Ui.surfaceSoft(this@PlayerActivity)); setStroke(px(1), Ui.strokeMid(this@PlayerActivity)) }
            setPadding(px(14), px(12), px(14), px(12))
        }
        val parts = GlassDialog.build(this, getString(R.string.lyrics_add_btn), getString(R.string.lyrics_msg),
            getString(android.R.string.ok), {
                val t = field.text.toString().trim()
                val f = Covers.lyricsFile(this, name)
                try {
                    if (t.isEmpty()) { if (f.exists()) f.delete() } else { f.writeText(t); Toast.makeText(this, R.string.lyrics_saved, Toast.LENGTH_SHORT).show() }
                } catch (_: Exception) {}
                showTrack(if (uri.isNotEmpty()) Uri.parse(uri) else null, curName())
            }, getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        val sc = android.widget.ScrollView(this); sc.addView(field, FrameLayout.LayoutParams(-1, -2))
        parts.body.addView(sc, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    /** Lyrics search inside the app: a rounded sheet with the search results. Copying the words there
     *  closes the sheet and opens the lyrics box with them already pasted - no manual return needed.
     *  (Android blocks this trick for copies made in other apps; it works because the search is in-app.) */
    private var lyricsSheet: View? = null
    private var lyricsWeb: android.webkit.WebView? = null
    private var clipListener: android.content.ClipboardManager.OnPrimaryClipChangedListener? = null

    private fun searchLyricsWeb() {
        val root = rootView ?: return
        closeLyricsSheet()
        val q = curName().substringBeforeLast('.') + " lyrics"
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val before = clipText(cm)?.trim()
        val web = android.webkit.WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = android.webkit.WebViewClient()   // tapped results stay inside the sheet
        lyricsWeb = web
        val title = TextView(this).apply {
            text = getString(R.string.lyrics_search_title); textSize = 16f; paint.isFakeBoldText = true
            setTextColor(Color.WHITE); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val close = ImageView(this).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Color.WHITE); setPadding(px(8), px(8), px(8), px(8))
            contentDescription = getString(android.R.string.cancel)
            setOnClickListener { closeLyricsSheet() }
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(close, LinearLayout.LayoutParams(px(36), px(36)))
        }
        val hint = TextView(this).apply {
            text = getString(R.string.lyrics_search_hint); textSize = 12.5f
            setTextColor(Ui.subText(this@PlayerActivity)); setPadding(0, px(4), 0, 0)
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(12), px(16), px(8))
            addView(topRow); addView(hint)
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = px(24).toFloat(); setColor(0xFA1E1712.toInt()); setStroke(px(1), Ui.stroke(this@PlayerActivity))
            }
            addView(head)
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        lyricsSheet = sheet
        root.addView(sheet, FrameLayout.LayoutParams(-1, -1).apply { setMargins(px(12), px(24), px(12), px(24)) })
        sheet.translationY = px(160).toFloat(); sheet.alpha = 0f
        sheet.animate().translationY(0f).alpha(1f).setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        web.loadUrl("https://www.google.com/search?q=" + Uri.encode(q))
        // A copy inside this sheet means the lyrics are on the clipboard: come straight back with them.
        val listener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
            val t = clipText(cm)?.trim()
            if (t != null && t.length >= 30 && t != before) {
                closeLyricsSheet()
                editLyricsHere(t)
            }
        }
        clipListener = listener
        try { cm.addPrimaryClipChangedListener(listener) } catch (_: Exception) {}
    }

    private fun closeLyricsSheet() {
        clipListener?.let { l ->
            try { (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).removePrimaryClipChangedListener(l) } catch (_: Exception) {}
        }
        clipListener = null
        val s = lyricsSheet ?: return
        lyricsSheet = null
        s.animate().cancel()
        s.animate().alpha(0f).translationY(px(120).toFloat()).setDuration(180).withEndAction {
            (s.parent as? ViewGroup)?.removeView(s)
            lyricsWeb?.destroy()
            lyricsWeb = null
        }.start()
    }

    private fun clipText(cm: android.content.ClipboardManager): String? =
        try { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() } catch (_: Exception) { null }

    private fun showSongMenu() {
        val u = curUri(); if (u.isEmpty()) return
        val uri = Uri.parse(u)
        val fav = Favs.has(this, uri)
        val entries = listOf(
            GlassMenu.Entry(R.drawable.ic_heart, getString(if (fav) R.string.fav_remove else R.string.fav_add)) { toggleHeart() },
            GlassMenu.Entry(R.drawable.ic_note, getString(R.string.pl_add_to)) { addCurrentToPlaylist() },
            GlassMenu.Entry(R.drawable.ic_share, getString(R.string.menu_share)) { shareCurrent() },
            GlassMenu.Entry(R.drawable.ic_bell, getString(R.string.ringtone_set)) { Ringtone.set(this, uri, curName(), null) },
        )
        GlassMenu.show(this, curName(), entries)
    }

    private fun addCurrentToPlaylist() {
        val uri = Uri.parse(curUri())
        fun done(name: String) {
            val added = Playlists.add(this, name, uri)
            Toast.makeText(this, if (added) getString(R.string.pl_added, name) else getString(R.string.pl_already), Toast.LENGTH_SHORT).show()
        }
        val entries = Playlists.load(this).map { pl -> GlassMenu.Entry(R.drawable.ic_note, pl.name) { done(pl.name) } } +
            GlassMenu.Entry(R.drawable.ic_check, getString(R.string.pl_new)) {
                val field = android.widget.EditText(this).apply {
                    hint = getString(R.string.pl_name_hint); setSingleLine()
                    setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(this@PlayerActivity))
                }
                val parts = GlassDialog.build(this, getString(R.string.pl_new), null, getString(android.R.string.ok), {
                    val n = field.text.toString().trim()
                    if (n.isEmpty() || !Playlists.create(this, n)) Toast.makeText(this, R.string.pl_name_taken, Toast.LENGTH_SHORT).show()
                    else done(n)
                }, getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
                parts.body.addView(field, LinearLayout.LayoutParams(-1, -2))
                parts.dialog.show()
            }
        GlassMenu.show(this, getString(R.string.pl_add_to), entries)
    }

    private fun shareCurrent() {
        try {
            val send = Intent(Intent.ACTION_SEND).setType("audio/*")
                .putExtra(Intent.EXTRA_STREAM, Uri.parse(curUri()))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, getString(R.string.menu_share)))
        } catch (_: Exception) {}
    }

    private fun setCurrentTopic() {
        val name = curName()
        val field = android.widget.EditText(this).apply {
            hint = getString(R.string.topic_hint); setSingleLine()
            setText(OrganizeStore.manualTopic(this@PlayerActivity, name) ?: "")
            setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(this@PlayerActivity))
        }
        val parts = GlassDialog.build(this, getString(R.string.topic_set), getString(R.string.topic_set_msg),
            getString(android.R.string.ok), { OrganizeStore.setManualTopic(this, name, field.text.toString()) },
            getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(field, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    private fun showSleepMenu() {
        val list = mutableListOf<GlassMenu.Entry>()
        for (m in intArrayOf(10, 15, 30, 45, 60, 90)) list.add(GlassMenu.Entry(R.drawable.ic_bell, getString(R.string.sleep_min, m)) {
            PlaybackBridge.setSleep(m)
            Toast.makeText(this, getString(R.string.sleep_set, m), Toast.LENGTH_SHORT).show()
        })
        if (PlaybackBridge.sleepEndsAt > 0) list.add(GlassMenu.Entry(R.drawable.ic_close, getString(R.string.sleep_off), true) { PlaybackBridge.setSleep(0) })
        GlassMenu.show(this, getString(R.string.sleep_timer), list)
    }

    // ---- queue (up next): tap to play, drag the handle to reorder, swipe left to remove

    private fun syncQueue() {
        PlaybackBridge.queueUris = queueUris; PlaybackBridge.queueNames = queueNames; PlaybackBridge.queueIdx = queueIdx
        shuffleLeft.clear(); history.clear()
        navRefresh()
        face?.setQueue(queueNames, queueIdx)
    }

    private fun moveQueue(from: Int, to: Int) {
        if (from == to || from !in queueUris.indices || to !in queueUris.indices) return
        val u = queueUris.toMutableList(); val n = queueNames.toMutableList()
        u.add(to, u.removeAt(from)); if (n.size > from) n.add(to.coerceAtMost(n.size), n.removeAt(from))
        var cur = queueIdx
        if (from == cur) cur = to
        else if (from < cur && to >= cur) cur--
        else if (from > cur && to <= cur) cur++
        queueUris = u; queueNames = n; queueIdx = cur
        syncQueue()
    }

    private fun removeQueue(pos: Int) {
        if (pos !in queueUris.indices || pos == queueIdx) return
        val u = queueUris.toMutableList(); val n = queueNames.toMutableList()
        u.removeAt(pos); if (pos < n.size) n.removeAt(pos)
        if (pos < queueIdx) queueIdx--
        val gone = queueUris[pos]
        PlaybackBridge.naturalUris?.let { nu ->
            val i = nu.indexOf(gone)
            if (i >= 0) {
                val nn = (PlaybackBridge.naturalNames ?: emptyList()).toMutableList()
                PlaybackBridge.naturalUris = nu.toMutableList().also { it.removeAt(i) }
                if (i < nn.size) nn.removeAt(i)
                PlaybackBridge.naturalNames = nn
            }
        }
        queueUris = u; queueNames = n
        syncQueue()
    }

    private class QVH(val row: LinearLayout, val img: ImageView, val t: TextView, val handle: ImageView) : RecyclerView.ViewHolder(row)

    private fun showQueue() {
        val root = rootView ?: return
        queueSheet?.let { s ->
            queueSheet = null; queueAdapter = null
            s.animate().translationY(maxOf(px(360).toFloat(), s.translationY)).alpha(0f).setDuration(200)
                .setInterpolator(android.view.animation.AccelerateInterpolator()).withEndAction { root.removeView(s) }.start()
            return
        }
        // Songs added from the Library go into the shared queue, not into this screen's copy of it; take the shared one
        // first so the sheet shows the song he just added (and a drag here cannot write the stale list back over it).
        adoptBridgeQueue()
        if (queueUris.isEmpty()) { Toast.makeText(this, R.string.queue_none, Toast.LENGTH_LONG).show(); return }
        val r = px(28).toFloat()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f); setColor(Ui.sheetFill(this@PlayerActivity)); setStroke(px(1), Ui.strokeMid(this@PlayerActivity))
            }
            setPadding(px(16), px(12), px(16), px(18))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val count = TextView(this).apply { textSize = 13f; setTextColor(Ui.labelText(this@PlayerActivity)) }
        head.addView(TextView(this).apply {
            text = getString(R.string.queue_title); textSize = 22f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(count)
        head.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Color.WHITE); setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener { showQueue() }
        }, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(6) })
        // Drag the top of the sheet down to close it (past about 120 dp or on a fling); otherwise it springs back.
        var qY0 = 0f
        var qVt: android.view.VelocityTracker? = null
        head.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    qY0 = e.rawY; qVt?.recycle(); qVt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }; true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    qVt?.addMovement(e)
                    val dy = (e.rawY - qY0).coerceAtLeast(0f)
                    sheet.translationY = dy
                    sheet.alpha = 1f - 0.5f * (dy / sheet.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    qVt?.addMovement(e); qVt?.computeCurrentVelocity(1000)
                    val vy = qVt?.yVelocity ?: 0f
                    qVt?.recycle(); qVt = null
                    if (e.actionMasked == android.view.MotionEvent.ACTION_UP && (sheet.translationY > px(120) || vy > 1200f)) showQueue()
                    else sheet.animate().translationY(0f).alpha(1f).setDuration(220).start()
                    true
                }
                else -> false
            }
        }
        sheet.addView(head)
        fun updCount() { count.text = queueUris.size.toString() }
        updCount()
        val rv = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@PlayerActivity); overScrollMode = View.OVER_SCROLL_NEVER }
        lateinit var touch: ItemTouchHelper
        val adapter = object : RecyclerView.Adapter<QVH>() {
            override fun getItemCount() = queueUris.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QVH {
                val img = ImageView(this@PlayerActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
                    background = Ui.tile(this@PlayerActivity)
                }
                val t = TextView(this@PlayerActivity).apply {
                    textSize = 15.5f; paint.isFakeBoldText = true; maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_LTR
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }
                val handle = ImageView(this@PlayerActivity).apply {
                    setImageResource(R.drawable.ic_handle); setColorFilter(Ui.subText(this@PlayerActivity)); setPadding(px(10), px(10), px(10), px(10))
                }
                val row = LinearLayout(this@PlayerActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setPadding(px(4), px(6), px(4), px(6))
                }
                row.addView(img, LinearLayout.LayoutParams(px(54), px(54)))
                row.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12); marginEnd = px(6) })
                row.addView(handle, LinearLayout.LayoutParams(px(44), px(44)))
                return QVH(row, img, t, handle)
            }
            override fun onBindViewHolder(h: QVH, pos: Int) {
                val u = queueUris[pos]
                val nm = queueNames.getOrNull(pos) ?: ""
                val cur = pos == queueIdx
                h.t.text = (if (cur) "\u25B6  " else "") + nm.substringBeforeLast('.', nm)
                h.t.setTextColor(if (cur) Ui.gold(this@PlayerActivity) else Color.WHITE)
                h.row.setBackgroundColor(if (cur) Ui.alpha(Ui.gold(this@PlayerActivity), 0x22) else 0)
                if (h.img.tag == u && h.img.drawable != null) {
                    // Same song as before (a highlight refresh): keep the picture, no new decode.
                } else {
                h.img.tag = u
                val hit = Covers.cached(nm, 160)
                if (hit != null) h.img.setImageBitmap(hit) else h.img.setImageDrawable(null)
                if (hit == null) artExec.execute {
                    val bmp = try { Covers.loadCover(this@PlayerActivity, Uri.parse(u), nm, 160) } catch (_: Exception) { null }
                    if (bmp != null) runOnUiThread { if (h.img.tag == u) h.img.setImageBitmap(bmp) }
                }
                }
                h.row.setOnClickListener { val i = h.bindingAdapterPosition; if (i >= 0) playAt(i, true) }
                h.row.setOnLongClickListener {
                    val i = h.bindingAdapterPosition
                    if (i >= 0) GlassMenu.show(this@PlayerActivity, nm, listOf(
                        GlassMenu.Entry(R.drawable.ic_next, getString(R.string.queue_play_next)) {
                            if (i != queueIdx) { val to = if (i > queueIdx) queueIdx + 1 else queueIdx; moveQueue(i, to); notifyDataSetChanged() }
                        },
                        GlassMenu.Entry(R.drawable.ic_order, getString(R.string.queue_move_end)) {
                            if (i != queueIdx) { moveQueue(i, queueUris.size - 1); notifyDataSetChanged() }
                        },
                        GlassMenu.Entry(R.drawable.ic_close, getString(R.string.queue_remove), true) {
                            if (i == queueIdx) Toast.makeText(this@PlayerActivity, R.string.queue_cant_remove, Toast.LENGTH_SHORT).show()
                            else { removeQueue(i); notifyDataSetChanged(); updCount() }
                        }))
                    true
                }
                h.handle.setOnTouchListener { _, ev ->
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) touch.startDrag(h)
                    false
                }
            }
        }
        val red = android.graphics.Paint().apply { color = 0x99C4564A.toInt() }
        touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.LEFT) {
            override fun isLongPressDragEnabled() = false
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val a = vh.bindingAdapterPosition; val b = target.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                moveQueue(a, b); adapter.notifyItemMoved(a, b); return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val pos = vh.bindingAdapterPosition; if (pos < 0) return
                if (pos == queueIdx || queueUris.size < 2) {
                    adapter.notifyItemChanged(pos)
                    Toast.makeText(this@PlayerActivity, R.string.queue_cant_remove, Toast.LENGTH_SHORT).show()
                    return
                }
                removeQueue(pos); adapter.notifyItemRemoved(pos); updCount()
            }
            override fun onChildDraw(c: android.graphics.Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, state: Int, active: Boolean) {
                if (dX < 0) c.drawRect(vh.itemView.right + dX, vh.itemView.top.toFloat(), vh.itemView.right.toFloat(), vh.itemView.bottom.toFloat(), red)
                super.onChildDraw(c, rv, vh, dX, dY, state, active)
            }
        })
        rv.adapter = adapter
        touch.attachToRecyclerView(rv)
        queueAdapter = adapter
        sheet.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(6) })
        // Bottom row: repeat one, repeat all, shuffle (the open one is filled).
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // The three modes: in order (the list's own order), shuffle (mixes only this queue), repeat the same song.
        val defs = listOf(Triple(MODE_REPEAT, R.drawable.ic_repeat, R.string.mode_repeat),
            Triple(MODE_ORDER, R.drawable.ic_queue_order, R.string.mode_order), Triple(MODE_SHUFFLE, R.drawable.ic_shuffle, R.string.mode_shuffle))
        val views = mutableListOf<Pair<Int, LinearLayout>>()
        fun paintBtns() {
            val m = playMode()
            for ((mode, v) in views) {
                val on = m == mode
                v.background = GradientDrawable().apply { cornerRadius = px(24).toFloat(); setColor(if (on) Ui.gold(this@PlayerActivity) else Ui.surfaceSoft(this@PlayerActivity)) }
                val fg = if (on) Ui.ink(this@PlayerActivity) else Color.WHITE
                (v.getChildAt(0) as ImageView).setColorFilter(fg)
            }
        }
        for ((mode, ic, lab) in defs) {
            val v = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; isClickable = true
                setOnClickListener {
                    // Shuffle is a fresh mix on every press, also when it is already on; the repeat buttons switch on and off.
                    val on = mode == MODE_SHUFFLE || playMode() != mode
                    savePlayMode(if (on) mode else MODE_ORDER); paintBtns(); modeRefresh()
                    val nm = getString(if (on) lab else R.string.mode_order)
                    Toast.makeText(this@PlayerActivity, if (on && mode == MODE_SHUFFLE) nm + ": " + getString(R.string.shuffle_on) else nm, Toast.LENGTH_SHORT).show()
                }
            }
            v.addView(ImageView(this).apply { setImageResource(ic) }, LinearLayout.LayoutParams(px(22), px(22)))
            v.contentDescription = getString(lab)
            Press.apply(v)
            views.add(mode to v)
            btns.addView(v, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(8) })
        }
        paintBtns()
        sheet.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        queueSheet = sheet
        root.addView(sheet, FrameLayout.LayoutParams(-1, -1).apply { topMargin = px(96) })
        sheet.translationY = px(360).toFloat(); sheet.alpha = 0f
        sheet.animate().translationY(0f).alpha(1f).setDuration(280).setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
        rv.scrollToPosition((queueIdx - 1).coerceAtLeast(0))
    }

    /** Approximate continuous scroll for untimed lyrics: the panel follows the song's progress.
     *  Off unless the toggle is on; timed (LRC) lyrics keep their own per-line sync. */
    private var lyricTouchUntil = 0L
    private fun lyricsPaused() = android.os.SystemClock.uptimeMillis() < lyricTouchUntil

    private fun autoScrollLyrics(posMs: Long, durMs: Long) {
        if (lyricsPaused()) return
        if (!prefs.getBoolean("lyrics_autoscroll", true)) return
        val sc = lyricScroll ?: return
        if (sc.visibility != View.VISIBLE || lyricLines.isNotEmpty()) return
        val child = sc.getChildAt(0) ?: return
        val max = (child.height - sc.height).coerceAtLeast(0)
        if (max <= 0 || durMs <= 0) return
        sc.smoothScrollTo(0, ((max.toLong() * posMs.coerceIn(0L, durMs)) / durMs).toInt())
    }

    /** Highlights the current synced line and keeps it in view. */
    private fun updateLyrics(posMs: Long) {
        if (lyricLines.isEmpty() || lyricScroll?.visibility != View.VISIBLE) return
        var idx = -1
        for (i in lyricLines.indices) if (lyricLines[i].ms <= posMs) idx = i else break
        if (idx == lyricIdx) return
        lyricIdx = idx
        lyricViews.forEachIndexed { i, v ->
            v.setTextColor(if (i == idx) Color.WHITE else Ui.dimWhite(this@PlayerActivity))
            v.paint.isFakeBoldText = i == idx
        }
        if (idx >= 0) {
            val v = lyricViews[idx]
            if (!lyricsPaused()) lyricScroll?.smoothScrollTo(0, (v.top - px(120)).coerceAtLeast(0))
        }
    }

    private fun buildPanel(root: FrameLayout, p: ExoPlayer, video: Boolean, pv: PlayerView?, top: View) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = null
            setPadding(px(14), px(8), px(14), px(8))
        }
        // A thin seek bar with a small thumb.
        fun trackBar(c: Int) = GradientDrawable().apply { cornerRadius = px(4).toFloat(); setColor(c); setSize(0, px(if (video) 5 else 7)) }
        // Songs: the seek bar and times sit in one rounded glass container; the video bar stays bare like the reference.
        val seekBox: LinearLayout = if (video) panel else LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = glass(22); setPadding(px(12), px(12), px(12), px(8))
        }
        val seek = SeekBar(this).apply {
            max = 1000
            val ld = android.graphics.drawable.LayerDrawable(arrayOf(
                trackBar(Ui.strokeStrong(this@PlayerActivity)),
                android.graphics.drawable.ClipDrawable(trackBar(Ui.gold(this@PlayerActivity)), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)))
            ld.setId(0, android.R.id.background); ld.setId(1, android.R.id.progress)
            progressDrawable = ld
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(px(if (video) 2 else 3), Ui.gold(this@PlayerActivity))
                val t = if (video) 16 else 20; setSize(px(t), px(t))
            }
            splitTrack = false
            setPadding(px(8), px(2), px(8), px(2))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        seekBox.addView(seek, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        val times = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        val cur = TextView(this).apply { setTextColor(Ui.labelText(this@PlayerActivity)); textSize = 11f; text = "0:00" }
        val rem = TextView(this).apply { setTextColor(Ui.labelText(this@PlayerActivity)); textSize = 11f; gravity = Gravity.END; text = if (video) "0:00" else "-0:00" }
        times.addView(cur, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(rem, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        seekBox.addView(times)
        if (!video) panel.addView(seekBox, LinearLayout.LayoutParams(-1, -2))

        fun row() = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val controls = row()
        val extra = row()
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
        val play = ImageView(this).apply {
            setImageResource(R.drawable.ic_pause)
            if (video) {
                setColorFilter(Color.WHITE)
                setPadding(px(16), px(16), px(16), px(16))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE61E1E1E.toInt()) }
            } else {
                setColorFilter(Ui.ink(this@PlayerActivity))
                setPadding(px(20), px(20), px(20), px(20))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.goldSoft(this@PlayerActivity)) }
            }
            setOnClickListener { if (p.isPlaying) p.pause() else p.play() }
        }
        fun navBtn(res: Int, desc: Int, pick: () -> Int): ImageView = ImageView(this).apply {
            setImageResource(res); setColorFilter(if (video) Color.WHITE else Ui.playerIconWarm(this@PlayerActivity))
            setPadding(px(if (video) 16 else 10), px(if (video) 16 else 10), px(if (video) 16 else 10), px(if (video) 16 else 10))
            if (video) background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE61E1E1E.toInt()) }
            contentDescription = getString(desc)
            setOnClickListener {
                if (res == R.drawable.ic_prev && p.currentPosition > 3000) { p.seekTo(0); return@setOnClickListener }
                val i = pick(); if (i >= 0) playAt(i, res == R.drawable.ic_next)
            }
        }
        val prevBtn = navBtn(R.drawable.ic_prev, R.string.player_prev) { manualPrev() }
        val nextBtn = navBtn(R.drawable.ic_next, R.string.player_next) { manualNext() }
        // Shuffle switch: on = random order, off = in order.
        val shuffleBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_shuffle)
            setPadding(px(8), px(8), px(8), px(8))
            contentDescription = getString(R.string.mode_shuffle)
        }
        // One button for repeat one / in order / repeat all / shuffle / play once, same as the video player had.
        val cycle = intArrayOf(MODE_ORDER, MODE_ALL, MODE_REPEAT, MODE_SHUFFLE, MODE_ONCE)
        val icons = intArrayOf(R.drawable.ic_repeat, R.drawable.ic_order, R.drawable.ic_shuffle, R.drawable.ic_once, R.drawable.ic_repeat)
        val labels = intArrayOf(R.string.mode_repeat, R.string.mode_order, R.string.mode_shuffle, R.string.mode_once, R.string.mode_repeat_all)
        val icon = ImageView(this).apply { setColorFilter(Ui.gold(this@PlayerActivity)) }
        val label = TextView(this).apply { textSize = 8f; gravity = Gravity.CENTER; setTextColor(Ui.labelText(this@PlayerActivity)); maxLines = 1 }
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
            val sh = m == MODE_SHUFFLE
            // The queue button shows the current mode: shuffle arrows, repeat, repeat one, play once, or plain in-order.
            queueIconRef?.setImageResource(when (m) { MODE_SHUFFLE -> R.drawable.ic_queue_shuffle; MODE_ALL -> R.drawable.ic_queue_repeat; MODE_REPEAT -> R.drawable.ic_queue_repeat1; MODE_ONCE -> R.drawable.ic_queue_once; else -> R.drawable.ic_queue_order })
            queueIconRef?.setColorFilter(if (sh || m == MODE_REPEAT || m == MODE_ALL) Ui.gold(this@PlayerActivity) else Ui.playerIconWarm(this@PlayerActivity))
            shuffleBtn.setColorFilter(if (sh) Ui.ink(this@PlayerActivity) else 0xCCFFFFFF.toInt())
            shuffleBtn.background = if (sh) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.gold(this@PlayerActivity)) } else null
            shuffleBtn.contentDescription = getString(R.string.mode_shuffle) + (if (sh) ": " + getString(R.string.shuffle_on) else ": " + getString(R.string.shuffle_off))
            p.repeatMode = if (m == MODE_REPEAT) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            navRefresh()
        }
        box.setOnClickListener { savePlayMode(cycle[(cycle.indexOf(playMode()) + 1) % cycle.size]); refreshMode() }
        shuffleBtn.setOnClickListener {
            val on = playMode() != MODE_SHUFFLE
            savePlayMode(if (on) MODE_SHUFFLE else MODE_ORDER); refreshMode()
            Toast.makeText(this, getString(R.string.mode_shuffle) + ": " + getString(if (on) R.string.shuffle_on else R.string.shuffle_off), Toast.LENGTH_SHORT).show()
        }
        navRefresh = {
            // Dimmed when there is nothing before / after in the list the file was opened from.
            prevBtn.alpha = if (queueIdx > 0 || history.isNotEmpty() || p.currentPosition > 3000) 1f else 0.35f
            val m = playMode()
            nextBtn.alpha = if (queueIdx >= 0 && (queueIdx + 1 < queueUris.size || ((m == MODE_SHUFFLE || m == MODE_ALL) && queueUris.size > 1))) 1f else 0.35f
        }
        // Row 1: shuffle (video) or repeat/mode (songs), previous, play/pause, next, repeat/mode (video) or queue (songs).
        val queueBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_queue_order); setColorFilter(Color.WHITE); setPadding(px(8), px(8), px(8), px(8))
            contentDescription = getString(R.string.queue_title)
            setOnClickListener { showQueue() }
        }
        if (video) {
            // Reference: three round buttons, previous / play / next, spread evenly. Play mode moved into the three-dots sheet.
            controls.setPadding(px(18), 0, px(18), 0)
            controls.addView(prevBtn, LinearLayout.LayoutParams(px(60), px(60)))
            controls.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            controls.addView(play, LinearLayout.LayoutParams(px(60), px(60)))
            controls.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            controls.addView(nextBtn, LinearLayout.LayoutParams(px(60), px(60)))
            Press.apply(play, true); Press.apply(prevBtn, true); Press.apply(nextBtn, true)
        } else {
            // Song: previous (left), play/pause (centre), next (right), nothing else.
            controls.addView(prevBtn, LinearLayout.LayoutParams(0, px(56), 1f))
            controls.addView(play, LinearLayout.LayoutParams(px(72), px(72)))
            controls.addView(nextBtn, LinearLayout.LayoutParams(0, px(56), 1f))
        }
        modeRefresh = { refreshMode() }
        // Row 2: speed, 10 seconds back, 10 seconds forward, fullscreen. The close X that used to sit here is gone:
        // the enlarge button takes its place, and the device Back button leaves the video.
        speedAction = { speed.performClick(); speed.text.toString() }
        fun pillIcon(res: Int, desc: Int, go: () -> Unit) = ImageView(this).apply {
            setImageResource(res); setColorFilter(Color.WHITE)
            setPadding(px(10), px(10), px(10), px(10)); contentDescription = getString(desc)
            setOnClickListener { go() }
        }
        if (video) {
            // Reference: one rounded row with audio only (headphones), speed, lock and rotate.
            extra.background = glass(26)
            extra.setPadding(px(8), px(4), px(8), px(4))
            val head = pillIcon(R.drawable.ic_headphones, R.string.player_audio_only) { audioOnlyAction() }
            audioOnlyBtn = head
            head.setColorFilter(if (audioOnlyMode) Ui.gold(this) else Color.WHITE)
            extra.addView(head, LinearLayout.LayoutParams(0, px(44), 1f))
            extra.addView(speed, LinearLayout.LayoutParams(0, px(44), 1f))
            extra.addView(pillIcon(R.drawable.ic_lock, R.string.player_lock) { lockAction() }, LinearLayout.LayoutParams(0, px(44), 1f))
            extra.addView(pillIcon(R.drawable.ic_rotate, R.string.player_fullscreen) { toggleFullscreen() }, LinearLayout.LayoutParams(0, px(44), 1f))
        }
        refreshMode()
        panel.addView(controls, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
        if (video) {
            panel.addView(extra, 0, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(14) })
            times.setPadding(px(6), 0, px(6), 0)
        } else {
            // Same bottom row as the reference: sound (left), Lyrics pill (centre), shuffle switch (right).
            val pill = TextView(this).apply {
                text = getString(R.string.lyrics_btn); textSize = 14f; paint.isFakeBoldText = true
                setTextColor(Ui.labelText(this@PlayerActivity)); background = glass(20)
                setPadding(px(22), px(8), px(22), px(8)); gravity = Gravity.CENTER
                setOnClickListener {
                    val sh = lyricSheetBox ?: return@setOnClickListener
                    val show = !lyricsOn
                    text = getString(if (show) R.string.lyrics_cover else R.string.lyrics_btn)
                    lyricIdx = -1
                    val headView = lyricHead
                    morphAnim?.cancel(); headView?.animate()?.cancel(); sh.animate().cancel()
                    val startP = if (morphDragActive) lyricMorphP else if (show) 1f else 0f
                    morphDragActive = false
                    morphBusy = true
                    lyricsOn = show
                    headView?.visibility = View.VISIBLE
                    sh.visibility = View.VISIBLE
                    // Both screens stay visible while the small cover and the big cover turn into each other.
                    morphViews(View.VISIBLE)
                    fitLyrics()
                    applyMorph(startP)
                    if (show) animateMorph(0f, 340) { endMorph(true) } else animateMorph(1f, 340) { endMorph(false) }
                }
            }
            lyricsToggle = { pill.performClick() }
            val bottom = row()
            bottom.addView(View(this), LinearLayout.LayoutParams(px(44), px(44)))
            bottom.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            bottom.addView(pill, LinearLayout.LayoutParams(-2, -2))
            bottom.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            queueBtn.setPadding(px(10), px(10), px(10), px(10))
            bottom.addView(queueBtn, LinearLayout.LayoutParams(px(44), px(44)))
            queueIconRef = queueBtn
            Press.apply(pill); Press.apply(queueBtn, true); Press.apply(play, true); Press.apply(prevBtn, true); Press.apply(nextBtn, true)
            refreshMode()
            panel.addView(bottom, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(10) })
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
            .apply { setMargins(px(14), 0, px(14), px(28)) })
        panelRef = panel
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitLyrics() }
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
        var seekAnim: android.animation.ObjectAnimator? = null
        val t = object : Runnable {
            override fun run() {
                val d = p.duration
                if (d > 0 && !dragging) {
                    // The bar glides between ticks instead of jumping every half second.
                    val target = (p.currentPosition * 1000 / d).toInt()
                    seekAnim?.cancel()
                    seekAnim = android.animation.ObjectAnimator.ofInt(seek, "progress", seek.progress, target).apply {
                        duration = 450; interpolator = android.view.animation.LinearInterpolator(); start()
                    }
                    cur.text = clock(p.currentPosition)
                    rem.text = if (video) clock(d) else "-" + clock(d - p.currentPosition)
                }
                updateLyrics(p.currentPosition)
                autoScrollLyrics(p.currentPosition, p.duration)
                if (kindNow == FileKind.VIDEO) rememberPos(p)
                if (lyricSheetBox?.visibility == View.VISIBLE) {
                    if (d > 0) lyricHeadBar?.setTarget(p.currentPosition * 100f / d)
                    lyricHeadPlay?.setImageResource(if (p.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                }
                handler.postDelayed(this, 500)
            }
        }
        ticker = t
        handler.post(t)
        if (video && pv != null) {
            val hide = Runnable { if (p.isPlaying) { panel.visibility = View.GONE; top.visibility = View.GONE } }
            fun show() {
                if (videoLocked) return
                panel.visibility = View.VISIBLE; top.visibility = View.VISIBLE
                handler.removeCallbacks(hide); handler.postDelayed(hide, 3500)
            }
            // Double-tap the right half to skip forward 10 s, the left half to skip back 10 s (single tap still shows/hides the controls).
            fun indicator(side: Int, label: String): TextView = TextView(this).apply {
                text = label; textSize = 18f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(0x66000000); setStroke(px(1), Ui.strokeStrong(this@PlayerActivity))
                }
                alpha = 0f
                root.addView(this, FrameLayout.LayoutParams(px(96), px(96), side or Gravity.CENTER_VERTICAL).apply {
                    marginStart = px(40); marginEnd = px(40)
                })
            }
            // Lock: hides the controls and ignores touches until the small lock button is tapped.
            val lockOv = ImageView(this).apply {
                setImageResource(R.drawable.ic_lock); setColorFilter(Color.WHITE)
                setPadding(px(14), px(14), px(14), px(14)); background = glass(26)
                contentDescription = getString(R.string.player_unlock); visibility = View.GONE
            }
            root.addView(lockOv, FrameLayout.LayoutParams(px(52), px(52), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = px(20) })
            val hideLockOv = Runnable { lockOv.visibility = View.GONE }
            fun flashLock() { lockOv.visibility = View.VISIBLE; handler.removeCallbacks(hideLockOv); handler.postDelayed(hideLockOv, 2500) }
            lockAction = {
                videoLocked = true
                handler.removeCallbacks(hide)
                panel.visibility = View.GONE; top.visibility = View.GONE
                flashLock()
            }
            lockOv.setOnClickListener {
                videoLocked = false; handler.removeCallbacks(hideLockOv); lockOv.visibility = View.GONE
                Toast.makeText(this, R.string.player_unlocked, Toast.LENGTH_SHORT).show()
                show()
            }
            // Physical sides on purpose (LEFT/RIGHT, not START/END): the touch x is physical, so Arabic mirroring must not swap them.
            val leftInd = indicator(Gravity.LEFT, "")
            val rightInd = indicator(Gravity.RIGHT, "")
            val midInd = ImageView(this).apply {
                setColorFilter(Color.WHITE); setPadding(px(24), px(24), px(24), px(24)); alpha = 0f
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000); setStroke(px(1), Ui.strokeStrong(this@PlayerActivity)) }
            }
            root.addView(midInd, FrameLayout.LayoutParams(px(96), px(96), Gravity.CENTER))
            fun flashMid(playing: Boolean) {
                midInd.setImageResource(if (playing) R.drawable.ic_play else R.drawable.ic_pause)
                midInd.animate().cancel()
                midInd.scaleX = 0.8f; midInd.scaleY = 0.8f; midInd.alpha = 1f
                midInd.animate().scaleX(1f).scaleY(1f).setDuration(160).withEndAction {
                    midInd.animate().alpha(0f).setStartDelay(350).setDuration(250).start()
                }.start()
            }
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
            root.addView(holdInd, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                // At the very top of the screen (below the status bar when it is showing), so it does not cover the picture or subtitles.
                val sb = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else 0 }
                topMargin = px(8) + (if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 0 else sb)
            })
            var holding = false
            var holdPrev = 1f
            fun endHold() {
                if (!holding) return
                holding = false
                p.setPlaybackSpeed(holdPrev)
                holdInd.visibility = View.GONE
            }
            // Swipe gestures: up/down on the left half = brightness, on the right half = volume, sideways = seek.
            val gestInd = TextView(this).apply {
                textSize = 15f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
                setPadding(px(16), px(8), px(16), px(8)); background = glass(18); visibility = View.GONE
            }
            root.addView(gestInd, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(160) })
            val audioMgr = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
            var gMode = 0
            var seekStart = 0L
            var seekTarget = 0L
            var volAcc = 0f
            var briNow = -1f
            val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
            fun endGesture() {
                if (gMode == 3) p.seekTo(seekTarget)
                gMode = 0
                gestInd.animate().cancel()
                gestInd.animate().alpha(0f).setStartDelay(350).setDuration(200).withEndAction { gestInd.visibility = View.GONE }.start()
            }
            val gestures = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: android.view.MotionEvent): Boolean { gMode = 0; return true }
                override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, dx: Float, dy: Float): Boolean {
                    if (e1 == null || holding) return false
                    val mx = e2.x - e1.x; val my = e2.y - e1.y
                    if (gMode == 0) {
                        if (Math.abs(mx) > slop * 2 && Math.abs(mx) > Math.abs(my)) { gMode = 3; seekStart = p.currentPosition }
                        else if (Math.abs(my) > slop * 2) {
                            gMode = if (e1.x < pv.width / 2f) 1 else 2
                            briNow = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
                            volAcc = audioMgr.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat()
                        } else return false
                        gestInd.animate().cancel(); gestInd.alpha = 1f; gestInd.visibility = View.VISIBLE
                    }
                    when (gMode) {
                        1 -> {
                            briNow = (briNow + dy / pv.height * 1.3f).coerceIn(0.02f, 1f)
                            window.attributes = window.attributes.apply { screenBrightness = briNow }
                            gestInd.text = "\u2600  " + Math.round(briNow * 100) + "%"
                        }
                        2 -> {
                            val max = audioMgr.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                            volAcc = (volAcc + dy / pv.height * max * 1.3f).coerceIn(0f, max.toFloat())
                            audioMgr.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(volAcc), 0)
                            gestInd.text = "\u266A  " + Math.round(volAcc * 100f / max) + "%"
                        }
                        3 -> {
                            val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                            seekTarget = (seekStart + (mx / pv.width * 120_000L).toLong()).coerceIn(0L, dur)
                            gestInd.text = clock(seekTarget) + "  (" + (if (seekTarget >= seekStart) "+" else "-") + Math.abs((seekTarget - seekStart) / 1000) + " s)"
                        }
                    }
                    return true
                }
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
                    // Middle third: pause / play. Left third: back 10 s. Right third: forward 10 s (physical sides).
                    if (e.x > pv.width / 3f && e.x < pv.width * 2f / 3f) {
                        val willPlay = !p.isPlaying
                        if (willPlay) p.play() else p.pause()
                        flashMid(willPlay)
                        return true
                    }
                    val forward = e.x > pv.width / 2f
                    val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    p.seekTo((p.currentPosition + (if (forward) 10_000L else -10_000L)).coerceIn(0L, dur))
                    flash(if (forward) rightInd else leftInd, forward)
                    return true
                }
            })
            pv.setOnTouchListener { v, ev ->
                if (videoLocked) {
                    if (ev.action == android.view.MotionEvent.ACTION_UP) flashLock()
                    return@setOnTouchListener true
                }
                val handled = gestures.onTouchEvent(ev)
                if (ev.action == android.view.MotionEvent.ACTION_UP || ev.action == android.view.MotionEvent.ACTION_CANCEL) { endHold(); if (gMode != 0) endGesture() }
                if (ev.action == android.view.MotionEvent.ACTION_UP) v.performClick()
                handled
            }
            p.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) show() else if (!videoLocked) { panel.visibility = View.VISIBLE; top.visibility = View.VISIBLE } }
            })
            show()
        }
    }

    private var topRef: View? = null
    private var audioOnlyAction: () -> Unit = {}
    private var audioOnlyBtn: ImageView? = null
    private var lockAction: () -> Unit = {}
    private var videoLocked = false


    // ---- video three-dots sheet: everything that used to crowd the video screen

    private fun showVideoSheet(p: ExoPlayer) {
        val pv = playerView
        val dlg = android.app.Dialog(this)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val r = px(26).toFloat()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(10), px(20), px(18))
            background = GradientDrawable().apply { setColor(Ui.sheetPanel(this@PlayerActivity)); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        }
        sheet.addView(View(this).apply {
            background = GradientDrawable().apply { cornerRadius = px(3).toFloat(); setColor(Ui.sheetHandle(this@PlayerActivity)) }
        }, LinearLayout.LayoutParams(px(44), px(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(14) })
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply {
            text = curName(); maxLines = 1; textSize = 17f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
            ellipsize = android.text.TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_LTR; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(10) })
        head.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_share); setColorFilter(Ui.sheetIcon(this@PlayerActivity)); setPadding(px(8), px(8), px(8), px(8))
            contentDescription = getString(R.string.menu_share)
            setOnClickListener { dlg.dismiss(); shareCurrent() }
        }, LinearLayout.LayoutParams(px(40), px(40)))
        sheet.addView(head)
        val h = p.videoFormat?.height ?: 0
        val dur = if (p.duration > 0) clock(p.duration) else ""
        sheet.addView(TextView(this).apply {
            text = listOf(if (h > 0) "${h}P" else "", dur).filter { it.isNotEmpty() }.joinToString(" | ")
            textSize = 13f; setTextColor(Ui.sheetText(this@PlayerActivity)); setPadding(0, px(8), 0, px(12))
        })
        fun divider() = sheet.addView(View(this).apply { setBackgroundColor(Ui.sheetLine(this@PlayerActivity)) },
            LinearLayout.LayoutParams(-1, px(1)).apply { topMargin = px(2); bottomMargin = px(2) })
        divider()
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun row(icon: Int, label: String, value: String?, go: () -> Unit) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, px(4), 0, px(4)); isClickable = true
                setOnClickListener { dlg.dismiss(); go() }
            }
            line.addView(ImageView(this).apply { setImageResource(icon); setColorFilter(Ui.sheetIcon(this@PlayerActivity)) }, LinearLayout.LayoutParams(px(24), px(24)))
            line.addView(TextView(this).apply { text = label; textSize = 16f; setTextColor(Color.WHITE); maxLines = 1; gravity = Gravity.CENTER_VERTICAL },
                LinearLayout.LayoutParams(0, px(52), 1f).apply { marginStart = px(22) })
            if (value != null) line.addView(TextView(this).apply {
                text = value; textSize = 14f; setTextColor(Ui.sheetText(this@PlayerActivity)); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = px(150)
            })
            rows.addView(line, LinearLayout.LayoutParams(-1, px(56)))
        }
        // Floating window
        row(R.drawable.ic_pip, getString(R.string.video_floating), null) { enterPip() }
        // Scale adjust
        val scales = listOf(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT to R.string.scale_original,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM to R.string.scale_fill,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL to R.string.scale_stretch,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH to R.string.scale_width)
        val curScale = scales.firstOrNull { it.first == (pv?.resizeMode ?: 0) } ?: scales[0]
        row(R.drawable.ic_scale, getString(R.string.scale_title), getString(curScale.second)) {
            GlassMenu.show(this, getString(R.string.scale_title), scales.map { sc ->
                GlassMenu.Entry(R.drawable.ic_scale, getString(sc.second), false, sc.first == curScale.first) { pv?.resizeMode = sc.first }
            })
        }
        // Play mode
        val modeNames = intArrayOf(R.string.mode_repeat, R.string.mode_order, R.string.mode_shuffle, R.string.mode_once, R.string.mode_repeat_all)
        row(R.drawable.ic_repeat, getString(R.string.mode_title), getString(modeNames[playMode()])) {
            GlassMenu.show(this, getString(R.string.mode_title), modeNames.indices.map { m ->
                GlassMenu.Entry(R.drawable.ic_repeat, getString(modeNames[m]), false, m == playMode()) { savePlayMode(m); modeRefresh() }
            })
        }
        // Subtitles / CC
        val texts = p.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.length > 0 }
        val onText = texts.firstOrNull { it.isSelected }
        val ccValue = if (onText == null) getString(R.string.player_captions_off) else onText.getTrackFormat(0).let { f ->
            f.label ?: f.language?.let { Subs.languageName(it) } ?: getString(R.string.player_captions_n, texts.indexOf(onText) + 1) }
        row(R.drawable.ic_cc, getString(R.string.player_captions), ccValue) { showCaptionChooser(p) }
        // Audio track
        val auds = p.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.length > 0 }
        fun audLabel(i: Int): String {
            val lang = auds[i].getTrackFormat(0).language?.takeIf { it != "und" }
            return getString(R.string.audio_track_n, i + 1) + (if (lang != null) " - [" + lang + "]" else "")
        }
        val selAud = auds.indexOfFirst { it.isSelected }
        row(R.drawable.ic_audiotrack, getString(R.string.audio_track), if (auds.isEmpty()) getString(R.string.audio_track_none) else audLabel(maxOf(selAud, 0))) {
            if (auds.size > 1) GlassMenu.show(this, getString(R.string.audio_track), auds.indices.map { i ->
                GlassMenu.Entry(R.drawable.ic_audiotrack, audLabel(i), false, i == selAud) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(auds[i].mediaTrackGroup, 0)).build()
                }
            }) else Toast.makeText(this, R.string.audio_track_none, Toast.LENGTH_SHORT).show()
        }
        rows.addView(View(this).apply { setBackgroundColor(Ui.sheetLine(this@PlayerActivity)) },
            LinearLayout.LayoutParams(-1, px(1)).apply { topMargin = px(4); bottomMargin = px(4) })
        // Add to playlist
        row(R.drawable.ic_playlist_add, getString(R.string.pl_add_to), null) { addCurrentToPlaylist() }
        sheet.addView(android.widget.ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, -2))
        dlg.setContentView(sheet)
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.35f)
        }
        dlg.show()
    }

    private fun enterPip() {
        try {
            val pv = playerView
            val vs = player?.videoSize
            val ratio = if (vs != null && vs.width > 0 && vs.height > 0) android.util.Rational(vs.width, vs.height) else android.util.Rational(16, 9)
            val r = if (ratio.toFloat() > 2.39f || ratio.toFloat() < 0.42f) android.util.Rational(16, 9) else ratio
            if (pv != null) enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(r).build())
        } catch (_: Exception) {}
    }

    /** Leaving the app while a video is playing drops straight into the floating window so it keeps
     *  playing; a paused or closed video is left exactly as it is. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val p = player ?: return
        if (kindNow != FileKind.VIDEO || audioOnlyMode || playerView == null) return
        if (!p.isPlaying || isInPictureInPictureMode) return
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) { panelRef?.visibility = View.GONE; topRef?.visibility = View.GONE }
        else if (!videoLocked && !lyricsOn) { panelRef?.visibility = View.VISIBLE; topRef?.visibility = View.VISIBLE }
    }

    /** True while this screen is holding the display awake (see applyKeepScreen). */
    private var screenHeld = false

    /** A video that is playing keeps the display awake. Without this the phone's own screen-off timer turns the screen
     *  off in the middle of a video, and the video is then only heard. Songs never hold it: an audio screen nobody is
     *  looking at should let the display sleep. It is released the moment playback pauses, ends or the screen closes,
     *  so the phone goes back to its normal screen-off timing. */
    private fun applyKeepScreen() {
        val want = kindNow == FileKind.VIDEO && player?.isPlaying == true && !isFinishing && !isDestroyed
        if (want == screenHeld) return
        screenHeld = want
        if (want) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStart() {
        super.onStart()
        // Back on screen: the in-app controls take over from the notification.
        // (An older screen of a song that was replaced must not stop the service of the song now playing.)
        if (player != null && PlaybackBridge.player === player) stopService(Intent(this, PlaybackService::class.java))
        adoptBridgeQueue()
        applyKeepScreen()
        AppLock.onStart(this)
    }

    override fun finish() {
        super.finish()
        // Closing with the arrow or the back key slides the screen down; a swipe has already moved it away.
        if (!swipedAway) overridePendingTransition(R.anim.stay, R.anim.player_out)
    }

    override fun onBackPressed() {
        if (lyricsSheet != null) { closeLyricsSheet(); return }
        if (lyricsOn) { lyricsToggle(); return }
        if (queueSheet != null) { showQueue(); return }
        if (AppLock.locked()) { moveTaskToBack(true); return }
        // Fullscreen video (landscape): the first Back returns to the normal screen, the next one leaves the video.
        if (kindNow == FileKind.VIDEO && playerView != null &&
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) { toggleFullscreen(); return }
        super.onBackPressed()
    }

    override fun onStop() {
        super.onStop()
        // The display is the phone's again: whatever plays on from here (a song, a floating video) holds no screen.
        screenHeld = false
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        AppLock.onStop(this)
        player?.let { if (kindNow == FileKind.VIDEO) rememberPos(it) }
        // Songs and audio-only video keep playing in the background (the service shows the notification); video pauses,
        // except in the floating (picture-in-picture) window, which is meant to keep playing over other apps.
        val keepPlaying = backgroundAudio() && player?.let { wantsToPlay(it) } == true
        if (!isInPictureInPictureMode && !keepPlaying) player?.pause()
        // Arm the foreground service again: onStart() stopped it when the screen came back, and without it Android
        // may kill the process while the song plays in another app or with the screen off.
        if (keepPlaying) syncService()
    }

    override fun onDestroy() {
        Ui.accentOverride = null
        try { resumeDialog?.dismiss() } catch (_: Exception) {}
        player?.let { if (kindNow == FileKind.VIDEO) rememberPos(it) }
        // Only the newest screen may clear this: an older one destroyed late would make the service and the new screen both advance the queue.
        if (PlaybackBridge.screenOwner === this || PlaybackBridge.screenOwner == null) {
            PlaybackBridge.screenOpen = false; PlaybackBridge.screenOwner = null
        }
        closeLyricsSheet()
        stopViz()
        playHandler.removeCallbacksAndMessages(null)
        if (playLogging) savePlayLog()
        handler.removeCallbacks(fadeRun)
        ticker?.let { handler.removeCallbacks(it) }
        playerView?.player = null
        // Music (and audio-only video) keeps playing when the screen closes: the mini-player in the Player tab
        // and the background notification take over. Video stops with the screen as before.
        // A paused song stays loaded too: collapsing the full player only minimizes it to the mini-player.
        val keepPlaying = backgroundAudio() && player != null
        // An older screen whose song was already replaced no longer owns the shared player, the notification or the effects:
        // touching them here used to remove the notification and the mini-player of the song that is playing now.
        val ownsShared = PlaybackBridge.player === player
        if (!keepPlaying && ownsShared) {
            stopService(Intent(this, PlaybackService::class.java))
            PlaybackBridge.player = null
            PlaybackBridge.releaseEffects()
            player?.release()
        } else if (!keepPlaying && !ownsShared) {
            try { player?.release() } catch (_: Exception) { }
        }
        player = null
        super.onDestroy()
    }
}
