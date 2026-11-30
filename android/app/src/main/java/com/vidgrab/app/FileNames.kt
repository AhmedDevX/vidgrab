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
}
