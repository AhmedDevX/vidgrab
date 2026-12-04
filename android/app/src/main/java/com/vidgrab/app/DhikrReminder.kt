package com.vidgrab.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Dhikr and ayah reminders: a heads-up notification every N minutes, also while WAGHA is closed.
 *
 * What Android allows, honestly: a Dynamic Island is an iPhone feature and does not exist here, so the reminder is an
 * ordinary notification that shows on top for about ten seconds (setTimeoutAfter) and then stays in the shade. A
 * heads-up needs notifications allowed (Android 13+) and a high-importance channel. When the phone sleeps (Doze) or
 * Honor's battery manager holds apps back, an alarm can arrive late; the exact-alarm permission makes it on time, and
 * without it WAGHA still schedules the reminder, just less exactly.
 */
object DhikrReminder {
    const val PREFS = "dhikr_reminders"
    const val KEY_ON = "on"
    const val KEY_MINUTES = "minutes"
    const val KEY_CONTENT = "content"      // azkar | ayat | both
    private const val CHANNEL = "dhikr_reminders"
    private const val REQ = 7107

    val INTERVALS = intArrayOf(5, 10, 15, 30, 60, 120)

    private val AZKAR = arrayOf(
        "سُبْحَانَ اللَّهِ وَبِحَمْدِهِ، سُبْحَانَ اللَّهِ الْعَظِيمِ",
        "لَا إِلَهَ إِلَّا اللَّهُ وَحْدَهُ لَا شَرِيكَ لَهُ، لَهُ الْمُلْكُ وَلَهُ الْحَمْدُ وَهُوَ عَلَى كُلِّ شَيْءٍ قَدِيرٌ",
        "أَسْتَغْفِرُ اللَّهَ وَأَتُوبُ إِلَيْهِ",
        "اللَّهُمَّ صَلِّ وَسَلِّمْ عَلَى نَبِيِّنَا مُحَمَّدٍ",
        "سُبْحَانَ اللَّهِ وَالْحَمْدُ لِلَّهِ وَلَا إِلَهَ إِلَّا اللَّهُ وَاللَّهُ أَكْبَرُ",
        "حَسْبِيَ اللَّهُ وَنِعْمَ الْوَكِيلُ",
        "اللَّهُمَّ أَعِنِّي عَلَى ذِكْرِكَ وَشُكْرِكَ وَحُسْنِ عِبَادَتِكَ"
    )

    private val AYAT = arrayOf(
        "أَلَا بِذِكْرِ اللَّهِ تَطْمَئِنُّ الْقُلُوبُ  (الرعد ٢٨)",
        "وَاذْكُر رَّبَّكَ إِذَا نَسِيتَ  (الكهف ٢٤)",
        "إِنَّ مَعَ الْعُسْرِ يُسْرًا  (الشرح ٦)",
        "وَمَن يَتَوَكَّلْ عَلَى اللَّهِ فَهُوَ حَسْبُهُ  (الطلاق ٣)",
        "رَبَّنَا آتِنَا فِي الدُّنْيَا حَسَنَةً وَفِي الْآخِرَةِ حَسَنَةً  (البقرة ٢٠١)",
        "فَاذْكُرُونِي أَذْكُرْكُمْ  (البقرة ١٥٢)",
        "وَقُل رَّبِّ زِدْنِي عِلْمًا  (طه ١١٤)"
    )

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = p(ctx).getBoolean(KEY_ON, false)
    fun minutes(ctx: Context) = p(ctx).getInt(KEY_MINUTES, 15)
    fun content(ctx: Context) = p(ctx).getString(KEY_CONTENT, "both") ?: "both"

    private fun pick(ctx: Context): String {
        val pool = when (content(ctx)) {
            "azkar" -> AZKAR
            "ayat" -> AYAT
            else -> AZKAR + AYAT
        }
        return pool[kotlin.random.Random.nextInt(pool.size)]
    }

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, REQ, Intent(ctx, DhikrAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Arm the next reminder. Called when the setting is turned on, after every reminder, and after a restart. */
    fun scheduleNext(ctx: Context) {
        if (!enabled(ctx)) { cancel(ctx); return }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val at = System.currentTimeMillis() + minutes(ctx) * 60_000L
        val pi = pending(ctx)
        try {
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms())
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: Throwable) {
            try { am.set(AlarmManager.RTC_WAKEUP, at, pi) } catch (_: Throwable) { }
        }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try { am.cancel(pending(ctx)) } catch (_: Throwable) { }
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, ctx.getString(R.string.dhikr_channel), NotificationManager.IMPORTANCE_HIGH)
        ch.description = ctx.getString(R.string.dhikr_channel_desc)
        ch.enableVibration(true)
        ch.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(ch)
    }

    /** Show one reminder now. It pops on top for about ten seconds, then stays in the notification shade. */
    fun notifyNow(ctx: Context) {
        ensureChannel(ctx)
        val text = pick(ctx)
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val tap = open?.let {
            PendingIntent.getActivity(ctx, REQ + 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vidgrab)
            .setColor(Ui.goldDeep(ctx))
            .setContentTitle(ctx.getString(R.string.dhikr_notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(10_000L)
            .apply { if (tap != null) setContentIntent(tap) }
            .build()
        try { NotificationManagerCompat.from(ctx).notify(REQ, n) } catch (_: Throwable) { }
    }
}

/** Fires at the reminder time: shows the notification, then arms the next one. */
class DhikrAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        DhikrReminder.notifyNow(context)
        DhikrReminder.scheduleNext(context)
    }
}

/** Android forgets alarms when the phone restarts; this puts the reminder back if it is switched on. */
class DhikrBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED || intent?.action == "android.intent.action.QUICKBOOT_POWERON")
            DhikrReminder.scheduleNext(context)
    }
}
