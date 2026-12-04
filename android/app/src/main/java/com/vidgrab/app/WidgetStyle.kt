package com.vidgrab.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.util.TypedValue
import android.widget.RemoteViews

/** How a home-screen widget looks: background colour and opacity, text and accent colour, and a size multiplier. The widget also
 *  scales its text with the size the launcher gives it when it is resized. Saved per widget kind ("t" tasbih, "p" prayer). */
object WidgetStyle {
    const val PREFS = "wagha_widget_style"
    const val KIND_TASBIH = "t"
    const val KIND_PRAYER = "p"

    class Look(val bg: Int, val alpha: Int, val text: Int, val accent: Int, val scale: Int)

    /** The glass look is the default: a neutral translucent panel with white text and the gold accent. The rest are the user's own picks. */
    val BG = intArrayOf(0xFF171A1F.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF0B2A3A.toInt(),
        0xFF14301F.toInt(), 0xFF3A1020.toInt(), 0xFFF3E9D8.toInt(), 0xFF2B2B2B.toInt())
    val TEXT = intArrayOf(0xFFFFFFFF.toInt(), 0xFF111111.toInt(), 0xFFD9BC90.toInt(), 0xFFB3E5FC.toInt(),
        0xFFC8F7C5.toInt(), 0xFFFFD1DC.toInt())
    val ACCENT = intArrayOf(0xFFD9BC90.toInt(), 0xFFFFFFFF.toInt(), 0xFF4FC3F7.toInt(), 0xFF81C784.toInt(),
        0xFFFF8A80.toInt(), 0xFFFFD54F.toInt())

    fun look(ctx: Context, kind: String): Look {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Look(p.getInt(kind + "_bg", BG[0]), p.getInt(kind + "_alpha", 205), p.getInt(kind + "_text", TEXT[0]),
            p.getInt(kind + "_accent", ACCENT[0]), p.getInt(kind + "_scale", 100))
    }

    fun save(ctx: Context, kind: String, l: Look) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(kind + "_bg", l.bg).putInt(kind + "_alpha", l.alpha)
            .putInt(kind + "_text", l.text).putInt(kind + "_accent", l.accent).putInt(kind + "_scale", l.scale).apply()
    }

    fun reset(ctx: Context, kind: String) {
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for (k in listOf("_bg", "_alpha", "_text", "_accent", "_scale")) e.remove(kind + k)
        e.apply()
    }

    /** How much bigger or smaller than its minimum size the launcher made this widget (0.6 to 2.4). */
    fun sizeFactor(mgr: AppWidgetManager, id: Int, baseW: Float, baseH: Float): Float {
        val o = try { mgr.getAppWidgetOptions(id) } catch (_: Throwable) { return 1f }
        val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).toFloat()
        val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0).toFloat()
        if (w <= 0f || h <= 0f) return 1f
        return minOf(w / baseW, h / baseH).coerceIn(0.6f, 2.4f)
    }

    fun background(rv: RemoteViews, bgId: Int, l: Look) {
        rv.setInt(bgId, "setColorFilter", l.bg or 0xFF000000.toInt())
        rv.setInt(bgId, "setImageAlpha", l.alpha.coerceIn(0, 255))
    }

    fun text(rv: RemoteViews, id: Int, baseSp: Float, factor: Float, l: Look, color: Int) {
        rv.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, baseSp * factor * l.scale / 100f)
        rv.setTextColor(id, color)
    }
}
