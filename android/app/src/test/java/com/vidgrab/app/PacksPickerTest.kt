package com.vidgrab.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * The offline translation screen, as it reaches a phone.
 *
 * 1.6.60 shipped it as one tall column: 16 languages, then the two buttons underneath, in a card whose height was
 * wrap_content. On a phone the card was taller than the screen, the buttons fell off the bottom, and the only way out
 * was the back key. Because the "asked" flag was written only inside those two buttons, leaving with the back key left
 * it unset and the screen came back on every launch and after every update. Tapping a language only ticked a row that
 * nobody could then download.
 *
 * These tests hold the three things that failed: the list scrolls inside the card, a Skip button exists and is the way
 * out, and tapping a language answers immediately.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PacksPickerTest {

    private lateinit var activity: AppCompatActivity

    private fun app(): Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app().getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit().clear().commit()
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_VidGrab)
    }

    private fun allViews(v: View, out: MutableList<View>) {
        out.add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out)
    }

    private fun views(root: View): List<View> = ArrayList<View>().also { allViews(root, it) }

    private fun texts(root: View): List<String> {
        val out = ArrayList<String>()
        for (v in views(root)) if (v is TextView) out.add(v.text?.toString() ?: "")
        return out
    }

    /** The dialog the picker showed, after opening it the way MainActivity does on a first launch. */
    private fun openPicker(): View {
        TransPacks.showPicker(activity, emptySet(), firstRun = true)
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("the picker showed no dialog", dialog)
        assertTrue("the picker dialog is not showing", dialog.isShowing)
        val card = dialog.window!!.decorView
        card.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST),
        )
        card.layout(0, 0, 1080, card.measuredHeight)
        return card
    }

    private fun rows(card: View): List<View> {
        val scroll = views(card).firstOrNull { it is ScrollView } as? ScrollView
        assertNotNull("the language list is not inside a ScrollView, so it cannot scroll and the buttons below it are cut off", scroll)
        val list = scroll!!.getChildAt(0) as ViewGroup
        return (0 until list.childCount).map { list.getChildAt(it) }
    }

    @Test
    fun theListScrollsAndTheCardFitsOnTheScreen() {
        val card = openPicker()
        assertTrue("the language rows are missing", rows(card).size >= 10)
        // The card is laid out at a phone's height at most: the buttons are inside the screen, not below it.
        assertTrue("the card is taller than a 1920 px screen: ${card.measuredHeight}", card.measuredHeight <= 1920)
    }

    @Test
    fun thereIsASkipButtonAndItClosesTheScreenForGood() {
        val card = openPicker()
        val skip = views(card).firstOrNull { it is ViewGroup && it.isClickable && texts(it).contains(activity.getString(R.string.packs_skip)) }
        assertNotNull("no Skip button on the translation screen", skip)
        skip!!.performClick()
        // Dialog.dismiss() delivers the dismiss listener through the main looper, so it has to run before the flag
        // can be read back. On a phone that is the next frame.
        ShadowLooper.idleMainLooper()
        val prefs = app().getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        assertTrue("Skip closed the screen but did not record the answer, so it comes back on the next launch",
            prefs.getBoolean("packs_asked", false))
    }

    @Test
    fun leavingWithTheBackKeyAlsoCountsAsAnAnswer() {
        val card = openPicker()
        val dialog = ShadowDialog.getLatestDialog()
        dialog.dismiss()
        ShadowLooper.idleMainLooper()
        val prefs = app().getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        assertTrue("dismissing without pressing a button left the screen to come back after an update",
            prefs.getBoolean("packs_asked", false))
        assertFalse("the card is still on screen after a dismiss", dialog.isShowing)
        assertNotNull(card)
    }

    @Test
    fun tappingALanguageAnswersImmediately() {
        val card = openPicker()
        val waiting = activity.getString(R.string.packs_row_waiting)
        val before = texts(card)
        assertFalse("a row already says it is downloading before anything was tapped: $before", before.contains(waiting))
        // "fr" is the third language in the picker and is never already on the phone in this test.
        val row = rows(card)[2]
        row.performClick()
        assertTrue("tapping a language changed nothing on the row: ${texts(card)}", texts(card).contains(waiting))
        assertEquals("the row that was tapped is not the one that answered", waiting,
            texts(row).firstOrNull { it == waiting })
    }
}
