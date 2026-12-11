package com.vidgrab.app

/** Pure helper (no Android classes). Android file names are limited to 255 BYTES, not characters, and Arabic letters
 *  take 2 bytes, emojis 4. This keeps a name well inside the limit, keeps the extension, and never cuts a character in half. */
object FileNames {
    const val MAX_BYTES = 120

    /** A free name in [dir] for [stem] plus [ext]: the stem itself, else "stem (2)", "stem (3)" and so on. The name is
     *  taken by CREATING the file, which is atomic, so two downloads that finish at the same instant cannot both take
     *  it; the caller then renames the real file over the placeholder. Null when 99 candidates are all taken. */
    fun reserve(dir: java.io.File, stem: String, ext: String): java.io.File? {
        // The plain name first, then "(2)", "(3)" and on: the first suffix a second copy gets is (2), not (1).
        val first = java.io.File(dir, stem + ext)
        try {
            if (first.createNewFile()) return first
        } catch (_: Throwable) {
            return null
        }
        var n = 2
        while (n < 100) {
            val f = java.io.File(dir, "$stem ($n)$ext")
            try {
                if (f.createNewFile()) return f
            } catch (_: Throwable) {
                return null
            }
            n++
        }
        return null
    }

    fun limit(name: String, maxBytes: Int = MAX_BYTES): String {
        if (name.toByteArray(Charsets.UTF_8).size <= maxBytes) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0 && name.length - dot <= 12) name.substring(dot) else ""
        val stem = name.substring(0, name.length - ext.length)
        val budget = (maxBytes - ext.toByteArray(Charsets.UTF_8).size).coerceAtLeast(8)
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < stem.length) {
            val cp = stem.codePointAt(i)
            val piece = String(Character.toChars(cp))
            val n = piece.toByteArray(Charsets.UTF_8).size
            if (used + n > budget) break
            sb.append(piece); used += n
            i += Character.charCount(cp)
        }
        val clean = sb.toString().trimEnd(' ', '.', '_', '-')
        return (if (clean.isEmpty()) "download" else clean) + ext
    }

    private val CTA = listOf(
        "don't forget to subscribe", "dont forget to subscribe", "like and subscribe", "like & subscribe",
        "subscribe to my channel", "subscribe for more", "subscribe now", "subscribe", "follow me", "link in bio", "link in description",
        "watch till the end", "watch until the end", "watch full video",
        "\u0644\u0627 \u062a\u0646\u0633\u0649 \u0627\u0644\u0627\u0634\u062a\u0631\u0627\u0643", "\u0644\u0627 \u062a\u0646\u0633\u0648\u0627 \u0627\u0644\u0627\u0634\u062a\u0631\u0627\u0643",
        "\u0627\u0634\u062a\u0631\u0643 \u0641\u064a \u0627\u0644\u0642\u0646\u0627\u0629", "\u0627\u0634\u062a\u0631\u0643\u0648\u0627 \u0641\u064a \u0627\u0644\u0642\u0646\u0627\u0629",
        "\u0627\u0634\u062a\u0631\u0643", "\u0627\u0634\u062a\u0631\u0643\u0648\u0627")

    /** Words a title carries that say nothing about the file: the site it came from, and the site's own word for what
     *  kind of thing it is. Matched whole and case-insensitively, so "facebook" goes but "facebooking" stays. */
    private val NOISE = listOf(
        "facebook", "fb", "youtube", "youtu", "tiktok", "instagram", "insta", "twitter", "whatsapp", "telegram",
        "snapchat", "reddit", "pinterest", "dailymotion", "vimeo", "soundcloud", "spotify", "linkedin", "tumblr",
        "\u0641\u064a\u0633\u0628\u0648\u0643", "\u064a\u0648\u062a\u064a\u0648\u0628", "\u062a\u064a\u0643 \u062a\u0648\u0643",
        "\u0627\u0646\u0633\u062a\u0642\u0631\u0627\u0645", "\u0627\u0646\u0633\u062a\u062c\u0631\u0627\u0645", "\u062a\u0644\u064a\u062c\u0631\u0627\u0645",
        "\u062a\u0644\u064a\u062c\u0631\u064a\u0645", "\u0648\u0627\u062a\u0633\u0627\u0628", "\u062a\u0648\u064a\u062a\u0631",
        "video", "videos", "reel", "reels", "shorts", "watch", "clip", "official", "hd", "4k", "8k", "mp4",
        // A count and its unit are removed together by COUNTED below, not as separate words: a real title can
        // contain "views" ("Views from the top") and must not lose it.
        "com", "net", "org", "www", "http", "https",
        "\u0641\u064a\u062f\u064a\u0648", "\u0645\u0642\u0637\u0639", "\u0645\u0634\u0627\u0647\u062f\u0629")

    /** A number with the unit that follows it, removed as one thing: "76K views", "840 reactions", "1,234,567 \u0645\u0634\u0627\u0647\u062f\u0629".
     *  The unit alone is not touched, because a real title can contain the word. */
    private fun stripCounts(text: String): String = text.replace(Regex(
        "[\\d.,]+\\s*[KMB]?\\s*(views?|reactions?|likes?|comments?|shares?|followers?|subscribers?" +
            "|\u0645\u0634\u0627\u0647\u062f\u0629|\u0645\u0634\u0627\u0647\u062f\u0627\u062a|\u0645\u062a\u0641\u0627\u0639\u0644|\u062a\u0641\u0627\u0639\u0644|\u062a\u0639\u0644\u064a\u0642|\u062a\u0639\u0644\u064a\u0642\u0627\u062a|\u0645\u0634\u0627\u0631\u0643\u0629)\\b",
        RegexOption.IGNORE_CASE), " ")

    /** A word that is not the subject of the video at all: a view count, a duration, a bare number, a separator.
     *  A site writes its title as "76K views \u00b7", and picking that as the name tells the user nothing. */
    private fun isMeta(word: String): Boolean {
        val w = word.trim().trim('.', ',', '\u00b7', '|', '-', '\u2013', '\u2014', ':', '\u060c')
        if (w.isEmpty()) return true
        if (Regex("^[\\d.,]+$").matches(w)) return true                                  // 76, 1,234,567
        if (Regex("^[\\d.,]+\\s*[KMB]$", RegexOption.IGNORE_CASE).matches(w)) return true    // 76K, 1.2M
        if (Regex("^[\\d.,]+\\s*[KMB]?\\s*(views?|view|\u0645\u0634\u0627\u0647\u062f\u0629|\u0645\u0634\u0627\u0647\u062f\u0627\u062a)$",
                RegexOption.IGNORE_CASE).matches(w)) return true                            // 76K views, 1.2M views
        if (Regex("^[\\d.,]+\\s*(\u0623\u0644\u0641|\u0627\u0644\u0641|\u0645\u0644\u064a\u0648\u0646)?\\s*(\u0645\u0634\u0627\u0647\u062f\u0629|\u0645\u0634\u0627\u0647\u062f\u0627\u062a)$").matches(w)) return true
        if (Regex("^\\d{1,2}(:\\d{2}){1,2}$").matches(w)) return true                        // 00:35, 1:17:58
        return false
    }

    /** Joining words that carry no meaning on their own. They are skipped when the few words are picked, so a title
     *  gives "\u062a\u0645\u0627\u0631\u064a\u0646 \u0639\u0636\u0644\u0627\u062a" rather than ending on a preposition. */
    private val FILLER = setOf(
        "\u0641\u064a", "\u0639\u0644\u0649", "\u0645\u0646", "\u0627\u0644\u0649", "\u0625\u0644\u0649", "\u0645\u0639", "\u0639\u0646",
        "\u0648", "\u0627\u0648", "\u0623\u0648",
        "the", "a", "an", "of", "to", "in", "on", "at", "for", "and", "or", "by", "with",
        "how", "why", "what", "when", "where", "who", "is", "are", "it", "its", "this", "that", "you", "your", "my")

    private fun isEmojiLike(cp: Int): Boolean =
        cp in 0x1F000..0x1FFFF || cp in 0x2600..0x27BF || cp in 0xFE00..0xFE0F || cp == 0x200D || cp == 0x20E3 ||
            cp in 0x2B00..0x2BFF || cp in 0x2300..0x23FF || cp in 0xE0000..0xE007F

    /** A short, readable name from a long video title (no extension): drops #hashtags, emojis and
     *  "subscribe" style call-to-action text, then cuts to about [max] characters on a word boundary.
     *  Falls back to the original when nothing readable is left. */
    fun smart(stem: String, max: Int = 50): String {
        var t = stem
        t = t.replace(Regex("[#\uFF03][\\p{L}\\p{N}_]+"), " ")
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            val cp = t.codePointAt(i)
            if (!isEmojiLike(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        t = sb.toString()
        for (c in CTA) t = t.replace(Regex("(?<!\\p{L})" + Regex.escape(c) + "(?!\\p{L})", RegexOption.IGNORE_CASE), " ")
        t = t.replace(Regex("[\\s_]+"), " ")
        t = t.replace(Regex("(\\s*[|/\\-\u2013\u2014:,;!]\\s*){2,}"), " - ")
        t = t.trim(' ', '-', '|', '/', ':', ',', ';', '!', '.', '\u2013', '\u2014')
        if (t.length > max) {
            val cut = t.substring(0, max)
            val sp = cut.lastIndexOf(' ')
            t = (if (sp >= 20) cut.substring(0, sp) else cut).trimEnd(' ', '-', '|', '/', ':', ',', ';', '!', '.', '\u2013', '\u2014')
            // do not leave half of a surrogate pair
            if (t.isNotEmpty() && Character.isHighSurrogate(t.last())) t = t.dropLast(1)
        }
        return if (t.length < 3) stem else t
    }

    /** A name a site hands a downloader is often a block of metadata rather than a title: Facebook gives
     *  "76K views \u00b7 840 reactions | \u0645\u0644\u0641 \u064a\u0641\u062a\u062d ... | IT Hi Tech - 0 min". This drops the segments that are
     *  only metadata, the duration tail (" - 0 min", "(3 min)") and then applies the three-word rule, so the words
     *  that survive are the ones that say what the video is. Falls back to the input when nothing readable is left. */
    fun fromBlob(text: String, words: Int = 3): String {
        var t = stripCounts(text)
        t = t.replace(Regex("\\s*[|\\-\u2013\u2014]\\s*\\d+\\s*(min|mins|minutes|\u062f\u0642\u064a\u0642\u0629|\u062f\u0642\u0627\u0626\u0642)\\s*$",
            RegexOption.IGNORE_CASE), " ")
        t = t.replace(Regex("\\(\\s*\\d+\\s*(min|mins|minutes)\\s*\\)", RegexOption.IGNORE_CASE), " ")
        fun useful(seg: String) = seg.trim().split(' ').any { w ->
            w.isNotBlank() && !isMeta(w) && w.lowercase() !in FILLER && w.lowercase() !in NOISE
        }
        val parts = t.split('|', '\u00b7')
        val kept = parts.filter { useful(it) }
        val base = (if (kept.isEmpty()) listOf(t) else kept).joinToString(" ")
        // Nothing with a letter or a digit left (separators only): the name he already has is better than punctuation.
        if (base.none { it.isLetterOrDigit() }) return text
        return short(base, words)
    }

    /** The two or three words that say what the file is, which is what a downloaded name should be: [smart] first
     *  (hashtags, emojis, "subscribe" text), then the site name and the site's word for the thing, then every jammed
     *  separator turned into a space, then the rest cut to [words] words. An "Artist - Title" song keeps that shape,
     *  because the library reads the artist from it: two words of artist, then [words] of title. The caller keeps the
     *  original title, so nothing is lost. A name that is already this short comes back as it is. */
    fun short(stem: String, words: Int = 3): String {
        var t = stripCounts(smart(stem, max = 90))
        for (s in NOISE) t = t.replace(Regex("(?<!\\p{L})" + Regex.escape(s) + "(?!\\p{L})", RegexOption.IGNORE_CASE), " ")
        // The song separator is held aside, so the cleanup below does not flatten it into an ordinary space.
        t = t.replace(" - ", " \u00a7 ")
        t = t.replace(Regex("[_\\-+.,;:!?()\\[\\]{}<>\"'|/\\\\*~^=#@&$%\u00b7\u060c\u061b\u061f\u00ab\u00bb]+"), " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return smart(stem)
        val segs = t.split('\u00a7').map { s -> s.trim().split(' ').filter { it.isNotBlank() } }.filter { it.isNotEmpty() }
        if (segs.isEmpty()) return smart(stem)
        if (segs.size >= 2) {
            val artist = segs[0].take(2).joinToString(" ")
            val title = segs[1].take(words).joinToString(" ")
            if (artist.isNotEmpty() && title.isNotEmpty()) return "$artist - $title"
        }
        val flat = segs.flatten()
        val kept = flat.filter { it.lowercase() !in FILLER && !isMeta(it) }
        // Nothing but a view count, a duration or separators left: the site's own name is more use than a made-up
        // short one, so the original comes back whole instead of inventing something useless.
        if (kept.isEmpty()) return stem
        val picked = kept.take(words)
        val out = picked.joinToString(" ")
        // Under three characters, or nothing but punctuation: the original name stands.
        return if (out.length < 3 || out.none { it.isLetterOrDigit() }) stem else out
    }
}
