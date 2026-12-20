package com.vidgrab.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Ayah widget: one verse in ornate brackets with its meaning underneath, on a glass card, changing by itself every few
 * hours. The verses are the same ones the reminder uses; the Arabic is the Uthmani text the app already carries, and the
 * meanings are plain English written for this widget. Tap the widget for the next verse.
 */
class AyahWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) { refreshAll(context) }

    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle) { refreshAll(context) }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACT_NEXT) { step(context); refreshAll(context) }
    }

    companion object {
        const val ACT_NEXT = "com.samagrab.app.AYAH_NEXT"
        private const val PREFS = "wagha_ayah"
        /** How long one verse stays: three hours. A launcher refresh also brings a new one. */
        private const val EVERY_MS = 3L * 60 * 60 * 1000

        private val AYAT = arrayOf(
            "أَلَا بِذِكْرِ اللَّهِ تَطْمَئِنُّ الْقُلُوبُ",
            "وَاذْكُر رَّبَّكَ إِذَا نَسِيتَ",
            "إِنَّ مَعَ الْعُسْرِ يُسْرًا",
            "وَمَن يَتَوَكَّلْ عَلَى اللَّهِ فَهُوَ حَسْبُهُ",
            "رَبَّنَا آتِنَا فِي الدُّنْيَا حَسَنَةً وَفِي الْآخِرَةِ حَسَنَةً",
            "فَاذْكُرُونِي أَذْكُرْكُمْ",
            "وَقُل رَّبِّ زِدْنِي عِلْمًا"
        )
        private val WHERE = arrayOf(
            "Ar-Ra'd 28", "Al-Kahf 24", "Ash-Sharh 6", "At-Talaq 3", "Al-Baqarah 201", "Al-Baqarah 152", "Ta-Ha 114"
        )
        private val MEANING = arrayOf(
            "Truly, in the remembrance of Allah hearts find rest.",
            "And remember your Lord when you forget.",
            "Indeed, with hardship comes ease.",
            "And whoever relies on Allah, He is enough for him.",
            "Our Lord, give us good in this world and good in the Hereafter.",
            "So remember Me, and I will remember you.",
            "And say: my Lord, increase me in knowledge."
        )

        private fun idx(ctx: Context): Int {
            val i = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("i", 0)
            return if (i in AYAT.indices) i else 0
        }

        private fun step(ctx: Context) {
            val next = (idx(ctx) + 1) % AYAT.size
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("i", next).apply()
        }

        fun refreshAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, AyahWidget::class.java))
            if (ids.isEmpty()) return
            val i = idx(ctx)
            ids.forEach { id ->
                val rv = RemoteViews(ctx.packageName, R.layout.widget_ayah)
                rv.setTextViewText(R.id.wa_ayah, "\uFD3F " + AYAT[i] + " \uFD3E")
                rv.setTextViewText(R.id.wa_trans, MEANING[i] + "  \u2022  " + WHERE[i])
                rv.setOnClickPendingIntent(R.id.wa_ayah, PendingIntent.getBroadcast(ctx, 31,
                    Intent(ctx, AyahWidget::class.java).setAction(ACT_NEXT),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                val f = WidgetStyle.sizeFactor(mgr, id, 250f, 90f)
                rv.setTextViewTextSize(R.id.wa_ayah, android.util.TypedValue.COMPLEX_UNIT_SP, 19f * f)
                rv.setTextViewTextSize(R.id.wa_trans, android.util.TypedValue.COMPLEX_UNIT_SP, 12f * f)
                mgr.updateAppWidget(id, rv)
            }
            // The next verse arrives on its own, and again when the phone reboots (see AyahBootReceiver).
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.set(AlarmManager.RTC, System.currentTimeMillis() + EVERY_MS, PendingIntent.getBroadcast(ctx, 32,
                Intent(ctx, AyahWidget::class.java).setAction(ACT_NEXT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
    }
}

/** Android forgets the next-verse alarm when the phone restarts; this puts it back. */
class AyahBootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED || intent?.action == "android.intent.action.QUICKBOOT_POWERON")
            AyahWidget.refreshAll(context)
    }
}
