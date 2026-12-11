package com.vidgrab.app

import android.content.Context
import android.media.MediaMetadataRetriever
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A topic and the words that put a file in it. */
class TopicRule(val name: String, val keywords: List<String>)

/** Topic matching by keywords. Pure (no Android classes). It reads words, it does not understand the video:
 *  a title with none of the keywords gets no topic, and a keyword in an unrelated title can give a wrong one. */
object Topics {
    fun hits(text: String, keyword: String): Boolean {
        val t = text.lowercase()
        val k = keyword.trim().lowercase()
        if (k.isEmpty()) return false
        // Latin words must start a word ("recipe" matches "recipes" but "cook" does not match "scooter"); Arabic is matched as is.
        return if (k.all { it.code < 128 }) Regex("(?<![a-z0-9])" + Regex.escape(k)).containsMatchIn(t) else t.contains(k)
    }

    /** The topic with the most keyword hits (first one wins a tie), or null when nothing matches. */
    fun best(text: String, rules: List<TopicRule>): String? {
        var name: String? = null
        var top = 0
        for (r in rules) {
            val score = r.keywords.count { hits(text, it) }
            if (score > top) { top = score; name = r.name }
        }
        return name
    }

    /** Title as a plain phrase: no extension, underscores and dots as spaces. */
    fun titleText(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0 && fileName.length - dot <= 6) fileName.substring(0, dot) else fileName
        return base.replace('_', ' ').replace('.', ' ')
    }

    /** Short or vertical video: taller than wide and at most 3 minutes. */
    fun looksShort(width: Int, height: Int, durationMs: Long): Boolean = height > width && durationMs in 1..180_000L

    fun urlIsShort(url: String): Boolean {
        val u = url.lowercase()
        return "/shorts/" in u || "/reel/" in u || "/reels/" in u || "tiktok.com" in u
    }

    fun defaults(): List<TopicRule> = listOf(
        TopicRule("Gym & fitness", listOf("gym", "workout", "fitness", "bodybuilding", "muscle", "exercise", "\u062a\u0645\u0627\u0631\u064a\u0646", "\u062a\u0645\u0631\u064a\u0646", "\u062c\u064a\u0645", "\u0643\u0645\u0627\u0644 \u0627\u062c\u0633\u0627\u0645", "\u0644\u064a\u0627\u0642\u0629")),
        TopicRule("Cooking", listOf("recipe", "cooking", "kitchen", "baking", "chef", "\u0648\u0635\u0641\u0629", "\u0637\u0628\u062e", "\u0645\u0637\u0628\u062e", "\u062d\u0644\u0648\u064a\u0627\u062a")),
        TopicRule("Football", listOf("football", "soccer", "premier league", "champions league", "messi", "ronaldo", "\u0643\u0631\u0629 \u0627\u0644\u0642\u062f\u0645", "\u0627\u0644\u062f\u0648\u0631\u064a", "\u0627\u0644\u0627\u0647\u0644\u064a", "\u0627\u0644\u0632\u0645\u0627\u0644\u0643")),
        TopicRule("Gaming", listOf("gameplay", "gaming", "minecraft", "fortnite", "pubg", "walkthrough", "\u0627\u0644\u0639\u0627\u0628", "\u062c\u064a\u0645 \u0628\u0644\u0627\u064a")),
        TopicRule("Tech", listOf("iphone", "android", "unboxing", "programming", "coding", "python", "smartphone", "\u0628\u0631\u0645\u062c\u0629", "\u062a\u0642\u0646\u064a\u0629", "\u0645\u0648\u0628\u0627\u064a\u0644")),
        TopicRule("Music", listOf("official video", "music video", "lyrics", "remix", "\u0627\u063a\u0646\u064a\u0629", "\u0623\u063a\u0646\u064a\u0629", "\u0643\u0644\u064a\u0628")),
        TopicRule("Quran", listOf("quran", "surah", "tilawa", "\u0642\u0631\u0622\u0646", "\u0627\u0644\u0642\u0631\u0627\u0646", "\u0633\u0648\u0631\u0629", "\u062a\u0644\u0627\u0648\u0629")),
        TopicRule("Funny", listOf("funny", "comedy", "prank", "\u0645\u0636\u062d\u0643", "\u0643\u0648\u0645\u064a\u062f\u064a", "\u0645\u0642\u0644\u0628")),
        TopicRule("Travel", listOf("travel", "vlog", "journey", "\u0633\u0641\u0631", "\u0631\u062d\u0644\u0629")),
        TopicRule("Learning", listOf("tutorial", "course", "lesson", "explained", "\u0634\u0631\u062d", "\u062f\u0648\u0631\u0629", "\u062f\u0631\u0633")),
    )
}

/** Stored organization data: topic rules (editable in Settings), manual topics per file, and the tags/categories
 *  yt-dlp gave at download time. Kept by file name. */
object OrganizeStore {
    private fun p(c: Context) = c.getSharedPreferences("vidgrab_organize", Context.MODE_PRIVATE)

    /** The per-file key prefixes this store keeps: manual topic, short mark, tags/meta, source link, extractor. */
    private val PREFIXES = listOf("m:", "s:", "t:", "u:", "x:")

    /** Moves everything kept under one file name to its new name. It lives here, next to the keys it knows, so the
     *  storage shape stays private: a caller that wrote "m:" itself would keep working after a key change here, and
     *  silently stop matching. A value already stored under the new name belongs to another file and is kept. */
    fun rename(c: Context, from: String, to: String) {
        if (from.isBlank() || to.isBlank() || from == to) return
        val prefs = p(c)
        val all = prefs.all
        val e = prefs.edit()
        for ((key, value) in all) {
            val prefix = PREFIXES.firstOrNull { key.startsWith(it) } ?: continue
            if (key != prefix + from) continue
            val newKey = prefix + to
            if (!all.containsKey(newKey)) {
                when (value) {
                    is String -> e.putString(newKey, value)
                    is Boolean -> e.putBoolean(newKey, value)
                    is Int -> e.putInt(newKey, value)
                    is Long -> e.putLong(newKey, value)
                    is Set<*> -> e.putStringSet(newKey, value.filterIsInstance<String>().toSet())
                }
            }
            e.remove(key)
        }
        e.apply()
    }

    fun rules(c: Context): List<TopicRule> {
        val raw = p(c).getString("rules", null) ?: return Topics.defaults()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val k = o.optJSONArray("k")
                TopicRule(o.getString("n"), if (k == null) emptyList() else (0 until k.length()).map { k.getString(it) })
            }
        } catch (_: Exception) { Topics.defaults() }
    }

    fun saveRules(c: Context, list: List<TopicRule>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("n", it.name).put("k", JSONArray(it.keywords))) }
        p(c).edit().putString("rules", a.toString()).apply()
    }

    fun resetRules(c: Context) { p(c).edit().remove("rules").apply() }

    fun manualTopic(c: Context, name: String): String? = p(c).getString("m:$name", null)
    fun setManualTopic(c: Context, name: String, topic: String?) {
        p(c).edit().apply { if (topic.isNullOrBlank()) remove("m:$name") else putString("m:$name", topic.trim()) }.apply()
    }

    fun markShort(c: Context, name: String) { p(c).edit().putBoolean("s:$name", true).apply() }
    fun isMarkedShort(c: Context, name: String) = p(c).getBoolean("s:$name", false)
    fun metaText(c: Context, name: String): String = p(c).getString("t:$name", "") ?: ""

    /** The page link a download came from, remembered so captions can be fetched on demand later. */
    fun sourceUrl(c: Context, name: String): String? = p(c).getString("u:$name", null)

    /** Same video, whatever the link shape (watch?v=, youtu.be, music.youtube.com). */
    fun linkKey(url: String): String {
        val m = Regex("(?:[?&]v=|youtu\\.be/|/shorts/)([A-Za-z0-9_-]{11})").find(url)
        return if (m != null) "yt:" + m.groupValues[1] else url.trim().substringBefore('#')
    }

    /** Saved file names that came from this link (the app's own memory; the caller checks the files still exist). */
    fun namesForLink(c: Context, url: String): List<String> {
        val k = linkKey(url)
        return p(c).all.entries.filter { it.key.startsWith("u:") && (it.value as? String)?.let { v -> linkKey(v) == k } == true }
            .map { it.key.removePrefix("u:") }
    }

    /** yt-dlp's extractor id (site key) for a download, remembered with the link. */
    fun sourceExtractor(c: Context, name: String): String? = p(c).getString("x:$name", null)

    /** The title the site gave, before the saved name was cut down to a couple of words. Kept so nothing is lost. */
    fun originalName(c: Context, name: String): String? = p(c).getString("o:$name", null)

    /** Called when a download is saved: remembers the link kind (Shorts), the source link and extractor,
     *  and yt-dlp's categories and tags, when it gave any. [originalName] is the title as the site wrote it, kept
     *  when the saved name is a shortened form of it. */
    fun remember(c: Context, savedName: String, url: String, info: File?, originalName: String? = null) {
        val e = p(c).edit()
        if (Topics.urlIsShort(url)) e.putBoolean("s:$savedName", true)
        if (url.isNotBlank()) e.putString("u:$savedName", url)
        if (!originalName.isNullOrBlank() && originalName != savedName.substringBeforeLast('.')) e.putString("o:$savedName", originalName)
        try {
            if (info != null) {
                val j = JSONObject(info.readText())
                val ex = j.optString("extractor_key", "").ifBlank { j.optString("extractor", "") }
                if (ex.isNotBlank()) e.putString("x:$savedName", ex)
                val parts = mutableListOf<String>()
                for (key in listOf("categories", "tags")) {
                    val a = j.optJSONArray(key) ?: continue
                    for (i in 0 until a.length()) parts += a.optString(i)
                }
                if (parts.isNotEmpty()) e.putString("t:$savedName", parts.joinToString(" ").take(400))
            }
        } catch (_: Exception) {}
        e.apply()
    }

    /** The topic of a file: the one the user set, else the best keyword match on the title and the saved tags. */
    fun topicOf(c: Context, item: LibItem, rules: List<TopicRule>): String? {
        manualTopic(c, item.name)?.let { return it }
        return Topics.best(Topics.titleText(item.name) + " " + metaText(c, item.name), rules)
    }
}

/** Shorts detection for the Shorts filter of the Downloads page. */
object VideoMeta {
    private val cache = HashMap<String, Boolean>()
    private fun key(item: LibItem) = item.uri.toString() + "|" + item.size

    @Synchronized fun cached(item: LibItem) = cache.containsKey(key(item))
    @Synchronized fun peek(c: Context, item: LibItem): Boolean =
        cache[key(item)] ?: OrganizeStore.isMarkedShort(c, item.name)

    /** Reads size and length from the file (slow: call off the main thread) and remembers the answer. Never throws. */
    fun get(c: Context, item: LibItem): Boolean {
        synchronized(this) { cache[key(item)]?.let { return it } }
        var short = OrganizeStore.isMarkedShort(c, item.name)
        if (!short) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(c, item.uri)
                var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                short = Topics.looksShort(w, h, dur)
            } catch (_: Exception) {
            } finally { try { r.release() } catch (_: Exception) {} }
        }
        synchronized(this) { cache[key(item)] = short }
        return short
    }
}
