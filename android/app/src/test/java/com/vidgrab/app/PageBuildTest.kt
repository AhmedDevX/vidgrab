package com.vidgrab.app

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Both Downloads pages must survive construction on a real Android runtime, inside a real Activity, laid out at a real
 * screen size.
 *
 * v1.6.9 shipped a page that threw before it drew anything: the hidden-files set was read in an init block that ran
 * ahead of the property holding it, so the app's own "could not be built" guard replaced the Downloads tab on a
 * phone. A green compile said nothing about that, because nothing constructed the page until the phone did.
 *
 * Maloka's review of the first version of this test was fair: it used an Application context, it accepted
 * childCount > 0 as proof, it never attached or laid the page out, and a preference seeded by one test leaked into
 * the next. All four are fixed here: the page is built with an Activity context, attached to that Activity's window,
 * measured and laid out at 1080x1920, and every store it reads is cleared before each test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageBuildTest {

    private lateinit var activity: Activity

    /** Stores the pages read. Cleared before every test so nothing one test writes can change another's result. */
    private val stores = listOf("vidgrab_settings", "dhikr_reminders", "vidgrab_prefs", "wagha_prefs")

    private fun app(): Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        for (name in stores) {
            app().getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        // An Activity, not the Application: a page built with an Activity context gets the app theme, the window and
        // the resources a phone gives it, and a context-dependent crash shows up here.
        activity = Robolectric.buildActivity(Activity::class.java).create().get()
        activity.setTheme(R.style.Theme_VidGrab)
    }

    /** A ScrollView takes one direct child; two is an IllegalStateException on a real phone, not just in a test. */
    private fun checkScrollers(v: View) {
        if (v is ScrollView) assertEquals("a ScrollView holding ${v.childCount} direct children", 1, v.childCount)
        if (v is ViewGroup) for (i in 0 until v.childCount) checkScrollers(v.getChildAt(i))
    }

    private fun texts(v: View, out: MutableList<String>) {
        if (v is TextView) out.add(v.text?.toString() ?: "")
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
    }

    private fun allTexts(v: View): List<String> = ArrayList<String>().also { texts(v, it) }

    /** Builds the page the way MainActivity does, then attaches and lays it out the way a window does. */
    private fun built(hub: Boolean): LibraryPage {
        val page = LibraryPage(activity, hub = hub)
        page.build()
        assertTrue("the page built no views", page.root.childCount > 0)
        activity.setContentView(page.root)
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 1920)
        assertTrue("the page laid out to zero height", page.root.height > 0)
        assertTrue("the page laid out to zero width", page.root.width > 0)
        checkScrollers(page.root)
        return page
    }

    @Test
    fun downloadsPageBuilds() {
        built(hub = false)
    }

    @Test
    fun playerLibraryPageBuilds() {
        built(hub = true)
    }

    @Test
    fun downloadsPageBuildsWithFilesAlreadyHidden() {
        app().getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putStringSet("lib_hidden", setOf("clip.mp4|1024")).commit()
        built(hub = false)
    }

    /** The file has to reach the screen, not just the list: the row's name is read back out of the view tree. */
    @Test
    fun downloadsPageDrawsItsFiles() {
        val page = built(hub = false)
        page.setItems(listOf(LibItem(android.net.Uri.parse("content://x/1"), "clip.mp4", 1024, "video/mp4", 1_795_000_000)))
        val texts = allTexts(page.root)
        // The row shows the name without its extension and the size beside it ("clip", "1 KB"), so the name is what is checked.
        assertTrue("the page drew no row carrying the file name: $texts", texts.any { it.contains("clip") })
    }

    /** One list, no leftover pill state: the Running and Completed buttons must not exist anywhere on the page. */
    @Test
    fun downloadsPageHasNoRunningOrCompletedPills() {
        val page = built(hub = false)
        val texts = allTexts(page.root)
        assertFalse("the Running pill is still built: $texts", texts.contains(activity.getString(R.string.dl_running)))
        assertFalse("the Completed pill is still built: $texts", texts.contains(activity.getString(R.string.dl_completed)))
    }

    // ---- The selection panel: the defect Ahmed reported, turned into something a build can fail on. ----

    private fun setSelecting(page: LibraryPage, uri: String) {
        LibraryPage::class.java.getDeclaredField("selecting").apply { isAccessible = true }.setBoolean(page, true)
        @Suppress("UNCHECKED_CAST")
        val sel = LibraryPage::class.java.getDeclaredField("selected").apply { isAccessible = true }.get(page) as MutableSet<String>
        sel.add(uri)
        LibraryPage::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(page)
    }

    private fun selBar(page: LibraryPage): View =
        LibraryPage::class.java.getDeclaredField("selBar").apply { isAccessible = true }.get(page) as View

    private fun relayout() {
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 1920)
    }

    private fun views(v: View, out: MutableList<View>) {
        out.add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out)
    }

    /** WCAG relative luminance, 0 for black and 1 for white. */
    private fun lum(c: Int): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(android.graphics.Color.red(c)) + 0.7152 * ch(android.graphics.Color.green(c)) +
            0.0722 * ch(android.graphics.Color.blue(c))
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = lum(a); val lb = lum(b)
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05)
    }

    /**
     * The panel has to fit the page and read in every theme. This is the check for the two things he reported: a
     * label running past the card, and text that could not be read because the panel and its labels were the same
     * near-white. It runs in the gate, on every theme the app offers, without needing a rendered bitmap.
     */
    @Test
    fun selectionPanelFitsAndReadsInEveryTheme() {
        val themes = listOf("dark", "light", "glass", "black", "sky", "custom")
        for (theme in themes) {
            app().getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
                .putString("theme", theme).putInt("accent_color", 0xFFE0B15A.toInt()).commit()
            val page = built(hub = false)
            page.setItems(listOf(LibItem(android.net.Uri.parse("content://x/1"), "clip.mp4", 1024, "video/mp4", 1_795_000_000)))
            setSelecting(page, "content://x/1")
            relayout()

            val bar = selBar(page)
            assertEquals("the panel is hidden in the $theme theme", View.VISIBLE, bar.visibility)

            // 1. It fits the page it is drawn on.
            assertTrue("the panel is wider than the page in $theme: ${bar.width} > 1080", bar.width <= 1080)

            // 2. Every label fits inside its button: the clipped "Add to favorite" in his screenshot.
            val all = ArrayList<View>().also { views(bar, it) }
            for (v in all) {
                if (v !is android.widget.Button || v.visibility != View.VISIBLE) continue
                val label = v.text?.toString() ?: continue
                val avail = v.width - v.paddingLeft - v.paddingRight
                assertTrue("in $theme the label \"$label\" needs ${v.paint.measureText(label)}px but the button gives it " +
                    "${avail}px", v.paint.measureText(label) <= avail + 1f)
            }

            // 3. It reads: the panel is a dark surface and its text is light on it, which is the pair that broke.
            val surface = Ui.deepBg(app())
            assertTrue("the panel surface is not a surface in $theme: luminance ${lum(surface)}", lum(surface) < 0.2)
            for (v in all) {
                if (v !is TextView || v.visibility != View.VISIBLE) continue
                // The header sits straight on the panel; a button carries its own fill, checked by its own rule.
                if (v is android.widget.Button) continue
                val ratio = contrast(v.currentTextColor, surface)
                assertTrue("in $theme the header text \"${v.text}\" contrasts ${"%.2f".format(ratio)}:1 with the panel",
                    ratio >= 3.0)
            }

            // 4. It says which item it acts on.
            val header = all.filterIsInstance<TextView>().firstOrNull { it.text?.contains("clip") == true }
            assertTrue("in $theme the panel does not name the selected item", header != null)
        }
    }

    /** The nearest background colour behind a view: its own, then its ancestors', then the page's own fill. */
    private fun behind(v: View, pageBg: Int, stop: View): Int {
        var cur: View? = v
        while (cur != null) {
            val d = cur.background
            if (d is android.graphics.drawable.ColorDrawable) {
                val c = d.color
                if (android.graphics.Color.alpha(c) == 255) return c
            }
            // Never above the page: the test Activity carries its own window background (light, from the plain
            // Activity theme), and reading that as the surface under a page label reported white-on-white for a
            // theme whose page is flat black. The page's own fill is the answer above its root.
            if (cur === stop) return pageBg
            cur = cur.parent as? View
        }
        return pageBg
    }

    private fun pageFill(): Int = try {
        val d = Ui.background(app())
        if (d is android.graphics.drawable.ColorDrawable) d.color else 0xFF0D1017.toInt()
    } catch (_: Throwable) { 0xFF0D1017.toInt() }

    /**
     * The whole page, not just the panel: every visible label must be readable against what is actually behind it, no
     * view may be wider than the view that holds it, and no button label may be wider than its button - in every theme.
     * This is the audit Ahmed asked for, expressed so a build fails when it stops being true.
     */
    @Test
    fun wholePageReadsAndFitsInEveryTheme() {
        val themes = listOf("dark", "light", "glass", "black", "sky", "custom")
        val problems = ArrayList<String>()
        for (theme in themes) {
            app().getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
                .putString("theme", theme).putInt("accent_color", 0xFFE0B15A.toInt()).commit()
            val page = built(hub = false)
            page.setItems(listOf(
                LibItem(android.net.Uri.parse("content://x/1"), "clip.mp4", 1024, "video/mp4", 1_795_000_000),
                LibItem(android.net.Uri.parse("content://x/2"), "song.mp3", 2048, "audio/mpeg", 1_795_000_100),
            ))
            relayout()
            val bg = pageFill()
            val all = ArrayList<View>().also { views(page.root, it) }
            for (v in all) {
                if (v.visibility != View.VISIBLE || v.width <= 0) continue
                val parentW = (v.parent as? View)?.width ?: 0
                if (parentW > 0 && v.width > parentW + 1) {
                    problems += "$theme: ${v.javaClass.simpleName} is ${v.width}px inside a ${parentW}px parent"
                }
                if (v is android.widget.Button) {
                    val label = v.text?.toString() ?: ""
                    val avail = v.width - v.paddingLeft - v.paddingRight
                    if (label.isNotEmpty() && v.paint.measureText(label) > avail + 1f) {
                        problems += "$theme: label \"$label\" needs ${v.paint.measureText(label).toInt()}px in ${avail}px"
                    }
                }
                if (v is TextView && v !is android.widget.Button) {
                    val label = v.text?.toString() ?: ""
                    if (label.isBlank()) continue
                    val ratio = contrast(v.currentTextColor, behind(v, bg, page.root))
                    if (ratio < 3.0) {
                        problems += "$theme: \"${label.take(30)}\" contrasts ${"%.2f".format(ratio)}:1"
                    }
                }
            }
        }
        assertTrue("surfaces that do not read or do not fit:\n" + problems.joinToString("\n"), problems.isEmpty())
    }
}
