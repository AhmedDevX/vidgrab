package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules the live speed and the time left follow, checked as plain numbers: no Android, no device.
 *
 *  These are the figures the card and the Running row show, so the tests pin the behaviour a user sees: a raw
 *  figure that swings is smoothed, a gap restarts the average, and an unknown time left is reported as unknown
 *  rather than as a made-up number.
 */
class SpeedMeterTest {

    @Test
    fun firstSampleIsShownAsItIs() {
        assertEquals(8.4e6, SpeedMeter.feed(1, 8.4e6, now = 0L), 1.0)
    }

    @Test
    fun aSwingIsDampedToUnderAThirdOfTheRawJump() {
        SpeedMeter.feed(2, 8.4e6, now = 0L)
        val shown = SpeedMeter.feed(2, 1.9e6, now = 1000L)
        // alpha 0.35: the shown figure moves 35% of the way, never the whole jump.
        assertEquals(8.4e6 - 0.35 * (8.4e6 - 1.9e6), shown, 1.0)
        assertTrue("the shown figure must stay above the raw low sample", shown > 1.9e6)
    }

    @Test
    fun aZeroSampleIsIgnored() {
        SpeedMeter.feed(3, 5.0e6, now = 0L)
        assertEquals(5.0e6, SpeedMeter.feed(3, 0.0, now = 1000L), 1.0)
    }

    @Test
    fun aLongGapRestartsTheAverage() {
        SpeedMeter.feed(4, 7.1e6, now = 0L)
        assertEquals(1.2e6, SpeedMeter.feed(4, 1.2e6, now = 6000L), 1.0)
    }

    @Test
    fun theAverageSettlesOnASteadyStream() {
        var shown = 0.0
        for (i in 0 until 12) shown = SpeedMeter.feed(5, 6.0e6, now = i * 1000L)
        assertEquals(6.0e6, shown, 1.0)
    }

    @Test
    fun etaIsUnknownUntilItCanBeKnown() {
        assertEquals(-1L, SpeedMeter.etaSeconds(0L, 27_000_000L, 7.0e6))
        assertEquals(-1L, SpeedMeter.etaSeconds(1_000_000L, 27_000_000L, 0.0))
        assertEquals(-1L, SpeedMeter.etaSeconds(27_000_000L, 27_000_000L, 7.0e6))
        assertEquals(-1L, SpeedMeter.etaSeconds(1_000_000L, 0L, 7.0e6))
    }

    @Test
    fun etaIsTheRemainingBytesOverTheSpeed() {
        // 15 MB left at 7.5 MB/s = 2 s
        assertEquals(2L, SpeedMeter.etaSeconds(12_000_000L, 27_000_000L, 7.5e6))
    }

    @Test
    fun theClockReadsMinutesThenHours() {
        assertEquals("0:02", SpeedMeter.clock(2))
        assertEquals("1:05", SpeedMeter.clock(65))
        assertEquals("1:02:03", SpeedMeter.clock(3723))
        assertEquals("0:00", SpeedMeter.clock(-5))
    }

    @Test
    fun jobsDoNotShareAMeter() {
        SpeedMeter.feed(6, 9.0e6, now = 0L)
        SpeedMeter.feed(7, 1.0e6, now = 0L)
        assertEquals(9.0e6, SpeedMeter.bps(6), 1.0)
        assertEquals(1.0e6, SpeedMeter.bps(7), 1.0)
        SpeedMeter.clear(6)
        assertEquals(0.0, SpeedMeter.bps(6), 0.0)
    }
}
