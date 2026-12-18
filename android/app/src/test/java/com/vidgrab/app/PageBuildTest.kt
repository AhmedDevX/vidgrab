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
}
