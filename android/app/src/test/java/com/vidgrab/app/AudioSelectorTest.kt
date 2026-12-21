package com.vidgrab.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An audio job must not be able to fetch video. His log ended an audio-only download on format 18, a 360p video
 * stream, because the audio selector's last resort was "/b" (best combined) and the retry ladder also offered "no
 * format" and "best*". This pins the rule: audio selectors end at an audio-only format.
 */
class AudioSelectorTest {

    private val audio = QUALITIES.filter { it.audioOnly }

    @Test
    fun everyAudioSelectorEndsOnAnAudioOnlyFormat() {
        assertTrue("there are audio qualities", audio.isNotEmpty())
        for (q in audio) {
            val last = q.format.split('/').last().trim()
            assertTrue("${q.label} ends on an audio-only selector, was '$last'", last.startsWith("ba"))
            assertFalse("${q.label} never falls back to a combined stream", last == "b" || last == "best" || last == "best*")
        }
    }

    @Test
    fun videoSelectorsAreUntouched() {
        val best = QUALITIES.first { !it.audioOnly }
        assertTrue("the best-quality row still prefers a real video+audio pair", best.format.contains("bv*"))
    }
}
