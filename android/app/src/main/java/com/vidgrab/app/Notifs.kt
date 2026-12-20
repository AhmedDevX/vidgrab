package com.vidgrab.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat

object Notifs {
    const val CHANNEL_ID = "vidgrab"
    /** Minimized, silent channel used for the download-progress notification when the user turns it off. */
    const val QUIET_CHANNEL_ID = "vidgrab_quiet"

    const val KEY_PROGRESS = "notif_progress"
    const val KEY_DONE = "notif_done"
    const val KEY_UPDATE = "notif_update"

    /** All three switches default to on. */
    fun enabled(context: Context, key: String): Boolean =
        context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getBoolean(key, true)

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Sama Grab", NotificationManager.IMPORTANCE_LOW)
            )
        }
        if (manager.getNotificationChannel(QUIET_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(QUIET_CHANNEL_ID, "Sama Grab (quiet progress)", NotificationManager.IMPORTANCE_MIN)
            )
        }
    }

    fun builder(context: Context): NotificationCompat.Builder =
        NotificationCompat.Builder(context, CHANNEL_ID).setSmallIcon(R.drawable.ic_stat_vidgrab).setColor(Ui.goldDeep(context))

    /** Download-progress notification. Android requires one for a background download, so when the
     *  user turns it off it is not removed, it just moves to the minimized, silent channel. */
    fun progressBuilder(context: Context): NotificationCompat.Builder {
        if (enabled(context, KEY_PROGRESS)) return builder(context)
        return NotificationCompat.Builder(context, QUIET_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_vidgrab).setColor(Ui.goldDeep(context))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
    }
}
