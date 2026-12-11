package com.vidgrab.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Favorite files, kept by file address, so a rename or a move to a playlist never loses the star.
 *  Every read-modify-write runs under one lock and commits synchronously: a download thread and
 *  the UI toggling a star at the same moment must not lose each other's update, and a process
 *  kill right after must not roll it back. */
object Favs {
    private const val KEY = "fav_uris"
    private val lock = Any()
    private fun p(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
    fun all(c: Context): Set<String> = synchronized(lock) { p(c).getStringSet(KEY, emptySet())?.toSet() ?: emptySet() }
    fun has(c: Context, uri: Uri) = uri.toString() in all(c)
    /** Returns true when the file is now a favorite. */
    fun toggle(c: Context, uri: Uri): Boolean = synchronized(lock) {
        val s = HashSet(all(c))
        val added = s.add(uri.toString())
        if (!added) s.remove(uri.toString())
        p(c).edit().putStringSet(KEY, s).commit()
        added
    }
    /** Adds many files with one write. */
    fun addMany(c: Context, uris: List<Uri>) {
        synchronized(lock) {
            val s = HashSet(all(c)); uris.forEach { s.add(it.toString()) }
            p(c).edit().putStringSet(KEY, s).commit()
        }
    }
    fun move(c: Context, from: Uri, to: Uri) {
        synchronized(lock) {
            val s = HashSet(all(c))
            if (s.remove(from.toString())) { s.add(to.toString()); p(c).edit().putStringSet(KEY, s).commit() }
        }
    }
}

/** The user's own playlists of files from the Downloads page. Stored as JSON: [{"n": name, "i": [file addresses]}].
 *  Same locking/commit rule as [Favs]. Bulk adds go through [addMany] (one read, one write);
 *  callers adding a whole package song-by-song should collect the addresses and call it once. */
object Playlists {
    /** [added] holds, per file address, the moment it was put in this playlist (epoch milliseconds). A playlist saved by an
     *  older build has none: those keep their stored position as the order, so nothing reshuffles on first open. */
    class Pl(val name: String, val items: List<String>, val added: Map<String, Long> = emptyMap())
    private const val KEY = "playlists_json"
    /** Where an unparseable playlists value is preserved before anything may overwrite it. */
    private const val BACKUP_KEY = "playlists_json_unreadable_backup"
    private val lock = Any()
    private fun p(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    /** Keeps a copy of a playlists value that no longer parses, so a later save cannot
     *  silently erase the only copy of the user's playlists. Caller holds [lock]. */
    private fun stashUnreadable(c: Context, raw: String) {
        try {
            val prefs = p(c)
            if (prefs.getString(BACKUP_KEY, null) != raw) {
                prefs.edit().putString(BACKUP_KEY, raw).commit()
            }
        } catch (_: Exception) {}
    }

    fun load(c: Context): List<Pl> = synchronized(lock) {
        val raw = p(c).getString(KEY, null) ?: return@synchronized emptyList()
        try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val items = o.optJSONArray("i")
                val addedObj = o.optJSONObject("a")
                val added = HashMap<String, Long>()
                if (addedObj != null) for (k in addedObj.keys()) added[k] = addedObj.optLong(k, 0L)
                Pl(o.getString("n"), if (items == null) emptyList() else (0 until items.length()).map { items.getString(it) }, added)
            }
        } catch (_: Exception) {
            stashUnreadable(c, raw)
            emptyList()
        }
    }

    private fun save(c: Context, list: List<Pl>) {
        synchronized(lock) {
            // If what is stored now cannot be read back, preserve it before replacing it.
            p(c).getString(KEY, null)?.let { raw ->
                try { JSONArray(raw) } catch (_: Exception) { stashUnreadable(c, raw) }
            }
            val a = JSONArray()
            list.forEach { pl ->
                val added = JSONObject()
                pl.added.forEach { (k, v) -> if (k in pl.items) added.put(k, v) }
                a.put(JSONObject().put("n", pl.name).put("i", JSONArray(pl.items)).put("a", added))
            }
            p(c).edit().putString(KEY, a.toString()).commit()
        }
    }

    fun count(c: Context): Int = synchronized(lock) {
        val raw = p(c).getString(KEY, null) ?: return@synchronized 0
        try { JSONArray(raw).length() } catch (_: Exception) { stashUnreadable(c, raw); 0 }
    }

    fun create(c: Context, name: String): Boolean = synchronized(lock) {
        val n = name.trim()
        val all = load(c)
        if (n.isEmpty() || all.any { it.name.equals(n, ignoreCase = true) }) return@synchronized false
        save(c, all + Pl(n, emptyList()))
        true
    }

    fun delete(c: Context, name: String) { synchronized(lock) { save(c, load(c).filter { it.name != name }) } }

    /** Adds the file; false when it is already in the playlist. */
    fun add(c: Context, name: String, uri: Uri): Boolean = synchronized(lock) {
        val all = load(c)
        val pl = all.firstOrNull { it.name == name } ?: return@synchronized false
        if (uri.toString() in pl.items) return@synchronized false
        // Never tie: a song added in the same millisecond as the one before it still has to sort above it.
        val stamp = maxOf(System.currentTimeMillis(), (pl.added.values.maxOrNull() ?: 0L) + 1)
        // The newest song goes first in the stored order too, so every view of the playlist (the list, its cover, Manage
        // songs) has it on top, not just the view that happens to sort by the date it was added.
        save(c, all.map { if (it.name == name) Pl(it.name, listOf(uri.toString()) + it.items, it.added + (uri.toString() to stamp)) else it })
        true
    }

    /** Adds many files with one read and one write. Returns how many were new to the playlist. */
    fun addMany(c: Context, name: String, uris: List<Uri>): Int = synchronized(lock) {
        val all = load(c)
        val pl = all.firstOrNull { it.name == name } ?: return@synchronized 0
        val have = pl.items.toHashSet()
        val fresh = uris.map { it.toString() }.filter { have.add(it) }
        if (fresh.isEmpty()) return@synchronized 0
        // One stamp per song, climbing in the order they were added, so an import of a whole album keeps its order
        // and its last song is the newest. A shared value would tie and leave the first song on top.
        val base = maxOf(System.currentTimeMillis(), (pl.added.values.maxOrNull() ?: 0L) + 1)
        val stamps = fresh.mapIndexed { i, u -> u to (base + i) }.toMap()
        // Reversed, so the last song picked (the newest, and the one with the highest stamp) ends up at the very top.
        save(c, all.map { if (it.name == name) Pl(it.name, fresh.reversed() + it.items, it.added + stamps) else it })
        fresh.size
    }

    /** Replaces the song list of one playlist (used by Manage songs: reorder and remove). */
    fun setOrder(c: Context, name: String, items: List<String>) {
        synchronized(lock) { save(c, load(c).map { if (it.name == name) Pl(it.name, items, it.added.filterKeys { k -> k in items }) else it }) }
    }

    fun remove(c: Context, name: String, uri: Uri) {
        synchronized(lock) { save(c, load(c).map { if (it.name == name) Pl(it.name, it.items.filter { x -> x != uri.toString() }, it.added - uri.toString()) else it }) }
    }

    fun contains(c: Context, name: String, uri: Uri) = load(c).firstOrNull { it.name == name }?.items?.contains(uri.toString()) == true
}

/** Artist and album of an audio file, for the "Artist" and "Album" views of the Downloads page.
 *  Order of trust: the tags inside the file (yt-dlp writes them when the site gives them), then the file name "Artist - Title". */
object AudioMeta {
    class Tags(val artist: String?, val album: String?)

    private val cache = HashMap<String, Tags>()

    /** "Artist - Title.mp3" gives "Artist". Null when the name has no such pattern. Pure, no Android classes. */
    fun artistFromName(fileName: String): String? {
        val dot = fileName.lastIndexOf('.')
        val base = (if (dot > 0 && fileName.length - dot <= 6) fileName.substring(0, dot) else fileName).trim()
        for (sep in listOf(" - ", " \u2013 ", " \u2014 ")) {
            val i = base.indexOf(sep)
            if (i in 2..60 && base.length - i - sep.length >= 1) return cleanArtist(base.substring(0, i))
        }
        return null
    }

    /** Removes the " - Topic" tail YouTube adds to auto-generated artist channels. Null when nothing is left. */
    fun cleanArtist(s: String?): String? {
        var t = (s ?: "").trim()
        if (t.endsWith(" - Topic", ignoreCase = true)) t = t.dropLast(8).trim()
        return t.ifEmpty { null }
    }

    private fun key(item: LibItem) = item.uri.toString() + "|" + item.size

    @Synchronized fun cached(item: LibItem) = cache.containsKey(key(item))

    /** What is known without reading the file: the cached tags, else the file name. */
    @Synchronized fun peek(item: LibItem): Tags = cache[key(item)] ?: Tags(artistFromName(item.name), null)

    /** Reads the tags (slow: call off the main thread) and remembers them. Never throws. */
    fun get(ctx: Context, item: LibItem): Tags {
        synchronized(this) { cache[key(item)]?.let { return it } }
        var artist: String? = null
        var album: String? = null
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, item.uri)
            artist = cleanArtist(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))
            album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.ifEmpty { null }
        } catch (_: Exception) {
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
        val t = Tags(artist ?: artistFromName(item.name), album)
        synchronized(this) { cache[key(item)] = t }
        return t
    }
}
