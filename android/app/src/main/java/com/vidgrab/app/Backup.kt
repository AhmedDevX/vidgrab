package com.vidgrab.app

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream

/**
 * One-file backup of everything the app knows about the user: every preference file it keeps (playlists, favorites,
 * play counts, topics, per-file notes, the download settings, the dhikr reminder, the tasbih count, the widgets and
 * the ad-block exceptions) and an index of the files those lists point at.
 *
 * The index is what makes a restore useful: a phone hands the same file a new address after a reinstall, a folder
 * change or a re-index, and a playlist that still points at the old address shows the song as missing. The index
 * remembers each address with the file's name and size, so a restore can find the file again and rewrite the lists.
 *
 * Not included: the app lock PIN, the YouTube sign-in, the device identity, and the files themselves. A file moved
 * into the vault is not in here either: it lives only in the app's private storage.
 */
object Backup {
    /** A real backup of this app is a few hundred KB of JSON; anything past this is not one. */
    private const val MAX_BYTES = 8 * 1024 * 1024

    /** 1: the three original stores. 2: every store, plus the file index. Both are read. */
    private const val FORMAT = 2

    /** Every preference file the app keeps. A file left out here is something the user loses on a reinstall, which is
     *  what this list is for: the reminder, the tasbih count and the widgets were missing from it. */
    private val STORES = listOf(
        "vidgrab_settings", "vidgrab_plays", "vidgrab_organize",
        "dhikr_reminders", "wagha_tasbih", "wagha_prayer", "wagha_ayah", "wagha_widget_style", "vidgrab_adblock",
    )

    /** Never carried: the app lock, the pairing pins, and anything that looks like a credential. */
    private val SKIP = listOf("pin", "lock", "hash", "salt", "cookie", "token", "auth", "secret")

    /** Written by a restore and read by [repair]. The app's own working note, so it is never carried back out. */
    const val INDEX_KEY = "backup_file_index"

    /** The four shapes the app stores a file address in. */
    private const val KEY_FAVS = "fav_uris"
    private const val KEY_HIDDEN = "lib_hidden"
    private const val KEY_PLAYLISTS = "playlists_json"
    private const val KEY_ORDER = "my_order_"

    private const val SETTINGS = "vidgrab_settings"

    /** One stored file address, with what it took to find that file again: its name and its size. */
    class FileRef(val uri: String, val name: String, val size: Long)

    class Encoded(val json: String, val count: Int)
    class Decoded(val stores: Map<String, Map<String, Any?>>, val files: List<FileRef>,
                  val lyrics: Map<String, String> = emptyMap())

    private fun skip(key: String) = key == INDEX_KEY || SKIP.any { key.contains(it, ignoreCase = true) }

    // ---- the addresses

    /** Every file address the stores hold, in whatever shape they hold it. */
    fun collectUris(stores: Map<String, Map<String, Any?>>): List<String> {
        val seen = LinkedHashSet<String>()
        mapUris(stores) { u -> if (u.startsWith("content://")) seen.add(u); u }
        return seen.toList()
    }

    /** The same stores with every address put through [map]; anything [map] does not know is left alone. */
    fun rewriteUris(stores: Map<String, Map<String, Any?>>, map: Map<String, String>): Map<String, Map<String, Any?>> =
        if (map.isEmpty()) stores else mapUris(stores) { u -> map[u] ?: u }

    private fun mapUris(stores: Map<String, Map<String, Any?>>, f: (String) -> String): Map<String, Map<String, Any?>> {
        val out = LinkedHashMap<String, Map<String, Any?>>()
        for ((store, values) in stores) {
            val fixed = LinkedHashMap<String, Any?>()
            for ((k, v) in values) {
                fixed[k] = when {
                    k == KEY_FAVS || k == KEY_HIDDEN -> (v as? Set<*>)?.mapTo(LinkedHashSet()) { f(it.toString()) } ?: v
                    k == KEY_PLAYLISTS -> (v as? String)?.let { rewritePlaylists(it, f) } ?: v
                    k.startsWith(KEY_ORDER) -> (v as? String)?.let { raw ->
                        raw.split('\n').joinToString("\n") { if (it.isEmpty()) it else f(it) }
                    } ?: v
                    else -> v
                }
            }
            out[store] = fixed
        }
        return out
    }

    /** A playlist blob is [{"n": name, "i": [addresses], "a": {address: moment}}]: the list and the moments both
     *  carry addresses, so both have to move together or the order is lost. */
    private fun rewritePlaylists(raw: String, f: (String) -> String): String = try {
        val a = JSONArray(raw)
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val items = o.optJSONArray("i")
            if (items != null) {
                val fixed = JSONArray()
                for (j in 0 until items.length()) fixed.put(f(items.getString(j)))
                o.put("i", fixed)
            }
            val added = o.optJSONObject("a")
            if (added != null) {
                val fixed = JSONObject()
                for (key in added.keys()) fixed.put(f(key), added.optLong(key, 0L))
                o.put("a", fixed)
            }
        }
        a.toString()
    } catch (_: Exception) { raw }

    /** Which stored addresses have to be replaced, and with what. An address that still opens is kept; a dead one is
     *  matched to a file that is on the phone now by name and size. Pure, so the rule is testable without a device. */
    fun replacements(files: List<FileRef>, resolves: (String) -> Boolean, find: (String, Long) -> String?): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (f in files) {
            if (f.uri.isEmpty() || f.name.isEmpty()) continue
            if (resolves(f.uri)) continue
            val now = find(f.name, f.size) ?: continue
            if (now != f.uri) map[f.uri] = now
        }
        return map
    }

    // ---- the file

    fun encode(stores: Map<String, Map<String, Any?>>, files: List<FileRef>,
               lyrics: Map<String, String> = emptyMap()): Encoded {
        val root = JSONObject()
        root.put("app", "WAGHA"); root.put("format", FORMAT)
        var n = 0
        val all = JSONObject()
        for (name in STORES) {
            val o = JSONObject()
            for ((k, v) in stores[name] ?: emptyMap<String, Any?>()) {
                if (skip(k) || v == null) continue
                val e = when (v) {
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                    is String -> JSONObject().put("t", "s").put("v", v)
                    is Set<*> -> JSONObject().put("t", "x").put("v", JSONArray(v.map { it.toString() }))
                    else -> null
                } ?: continue
                o.put(k, e); n++
            }
            all.put(name, o)
        }
        root.put("stores", all)
        root.put("files", filesJson(files))
        // The saved words are files, not preferences, and they were the one thing a reinstall still took.
        if (lyrics.isNotEmpty()) {
            val l = JSONObject()
            for ((name, text) in lyrics) if (text.isNotBlank()) l.put(name, text)
            root.put("lyrics", l)
            n += l.length()
        }
        return Encoded(root.toString(), n)
    }

    /** Null when this is not a WAGHA backup. */
    fun decode(text: String): Decoded? {
        val root = try { JSONObject(text) } catch (_: Exception) { return null }
        if (root.optString("app") != "WAGHA") return null
        val all = root.optJSONObject("stores") ?: return null
        val stores = LinkedHashMap<String, Map<String, Any?>>()
        for (name in STORES) {
            val o = all.optJSONObject(name) ?: continue
            val m = LinkedHashMap<String, Any?>()
            for (k in o.keys()) {
                if (skip(k)) continue
                val e = o.optJSONObject(k) ?: continue
                when (e.optString("t")) {
                    "b" -> m[k] = e.optBoolean("v")
                    "i" -> m[k] = e.optInt("v")
                    "l" -> m[k] = e.optLong("v")
                    "f" -> m[k] = e.optDouble("v").toFloat()
                    "s" -> m[k] = e.optString("v")
                    "x" -> {
                        val a = e.optJSONArray("v") ?: continue
                        m[k] = (0 until a.length()).map { a.optString(it) }.toSet()
                    }
                }
            }
            stores[name] = m
        }
        val lyrics = LinkedHashMap<String, String>()
        root.optJSONObject("lyrics")?.let { l ->
            for (k in l.keys()) {
                val t = l.optString(k)
                if (t.isNotBlank()) lyrics[k] = t
            }
        }
        return Decoded(stores, filesFrom(root.optJSONArray("files")), lyrics)
    }

    private fun filesJson(files: List<FileRef>): JSONArray {
        val a = JSONArray()
        files.forEach { a.put(JSONObject().put("u", it.uri).put("n", it.name).put("s", it.size)) }
        return a
    }

    private fun filesFrom(a: JSONArray?): List<FileRef> {
        if (a == null) return emptyList()
        val out = ArrayList<FileRef>()
        for (i in 0 until a.length()) {
            val e = a.optJSONObject(i) ?: continue
            val u = e.optString("u")
            if (u.isEmpty()) continue
            out += FileRef(u, e.optString("n"), e.optLong("s", -1L))
        }
        return out
    }

    // ---- against the phone

    private fun storesOf(ctx: Context): Map<String, Map<String, Any?>> {
        val out = LinkedHashMap<String, Map<String, Any?>>()
        for (name in STORES) out[name] = HashMap(ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all)
        return out
    }

    /** The automatic copy lives in the same folder as the downloads, so an uninstall cannot take it. */
    const val AUTO_NAME = "wagha-backup.json"
    private const val AUTO_AT = "backup_auto_at"
    private const val AUTO_EVERY_MS = 24 * 60 * 60 * 1000L

    /** A fresh install: nothing of the user's own has been written yet, so a backup found on the phone is worth
     *  offering before anything overwrites it. */
    fun isFresh(ctx: Context): Boolean = try {
        val s = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        s.all.keys.none { it == KEY_FAVS || it == KEY_PLAYLISTS || it == KEY_HIDDEN || it.startsWith(KEY_ORDER) }
    } catch (_: Throwable) { false }

    /** True when the automatic backup is due: once a day, or on a fresh install where nothing has been written. */
    fun autoDue(lastAt: Long, now: Long): Boolean = lastAt <= 0L || now - lastAt > AUTO_EVERY_MS

    /** Writes the automatic backup into Download/WAGHA next to the downloads. Returns the item count, or -1. */
    fun autoWrite(ctx: Context): Int = try {
        val now = System.currentTimeMillis()
        val prefs = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        if (!autoDue(prefs.getLong(AUTO_AT, 0L), now)) -1 else {
            val buf = java.io.ByteArrayOutputStream()
            val n = write(ctx, buf)
            CrashLog.saveNamed(ctx, AUTO_NAME, buf.toString("UTF-8"))
            prefs.edit().putLong(AUTO_AT, now).apply()
            n
        }
    } catch (_: Throwable) { -1 }

    /** How many items the automatic backup holds, or -1 when there is none to read. */
    fun autoRead(ctx: Context): Int = try {
        val text = autoText(ctx)
        val d = if (text == null) null else decode(text)
        if (d == null) -1 else d.stores.values.sumOf { it.size }
    } catch (_: Throwable) { -1 }

    /** Restores from the automatic backup. Returns the item count, or -1. */
    fun autoRestore(ctx: Context): Int = try {
        val text = autoText(ctx)
        if (text == null) -1 else read(ctx, text.byteInputStream())
    } catch (_: Throwable) { -1 }

    private fun autoText(ctx: Context): String? = try {
        val dir = "Download/VidGrab"
        val cols = arrayOf(MediaStore.MediaColumns._ID)
        ctx.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cols,
            MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " + MediaStore.MediaColumns.DISPLAY_NAME + " = ?",
            arrayOf("$dir%", AUTO_NAME), null,
        )?.use { c ->
            if (!c.moveToFirst()) null else {
                val id = c.getLong(0)
                val uri = android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            }
        }
    } catch (_: Throwable) { null }

    fun write(ctx: Context, out: OutputStream): Int {
        val stores = storesOf(ctx)
        val encoded = encode(stores, refsFor(ctx, collectUris(stores)), Covers.allLyrics(ctx))
        out.write(encoded.json.toByteArray(Charsets.UTF_8))
        out.flush()
        return encoded.count
    }

    /** Returns how many entries were restored, or -1 when the file is not a WAGHA backup. */
    fun read(ctx: Context, input: InputStream): Int {
        // Bounded read: a wrong file picked by mistake used to be read whole into memory, which is an OOM on a
        // large one. Anything past the cap is not a WAGHA backup.
        val bytes = try {
            val buf = java.io.ByteArrayOutputStream()
            val b = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) return -1
                buf.write(b, 0, n)
            }
            buf.toByteArray()
        } catch (_: Exception) { return -1 }
        val decoded = decode(String(bytes, Charsets.UTF_8)) ?: return -1

        // Find the files again first: the lists are written back once, with the addresses this phone uses now.
        val map = replacements(decoded.files, { resolves(ctx, it) }, { n, s -> findByNameSize(ctx, n, s) })
        val fixed = rewriteUris(decoded.stores, map)

        var n = 0
        for (name in STORES) {
            val m = fixed[name] ?: continue
            if (m.isEmpty()) continue
            val ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            for ((k, v) in m) {
                when (v) {
                    is Boolean -> ed.putBoolean(k, v)
                    is Int -> ed.putInt(k, v)
                    is Long -> ed.putLong(k, v)
                    is Float -> ed.putFloat(k, v)
                    is String -> ed.putString(k, v)
                    is Set<*> -> ed.putStringSet(k, v.filterIsInstance<String>().toSet())
                    else -> continue
                }
                n++
            }
            ed.apply()
        }
        // The saved words come back with the songs they belong to.
        for ((name, text) in decoded.lyrics) {
            Covers.saveLyrics(ctx, name, text)
            n++
        }
        // Keep the index, so the addresses can be repaired again later: the files may only become visible when a
        // folder is picked, which is after this restore.
        try {
            ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit()
                .putString(INDEX_KEY, filesJson(decoded.files).toString()).apply()
        } catch (_: Exception) {}
        return n
    }

    /** Rewrites the lists' addresses again against what is on the phone now. Called after a restore and after the
     *  user picks a download folder, which is the moment files the app could not see become visible. Returns how many
     *  addresses moved. */
    fun repair(ctx: Context): Int {
        val stored = try {
            ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString(INDEX_KEY, null)
        } catch (_: Exception) { null } ?: return 0
        val files = try { filesFrom(JSONArray(stored)) } catch (_: Exception) { return 0 }
        if (files.isEmpty()) return 0
        val stores = storesOf(ctx)
        val map = replacements(files, { resolves(ctx, it) }, { n, s -> findByNameSize(ctx, n, s) })
        if (map.isEmpty()) return 0
        applyUris(ctx, rewriteUris(stores, map))
        return map.size
    }

    /** Writes back only the four address-carrying keys, so a repair can never touch a setting. */
    private fun applyUris(ctx: Context, stores: Map<String, Map<String, Any?>>) {
        for (name in STORES) {
            val m = stores[name] ?: continue
            val ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            var any = false
            for ((k, v) in m) {
                if (!(k == KEY_FAVS || k == KEY_HIDDEN || k == KEY_PLAYLISTS || k.startsWith(KEY_ORDER))) continue
                when (v) {
                    is String -> { ed.putString(k, v); any = true }
                    is Set<*> -> { ed.putStringSet(k, v.filterIsInstance<String>().toSet()); any = true }
                }
            }
            if (any) ed.apply()
        }
    }

    private fun refsFor(ctx: Context, uris: Collection<String>): List<FileRef> = uris.map { u ->
        var name = ""
        var size = -1L
        try {
            ctx.contentResolver.query(
                Uri.parse(u), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0) ?: ""
                    size = if (c.isNull(1)) -1L else c.getLong(1)
                }
            }
        } catch (_: Exception) {}
        FileRef(u, name, size)
    }

    /** True when this phone still answers for the address. */
    private fun resolves(ctx: Context, uri: String): Boolean {
        val u = try { Uri.parse(uri) } catch (_: Exception) { return false }
        try {
            ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { if (it.moveToFirst()) return true }
        } catch (_: Exception) {}
        // A provider that does not answer that column may still open the file.
        return try { ctx.contentResolver.openAssetFileDescriptor(u, "r")?.use { true } ?: false } catch (_: Exception) { false }
    }

    private fun findByNameSize(ctx: Context, name: String, size: Long): String? {
        val all = try { LibraryPage.query(ctx) } catch (_: Exception) { return null }
        return all.firstOrNull { it.name == name && (size <= 0 || it.size == size) }?.uri?.toString()
    }
}
