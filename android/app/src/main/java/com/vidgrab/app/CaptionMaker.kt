package com.vidgrab.app

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.common.model.DownloadConditions

/** Translates a saved .srt caption file into another language on the phone (ML Kit on-device translation).
 *  The language data (about 30 MB per language) is downloaded once; after that it works offline.
 *  This does NOT turn speech into text: it needs captions that already exist next to the video. */
object CaptionMaker {
    class Cue(val timing: String, val text: String)

    /** Languages offered in the chooser (ML Kit codes). */
    val LANGS = listOf("ar", "en", "fr", "es", "de", "tr", "ru", "it", "pt", "hi", "ur", "fa", "id", "zh", "ja", "ko")

    /** Pure: SRT text to cues (the index lines are dropped, they are renumbered when written). */
    fun parseSrt(raw: String): List<Cue> {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').trimStart('\uFEFF')
        val out = mutableListOf<Cue>()
        for (block in text.split(Regex("\n{2,}"))) {
            val lines = block.trim('\n').split('\n')
            val t = lines.indexOfFirst { it.contains("-->") }
            if (t < 0) continue
            val body = lines.drop(t + 1).joinToString("\n").trim()
            if (body.isNotEmpty()) out += Cue(lines[t].trim(), body)
        }
        return out
    }

    /** Pure: cues back to SRT text. */
    fun writeSrt(cues: List<Cue>): String {
        val sb = StringBuilder()
        cues.forEachIndexed { i, c -> sb.append(i + 1).append('\n').append(c.timing).append('\n').append(c.text).append("\n\n") }
        return sb.toString()
    }

    /** Pure: the language of a caption text when the file name did not say: Arabic script means "ar", else English. */
    fun guessLang(sample: String): String {
        val letters = sample.filter { it.isLetter() }
        if (letters.isEmpty()) return "en"
        val ar = letters.count { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' }
        return if (ar * 2 >= letters.length) "ar" else "en"
    }

    sealed class Result {
        class Ok(val srt: String) : Result()
        object NoNetwork : Result()
        object Failed : Result()
    }

    /** Runs on a background thread. [source] is the language of [cues] (ML Kit code), [target] the wanted one. */
    fun translate(cues: List<Cue>, source: String, target: String, cancelled: () -> Boolean): Result {
        val src = TranslateLanguage.fromLanguageTag(source) ?: return Result.Failed
        val dst = TranslateLanguage.fromLanguageTag(target) ?: return Result.Failed
        val tr = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(dst).build())
        try {
            try {
                Tasks.await(tr.downloadModelIfNeeded(DownloadConditions.Builder().build()))
            } catch (_: Exception) { return Result.NoNetwork }
            val out = ArrayList<Cue>(cues.size)
            for (c in cues) {
                if (cancelled()) return Result.Failed
                val t = try { Tasks.await(tr.translate(c.text)) } catch (_: Exception) { c.text }
                out += Cue(c.timing, t)
            }
            return Result.Ok(writeSrt(out))
        } catch (_: Exception) {
            return Result.Failed
        } finally {
            try { tr.close() } catch (_: Exception) {}
        }
    }

    /** Saves the new caption file next to the video as "<video name>.<lang>.srt". True when it was written. */
    fun save(ctx: Context, videoName: String, lang: String, srt: String): Boolean {
        return try {
            val name = videoName.substringBeforeLast('.') + "." + lang + ".srt"
            val out = SaveTarget.open(ctx, name, "application/x-subrip")
            try {
                out.stream.use { it.write(srt.toByteArray(Charsets.UTF_8)) }
                out.commit()
                true
            } catch (e: Exception) { out.abort(); false }
        } catch (_: Exception) { false }
    }

    fun readText(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (_: Exception) { null }

    /** Direct read of one caption track from a yt-dlp info JSON: finds the track URL, downloads it and
     *  converts WebVTT to SRT. Null when the track is missing or unreadable. Runs on a background thread. */
    fun fromInfoJson(json: org.json.JSONObject, lang: String): String? {
        return try {
            val arr = json.optJSONObject("subtitles")?.optJSONArray(lang)
                ?: json.optJSONObject("automatic_captions")?.optJSONArray(lang) ?: return null
            var link: String? = null
            for (want in listOf("vtt", "srt")) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("ext") == want && o.optString("url").isNotBlank()) { link = o.optString("url"); break }
                }
                if (link != null) break
            }
            if (link == null) return null
            val conn = java.net.URL(link).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 10_000; conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
            val code = conn.responseCode
            if (code != 200) { conn.disconnect(); return null }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()
            if (body.trimStart('\uFEFF', ' ', '\n').startsWith("WEBVTT")) SubConvert.vttToSrt(body).ifBlank { null } else body
        } catch (_: Exception) { null }
    }
}
