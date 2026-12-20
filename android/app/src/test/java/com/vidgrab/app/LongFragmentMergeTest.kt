package com.vidgrab.app

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The merge on a long fragmented pair, not on a two-second fixture.
 *
 * His 50-minute download merged with every count right and the video broke partway through playback: a table can agree
 * with itself and still point at the wrong bytes. A two-second fixture cannot show that, so this test runs the merge on
 * real encoder output of several minutes when it is present (see the note below), leaves the result where it can be
 * decoded, and the decode is what decides.
 *
 * Fixtures are made outside the test because they are too large to keep in the repository:
 *   ffmpeg -f lavfi -i testsrc2=size=640x360:rate=30 -t 240 -c:v libx264 -preset ultrafast -g 30 -b:v 800k \
 *          -movflags frag_keyframe+empty_moov+default_base_moof -f mp4 /tmp/longfx/v.mp4
 *   ffmpeg -f lavfi -i sine=frequency=440:duration=240 -c:a aac -b:a 96k \
 *          -movflags frag_keyframe+empty_moov+default_base_moof -f mp4 /tmp/longfx/a.m4a
 * Then, after this test writes /tmp/longfx/merged.mp4:
 *   ffmpeg -v error -i /tmp/longfx/merged.mp4 -f null -
 * which must print nothing and decode to the end.
 */
class LongFragmentMergeTest {

    private val dir = File(System.getProperty("wagha.longfx") ?: "/tmp/longfx")

    @Test
    fun mergesALongFragmentedPair() {
        val v = File(dir, "v.mp4")
        val a = File(dir, "a.m4a")
        assumeTrue("no long fixtures at ${dir.path}", v.isFile && a.isFile)
        assertTrue("video fixture is fragmented", Mp4Remux.isFragmented(v))
        assertTrue("audio fixture is fragmented", Mp4Remux.isFragmented(a))

        val out = File(dir, "merged.mp4")
        out.delete()
        val r = Mp4Remux.merge(v, a, out)
        println("long merge: v=" + r.vSamples + " to " + (r.vEndUs / 1000) + "ms a=" + r.aSamples +
            " to " + (r.aEndUs / 1000) + "ms bytes=" + r.bytes)

        // Any length works: the decode of the output is what decides, not these numbers.
        assertTrue("video reaches the end, was " + r.vEndUs / 1000 + "ms", r.vEndUs >= 50_000_000L)
        assertTrue("audio reaches the end, was " + r.aEndUs / 1000 + "ms", r.aEndUs >= 50_000_000L)
        assertTrue("video samples were counted, was " + r.vSamples, r.vSamples > 1_000L)
        assertTrue("the output carries the media", r.bytes >= v.length() + a.length() - (v.length() + a.length()) / 100)
    }
}
