package com.vidgrab.app

/** Pure text helper (no Android classes): turns a WebVTT subtitle file into SRT. */
object SubConvert {
    private val tag = Regex("<[^>]*>")
    private val time = Regex("""((?:\d+:)?\d{1,2}:\d{2})[.,](\d{1,3})""")

    private fun ms(h: String, frac: String): Long {
        val parts = h.split(':').map { it.toLong() }
        val (hh, mm, ss) = if (parts.size == 3) Triple(parts[0], parts[1], parts[2]) else Triple(0L, parts[0], parts[1])
        return ((hh * 60 + mm) * 60 + ss) * 1000 + frac.padEnd(3, '0').take(3).toLong()
    }

    private fun stamp(v: Long): String =
        "%02d:%02d:%02d,%03d".format(v / 3_600_000, v / 60_000 % 60, v / 1000 % 60, v % 1000)

    private fun clean(s: String): String = s.replace(tag, "")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").trim()

    /** Returns the SRT text, or "" when [vtt] holds no cues. YouTube's rolling auto-captions repeat the
     *  previous line in the next cue; repeated lines are dropped so each line appears once. */
    fun vttToSrt(vtt: String): String {
        val blocks = vtt.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n').split(Regex("\n{2,}"))
        val out = StringBuilder()
        var n = 0
        var prev: List<String> = emptyList()
        for (b in blocks) {
            val lines = b.split('\n')
            val ti = lines.indexOfFirst { "-->" in it }
            if (ti < 0) continue
            val m = time.findAll(lines[ti]).toList()
            if (m.size < 2) continue
            val start = ms(m[0].groupValues[1], m[0].groupValues[2])
            val end = ms(m[1].groupValues[1], m[1].groupValues[2])
            val text = lines.drop(ti + 1).map { clean(it) }.filter { it.isNotEmpty() }
            val fresh = text.filter { it !in prev }
            prev = text
            if (fresh.isEmpty()) continue
            n++
            out.append(n).append('\n').append(stamp(start)).append(" --> ").append(stamp(end)).append('\n')
            fresh.forEach { out.append(it).append('\n') }
            out.append('\n')
        }
        return out.toString()
    }
}
