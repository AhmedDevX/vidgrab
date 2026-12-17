package com.vidgrab.app

import android.content.Context

/** The note a download earned, kept with the file so it is still there when the row is drawn later: the sound was
 *  missing, the picture came out smaller than the quality that was picked, or the subtitles could not be added.
 *
 *  Stored in the app's own settings as "name\u0000note" pairs, capped, and only for files the app itself saved. The
 *  row shows it inline right after the size, which is where the note belongs: the size is what it qualifies.
 */
object FileNotes {
    private const val KEY = "file_notes"
    private const val MAX = 300
    private const val SEP = "\u0000"

    private fun prefs(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    fun put(c: Context, name: String, note: String) {
        val n = note.trim()
        if (name.isBlank() || n.isEmpty()) return
        val all = prefs(c).getStringSet(KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        all.removeAll { it.substringBefore(SEP) == name }
        all.add(name + SEP + n)
        val trimmed = if (all.size > MAX) all.toList().takeLast(MAX).toSet() else all
        prefs(c).edit().putStringSet(KEY, HashSet(trimmed)).apply()
    }

    fun get(c: Context, name: String): String {
        val all = prefs(c).getStringSet(KEY, emptySet()) ?: return ""
        return all.firstOrNull { it.substringBefore(SEP) == name }?.substringAfter(SEP).orEmpty()
    }

    /** Drops notes whose file is gone, so the store cannot grow stale. */
    fun prune(c: Context, alive: Set<String>) {
        val all = prefs(c).getStringSet(KEY, emptySet())?.toMutableSet() ?: return
        if (all.removeAll { it.substringBefore(SEP) !in alive }) prefs(c).edit().putStringSet(KEY, HashSet(all)).apply()
    }
}
