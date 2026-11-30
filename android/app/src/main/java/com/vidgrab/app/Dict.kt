package com.vidgrab.app

import android.content.Context

/** Offline word dictionary bundled with the app (assets/dict_ar2en.tsv and dict_en2ar.tsv):
 *  Arabic (MSA + Egyptian colloquial) to English and English to Arabic. Single words and short
 *  phrases only; it does not translate sentences. Data: Wiktionary extracts via Kaikki.org and
 *  WikDict, CC BY-SA (see assets/dict_notice.txt).
 *  Each line is: normalized key TAB display word TAB gloss TAB flag ("arz" = Egyptian). */
object Dict {
    class Line(val display: String, val gloss: String, val egyptian: Boolean)

    @Volatile private var arLines: List<String>? = null
    @Volatile private var enLines: List<String>? = null

    private val DIAC = Regex("[ـً-ْٰ]")

    /** Same normalization the files were built with: no diacritics/tatweel, unified alef/ya/ta marbuta. */
    fun normAr(s: String): String = DIAC.replace(s, "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ى', 'ي').replace('ؤ', 'و').replace('ئ', 'ي').replace('ة', 'ه')

    fun isArabic(s: String): Boolean = s.any { it in '؀'..'ۿ' }

    fun norm(s: String): String = if (isArabic(s)) normAr(s.trim()) else s.lowercase().trim()

    @Synchronized
    private fun load(ctx: Context, arabic: Boolean): List<String> {
        val cur = if (arabic) arLines else enLines
        if (cur != null) return cur
        val lines = try {
            ctx.assets.open(if (arabic) "dict_ar2en.tsv" else "dict_en2ar.tsv")
                .bufferedReader(Charsets.UTF_8).use { it.readLines() }
        } catch (_: Exception) { emptyList() }
        if (arabic) arLines = lines else enLines = lines
        return lines
    }

    /** Up to [max] entries whose key starts with [query] (normalized), best (shortest) keys first. */
    fun lookup(ctx: Context, query: String, max: Int = 24): List<Line> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val lines = load(ctx, isArabic(q))
        if (lines.isEmpty()) return emptyList()
        // Binary search for the first line whose key is >= q, then walk forward while it starts with q.
        var lo = 0; var hi = lines.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].substringBefore('\t') < q) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<Line>(max)
        var i = lo
        while (i < lines.size && out.size < max) {
            val ln = lines[i]
            val key = ln.substringBefore('\t')
            if (!key.startsWith(q)) break
            val p = ln.split('\t')
            if (p.size >= 3) out += Line(p[1], p[2], p.getOrNull(3) == "arz")
            i++
        }
        return out
    }
}
