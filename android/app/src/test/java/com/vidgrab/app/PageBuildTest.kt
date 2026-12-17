package com.vidgrab.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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

    @Test
    fun downloadsPageBuilds() {
        val page = LibraryPage(ctx)
        page.build()
        assertTrue("the Downloads page built no views", page.root.childCount > 0)
    }

    @Test
    fun playerLibraryPageBuilds() {
        val page = LibraryPage(ctx, hub = true)
        page.build()
        assertTrue("the player's file list built no views", page.root.childCount > 0)
    }

    @Test
    fun downloadsPageBuildsWithFilesAlreadyHidden() {
        ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putStringSet("lib_hidden", setOf("clip.mp4|1024")).commit()
        val page = LibraryPage(ctx)
        page.build()
        assertTrue("the Downloads page built no views", page.root.childCount > 0)
    }
}
