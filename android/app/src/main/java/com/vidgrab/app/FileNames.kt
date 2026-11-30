package com.vidgrab.app

/** Pure helper (no Android classes). Android file names are limited to 255 BYTES, not characters, and Arabic letters
 *  take 2 bytes, emojis 4. This keeps a name well inside the limit, keeps the extension, and never cuts a character in half. */
object FileNames {
    const val MAX_BYTES = 120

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
}
