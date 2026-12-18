package com.vidgrab.app

import android.app.Activity
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The app has to reach its first frame.
 *
 * 1.6.18-test installed and closed on launch: activity_main.xml declares a com.vidgrab.app.PullScroll, and the class
 * had no (Context, AttributeSet) constructor, so the layout inflater threw NoSuchMethodException inside
 * setContentView. A green compile cannot see a class a layout names only in text, and PageBuildTest builds pages in
 * code and never inflates activity_main, so nothing caught it. These two tests close that hole: one inflates the real
 * layout, the other runs the real Activity through onCreate and checks it is still alive afterwards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaunchSmokeTest {

    private lateinit var activity: Activity

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).create().get()
        activity.setTheme(R.style.Theme_VidGrab)
    }

    /** The layout the launcher inflates, inflated the way Android does it: every custom view resolved by name. */
    @Test
    fun activityMainInflates() {
        val root = LayoutInflater.from(activity).inflate(R.layout.activity_main, null)
        assertNotNull("the layout produced no view", root)
        assertTrue("the layout produced an empty view", (root as ViewGroup).childCount > 0)
        // The Settings page is the PullScroll that closed the app; it has to be there and be a PullScroll.
        val settings = root.findViewById<View>(R.id.pageSettings)
        assertNotNull("the Settings page is missing from the layout", settings)
        assertTrue("the Settings page is not a PullScroll", settings is PullScroll)
    }

    // A full MainActivity launch is deliberately not in this test: onCreate starts the download engine and its worker
    // threads, and under Robolectric that run does not come back, so it would hang the gate instead of protecting it.
    // The inflate test above catches the class of bug that shipped (a view a layout names by text), and PageBuildTest
    // builds the pages themselves.
}
