package com.vidgrab.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream

/** One-file backup of the app's lists and settings (playlists, favorites, play counts, topics, preferences).
 *  Not included: the app lock PIN, sign-in cookies and the downloaded files themselves. */
object Backup {
    /** A real backup of this app is a few hundred KB of JSON; anything past this is not one. */
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val STORES = listOf("vidgrab_settings", "vidgrab_plays", "vidgrab_organize")
    private val SKIP = listOf("pin", "lock", "hash", "salt", "cookie", "token", "auth", "secret")

    private fun skip(key: String) = SKIP.any { key.contains(it, ignoreCase = true) }

    fun write(ctx: Context, out: OutputStream): Int {
        val root = JSONObject()
        root.put("app", "Sama Grab"); root.put("format", 1)
        var n = 0
        val stores = JSONObject()
        for (name in STORES) {
            val o = JSONObject()
            for ((k, v) in ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                if (skip(k) || v == null) continue
                val e = JSONObject()
                when (v) {
                    is Boolean -> { e.put("t", "b"); e.put("v", v) }
                    is Int -> { e.put("t", "i"); e.put("v", v) }
                    is Long -> { e.put("t", "l"); e.put("v", v) }
                    is Float -> { e.put("t", "f"); e.put("v", v.toDouble()) }
                    is String -> { e.put("t", "s"); e.put("v", v) }
                    is Set<*> -> { e.put("t", "x"); e.put("v", JSONArray(v.map { it.toString() })) }
                    else -> continue
                }
                o.put(k, e); n++
            }
            stores.put(name, o)
        }
        root.put("stores", stores)
        out.write(root.toString().toByteArray(Charsets.UTF_8))
        out.flush()
        return n
    }

    /** Returns how many entries were restored, or -1 when the file is not a Sama Grab backup. */
    fun read(ctx: Context, input: InputStream): Int {
        // Bounded read: a wrong file picked by mistake used to be read whole into memory, which is an OOM on a
        // large one. Anything past the cap is not a Sama Grab backup.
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
        val root = try { JSONObject(String(bytes, Charsets.UTF_8)) } catch (_: Exception) { return -1 }
        if (root.optString("app") != "Sama Grab") return -1
        val stores = root.optJSONObject("stores") ?: return -1
        var n = 0
        for (name in STORES) {
            val o = stores.optJSONObject(name) ?: continue
            val ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            for (k in o.keys()) {
                if (skip(k)) continue
                val e = o.optJSONObject(k) ?: continue
                when (e.optString("t")) {
                    "b" -> ed.putBoolean(k, e.optBoolean("v"))
                    "i" -> ed.putInt(k, e.optInt("v"))
                    "l" -> ed.putLong(k, e.optLong("v"))
                    "f" -> ed.putFloat(k, e.optDouble("v").toFloat())
                    "s" -> ed.putString(k, e.optString("v"))
                    "x" -> { val a = e.optJSONArray("v") ?: continue; ed.putStringSet(k, (0 until a.length()).map { a.optString(it) }.toSet()) }
                    else -> continue
                }
                n++
            }
            ed.apply()
        }
        return n
    }
}
