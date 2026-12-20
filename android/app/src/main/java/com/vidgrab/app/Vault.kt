package com.vidgrab.app

import android.content.Context
import java.io.File

/** Protected vault: files moved here are removed from Downloads and kept in SamaGrab's own private storage
 *  (no other app and no gallery can see them). Opening the vault needs the app lock (see VaultActivity). */
object Vault {
    fun dir(c: Context): File = File(c.filesDir, "vault").apply { mkdirs() }

    fun list(c: Context): List<File> =
        dir(c).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    private fun uniqueName(d: File, name: String): String {
        if (!File(d, name).exists()) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (File(d, "$stem ($i)$ext").exists()) i++
        return "$stem ($i)$ext"
    }

    /** Copies the file into the vault, checks the copy, then removes the original. False (original kept) on any problem. */
    fun add(c: Context, item: LibItem): Boolean {
        val d = dir(c)
        // Basename only: a display name carrying separators must not be able to write outside the vault folder.
        val safe = FileNames.limit(File(item.name).name)
        val dest = File(d, uniqueName(d, safe))
        if (!dest.canonicalPath.startsWith(d.canonicalPath + File.separator)) return false
        try {
            val ins = c.contentResolver.openInputStream(item.uri) ?: return false
            ins.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
            if (item.size > 0 && dest.length() != item.size) { dest.delete(); return false }
            if (!LibraryPage.removeForever(c, item)) { dest.delete(); return false }
            return true
        } catch (_: Exception) {
            dest.delete()
            return false
        }
    }

    /** Puts a vault file back into the download folder (Settings > Downloads) and removes it from the vault. */
    fun restore(c: Context, f: File): Boolean {
        return try {
            val out = SaveTarget.open(c, f.name, mimeOf(f.name))
            try {
                out.stream.use { o -> f.inputStream().use { it.copyTo(o) } }
                out.commit()
            } catch (e: Exception) { out.abort(); throw e }
            f.delete()
            true
        } catch (_: Exception) { false }
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "ogg", "opus" -> "audio/ogg"; "wav" -> "audio/x-wav"; "flac" -> "audio/flac"
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"
        else -> "application/octet-stream"
    }
}
