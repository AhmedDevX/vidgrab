package com.vidgrab.app

/**
 * Putting songs into the queue, as plain lists: nothing Android in here, so the rule is checked by a plain JVM test.
 *
 * The rule (his ask, 2 Jan 2027): the songs go right after the one playing now. A song the queue already holds is
 * added again as a second copy, so it plays next instead of staying wherever the shuffle put it, and the first copy
 * keeps its place. Before this such a song was dropped and the app only said it was already there, which left him
 * hunting for it in the shuffled order.
 */
object QueueEdit {

    /**
     * What an add did: the queue after it, the songs it put in (in order), where they went, and how many of them the
     * queue already held (each of those is a second copy).
     */
    class Added(val queue: List<String>, val songs: List<String>, val at: Int, val copies: Int) {
        val added: Int get() = songs.size
    }

    /** [queue] with [add] put in right after [playing] (the end when nothing is playing). */
    fun add(queue: List<String>, playing: Int, add: List<String>): Added {
        val songs = ArrayList<String>(add.size)
        // A song named twice in one add goes in once; the queue already holding it is no reason to skip it.
        for (s in add) if (s !in songs) songs.add(s)
        if (songs.isEmpty()) return Added(queue, emptyList(), 0, 0)
        val have = queue.toHashSet()
        val copies = songs.count { it in have }
        val at = if (playing in queue.indices) playing + 1 else queue.size
        return Added(splice(queue, songs, at), songs, at, copies)
    }

    /** [queue] with [songs] spliced in at [at]. */
    fun splice(queue: List<String>, songs: List<String>, at: Int): List<String> {
        if (songs.isEmpty()) return queue
        val cut = at.coerceIn(0, queue.size)
        val out = ArrayList<String>(queue.size + songs.size)
        out.addAll(queue.subList(0, cut)); out.addAll(songs); out.addAll(queue.subList(cut, queue.size))
        return out
    }
}
