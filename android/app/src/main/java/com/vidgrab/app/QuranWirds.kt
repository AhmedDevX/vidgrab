package com.vidgrab.app

import org.json.JSONArray
import org.json.JSONObject

/** The wirds (أوراد) saved in the Quran reader: a name he chose and the page it stands on.
 *
 *  He reads in wirds, so one remembered page is not what he asked for: he wants to stand on a page, save it under a
 *  name, keep several of them, and later pick which one to open. This holds that list. The page the reader was last
 *  on stays a separate preference and still decides where the reader opens when he picks no wird.
 *
 *  The list is one JSON array in a preference string, so a name can hold any character he types. Nothing here throws:
 *  a value that no longer parses reads as an empty list instead of breaking the Quran screen.
 */
object QuranWirds {
    class Wird(val name: String, val page: Int) {
        override fun toString() = "$page\t$name"
    }

    /** Preference key holding the whole list. */
    const val KEY = "quran_wirds"

    /** Pages in the Madinah mushaf the reader can open. */
    const val PAGES = 604

    /** A cap so a runaway list cannot fill the preferences; far more than he will ever save. */
    const val MAX = 100

    /** What he typed, made safe to keep: one line, trimmed, and short enough to show on a row. */
    fun cleanName(raw: String): String =
        raw.replace(Regex("[\\r\\n\\t]+"), " ").replace(Regex(" {2,}"), " ").trim().take(60)

    /** The saved list, in the order he saved them. */
    fun parse(raw: String?): List<Wird> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val a = JSONArray(raw)
            val out = ArrayList<Wird>()
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val name = cleanName(o.optString("n", ""))
                val page = o.optInt("p", 0)
                if (name.isEmpty() || page < 1 || page > PAGES) continue
                if (out.any { it.name == name }) continue
                out.add(Wird(name, page))
                if (out.size >= MAX) break
            }
            out
        } catch (_: Exception) { emptyList() }
    }

    fun encode(list: List<Wird>): String {
        val a = JSONArray()
        list.take(MAX).forEach { a.put(JSONObject().put("n", it.name).put("p", it.page)) }
        return a.toString()
    }

    /** Saves [page] under [rawName]. A name he already used moves to the new page instead of appearing twice, so
     *  saving the same wird again updates it. An empty name changes nothing. */
    fun put(list: List<Wird>, rawName: String, page: Int): List<Wird> {
        val name = cleanName(rawName)
        if (name.isEmpty()) return list
        val p = page.coerceIn(1, PAGES)
        val at = list.indexOfFirst { it.name == name }
        return if (at >= 0) list.toMutableList().also { it[at] = Wird(name, p) }
        else (list + Wird(name, p)).take(MAX)
    }

    /** Gives the wird at [index] a new name. Another wird's name is refused (the caller says so), and so is an
     *  empty one, so two rows can never read the same. */
    fun rename(list: List<Wird>, index: Int, rawName: String): List<Wird> {
        if (index !in list.indices) return list
        val name = cleanName(rawName)
        if (name.isEmpty()) return list
        if (list.withIndex().any { (i, w) -> i != index && w.name == name }) return list
        return list.toMutableList().also { it[index] = Wird(name, list[index].page) }
    }

    fun remove(list: List<Wird>, index: Int): List<Wird> =
        if (index in list.indices) list.filterIndexed { i, _ -> i != index } else list

    /** The wird saved on [page], or null: the save sheet then says the page is already saved under that name. */
    fun atPage(list: List<Wird>, page: Int): Wird? = list.firstOrNull { it.page == page }

    /** True when [rawName] is already another wird's name. */
    fun nameTaken(list: List<Wird>, rawName: String, exceptIndex: Int = -1): Boolean {
        val name = cleanName(rawName)
        return name.isNotEmpty() && list.withIndex().any { (i, w) -> i != exceptIndex && w.name == name }
    }
}
