package com.vidgrab.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Favorite files, kept by file address, so a rename or a move to a playlist never loses the star. */
object Favs {
    private const val KEY = "fav_uris"
    private fun p(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
    fun all(c: Context): Set<String> = p(c).getStringSet(KEY, emptySet()) ?: emptySet()
    fun has(c: Context, uri: Uri) = uri.toString() in all(c)
    /** Returns true when the file is now a favorite. */
    fun toggle(c: Context, uri: Uri): Boolean {
        val s = HashSet(all(c))
        val added = s.add(uri.toString())
        if (!added) s.remove(uri.toString())
        p(c).edit().putStringSet(KEY, s).apply()
        return added
    }
    /** Adds many files with one write. */
    fun addMany(c: Context, uris: List<Uri>) {
        val s = HashSet(all(c)); uris.forEach { s.add(it.toString()) }
        p(c).edit().putStringSet(KEY, s).apply()
    }
    fun move(c: Context, from: Uri, to: Uri) {
        val s = HashSet(all(c))
        if (s.remove(from.toString())) { s.add(to.toString()); p(c).edit().putStringSet(KEY, s).apply() }
    }
}

/** The user's own playlists of files from the Downloads page. Stored as JSON: [{"n": name, "i": [file addresses]}]. */
object Playlists {
    class Pl(val name: String, val items: List<String>)
    private const val KEY = "playlists_json"
    private fun p(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    fun load(c: Context): List<Pl> {
        val raw = p(c).getString(KEY, null) ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val items = o.optJSONArray("i")
                Pl(o.getString("n"), if (items == null) emptyList() else (0 until items.length()).map { items.getString(it) })
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun save(c: Context, list: List<Pl>) {
        val a = JSONArray()
        list.forEach { pl -> a.put(JSONObject().put("n", pl.name).put("i", JSONArray(pl.items))) }
        p(c).edit().putString(KEY, a.toString()).apply()
    }

    fun count(c: Context): Int {
        val raw = p(c).getString(KEY, null) ?: return 0
        return try { JSONArray(raw).length() } catch (_: Exception) { 0 }
    }

    fun create(c: Context, name: String): Boolean {
        val n = name.trim()
        val all = load(c)
        if (n.isEmpty() || all.any { it.name.equals(n, ignoreCase = true) }) return false
        save(c, all + Pl(n, emptyList()))
        return true
    }

    fun delete(c: Context, name: String) { save(c, load(c).filter { it.name != name }) }

    /** Adds the file; false when it is already in the playlist. */
    fun add(c: Context, name: String, uri: Uri): Boolean {
        val all = load(c)
        val pl = all.firstOrNull { it.name == name } ?: return false
        if (uri.toString() in pl.items) return false
        save(c, all.map { if (it.name == name) Pl(it.name, it.items + uri.toString()) else it })
        return true
    }

    /** Adds many files with one read and one write. Returns how many were new to the playlist. */
    fun addMany(c: Context, name: String, uris: List<Uri>): Int {
        val all = load(c)
        val pl = all.firstOrNull { it.name == name } ?: return 0
        val have = pl.items.toHashSet()
        val fresh = uris.map { it.toString() }.filter { have.add(it) }
        if (fresh.isEmpty()) return 0
        save(c, all.map { if (it.name == name) Pl(it.name, it.items + fresh) else it })
        return fresh.size
    }

    /** Replaces the song list of one playlist (used by Manage songs: reorder and remove). */
    fun setOrder(c: Context, name: String, items: List<String>) {
        save(c, load(c).map { if (it.name == name) Pl(it.name, items) else it })
    }

    fun remove(c: Context, name: String, uri: Uri) {
        save(c, load(c).map { if (it.name == name) Pl(it.name, it.items.filter { x -> x != uri.toString() }) else it })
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
