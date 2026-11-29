package com.vidgrab.app

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** What the in-app player shares with the background-playback service. */
object PlaybackBridge {
    @Volatile var player: ExoPlayer? = null
    @Volatile var title: String = ""
}

/** Keeps audio playing when the app is off screen or the phone is locked, and shows a notification with
 *  play/pause and stop. The player itself stays in PlayerActivity; this service keeps the process alive. */
class PlaybackService : Service() {
    companion object {
        const val ACTION_TOGGLE = "com.vidgrab.app.PLAYBACK_TOGGLE"
        const val ACTION_STOP = "com.vidgrab.app.PLAYBACK_STOP"
        private const val NOTIF_ID = 4711
    }

    private var attached: Player? = null
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = refresh()
        override fun onPlaybackStateChanged(state: Int) = refresh()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun action(code: Int, act: String): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, PlaybackService::class.java).setAction(act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(p: Player?): android.app.Notification {
        val playing = p?.isPlaying == true
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, Notifs.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(PlaybackBridge.title.ifBlank { getString(R.string.app_name) })
            .setContentText(getString(if (playing) R.string.bg_playing else R.string.bg_paused))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (playing) R.string.bg_pause else R.string.bg_play), action(1, ACTION_TOGGLE))
            .addAction(R.drawable.ic_close, getString(R.string.bg_stop), action(2, ACTION_STOP))
            .build()
    }

    private fun refresh() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        nm.notify(NOTIF_ID, notification(PlaybackBridge.player))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifs.ensureChannel(this)
        val p = PlaybackBridge.player
        // Android requires startForeground soon after the service starts, so call it first.
        startForeground(NOTIF_ID, notification(p))
        if (p == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        when (intent?.action) {
            ACTION_TOGGLE -> if (p.isPlaying) p.pause() else p.play()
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
        attached?.removeListener(listener)
        attached = null
        super.onDestroy()
    }
}
