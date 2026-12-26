package com.vidgrab.app

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
