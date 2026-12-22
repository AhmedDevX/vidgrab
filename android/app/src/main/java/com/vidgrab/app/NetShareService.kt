package com.vidgrab.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Keeps the app alive while a file is moving over the internet.
 *
 * Android will happily kill a background app in the middle of a transfer, and the person on the other end is left with
 * half a file. A foreground service with a notification is the platform's answer: the transfer is something the user
 * started and can see, so the process stays.
 *
 * This service only holds the process up; the transfer itself runs in the screen that started it. That is enough for the
 * case that matters - the phone going to the home screen or the screen locking - and it is honest about what it does not
 * cover: closing the app's screen ends the transfer.
 */
class NetShareService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: getString(R.string.net_sending)
        startForeground(NOTIFICATION_ID, notification(text))
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, getString(R.string.net_title), NotificationManager.IMPORTANCE_LOW)
                )
            }
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return b.setContentTitle(getString(R.string.net_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_send)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "net_share"
        private const val NOTIFICATION_ID = 0x4E51
        private const val EXTRA_TEXT = "text"

        /** Called when a transfer starts. Never throws: a phone that refuses the service still gets its transfer. */
        fun start(ctx: Context, text: String) {
            try {
                val i = Intent(ctx, NetShareService::class.java).putExtra(EXTRA_TEXT, text)
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Exception) {
            }
        }

        fun stop(ctx: Context) {
            try {
                ctx.stopService(Intent(ctx, NetShareService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
