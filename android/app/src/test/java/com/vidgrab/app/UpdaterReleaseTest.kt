package com.vidgrab.app

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which release the app offers itself. A phone on a -test build is the case that matters: /releases/latest skips
 *  prereleases, so the list it is given here is the only place its own updates can come from. */
class UpdaterReleaseTest {

    private fun rel(tag: String, draft: Boolean = false) =
        """{"tag_name":"$tag","draft":$draft,"prerelease":true,"assets":[]}"""

    private fun list(vararg items: String) = JSONArray("[" + items.joinToString(",") + "]")

    @Test
    fun theNewestBuildWinsEvenWhenItIsAPrerelease() {
        val a = list(rel("v1.6.51-test"), rel("v1.6.53-test"), rel("v1.6.52-test"))
        assertEquals("v1.6.53-test", Updater.newestOf(a)?.optString("tag_name"))
    }

    @Test
    fun aNumberIsComparedAsANumberNotAsText() {
        // As text "v1.6.9" would beat "v1.6.10"; the version parts make 10 the newer one.
        assertEquals("v1.6.10-test", Updater.newestOf(list(rel("v1.6.9-test"), rel("v1.6.10-test")))?.optString("tag_name"))
    }

    @Test
    fun aDraftIsNeverOffered() {
        val a = list(rel("v1.6.53-test"), rel("v1.6.54-test", draft = true))
        assertEquals("v1.6.53-test", Updater.newestOf(a)?.optString("tag_name"))
    }

    @Test
    fun anEmptyListOffersNothing() {
        assertNull(Updater.newestOf(list()))
    }

    // His phone, 1.6.66-test installed, 1.6.67-test published: the comparison with the real strings.
    @Test
    fun theRealVersionStringsCompareTheRightWay() {
        assertTrue(Updater.isNewer("v1.6.67-test", "1.6.66-test"))
        assertFalse(Updater.isNewer("v1.6.66-test", "1.6.66-test"))
        assertTrue(Updater.isNewer("v1.6.67-test", "v1.6.66-test"))
    }

    /** What shipped and why it said "you are on the latest": 1.6.67-test was created on a commit three weeks older
     *  than the releases above it, so the date-ordered page did not hold it and the app never saw it. */
    @Test
    fun aReleaseBelowThePageIsStillFoundThroughLatest() {
        val page = "[" + (60 downTo 47).joinToString(",") { rel("v1.6.$it-test") } + "]"
        assertNull("the page alone must not hold it: the bug this guards", Updater.newestOf(page, null)
            ?.optString("tag_name")?.takeIf { it == "v1.6.67-test" })
        assertEquals("v1.6.67-test", Updater.newestOf(page, rel("v1.6.67-test"))?.optString("tag_name"))
    }

    @Test
    fun anUnreadableLatestStillLeavesTheList() {
        assertEquals("v1.6.60-test", Updater.newestOf("[" + rel("v1.6.60-test") + "]", null)?.optString("tag_name"))
    }
}
