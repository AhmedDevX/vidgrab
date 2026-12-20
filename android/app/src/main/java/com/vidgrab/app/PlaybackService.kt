package com.vidgrab.app

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** What the in-app player shares with the background-playback service and the mini-player. */
object PlaybackBridge {
    @Volatile var player: ExoPlayer? = null
    @Volatile var title: String = ""
    @Volatile var uri: String = ""
    @Volatile var kind: String = "AUDIO"
    @Volatile var queueUris: List<String> = emptyList()
    @Volatile var queueNames: List<String> = emptyList()
    @Volatile var queueIdx: Int = -1
    /** The queue in its natural (list) order while shuffle has mixed it; shuffle off puts it back. Null when not mixed. */
    @Volatile var naturalUris: List<String>? = null
    @Volatile var naturalNames: List<String>? = null

    fun markNatural(u: List<String>, n: List<String>) { if (naturalUris == null) { naturalUris = ArrayList(u); naturalNames = ArrayList(n) } }

    /** Shuffle was switched off: the queue returns to its list order, keeping the playing song. False when nothing was mixed. */
    fun restoreNatural(): Boolean {
        val nu = naturalUris ?: return false
        val nn = naturalNames ?: emptyList()
        val cur = queueUris.getOrNull(queueIdx)
        naturalUris = null; naturalNames = null
        queueUris = nu; queueNames = nn
        queueIdx = if (cur == null) 0 else nu.indexOf(cur).coerceAtLeast(0)
        return true
    }

    /** Puts songs in the queue right after the one playing now (songs already in it are skipped). Returns how many were added. */
    fun addToQueue(u: List<String>, n: List<String>): Int {
        val have = queueUris.toHashSet()
        val au = ArrayList<String>(); val an = ArrayList<String>()
        for (i in u.indices) if (u[i] !in have && u[i] !in au) { au.add(u[i]); an.add(n.getOrNull(i) ?: "") }
        if (au.isEmpty()) return 0
        val cur = queueUris.getOrNull(queueIdx)
        val names = ArrayList(queueNames); while (names.size < queueUris.size) names.add("")
        // Next in line, not last: with the first song playing the new one is second, and after two songs have played
        // it is the fourth. Nothing playing (or an index that no longer matches the queue) means the end of the queue.
        val at = if (queueIdx in queueUris.indices) queueIdx + 1 else queueUris.size
        val nu = ArrayList<String>(queueUris.size + au.size)
        nu.addAll(queueUris.subList(0, at)); nu.addAll(au); nu.addAll(queueUris.subList(at, queueUris.size))
        val nn = ArrayList<String>(names.size + an.size)
        nn.addAll(names.subList(0, at)); nn.addAll(an); nn.addAll(names.subList(at, names.size))
        queueUris = nu; queueNames = nn
        // The same place in the natural (unshuffled) order, so switching shuffle off keeps it next to where it was added.
        naturalUris?.let { nat ->
            val natNames = (naturalNames ?: emptyList()).toMutableList()
            while (natNames.size < nat.size) natNames.add("")
            val i = if (cur == null) -1 else nat.indexOf(cur)
            val natAt = if (i >= 0) i + 1 else nat.size
            val mu = ArrayList<String>(nat.size + au.size)
            mu.addAll(nat.subList(0, natAt)); mu.addAll(au); mu.addAll(nat.subList(natAt, nat.size))
            val mn = ArrayList<String>(natNames.size + an.size)
            mn.addAll(natNames.subList(0, natAt)); mn.addAll(an); mn.addAll(natNames.subList(natAt, natNames.size))
            naturalUris = mu; naturalNames = mn
        }
        return au.size
    }
    /** True while the full player screen is open; it then handles "next song" itself. */
    @Volatile var screenOpen: Boolean = false
    /** The player screen that currently owns [screenOpen]; an older screen being destroyed must not clear it. */
    @Volatile var screenOwner: Any? = null
    /** True while the background service is running (it follows the shared player by itself, so nobody needs to restart it). */
    @Volatile var serviceUp: Boolean = false
    /** Listeners the open player screen attached to the shared player; removed when that screen is recreated. */
    val screenListeners = java.util.concurrent.CopyOnWriteArrayList<androidx.media3.common.Player.Listener>()

    @Volatile var eq: android.media.audiofx.Equalizer? = null
    @Volatile var bass: android.media.audiofx.BassBoost? = null
    @Volatile var loud: android.media.audiofx.LoudnessEnhancer? = null
    fun releaseEffects() {
        try { eq?.release() } catch (_: Exception) {}
        try { bass?.release() } catch (_: Exception) {}
        try { loud?.release() } catch (_: Exception) {}
        eq = null; bass = null; loud = null
    }

    private val sleepHandler = Handler(Looper.getMainLooper())
    private var sleepRun: Runnable? = null
    @Volatile var sleepEndsAt: Long = 0L

    /** Pauses the music after [minutes] (0 = cancel). Lives here so it still fires when the player screen is closed. */
    fun setSleep(minutes: Int) {
        sleepRun?.let { sleepHandler.removeCallbacks(it) }
        sleepRun = null; sleepEndsAt = 0L
        if (minutes <= 0) return
        sleepEndsAt = System.currentTimeMillis() + minutes * 60_000L
        val r = Runnable { try { player?.pause() } catch (_: Exception) {}; sleepEndsAt = 0L }
        sleepRun = r
        sleepHandler.postDelayed(r, minutes * 60_000L)
    }
}

/** Which song comes next, for the background service (the player screen has the same rules). Modes follow the
 *  player's switches: repeat one, in order, shuffle, play once, repeat all. */
object PlayQueue {
    private val left = mutableListOf<Int>()
    private var leftFor: List<String>? = null

    fun mode(c: android.content.Context): Int {
        val p = c.getSharedPreferences("vidgrab_settings", android.content.Context.MODE_PRIVATE)
        return when {
            p.getBoolean("loop_video", false) -> 0
            !p.getBoolean("autoplay_next", true) -> 3
            p.getBoolean("play_shuffle", false) -> 2
            p.getBoolean("loop_all", false) -> 4
            else -> 1
        }
    }

    /** Next index, or -1 to stop. [manual] = the user pressed Next (so Play once still moves on). */
    fun next(c: android.content.Context, idx: Int, queue: List<String>, manual: Boolean): Int {
        if (idx < 0 || queue.isEmpty()) return -1
        val m = mode(c)
        if (m == 2) {
            if (queue.size < 2) return -1
            // The player already mixed this queue (the list the user sees): Next follows that order, wrapping at the end.
            if (PlaybackBridge.naturalUris != null && queue === PlaybackBridge.queueUris) return if (idx + 1 < queue.size) idx + 1 else 0
            if (leftFor !== queue || left.isEmpty()) { leftFor = queue; left.clear(); left.addAll(queue.indices.filter { it != idx }.shuffled()) }
            return left.removeAt(0)
        }
        if (idx + 1 < queue.size) return if (m == 3 && !manual) -1 else idx + 1
        return if (m == 4) 0 else -1
    }
}

/** Keeps audio playing when the app is off screen or the phone is locked, and shows a media notification with
 *  cover art, live progress and previous / play-pause / next / stop controls. The player itself stays in
 *  PlayerActivity; this service keeps the process alive and mirrors the shared PlaybackBridge state. */
class PlaybackService : Service() {
    companion object {
        const val ACTION_TOGGLE = "com.samagrab.app.PLAYBACK_TOGGLE"
        const val ACTION_STOP = "com.samagrab.app.PLAYBACK_STOP"
        const val ACTION_NEXT = "com.samagrab.app.PLAYBACK_NEXT"
        const val ACTION_PREV = "com.samagrab.app.PLAYBACK_PREV"
        private const val NOTIF_ID = 4711
    }

    private var attached: Player? = null
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSessionCompat? = null
    @Volatile private var art: Bitmap? = null
    @Volatile private var artFor: String = ""
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = refresh()
        override fun onPlaybackStateChanged(state: Int) {
            refresh()
            // The player screen is closed and the song ended: carry on with the playlist (it used to stop here).
            if (state == Player.STATE_ENDED && !PlaybackBridge.screenOpen) {
                val q = PlaybackBridge.queueUris
                val n = PlayQueue.next(this@PlaybackService, PlaybackBridge.queueIdx, q, false)
                if (n >= 0) playIndex(n)
            }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = refresh()
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = refresh()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun action(code: Int, act: String): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, PlaybackService::class.java).setAction(act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun openIntent(): PendingIntent =
        PendingIntent.getActivity(this, 0,
            Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun ensureSession(): MediaSessionCompat {
        val s = session ?: MediaSessionCompat(this, "vidgrab").apply {
            setSessionActivity(openIntent())
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { PlaybackBridge.player?.play() }
                override fun onPause() { PlaybackBridge.player?.pause() }
                override fun onSeekTo(pos: Long) { PlaybackBridge.player?.seekTo(pos) }
                override fun onSkipToNext() { skip(1) }
                override fun onSkipToPrevious() { skip(-1) }
            })
            isActive = true
        }
        session = s
        return s
    }

    /** Move one step in the shared queue, the same switch the in-player next/previous buttons do. */
    private fun skip(delta: Int) {
        val p = PlaybackBridge.player ?: return
        val q = PlaybackBridge.queueUris
        if (delta < 0 && p.currentPosition > 3000) { p.seekTo(0); return }
        val i = if (delta > 0) PlayQueue.next(this, PlaybackBridge.queueIdx, q, true) else PlaybackBridge.queueIdx - 1
        if (q.isEmpty() || i < 0 || i >= q.size) return
        playIndex(i)
    }

    private fun playIndex(i: Int) {
        val p = PlaybackBridge.player ?: return
        val q = PlaybackBridge.queueUris
        if (i < 0 || i >= q.size) return
        val label = PlaybackBridge.queueNames.getOrNull(i) ?: ""
        PlaybackBridge.title = label
        PlaybackBridge.uri = q[i]
        PlaybackBridge.queueIdx = i
        PlayCounts.bump(this, q[i])
        p.setMediaItem(if (PlaybackBridge.kind == FileKind.VIDEO.name) SubFiles.mediaItem(this, Uri.parse(q[i]), label)
            else MediaItem.fromUri(Uri.parse(q[i])))
        p.prepare()
        p.playWhenReady = true
    }

    /** Cover art for the current track, loaded off the main thread and cached per track. */
    private fun loadArt() {
        val key = PlaybackBridge.uri + "|" + PlaybackBridge.title
        if (key == artFor) return
        artFor = key
        art = null
        if (PlaybackBridge.uri.isEmpty()) return
        Thread {
            val bmp = try { Covers.loadCover(this, Uri.parse(PlaybackBridge.uri), PlaybackBridge.title, 512) } catch (_: Exception) { null }
            // ExoPlayer may only be touched on the main thread, so hand the result back there.
            main.post { if (artFor == key) { art = bmp; refresh() } }
        }.start()
    }

    /** The session carries title, duration and position, which is what draws the seek bar on newer Android. */
    private fun pushSession(p: Player?) {
        val playing = p?.isPlaying == true
        val pos = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val dur = p?.duration?.takeIf { it > 0 } ?: 0L
        val s = ensureSession()
        s.setMetadata(MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, PlaybackBridge.title.ifBlank { getString(R.string.app_name) })
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, getString(R.string.app_name))
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur)
            .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
            .build())
        s.setPlaybackState(PlaybackStateCompat.Builder()
            .setActions(PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_SEEK_TO)
            .setState(if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                pos, if (playing) 1f else 0f)
            .build())
    }

    private fun notification(p: Player?): android.app.Notification {
        val playing = p?.isPlaying == true
        val b = NotificationCompat.Builder(this, Notifs.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(PlaybackBridge.title.ifBlank { getString(R.string.app_name) })
            .setContentText(getString(if (playing) R.string.bg_playing else R.string.bg_paused))
            .setContentIntent(openIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setColor(Ui.goldDeep(this))
            .setColorized(true)
            .setStyle(androidx.media.app.NotificationCompat.MediaStyle()
                .setMediaSession(ensureSession().sessionToken)
                .setShowActionsInCompactView(0, 1, 2))
            .addAction(R.drawable.ic_prev, getString(R.string.bg_prev), action(3, ACTION_PREV))
            .addAction(if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (playing) R.string.bg_pause else R.string.bg_play), action(1, ACTION_TOGGLE))
            .addAction(R.drawable.ic_next, getString(R.string.bg_next), action(4, ACTION_NEXT))
            .addAction(R.drawable.ic_close, getString(R.string.bg_stop), action(2, ACTION_STOP))
        art?.let { b.setLargeIcon(it) }
        // On older Android the media style has no seek bar, so show a running elapsed clock while playing.
        if (playing && p != null) b.setWhen(System.currentTimeMillis() - p.currentPosition).setUsesChronometer(true)
        return b.build()
    }

    private fun refresh() {
        if (PlaybackBridge.player == null) return
        // A failure in the notification or media session must never take the player down with it.
        try {
            loadArt()
            pushSession(PlaybackBridge.player)
            val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.notify(NOTIF_ID, notification(PlaybackBridge.player))
        } catch (_: Exception) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifs.ensureChannel(this)
        PlaybackBridge.serviceUp = true
        val p = PlaybackBridge.player
        // Android requires startForeground soon after the service starts, so call it first.
        val first = try { notification(p) } catch (_: Exception) {
            NotificationCompat.Builder(this, Notifs.CHANNEL_ID).setSmallIcon(R.drawable.ic_note)
                .setContentTitle(getString(R.string.app_name)).setSilent(true).setOngoing(true).build()
        }
        startForeground(NOTIF_ID, first)
        if (p == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        when (intent?.action) {
            ACTION_TOGGLE -> if (p.isPlaying) p.pause() else p.play()
            ACTION_NEXT -> skip(1)
            ACTION_PREV -> skip(-1)
            ACTION_STOP -> {
                p.pause()
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                return START_NOT_STICKY
            }
        }
        if (attached !== p) {
            attached?.removeListener(listener)
            p.addListener(listener); attached = p
        }
        refresh()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        PlaybackBridge.serviceUp = false
        attached?.removeListener(listener)
        attached = null
        session?.release()
        session = null
        super.onDestroy()
    }
}
