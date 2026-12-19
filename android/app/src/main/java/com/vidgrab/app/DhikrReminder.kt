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
 * ordinary notification that shows on top and then stays in the shade until it is dismissed. A
 * heads-up needs notifications allowed (Android 13+) and a high-importance channel. When the phone sleeps (Doze) or
 * Honor's battery manager holds apps back, an alarm can arrive late; the exact-alarm permission makes it on time, and
 * without it WAGHA still schedules the reminder, just less exactly.
 */
object DhikrReminder {
    const val PREFS = "dhikr_reminders"
    const val KEY_ON = "on"
    const val KEY_MINUTES = "minutes"
    const val KEY_CONTENT = "content"      // azkar | ayat | both
    /** Show the reminder in the system's media card (Honor draws its capsule for media sessions). Off by default: on the
     *  phone this was reported as sound with no visible reminder, so the normal notification is what a fresh install gets
     *  and the card stays an option in Reminders. */
    const val KEY_CARD = "media_card"
    /** "voice": the reminder is the bundled voice saying \u0635\u0644\u0650\u0651 \u0639\u0644\u0649 \u0631\u0633\u0648\u0644 \u0627\u0644\u0644\u0647, every five minutes. */
    const val CONTENT_VOICE = "voice"
    private const val CHANNEL = "dhikr_reminders"
    /** A channel's sound is fixed the moment the channel is created, so the voice gets its own, and its name carries a
     *  version: when a new clip is bundled the version goes up and the phone builds a fresh channel with the new sound. */
    private const val VOICE_CHANNEL = "dhikr_voice_1"
    private const val VOICE_RAW = "salawat"
    private const val REQ = 7107
    /** When the exact-alarm access was last asked for, so a lost permission is asked about again without nagging. */
    private const val KEY_ASKED = "exact_asked_at"
    /** The backstop's own alarm: a slow, inexact tick that puts a stalled reminder back on its feet. */
    private const val REQ_BACKSTOP = 7108
    private const val KEY_NEXT = "next_at"
    private const val KEY_LOG = "log"
    private const val LOG_MAX = 80

    val INTERVALS = intArrayOf(5, 10, 15, 30, 60, 120)

    private var session: android.support.v4.media.session.MediaSessionCompat? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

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
    fun card(ctx: Context) = p(ctx).getBoolean(KEY_CARD, false)

    /** The bundled voice clip. Looked up by name so the file can be dropped into res/raw without a code change;
     *  0 means it is not bundled in this build yet. */
    private fun voiceRes(ctx: Context): Int = try {
        // Referenced directly, not only by name: resource shrinking drops a file nothing points at, and then the
        // channel would come up silent. The by-name lookup stays as the fallback for a future swap.
        val direct = R.raw.salawat
        if (direct != 0) direct else ctx.resources.getIdentifier(VOICE_RAW, "raw", ctx.packageName)
    } catch (_: Throwable) {
        try { ctx.resources.getIdentifier(VOICE_RAW, "raw", ctx.packageName) } catch (_: Throwable) { 0 }
    }

    private fun ensureVoiceChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(VOICE_CHANNEL) != null) return
        val ch = NotificationChannel(VOICE_CHANNEL, ctx.getString(R.string.dhikr_voice_channel), NotificationManager.IMPORTANCE_HIGH)
        ch.description = ctx.getString(R.string.dhikr_voice_channel_desc)
        val res = voiceRes(ctx)
        if (res != 0) {
            val uri = android.net.Uri.parse("android.resource://" + ctx.packageName + "/" + res)
            val attrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            ch.setSound(uri, attrs)
        }
        ch.enableVibration(false)
        ch.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(ch)
    }

    /** The reminder as the voice clip: same shape as the text reminder, on the channel that carries the sound. */
    private fun notifyVoice(ctx: Context) {
        ensureVoiceChannel(ctx)
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val tap = open?.let {
            PendingIntent.getActivity(ctx, REQ + 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val text = ctx.getString(R.string.dhikr_voice_text)
        val n = NotificationCompat.Builder(ctx, VOICE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vidgrab)
            .setColor(Ui.goldDeep(ctx))
            .setColorized(true)
            .setLargeIcon(artwork())
            .setContentTitle(text)
            .setContentText(ctx.getString(R.string.dhikr_notif_title))
            .setSubText(ctx.getString(R.string.app_name))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .apply { if (tap != null) setContentIntent(tap) }
            .build()
        try { NotificationManagerCompat.from(ctx).notify(REQ, n) } catch (_: Throwable) { }
    }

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

    private fun alarm(ctx: Context) = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    /** True when the phone lets WAGHA set exact alarms. Below Android 12 there is no such permission to ask for. */
    fun exactAllowed(ctx: Context): Boolean = try {
        Build.VERSION.SDK_INT < 31 || alarm(ctx)?.canScheduleExactAlarms() == true
    } catch (_: Throwable) { false }

    /** Open the system screen that grants the exact-alarm permission. Nothing is granted from inside the app. */
    fun askExact(ctx: Context) {
        if (Build.VERSION.SDK_INT < 31 || exactAllowed(ctx)) return
        try {
            val i = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                android.net.Uri.parse("package:" + ctx.packageName))
            if (ctx !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            log(ctx, "asked the system for the exact-alarm permission")
        } catch (_: Throwable) { log(ctx, "could not open the exact-alarm screen") }
    }

    private fun stamp(at: Long) = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(at))

    /** One timestamped line per arm, fire and backstop, kept in the app and written to Download/VidGrab/wagha-dhikr.txt
     *  so a missed reminder can be explained from the phone's own record instead of guessed at. */
    fun log(ctx: Context, line: String) {
        try {
            val old = p(ctx).getString(KEY_LOG, "") ?: ""
            val body = (old + stamp(System.currentTimeMillis()) + "  " + line + "\n")
                .lines().filter { it.isNotBlank() }.takeLast(LOG_MAX).joinToString("\n") + "\n"
            p(ctx).edit().putString(KEY_LOG, body).apply()
            CrashLog.saveNamed(ctx, "wagha-dhikr.txt", body + "\n" + CrashLog.deviceInfo(ctx))
        } catch (_: Throwable) { }
    }

    /** Arm the next reminder. Called when the setting is turned on, after every reminder, and after a restart. */
    fun scheduleNext(ctx: Context) {
        if (!enabled(ctx)) { cancel(ctx); return }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val at = System.currentTimeMillis() + minutes(ctx) * 60_000L
        val pi = pending(ctx)
        val exact = exactAllowed(ctx)
        // What actually happened, not what was intended: the log said "exact" for hours after the permission had been
        // taken away, because it reported the decision instead of the call.
        var armed = if (exact) "exact" else "inexact: exact-alarm access is not allowed"
        try {
            if (Build.VERSION.SDK_INT >= 31 && exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                armed = "exact"
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                if (Build.VERSION.SDK_INT < 31) armed = "inexact: this Android has no exact-alarm switch"
            }
        } catch (t: Throwable) {
            armed = "inexact: the exact call failed (" + (t.message ?: t.javaClass.simpleName) + ")"
            try { am.set(AlarmManager.RTC_WAKEUP, at, pi) } catch (_: Throwable) { armed = "not armed at all" }
        }
        p(ctx).edit().putLong(KEY_NEXT, at).apply()
        armBackstop(ctx)
        log(ctx, "armed for " + stamp(at) + " (" + minutes(ctx) + " min, " + armed + ")")
        // Ask again rather than arm silently and let him find out from a late reminder. From a screen this opens the
        // system dialog at once; from a background arm it waits for the next time the app is open, because Android
        // does not let a background app open one.
        if (!exact) maybeAskExact(ctx)
    }

    /** Ask for the exact-alarm access at most once every twelve hours. A background arm cannot open a screen, so this
     *  is called again the next time the app is in front of him; the reminder itself keeps working meanwhile. */
    fun maybeAskExact(ctx: Context) {
        if (Build.VERSION.SDK_INT < 31 || exactAllowed(ctx)) return
        val prefs = p(ctx)
        val last = prefs.getLong(KEY_ASKED, 0L)
        if (System.currentTimeMillis() - last < 12 * 60 * 60 * 1000L) return
        prefs.edit().putLong(KEY_ASKED, System.currentTimeMillis()).apply()
        if (ctx is android.app.Activity) askExact(ctx) else log(ctx, "exact-alarm access is missing: will ask next time the app is open")
    }

    /** True when the phone has been told not to stop WAGHA in the background. False means it may, and a reminder can
     *  then be held back for hours; nothing inside the app can prevent that. */
    fun ignoringBattery(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
            .isIgnoringBatteryOptimizations(ctx.packageName)
    } catch (_: Throwable) { false }

    /** Open the system dialog that asks for the battery-optimisation exemption. Only he can grant it. */
    fun askBattery(ctx: Context) {
        if (ignoringBattery(ctx)) return
        val newTask = if (ctx is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
        try {
            ctx.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:" + ctx.packageName)).addFlags(newTask))
            log(ctx, "asked the system for the battery-optimisation exemption")
        } catch (_: Throwable) {
            try {
                ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(newTask))
                log(ctx, "opened the battery-optimisation list")
            } catch (_: Throwable) { log(ctx, "could not open the battery screen") }
        }
    }

    /** Put the reminder back only when nothing is armed or the armed time has already passed. The backstop calls this,
     *  never scheduleNext: re-arming on every tick would push the reminder forward and it would never come. */
    fun ensureArmed(ctx: Context) {
        if (!enabled(ctx)) { cancel(ctx); return }
        val next = p(ctx).getLong(KEY_NEXT, 0L)
        if (next > System.currentTimeMillis()) { armBackstop(ctx); return }
        log(ctx, "nothing armed (or it is in the past): arming now")
        scheduleNext(ctx)
    }

    private fun backstopPI(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, REQ_BACKSTOP, Intent(ctx, DhikrBackstopReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** A slow tick every 15 minutes. Doze and the phone's battery manager can hold a reminder back for hours; this is
     *  the backstop that notices and fires it instead of leaving it silent until the next time the app is opened. */
    private fun armBackstop(ctx: Context) {
        val am = alarm(ctx) ?: return
        try {
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 15 * 60_000L,
                15 * 60_000L, backstopPI(ctx))
        } catch (_: Throwable) { }
    }

    /** One backstop tick: if the armed time has passed by more than two minutes, show the reminder and arm the next. */
    fun backstopTick(ctx: Context) {
        if (!enabled(ctx)) { cancel(ctx); return }
        val next = p(ctx).getLong(KEY_NEXT, 0L)
        val lateMs = System.currentTimeMillis() - next
        if (next > 0 && lateMs > 2 * 60_000L) {
            log(ctx, "backstop: the reminder was " + (lateMs / 60_000L) + " min late, showing it now")
            notifyNow(ctx)
            scheduleNext(ctx)
        } else {
            log(ctx, "backstop: nothing overdue, next " + (if (next > 0) stamp(next) else "not armed"))
            ensureArmed(ctx)
        }
    }

    fun cancel(ctx: Context) {
        val am = alarm(ctx) ?: return
        try { am.cancel(pending(ctx)) } catch (_: Throwable) { }
        try { am.cancel(backstopPI(ctx)) } catch (_: Throwable) { }
        p(ctx).edit().remove(KEY_NEXT).apply()
        log(ctx, "reminder off: both alarms cancelled")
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

    /** The picture on the reminder: a dark glass tile with a gold ring and the word ذكر. Drawn once and kept. */
    private var artCache: android.graphics.Bitmap? = null
    private fun artwork(): android.graphics.Bitmap {
        artCache?.let { return it }
        val size = 512
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(0xFF14171C.toInt(), 0xFF2B2216.toInt(), 0xFF14171C.toInt()), null,
                android.graphics.Shader.TileMode.CLAMP
            )
        }
        c.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), 96f, 96f, bg)
        val ring = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 9f; color = 0xFFD9BC90.toInt()
        }
        c.drawCircle(size / 2f, size / 2f, 170f, ring)
        val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFD9BC90.toInt(); textSize = 168f; textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD)
        }
        val fm = txt.fontMetrics
        c.drawText("ذِكْر", size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, txt)
        artCache = bmp
        return bmp
    }

    private fun actionPI(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, REQ + 2, Intent(ctx, DhikrActionReceiver::class.java).setAction(DhikrActionReceiver.ACTION_NEXT),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /**
     * The reminder drawn as a media card: a MediaStyle notification backed by a MediaSession, which is the shape Honor's
     * Magic Capsule picks up (its settings list only system services, and Media playback is the one a third-party app can
     * reach). The session lives only while the card is on screen, asks for no audio focus, and holds no player, so the
     * music that is already playing is not interrupted. Hypothesis, not verified: that MagicOS draws the capsule for it.
     */
    private fun showAsCard(ctx: Context, text: String) {
        val s = android.support.v4.media.session.MediaSessionCompat(ctx, "wagha_dhikr").apply {
            setFlags(android.support.v4.media.session.MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS)
            setMetadata(android.support.v4.media.MediaMetadataCompat.Builder()
                .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_TITLE, text)
                .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ARTIST, ctx.getString(R.string.app_name))
                .putBitmap(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artwork())
                .build())
            setPlaybackState(android.support.v4.media.session.PlaybackStateCompat.Builder()
                .setActions(android.support.v4.media.session.PlaybackStateCompat.ACTION_STOP)
                .setState(android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED, 0L, 0f)
                .build())
            isActive = true
        }
        val old = session
        session = s
        try { old?.release() } catch (_: Throwable) { }
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val tap = open?.let {
            PendingIntent.getActivity(ctx, REQ + 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vidgrab)
            .setColor(Ui.goldDeep(ctx))
            .setColorized(true)
            .setLargeIcon(artwork())
            .setContentTitle(text)
            .setContentText(ctx.getString(R.string.dhikr_notif_title))
            .setSubText(ctx.getString(R.string.app_name))
            .setStyle(androidx.media.app.NotificationCompat.MediaStyle()
                .setMediaSession(s.sessionToken)
                .setShowActionsInCompactView(0))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setTimeoutAfter(10_000L)
            .addAction(R.drawable.ic_deeny, ctx.getString(R.string.dhikr_action_next), actionPI(ctx))
            .apply { if (tap != null) setContentIntent(tap) }
            .build()
        try { NotificationManagerCompat.from(ctx).notify(REQ, n) } catch (_: Throwable) { }
        // Short lived: once the card is gone the session goes with it, so nothing lingers in the media controls.
        main.postDelayed({
            if (session === s) {
                try { s.release() } catch (_: Throwable) { }
                session = null
            }
        }, 15_000L)
    }

    /** Show one reminder now: a heads-up on top that stays in the notification shade until it is tapped or swiped away. */
    fun notifyNow(ctx: Context) {
        // The voice reminder is a sound, not a line of text: it has its own channel, which carries the clip.
        if (content(ctx) == CONTENT_VOICE) { notifyVoice(ctx); return }
        ensureChannel(ctx)
        val text = pick(ctx)
        if (card(ctx)) { showAsCard(ctx, text); return }
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val tap = open?.let {
            PendingIntent.getActivity(ctx, REQ + 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vidgrab)
            .setColor(Ui.goldDeep(ctx))
            .setColorized(true)
            .setLargeIcon(artwork())
            .setContentTitle(ctx.getString(R.string.dhikr_notif_title))
            .setContentText(text)
            .setSubText(ctx.getString(R.string.app_name))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .addAction(R.drawable.ic_deeny, ctx.getString(R.string.dhikr_action_next), actionPI(ctx))
            .apply { if (tap != null) setContentIntent(tap) }
            .build()
        try { NotificationManagerCompat.from(ctx).notify(REQ, n) } catch (_: Throwable) { }
    }
}

/** Fires at the reminder time: shows the notification, then arms the next one. */
class DhikrAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        DhikrReminder.log(context, "alarm fired")
        DhikrReminder.notifyNow(context)
        DhikrReminder.scheduleNext(context)
    }
}

/** The slow backstop tick: the reminder that a Doze or battery manager held back is shown from here. */
class DhikrBackstopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        DhikrReminder.backstopTick(context)
    }
}

/** The "another dhikr" button on the reminder itself: shows the next one without opening the app. */
class DhikrActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_NEXT) DhikrReminder.notifyNow(context)
    }
    companion object { const val ACTION_NEXT = "com.vidgrab.app.DHIKR_NEXT" }
}

/** Android forgets alarms when the phone restarts; this puts the reminder back if it is switched on. */
class DhikrBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED, "android.intent.action.QUICKBOOT_POWERON" -> {
                DhikrReminder.log(context, "phone restarted: re-arming")
                DhikrReminder.ensureArmed(context)
            }
            // A new clock or a new time zone moves every wall-clock alarm with it; re-arming keeps it where the user expects.
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                DhikrReminder.log(context, "clock or time zone changed: re-arming")
                DhikrReminder.scheduleNext(context)
            }
        }
    }
}
