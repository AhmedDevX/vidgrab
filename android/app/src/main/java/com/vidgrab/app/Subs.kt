package com.vidgrab.app

import org.json.JSONObject
import java.util.Locale

enum class SubKind { REAL, AUTO }

/** One subtitle choice. REAL = a track the uploader made. AUTO = YouTube's auto-generated
 *  captions, either in the video's own language or auto-translated into [lang]. */
data class SubSel(val kind: SubKind, val lang: String)

/** What yt-dlp reported for one video. Lists hold yt-dlp language codes. */
data class SubInfo(
    val videoLang: String?,
    val real: List<String>,
    val autoOrig: List<String>,
    val autoTranslated: List<String>,
) {
    val any: Boolean get() = real.isNotEmpty() || autoOrig.isNotEmpty() || autoTranslated.isNotEmpty()
}

/** Pure helpers for the subtitle feature (no Android classes, so they can be unit tested). */
object Subs {
    /** "ar-EG" -> "ar", "en-orig" -> "en". */
    fun base(code: String): String =
        code.lowercase().removeSuffix("-orig").substringBefore('-').substringBefore('_')

    fun parse(json: JSONObject): SubInfo {
        fun keys(name: String): List<String> {
            val o = json.optJSONObject(name) ?: return emptyList()
            val out = mutableListOf<String>()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                val arr = o.optJSONArray(k)
                if (k != "live_chat" && arr != null && arr.length() > 0) out += k
            }
            return out
        }
        val real = keys("subtitles")
        val auto = keys("automatic_captions")
        val declared = json.optString("language", "").takeIf { it.isNotBlank() && it != "null" }
        var orig = auto.filter { it.endsWith("-orig") }
        if (orig.isEmpty() && declared != null) orig = auto.filter { it == declared }
        val origBases = orig.map { base(it) }.toSet()
        val translated = auto.filter { it !in orig && base(it) !in origBases }
        val lang = detectLang(declared, orig, json.optString("title", ""))
        return SubInfo(lang, real, orig, translated)
    }

    /** Declared language, else the language of the original auto-captions, else Arabic if the title is mostly Arabic script. */
    fun detectLang(declared: String?, autoOrig: List<String>, title: String): String? {
        if (declared != null) return declared
        autoOrig.firstOrNull()?.let { return base(it) }
        val letters = title.filter { it.isLetter() }
        if (letters.isNotEmpty()) {
            val arabic = letters.count { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' }
            if (arabic * 2 >= letters.length) return "ar"
        }
        return null
    }

    /** The automatic choice: nothing when the video is already in [target]; otherwise real subtitles in
     *  [target], else (if allowed) auto-translated captions in [target], else nothing. */
    fun defaultFor(info: SubInfo, enabled: Boolean, target: String, allowAuto: Boolean): SubSel? {
        if (!enabled) return null
        val t = base(target)
        info.videoLang?.let { if (base(it) == t) return null }
        info.real.firstOrNull { it.equals(target, true) }?.let { return SubSel(SubKind.REAL, it) }
        info.real.firstOrNull { base(it) == t }?.let { return SubSel(SubKind.REAL, it) }
        if (allowAuto) {
            info.autoTranslated.firstOrNull { it.equals(target, true) }?.let { return SubSel(SubKind.AUTO, it) }
            info.autoTranslated.firstOrNull { base(it) == t }?.let { return SubSel(SubKind.AUTO, it) }
        }
        return null
    }

    /** The video's own captions: real subs in the video's language, else the original auto captions, else any real track. */
    fun originalFor(info: SubInfo): SubSel? {
        val v = info.videoLang?.let { base(it) }
        if (v != null) info.real.firstOrNull { base(it) == v }?.let { return SubSel(SubKind.REAL, it) }
        info.autoOrig.firstOrNull()?.let { return SubSel(SubKind.AUTO, it) }
        info.real.firstOrNull()?.let { return SubSel(SubKind.REAL, it) }
        return null
    }

    /** What a new download gets without the user picking anything: target-language subtitles when useful
     *  (defaultFor), else, when "captions with every download" is on, the video's own captions. */
    fun autoChoice(info: SubInfo, enabled: Boolean, target: String, allowAuto: Boolean, saveAlways: Boolean): SubSel? =
        defaultFor(info, enabled, target, allowAuto) ?: if (saveAlways) originalFor(info) else null

    /** yt-dlp options (flag, value or null) for a choice. Real subs are kept as .srt next to the download
     *  (yt-dlp keeps files written with --write-subs even when embedding). */
    fun options(sel: SubSel, embed: Boolean): List<Pair<String, String?>> {
        val out = mutableListOf<Pair<String, String?>>()
        // Both flags: real subtitles win when the language has them, else the auto captions are used.
        // With --write-subs yt-dlp also keeps the .srt after embedding (it deletes auto-caption files otherwise).
        out += "--write-subs" to null
        out += "--write-auto-subs" to null
        out += "--sub-langs" to sel.lang
        out += "--convert-subs" to "srt"
        if (embed) out += "--embed-subs" to null
        return out
    }

    fun languageName(code: String): String {
        val b = base(code)
        val n = Locale.forLanguageTag(b).getDisplayName(Locale.getDefault())
        return if (n.isBlank() || n.equals(b, true)) code else n.replaceFirstChar { it.uppercase() }
    }

    /** Preferred languages first (Arabic, English), then A to Z by display name. */
    fun sortedByName(codes: List<String>): List<String> =
        codes.sortedWith(compareBy<String>({ when (base(it)) { "ar" -> 0; "en" -> 1; else -> 2 } }, { languageName(it).lowercase() }))
}
