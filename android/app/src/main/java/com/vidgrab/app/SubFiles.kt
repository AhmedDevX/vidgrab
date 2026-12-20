package com.vidgrab.app

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes

/** Finds the .srt files saved next to a video ("<video name>.<lang>.srt") so the player can offer them as captions. */
object SubFiles {
    class Found(val uri: Uri, val lang: String?)

    /** Pure: the language part of "<stem>.<lang>.srt", or null when the name has none. */
    fun langOf(videoName: String, srtName: String): String? {
        val stem = videoName.substringBeforeLast('.')
        if (!srtName.startsWith("$stem.", ignoreCase = true) || !srtName.endsWith(".srt", ignoreCase = true)) return null
        val mid = srtName.substring(stem.length + 1, srtName.length - 4)
        return mid.ifBlank { null }
    }

    fun belongs(videoName: String, srtName: String): Boolean {
        val stem = videoName.substringBeforeLast('.')
        return srtName.endsWith(".srt", ignoreCase = true) &&
            (srtName.equals("$stem.srt", ignoreCase = true) || srtName.startsWith("$stem.", ignoreCase = true))
    }

    fun find(ctx: Context, videoName: String): List<Found> {
        val out = mutableListOf<Found>()
        try {
            val tree = DlPrefs.treeUri(ctx)?.let { Uri.parse(it) }
            if (tree != null) {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                ctx.contentResolver.query(children, arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val nm = c.getString(1) ?: continue
                        if (belongs(videoName, nm)) out += Found(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), langOf(videoName, nm))
                    }
                }
            }
            ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
                "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                arrayOf("Download/SamaGrab%", "%.srt"), null)?.use { c ->
                while (c.moveToNext()) {
                    val nm = c.getString(1) ?: continue
                    if (belongs(videoName, nm)) out += Found(
                        android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)), langOf(videoName, nm))
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /** Settings > Subtitles > "Show subtitles automatically". Off by default: saved captions stay attached to the video
     *  but are only shown after the user picks one with CC. */
    const val KEY_SHOW_AUTO = "sub_show_auto"
    fun showAuto(ctx: Context): Boolean =
        ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getBoolean(KEY_SHOW_AUTO, false)

    /** The media item with every found .srt attached. A caption is marked default (shown at once) only when
     *  [preferLang] is given (the user just fetched or translated captions) or "Show subtitles automatically" is on. */
    fun mediaItem(ctx: Context, uri: Uri, videoName: String, preferLang: String? = null): MediaItem {
        val subs = find(ctx, videoName)
        if (subs.isEmpty()) return MediaItem.fromUri(uri)
        val first = if (preferLang == null) { if (showAuto(ctx)) 0 else -1 }
            else subs.indexOfFirst { it.lang?.let { l -> Subs.base(l) } == preferLang }.let { if (it < 0 && showAuto(ctx)) 0 else it }
        val cfgs = subs.mapIndexed { i, f ->
            MediaItem.SubtitleConfiguration.Builder(f.uri)
                .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .apply { f.lang?.let { setLanguage(it); setLabel(Subs.languageName(it)) } }
                .setSelectionFlags(if (i == first) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
        return MediaItem.Builder().setUri(uri).setSubtitleConfigurations(cfgs).build()
    }
}
