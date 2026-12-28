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
    /** Set by the player while a song is open: the song's cover colour, so every control follows the track. */
    @Volatile var accentOverride: Int? = null

    fun themeName(ctx: Context): String =
        ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getString("theme", "dark") ?: "dark"

    /** One colour that stands for the page behind everything, per theme. The page is a gradient in most themes, so
     *  this is the mid-point of it: it exists so a check can ask "what is this text sitting on" without a bitmap, and
     *  so the light theme is measured against its real light page instead of a dark fallback. */
    fun pageFill(ctx: Context): Int = when (themeName(ctx)) {
        "black" -> Color.BLACK
        "sky" -> 0xFF08090D.toInt()
        "light" -> 0xFFF4EDE1.toInt()          // between #FAF6EF and #EDE3D3
        "glass" -> 0xFF2A1F22.toInt()          // between #1A1315 and #3A2B2E
        "custom" -> customAccent(ctx)?.let { mixc(lifted(it), Color.BLACK, 0.82f) } ?: 0xFF1D1815.toInt()
        else -> 0xFF1D1815.toInt()             // between #14110F and #271F1A
    }

    fun background(ctx: Context): Drawable {
        val t = themeName(ctx)
        if (t == "black") return android.graphics.drawable.ColorDrawable(Color.BLACK)   // AMOLED: true #000, no glow
        if (t == "sky") return android.graphics.drawable.ColorDrawable(0xFF08090D.toInt())   // sky: flat #08090D, the cards carry the depth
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
        // The label on a filled button is whichever of dark and light actually contrasts with that button. A fixed
        // rule failed twice: white on the sky theme's light blue measured 2.23:1, and white on a custom theme's
        // derived #6A97EB measured 2.90:1. Both were found by the palette check in the test suite, not by eye.
        val bg = if (sky(ctx)) goldTop(ctx) else custom(ctx) ?: return 0xFF2A1F14.toInt()
        val dark = 0xFF1B1B1B.toInt()
        val light = 0xFFFFFFFF.toInt()
        return if (androidx.core.graphics.ColorUtils.calculateContrast(dark, bg) >=
            androidx.core.graphics.ColorUtils.calculateContrast(light, bg)) dark else light
    }
    /** The colour of the picked theme itself (blue for a blue theme), for things that should match the screen, like the volume overlay. */
    fun themeAccent(ctx: Context): Int {
        if (sky(ctx)) return 0xFF34B1EB.toInt()
        if (themeName(ctx) == "custom") {
            val c = customAccent(ctx)
            if (c != null) {
                val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
                if (hsv[2] >= 0.06f && hsv[1] >= 0.12f) { if (hsv[2] < 0.7f) hsv[2] = 0.7f; return Color.HSVToColor(hsv) }
            }
        }
        return 0xFFD9BC90.toInt()
    }
    fun gold(ctx: Context): Int = accentOverride ?: if (sky(ctx)) 0xFF34B1EB.toInt() else custom(ctx)?.let { lifted(it) } ?: 0xFFD9BC90.toInt()
    fun goldTop(ctx: Context): Int = accentOverride ?: if (sky(ctx)) 0xFF34B1EB.toInt() else custom(ctx)?.let { lifted(it) } ?: 0xFFD8BC92.toInt()
    fun goldLight(ctx: Context): Int = accentOverride?.let { mixc(it, Color.WHITE, 0.2f) } ?: if (sky(ctx)) 0xFF6FC8F0.toInt() else custom(ctx)?.let { mixc(lifted(it), Color.WHITE, 0.2f) } ?: 0xFFE3C99F.toInt()
    fun goldDeep(ctx: Context): Int = accentOverride?.let { mixc(it, Color.BLACK, 0.25f) } ?: if (sky(ctx)) 0xFF4E88EC.toInt() else custom(ctx)?.let { mixc(lifted(it), Color.BLACK, 0.25f) } ?: 0xFFB98F6A.toInt()
    fun goldDeeper(ctx: Context): Int = accentOverride?.let { mixc(it, Color.BLACK, 0.45f) } ?: if (sky(ctx)) 0xFF2F6BC8.toInt() else custom(ctx)?.let { mixc(lifted(it), Color.BLACK, 0.45f) } ?: 0xFF8A6D4F.toInt()
    fun alpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)
    fun orb(ctx: Context): Drawable {
        val glow = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(alpha(goldTop(ctx), 0x55), alpha(goldTop(ctx), 0))).apply { shape = GradientDrawable.OVAL; gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = 90f * ctx.resources.displayMetrics.density }
        val core = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(goldTop(ctx), goldDeep(ctx))).apply { shape = GradientDrawable.OVAL }
        val d = (14 * ctx.resources.displayMetrics.density).toInt()
        return LayerDrawable(arrayOf(glow, core)).apply { setLayerInset(1, d, d, d, d) }
    }
    fun goldSoft(ctx: Context): Int = if (sky(ctx)) 0xFF9FD3F2.toInt() else custom(ctx)?.let { mixc(lifted(it), Color.WHITE, 0.75f) } ?: 0xFFEDE3D6.toInt()
    /** Placeholder tile behind the note icon for songs without cover art: follows the picked colour, sand by default. */
    fun tile(ctx: Context): Drawable = GradientDrawable().apply { cornerRadius = 12 * ctx.resources.displayMetrics.density; setColor(goldDeep(ctx)) }


    // ---- The round mark on the home screen: the logo at the top and the big download button under it. It wears the
    // theme's own colour, and its glyph is picked so the two always contrast, whatever the theme.

    /** The colour that mark is filled with: the picked colour for a custom theme, the sky blue, true black for the black
     *  theme, and the sand gold everywhere else. */
    fun markFill(ctx: Context): Int {
        if (sky(ctx)) return 0xFF34B1EB.toInt()
        val t = themeName(ctx)
        if (t == "custom") {
            val c = customAccent(ctx)
            if (c != null) {
                val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
                if (hsv[2] < 0.06f) return Color.BLACK          // a black pick stays black, like the black theme
                if (hsv[2] < 0.7f) hsv[2] = 0.7f                // a dark pick is lifted so the mark reads on a dark screen
                return Color.HSVToColor(hsv)
            }
        }
        if (t == "black") return Color.BLACK
        // On the cream light theme the sand is too close to the background to read as a shape, so the mark takes the
        // darker end of it.
        if (t == "light") return goldDeeper(ctx)
        return goldDeep(ctx)
    }

    /** WCAG contrast ratio of two colours: 1.0 for the same colour, 21.0 for black on white. */
    private fun ratio(a: Int, b: Int): Double {
        val la = androidx.core.graphics.ColorUtils.calculateLuminance(a)
        val lb = androidx.core.graphics.ColorUtils.calculateLuminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** The glyph on that mark: white once it clears 4.5:1 against the fill, otherwise the dark brown ink. 4.5 is the
     *  text ratio, not the looser 3:1 graphic one, because the glyph is a thin icon and a custom pick can sit close to
     *  3:1 (a mid blue measured 3.1). Sand gold keeps the dark glyph it always had: white on it would be the weaker pair. */
    fun markInk(ctx: Context): Int {
        val f = markFill(ctx)
        return if (ratio(f, Color.WHITE) >= 4.5) Color.WHITE else 0xFF2A1F14.toInt()
    }

    /** The mark itself: the theme colour as a soft top-left to bottom-right gradient. A black fill gets a hairline light
     *  ring, because a black circle on a black screen would otherwise have no edge at all. */
    fun markOval(ctx: Context): Drawable {
        val f = markFill(ctx)
        val dark = androidx.core.graphics.ColorUtils.calculateLuminance(f) < 0.06
        val d = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
            if (dark) f else mixc(f, Color.WHITE, 0.16f),
            if (dark) f else mixc(f, Color.BLACK, 0.16f))).apply { shape = GradientDrawable.OVAL }
        if (dark) d.setStroke((1.2f * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(1), 0x40FFFFFF)
        return d
    }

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

    /** True for the sky theme: the dark blue-grey palette taken from the reference app. */
    fun sky(ctx: Context) = themeName(ctx) == "sky"

    // ---- Surfaces, borders and body text. Every value here is exactly what the app already drew before the sky
    // ---- theme existed, so the other themes keep their pixels; only "sky" answers with its own palette.
    fun surface(ctx: Context) = if (sky(ctx)) 0xFF12151E.toInt() else 0x1FFFFFFF          // card and row fill
    fun surfaceHigh(ctx: Context) = if (sky(ctx)) 0xFF1B1E27.toInt() else 0x26FFFFFF      // raised or selected fill
    fun surfaceSoft(ctx: Context) = if (sky(ctx)) 0xFF161A24.toInt() else 0x22FFFFFF
    fun surfaceFaint(ctx: Context) = if (sky(ctx)) 0xFF12151E.toInt() else 0x1AFFFFFF
    fun faint(ctx: Context) = if (sky(ctx)) 0xFF10131A.toInt() else 0x14FFFFFF
    fun chipBg(ctx: Context) = if (sky(ctx)) 0xFF1B1E27.toInt() else 0xFF2A2320.toInt()
    fun sheetBg(ctx: Context) = if (sky(ctx)) 0xFF12151E.toInt() else 0xFF241F1C.toInt()
    fun sheetFill(ctx: Context) = if (sky(ctx)) 0xF212151E.toInt() else 0xF2241C17.toInt()
    fun sheetTop(ctx: Context) = if (sky(ctx)) 0xF2151922.toInt() else 0xD92B221C.toInt()
    fun sheetBottom(ctx: Context) = if (sky(ctx)) 0xF20D1017.toInt() else 0xD91A1411.toInt()
    fun tileBg(ctx: Context) = if (sky(ctx)) 0xFF0D1017.toInt() else 0xFF15120F.toInt()
    fun deepBg(ctx: Context) = if (sky(ctx)) 0xFF0D1017.toInt() else 0xFF1A1512.toInt()
    fun videoBg(ctx: Context) = if (sky(ctx)) 0xFF08090D.toInt() else 0xFF0C0B0A.toInt()
    fun coverOverlay(ctx: Context) = if (sky(ctx)) 0xE60D1017.toInt() else 0xE61E1712.toInt()
    fun stroke(ctx: Context) = if (sky(ctx)) 0xFF14202A.toInt() else 0x33FFFFFF          // card border
    fun strokeMid(ctx: Context) = if (sky(ctx)) 0xFF17242F.toInt() else 0x44FFFFFF
    fun strokeStrong(ctx: Context) = if (sky(ctx)) 0xFF1D2F3E.toInt() else 0x55FFFFFF
    fun strokeSoft(ctx: Context) = if (sky(ctx)) 0xFF1B2C3A.toInt() else 0x2EFFFFFF
    fun strokePill(ctx: Context) = if (sky(ctx)) 0xFF26384A.toInt() else 0x66FFFFFF
    fun ringStroke(ctx: Context) = if (sky(ctx)) 0xFF14202A.toInt() else 0xFF3A3532.toInt()
    fun subText(ctx: Context) = if (sky(ctx)) 0xFFC1C2C4.toInt() else 0xAAFFFFFF.toInt()
    fun hintText(ctx: Context) = if (sky(ctx)) 0xFF8F94A0.toInt() else 0x99FFFFFF.toInt()
    fun bodyText(ctx: Context) = if (sky(ctx)) 0xFFD3D7DE.toInt() else 0xFFD9CDBF.toInt()
    fun labelText(ctx: Context) = if (sky(ctx)) 0xFFC1C2C4.toInt() else 0xFFE9DDD0.toInt()
    fun strongText(ctx: Context) = if (sky(ctx)) 0xFFF2F5FC.toInt() else 0xFFF1E3CC.toInt()
    fun accentMid(ctx: Context) = if (sky(ctx)) 0xFF4E88EC.toInt() else 0xFFC9A97A.toInt()

    // Colours the player and its bottom sheet used to write as literals. Each one returns exactly the literal those
    // screens used before for every theme except sky, so those themes keep their pixels, and follows the sky palette
    // when it is on, so no screen keeps a fixed colour that ignores the theme.
    fun lyricSub(ctx: Context) = if (sky(ctx)) 0xFFB6C7D6.toInt() else 0xFFC1C2BC.toInt()
    fun playerInk(ctx: Context) = if (sky(ctx)) 0xFFDCE8F2.toInt() else 0xFFEDE7DF.toInt()
    fun playerIcon(ctx: Context) = if (sky(ctx)) 0xFFB9C9D6.toInt() else 0xFFC4C5C0.toInt()
    fun playerIconWarm(ctx: Context) = if (sky(ctx)) 0xFFC2D2E0.toInt() else 0xFFD6CBC0.toInt()
    fun lyricText(ctx: Context) = if (sky(ctx)) 0xFFE4EEF6.toInt() else 0xFFE0DED8.toInt()
    fun dimWhite(ctx: Context) = if (sky(ctx)) 0x99C2D2E0.toInt() else 0x88FFFFFF.toInt()
    fun strokeDim(ctx: Context) = if (sky(ctx)) 0x66A9BACB else 0x77FFFFFF
    fun sheetPanel(ctx: Context) = if (sky(ctx)) 0xFF0F1219.toInt() else 0xFF121212.toInt()
    fun sheetHandle(ctx: Context) = if (sky(ctx)) 0xFF3A4A5C.toInt() else 0xFF6A6A6A.toInt()
    fun sheetIcon(ctx: Context) = if (sky(ctx)) 0xFFA9BACB.toInt() else 0xFFCCCCCC.toInt()
    fun sheetText(ctx: Context) = if (sky(ctx)) 0xFF8FA3B8.toInt() else 0xFF9A9A9A.toInt()
    fun sheetLine(ctx: Context) = if (sky(ctx)) 0xFF1D2A36.toInt() else 0xFF2A2A2A.toInt()
    fun navInactive(ctx: Context) = if (sky(ctx)) 0xFF7E8C99.toInt() else 0xFF8E8A86.toInt()


    fun primaryText(ctx: Context) = if (sky(ctx)) 0xFFF2F5FC.toInt() else ContextCompat.getColor(ctx, R.color.text_primary)
    fun secondaryText(ctx: Context) = if (sky(ctx)) 0xFFC1C2C4.toInt() else ContextCompat.getColor(ctx, R.color.text_secondary)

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
