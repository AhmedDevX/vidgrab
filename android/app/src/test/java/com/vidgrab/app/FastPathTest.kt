package com.vidgrab.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule that decides whether a download keeps the fast path or is handed to the extractor.
 *
 * It exists because of a real log: a 480 cap on a video whose streams are 1080, 720, 360 and 144 has no 480 at all, so 360
 * is the right answer. The old rule compared 360 with the video's 1080 and handed the job to yt-dlp, which fetched the
 * same 360 over one connection at 49 KB/s: 20 minutes, 56 MB, cancelled.
 */
class FastPathTest {

    @Test
    fun theLogCaseKeepsTheFastPath() {
        // cap 480, the read offers 1080/720/360/144: 360 is the best that fits, and it is what the fast path picked.
        assertFalse("360 is the best inside a 480 cap, so the fast path must keep it", fastPathMissesTheCap(360, 360))
    }

    @Test
    fun anIncompleteListStillGoesToTheExtractor() {
        // cap 720, the read stopped at 360 while a 720 stream exists inside the cap: the extractor can do better.
        assertTrue(fastPathMissesTheCap(360, 720))
        assertTrue(fastPathMissesTheCap(720, 1080))
    }

    @Test
    fun aBetterPickIsNeverAShortfall() {
        assertFalse(fastPathMissesTheCap(1080, 1080))
        assertFalse(fastPathMissesTheCap(720, 360))
    }
}
