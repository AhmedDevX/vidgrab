package com.vidgrab.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Both Downloads pages must survive construction on a real Android runtime.
 *
 * v1.6.9 shipped a page that threw before it drew anything: the hidden-files set was read in an init block that ran
 * ahead of the property holding it, so the app's own "could not be built" guard replaced the Downloads tab on a
 * phone. A green compile said nothing about that, because nothing constructed the page until the phone did. These
 * tests construct it the way MainActivity does and fail if it throws or comes out empty.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageBuildTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    /** A ScrollView takes one direct child; two is an IllegalStateException on a real phone, not just in a test. */
    private fun checkScrollers(v: View) {
        if (v is ScrollView) assertEquals("a ScrollView holding ${v.childCount} direct children", 1, v.childCount)
        if (v is ViewGroup) for (i in 0 until v.childCount) checkScrollers(v.getChildAt(i))
    }

    private fun built(hub: Boolean): LibraryPage {
        val page = LibraryPage(ctx, hub = hub)
        page.build()
        assertTrue("the page built no views", page.root.childCount > 0)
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
        ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putStringSet("lib_hidden", setOf("clip.mp4|1024")).commit()
        built(hub = false)
    }

    @Test
    fun downloadsPageDrawsItsFiles() {
        val page = built(hub = false)
        page.setItems(listOf(LibItem(android.net.Uri.parse("content://x/1"), "clip.mp4", 1024, "video/mp4", 1_795_000_000)))
        assertTrue("the page drew no row for its file", page.root.childCount > 0)
    }
}
