package com.vidgrab.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat

/** Shared look for v9: dark navy-violet gradient with soft colour glows,
 *  translucent cards. Layering and transparency only; no real blur. */
object Ui {
    fun themeName(ctx: Context): String =
        ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getString("theme", "dark") ?: "dark"

    fun background(ctx: Context): Drawable {
        val t = themeName(ctx)
        if (t == "black") return android.graphics.drawable.ColorDrawable(Color.BLACK)   // AMOLED: true #000, no glow
        if (t == "custom") return customBackground(ctx)
        if (t == "photo") photoBackground(ctx)?.let { return it }
        val (top, bottom, glowA, glowB) = when (t) {
            "light" -> listOf(0xFFFAF6EF.toInt(), 0xFFEDE3D3.toInt(), 0x338A6D4F, 0x33C9A97A)
            "glass" -> listOf(0xFF1A1315.toInt(), 0xFF3A2B2E.toInt(), 0x66C9A0A0, 0x55D9B38C)
            else -> listOf(0xFF14110F.toInt(), 0xFF271F1A.toInt(), 0x44C9A97A, 0x40A68A7B)
        }
        val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom))
        fun glow(color: Int) = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 520f
            colors = intArrayOf(color, color and 0x00FFFFFF)
            shape = GradientDrawable.RECTANGLE
        }
        val a = glow(glowA); val b = glow(glowB)
        val layers = LayerDrawable(arrayOf(base, a, b))
        // glow A top-left, glow B bottom-right
        a.setGradientCenter(0.1f, 0.12f); b.setGradientCenter(0.9f, 0.8f)
        return layers
    }

    private var photoCache: Pair<Long, android.graphics.Bitmap>? = null

    fun photoFile(ctx: Context) = java.io.File(ctx.filesDir, "bg.jpg")

    /** The user's own photo, cropped to the screen shape, under a dark veil so text stays readable. */
    private fun photoBackground(ctx: Context): Drawable? {
        val f = photoFile(ctx)
        if (!f.exists()) return null
        var c = photoCache
        if (c == null || c.first != f.lastModified()) {
            val src = android.graphics.BitmapFactory.decodeFile(f.absolutePath) ?: return null
            val dm = ctx.resources.displayMetrics
            val tw = dm.widthPixels; val th = dm.heightPixels
            val scale = maxOf(tw / src.width.toFloat(), th / src.height.toFloat())
            val sw = (src.width * scale).toInt().coerceAtLeast(tw); val sh = (src.height * scale).toInt().coerceAtLeast(th)
            val scaled = android.graphics.Bitmap.createScaledBitmap(src, sw, sh, true)
            val out = android.graphics.Bitmap.createBitmap(scaled, (sw - tw) / 2, (sh - th) / 2, tw, th)
            c = f.lastModified() to out
            photoCache = c
        }
        return LayerDrawable(arrayOf(
            android.graphics.drawable.BitmapDrawable(ctx.resources, c.second),
            android.graphics.drawable.ColorDrawable(0xA6000000.toInt())))
    }


    // ---- Button / accent colours that follow the colour wheel. With no custom colour they are the original sand and gold.
    /** The button colour for a custom theme: the colour opposite the wheel pick (complementary hue), light and clear, so the
     *  controls stand out from the tinted background instead of blending into it. Null for black and grey picks (the original gold is used). */
    private fun custom(ctx: Context): Int? {
        if (themeName(ctx) != "custom") return null
        val c = customAccent(ctx) ?: return null
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
        if (hsv[2] < 0.06f || hsv[1] < 0.12f) return null
        return Color.HSVToColor(floatArrayOf((hsv[0] + 180f) % 360f, 0.55f, 0.92f))
    }
    private fun mixc(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())
    private fun lifted(c: Int): Int = c
    /** Text and icon colour on a gold button: the original dark brown, or white if a custom button colour is dark. */
    fun ink(ctx: Context): Int {
        val c = custom(ctx) ?: return 0xFF2A1F14.toInt()
        return if (androidx.core.graphics.ColorUtils.calculateLuminance(c) > 0.4) 0xFF1B1B1B.toInt() else Color.WHITE
    }
    /** The colour of the picked theme itself (blue for a blue theme), for things that should match the screen, like the volume overlay. */
    fun themeAccent(ctx: Context): Int {
        if (themeName(ctx) == "custom") {
            val c = customAccent(ctx)
            if (c != null) {
                val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
                if (hsv[2] >= 0.06f && hsv[1] >= 0.12f) { if (hsv[2] < 0.7f) hsv[2] = 0.7f; return Color.HSVToColor(hsv) }
            }
        }
        return 0xFFD9BC90.toInt()
    }
    fun gold(ctx: Context): Int = custom(ctx)?.let { lifted(it) } ?: 0xFFD9BC90.toInt()
    fun goldTop(ctx: Context): Int = custom(ctx)?.let { lifted(it) } ?: 0xFFD8BC92.toInt()
    fun goldLight(ctx: Context): Int = custom(ctx)?.let { mixc(lifted(it), Color.WHITE, 0.2f) } ?: 0xFFE3C99F.toInt()
    fun goldDeep(ctx: Context): Int = custom(ctx)?.let { mixc(lifted(it), Color.BLACK, 0.25f) } ?: 0xFFB98F6A.toInt()
    fun goldDeeper(ctx: Context): Int = custom(ctx)?.let { mixc(lifted(it), Color.BLACK, 0.45f) } ?: 0xFF8A6D4F.toInt()
    fun alpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)
    fun orb(ctx: Context): Drawable {
        val glow = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(alpha(goldTop(ctx), 0x55), alpha(goldTop(ctx), 0))).apply { shape = GradientDrawable.OVAL; gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = 90f * ctx.resources.displayMetrics.density }
        val core = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(goldTop(ctx), goldDeep(ctx))).apply { shape = GradientDrawable.OVAL }
        val d = (14 * ctx.resources.displayMetrics.density).toInt()
        return LayerDrawable(arrayOf(glow, core)).apply { setLayerInset(1, d, d, d, d) }
    }
    fun goldSoft(ctx: Context): Int = custom(ctx)?.let { mixc(lifted(it), Color.WHITE, 0.75f) } ?: 0xFFEDE3D6.toInt()
    /** Placeholder tile behind the note icon for songs without cover art: follows the picked colour, sand by default. */
    fun tile(ctx: Context): Drawable = GradientDrawable().apply { cornerRadius = 12 * ctx.resources.displayMetrics.density; setColor(goldDeep(ctx)) }


    /** The accent picked on the colour wheel, or null when no custom colour is set. */
    fun customAccent(ctx: Context): Int? {
        val p = ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        return if (p.contains("accent_color")) p.getInt("accent_color", 0) else null
    }

    /** Black pick = pure black (AMOLED). Any other colour = a dark-to-light tonal range of that hue. */
    private fun customBackground(ctx: Context): Drawable {
        val accent = customAccent(ctx) ?: 0xFFD9BC90.toInt()
        val hsv = FloatArray(3)
        Color.colorToHSV(accent, hsv)
        if (hsv[2] < 0.06f) return android.graphics.drawable.ColorDrawable(Color.BLACK)
        fun tone(s: Float, v: Float) = Color.HSVToColor(floatArrayOf(hsv[0], s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))
        fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
        val top = tone(hsv[1] * 0.8f + 0.1f, 0.07f + 0.09f * hsv[2])
        val bottom = tone(hsv[1] * 0.7f + 0.1f, 0.16f + 0.2f * hsv[2])
        val glowA = withAlpha(tone(hsv[1], 0.5f + 0.5f * hsv[2]), 0x66)
        val glowB = withAlpha(tone(hsv[1] * 0.55f, 0.75f + 0.25f * hsv[2]), 0x44)
        val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom))
        fun glow(color: Int) = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 520f
            colors = intArrayOf(color, color and 0x00FFFFFF)
            shape = GradientDrawable.RECTANGLE
        }
        val a = glow(glowA); val b = glow(glowB)
        a.setGradientCenter(0.1f, 0.12f); b.setGradientCenter(0.9f, 0.8f)
        return LayerDrawable(arrayOf(base, a, b))
    }

    fun isLight(ctx: Context) = themeName(ctx) == "light"

    fun primaryText(ctx: Context) = ContextCompat.getColor(ctx, R.color.text_primary)
    fun secondaryText(ctx: Context) = ContextCompat.getColor(ctx, R.color.text_secondary)

    fun tile(ctx: Context, color: String): Int = when (color) {
        "blue" -> R.drawable.tile_blue
        "orange" -> R.drawable.tile_orange
        "pink" -> R.drawable.tile_pink
        "green" -> R.drawable.tile_green
        "teal" -> R.drawable.tile_teal
        "yellow" -> R.drawable.tile_yellow
        else -> R.drawable.tile_purple
    }

    fun badge(ctx: Context, text: String, bg: Int, fg: Int = 0xFF2A1F14.toInt()): TextView {
        val dp = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            this.text = text
            textSize = 11.5f
            setTextColor(fg)
            paint.isFakeBoldText = true
            setPadding((9 * dp).toInt(), (2 * dp).toInt(), (9 * dp).toInt(), (2 * dp).toInt())
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(bg) }
        }
    }

    fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()
}
