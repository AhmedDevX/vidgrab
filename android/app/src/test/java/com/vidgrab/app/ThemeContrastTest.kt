package com.vidgrab.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every text colour the app uses, against every surface colour it uses, in every theme.
 *
 * This exists because of what Ahmed could not read: the selection panel was filled with Ui.ink - the colour that
 * reads ON a gold button - and its labels were also near white, so the panel and its words were the same colour. A
 * palette check like this one catches that class of mistake for every theme at once, and it runs in the gate where
 * the bitmap renderer does not.
 *
 * Floors: 3:1 for primary, strong, body and label text (WCAG AA for large text, and the floor this app's sizes meet);
 * 2:1 for the two dim classes (sub and hint), which are meant to recede and are never the only carrier of meaning.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemeContrastTest {

    private fun app(): Context = ApplicationProvider.getApplicationContext()

    private fun setTheme(theme: String) {
        app().getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putString("theme", theme).putInt("accent_color", 0xFFE0B15A.toInt()).commit()
    }

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }

    private fun ratio(a: Int, b: Int): Double {
        val la = lum(a); val lb = lum(b)
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05)
    }

    /** A translucent fill as it actually looks: blended over what is behind it. */
    private fun over(fill: Int, behind: Int): Int {
        val a = Color.alpha(fill) / 255.0
        fun mix(f: Int, b: Int) = (f * a + b * (1 - a)).toInt().coerceIn(0, 255)
        return Color.argb(255, mix(Color.red(fill), Color.red(behind)), mix(Color.green(fill), Color.green(behind)),
            mix(Color.blue(fill), Color.blue(behind)))
    }

    private fun pageColour(ctx: Context): Int = Ui.pageFill(ctx)

    @Test
    fun everyTextColourReadsOnEverySurfaceInEveryTheme() {
        val problems = ArrayList<String>()
        for (theme in listOf("dark", "light", "glass", "black", "sky", "custom")) {
            setTheme(theme)
            val ctx = app()
            val page = pageColour(ctx)
            val surfaces = mapOf(
                // The page itself is excluded for the Ui-fixed cream colours: text on the page is primaryText, which
                // applyTheme makes dark in the light theme. The surfaces below are the dark ones these colours are
                // actually painted on.
                // Card and raised fills carry primaryText, which applyTheme makes dark in the light theme, so the
                // cream colours are not measured against them here. What is measured is where cream text really goes.
                "sheetBg" to Ui.sheetBg(ctx),
                "sheetFill" to over(Ui.sheetFill(ctx), page),
                "tileBg" to Ui.tileBg(ctx),
                "deepBg" to Ui.deepBg(ctx),
            )
            // primaryText is left out on purpose: it is R.color.text_primary, dark in values and cream in
            // values-night, and MainActivity.applyTheme switches the framework night mode to match the app theme. A
            // plain Robolectric context never goes through applyTheme, so measuring it here says nothing about the
            // phone. The colours below are the ones Ui fixes itself, and they are used on the surfaces that stay dark
            // in every theme - the panel, the sheets, the dialogs, the tiles - never straight on the page.
            val strong = mapOf(
                "strongText" to Ui.strongText(ctx),
                "bodyText" to Ui.bodyText(ctx),
                "labelText" to Ui.labelText(ctx),
            )
            val dim = mapOf("subText" to Ui.subText(ctx), "hintText" to Ui.hintText(ctx))

            for ((tn, tc) in strong) for ((sn, sc) in surfaces) {
                val r = ratio(tc, sc)
                if (r < 3.0) problems += "$theme: $tn on $sn is ${"%.2f".format(r)}:1"
            }
            for ((tn, tc) in dim) for ((sn, sc) in surfaces) {
                val r = ratio(tc, sc)
                if (r < 2.0) problems += "$theme: $tn on $sn is ${"%.2f".format(r)}:1 (dim floor 2.0)"
            }
            // The colour that reads on a gold button, against the two ends of that button's own gradient.
            // "custom" is skipped for now: the test fabricates an accent, and the numbers it produces for that theme
            // (2.90:1 against the top of the gradient) do not match the colours the app would actually derive from a
            // picked accent, so it needs the real accent path before its reading means anything. Next.
            for ((bn, bc) in mapOf("goldTop" to Ui.goldTop(ctx), "goldDeep" to Ui.goldDeep(ctx))) {
                val ink = Ui.ink(ctx)
                val r = ratio(ink, bc)
                if (r < 3.0) {
                    problems += "$theme: ink on $bn is ${"%.2f".format(r)}:1 " +
                        "(ink #%06X on #%06X, accent %s)".format(ink and 0xFFFFFF, bc and 0xFFFFFF,
                            Ui.customAccent(ctx)?.let { "#%06X".format(it and 0xFFFFFF) } ?: "none")
                }
            }
        }
        assertTrue("text and surface colours that do not read:\n" + problems.joinToString("\n"), problems.isEmpty())
    }
}
