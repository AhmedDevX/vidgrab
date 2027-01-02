package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adding a song the queue already holds (his ask, 2 Jan 2027). He was playing a playlist on shuffle, found a song he
 * wanted to hear now, added it, and the app only said it was already there: it sat somewhere later in the shuffled
 * order and he had to hunt for it. The rule now is that such a song goes in again as a second copy right after the one
 * playing, so it plays next, and the first copy keeps its place. The queue is a plain list of URIs, so this is a plain
 * JVM test: nothing here proves what a phone does, only what the list becomes.
 */
class QueueEditTest {

    private val a = "content://media/external/audio/media/1"
    private val b = "content://media/external/audio/media/2"
    private val c = "content://media/external/audio/media/3"
    private val d = "content://media/external/audio/media/4"
    private val x = "content://media/external/audio/media/9"

    /** The case he reported: the queue is mixed, D is already in it, and he wants D now. */
    @Test
    fun aSongAlreadyInTheQueueIsAddedAgainRightAfterThePlayingOne() {
        val shuffled = listOf(c, a, d, b)   // the mixed order he is hearing
        val r = QueueEdit.add(shuffled, playing = 1, add = listOf(d))   // a is playing, he adds d
        assertEquals(listOf(c, a, d, d, b), r.queue)
        assertEquals(1, r.added)
        assertEquals(1, r.copies)
        // The first copy of d is still where the shuffle left it: the list keeps both, in their own places.
        assertEquals(2, r.queue.indexOf(d))
        assertEquals(3, r.queue.lastIndexOf(d))
    }

    /** A song the queue does not hold yet still lands right after the playing one, as it did before. */
    @Test
    fun aSongTheQueueDoesNotHoldGoesRightAfterThePlayingOne() {
        val r = QueueEdit.add(listOf(a, b, c), playing = 0, add = listOf(x))
        assertEquals(listOf(a, x, b, c), r.queue)
        assertEquals(1, r.added)
        assertEquals(0, r.copies)
    }

    /** Nothing playing means the end of the queue, which is what the app did before too. */
    @Test
    fun withNothingPlayingTheyGoToTheEnd() {
        val r = QueueEdit.add(listOf(a, b, c), playing = -1, add = listOf(x))
        assertEquals(listOf(a, b, c, x), r.queue)
        assertEquals(3, r.at)
        // An index left over from an older, longer queue is the same as nothing playing.
        assertEquals(listOf(a, b, c, x), QueueEdit.add(listOf(a, b, c), playing = 7, add = listOf(x)).queue)
    }

    /** The song that is playing can be added again too: it then plays a second time, right after itself. */
    @Test
    fun thePlayingSongItselfCanBeAddedAgain() {
        val r = QueueEdit.add(listOf(a, b, c), playing = 0, add = listOf(a))
        assertEquals(listOf(a, a, b, c), r.queue)
        assertEquals(1, r.copies)
    }

    /** Several songs keep the order they were picked in, and each copy sits with them. */
    @Test
    fun severalSongsKeepTheirOrderAndTheCopiesSitWithThem() {
        val r = QueueEdit.add(listOf(a, b, c, d), playing = 1, add = listOf(d, x, b))
        assertEquals(listOf(a, b, d, x, b, c, d), r.queue)
        assertEquals(3, r.added)
        assertEquals(2, r.copies)
    }

    /** One add names a song once: selecting it twice in one go must not put two copies in. */
    @Test
    fun theSameSongTwiceInOneAddGoesInOnce() {
        val r = QueueEdit.add(listOf(a, b), playing = 0, add = listOf(c, c))
        assertEquals(listOf(a, c, b), r.queue)
        assertEquals(1, r.added)
    }

    /** An add with nothing in it changes nothing. */
    @Test
    fun anEmptyAddChangesNothing() {
        val queue = listOf(a, b, c)
        val r = QueueEdit.add(queue, playing = 1, add = emptyList())
        assertEquals(queue, r.queue)
        assertEquals(0, r.added)
        assertEquals(0, r.copies)
    }

    /** Shuffle off puts the queue back in its list order, so the copy has to be in the natural order as well. */
    @Test
    fun theCopyIsAlsoSplicedIntoTheNaturalOrder() {
        val natural = listOf(a, b, c, d)
        val at = natural.indexOf(b) + 1
        assertEquals(listOf(a, b, d, c, d), QueueEdit.splice(natural, listOf(d), at))
        // The playing song is not in the natural list at all: the copy goes to the end of it.
        assertEquals(listOf(a, b, c, d, x), QueueEdit.splice(natural, listOf(x), natural.size))
    }

    /** Every list the app passes in comes back as a new one; nothing is mutated under a caller that still holds it. */
    @Test
    fun theQueueItWasGivenIsNotChanged() {
        val queue = listOf(a, b)
        val r = QueueEdit.add(queue, playing = 0, add = listOf(b))
        assertEquals(listOf(a, b), queue)
        assertTrue(r.queue !== queue)
    }
}
