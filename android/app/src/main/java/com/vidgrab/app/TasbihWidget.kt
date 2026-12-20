package com.vidgrab.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Home-screen tasbih: tap the widget to count, the small buttons switch the phrase or start again. */
class TasbihWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { mgr.updateAppWidget(it, views(context, mgr, it)) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle) {
        mgr.updateAppWidget(id, views(context, mgr, id))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        when (intent.action) {
            ACT_TAP -> p.edit().putInt("count", p.getInt("count", 0) + 1).apply()
            ACT_NEXT -> p.edit().putInt("idx", (p.getInt("idx", 0) + 1) % PHRASES.size).putInt("count", 0).apply()
            ACT_RESET -> p.edit().putInt("count", 0).apply()
            else -> return
        }
        val mgr = AppWidgetManager.getInstance(context)
        val ids = mgr.getAppWidgetIds(ComponentName(context, TasbihWidget::class.java))
        ids.forEach { mgr.updateAppWidget(it, views(context, mgr, it)) }
    }

    fun views(ctx: Context, mgr: AppWidgetManager, id: Int): RemoteViews {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rv = RemoteViews(ctx.packageName, R.layout.widget_tasbih)
        rv.setTextViewText(R.id.tw_phrase, PHRASES[p.getInt("idx", 0).coerceIn(0, PHRASES.size - 1)])
        rv.setTextViewText(R.id.tw_count, p.getInt("count", 0).toString())
        rv.setOnClickPendingIntent(R.id.tw_root, pi(ctx, ACT_TAP, 1))
        rv.setOnClickPendingIntent(R.id.tw_next, pi(ctx, ACT_NEXT, 2))
        rv.setOnClickPendingIntent(R.id.tw_reset, pi(ctx, ACT_RESET, 3))
        rv.setOnClickPendingIntent(R.id.tw_gear, PendingIntent.getActivity(ctx, 21,
            Intent(ctx, WidgetStyleActivity::class.java).putExtra(WidgetStyleActivity.EXTRA_KIND, WidgetStyle.KIND_TASBIH)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        // Colours, opacity and size come from the widget's look; the launcher's size scales the text further.
        val look = WidgetStyle.look(ctx, WidgetStyle.KIND_TASBIH)
        val f = WidgetStyle.sizeFactor(mgr, id, 180f, 110f)
        WidgetStyle.background(rv, R.id.tw_bg, look)
        WidgetStyle.text(rv, R.id.tw_phrase, 20f, f, look, look.accent)
        WidgetStyle.text(rv, R.id.tw_count, 38f, f, look, look.text)
        WidgetStyle.text(rv, R.id.tw_next, 14f, f, look, look.text)
        WidgetStyle.text(rv, R.id.tw_reset, 14f, f, look, look.text)
        rv.setInt(R.id.tw_gear, "setColorFilter", look.accent)
        return rv
    }

    private fun pi(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, code, Intent(ctx, TasbihWidget::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    companion object {
        /** Redraws every tasbih widget (after the look changed). */
        fun refreshAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, TasbihWidget::class.java))
            if (ids.isEmpty()) return
            val w = TasbihWidget()
            ids.forEach { mgr.updateAppWidget(it, w.views(ctx, mgr, it)) }
        }

        const val PREFS = "wagha_tasbih"
        const val ACT_TAP = "com.samagrab.app.TASBIH_TAP"
        const val ACT_NEXT = "com.samagrab.app.TASBIH_NEXT"
        const val ACT_RESET = "com.samagrab.app.TASBIH_RESET"
        val PHRASES = listOf(
            "سُبْحَانَ اللَّهِ", "الْحَمْدُ لِلَّهِ", "لَا إِلَٰهَ إِلَّا اللَّهُ", "اللَّهُ أَكْبَرُ",
            "لَا حَوْلَ وَلَا قُوَّةَ إِلَّا بِاللَّهِ", "أَسْتَغْفِرُ اللَّهَ", "سُبْحَانَ اللَّهِ وَبِحَمْدِهِ",
            "اللَّهُمَّ صَلِّ وَسَلِّمْ عَلَىٰ نَبِيِّنَا مُحَمَّدٍ",
        )
    }
}
