package com.vidgrab.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.OutputStream

/** Where a finished download is written: the folder the user picked in Settings (system folder picker, kept as a
 *  persisted permission), or Downloads/VidGrab when none is set or the permission was lost. */
object SaveTarget {
    class Out(val uri: Uri, val stream: OutputStream, val saf: Boolean, private val ctx: Context, private val values: ContentValues?) {
        /** What the file really holds, written with the row so the media index never has to guess it. */
        private val meta = ContentValues()
        fun meta(durMs: Long, width: Int, height: Int): Out {
            if (durMs > 0) meta.put(MediaStore.MediaColumns.DURATION, durMs)
            if (width > 0) meta.put(MediaStore.MediaColumns.WIDTH, width)
            if (height > 0) meta.put(MediaStore.MediaColumns.HEIGHT, height)
            return this
        }
        /** Make the file visible (MediaStore) once every byte is written. */
        fun commit() {
            if (values != null) {
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                // The length and the picture size travel with the commit. The index otherwise reads them itself, and
                // on his 1.6.52 file it read a 87-minute 720p download as 5:00:35 (18,035 s against a container that
                // says 5,234.776 s): the row was scanned from the file while it was still being written.
                values.putAll(meta)
                // A commit that updated no row leaves the file pending and invisible; say so instead of "saved".
                val rows = ctx.contentResolver.update(uri, values, null, null)
                if (rows <= 0) throw java.io.IOException("commit failed")
            }
        }
        /** Remove a half-written file. */
        fun abort() {
            try { if (saf) DocumentsContract.deleteDocument(ctx.contentResolver, uri) else ctx.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
        }
    }

    fun treeRoot(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** Readable folder name for Settings, for example "Movies/Clips". */
    fun folderLabel(tree: Uri): String {
        val id = try { DocumentsContract.getTreeDocumentId(tree) } catch (_: Exception) { return tree.lastPathSegment ?: "" }
        val path = id.substringAfter(':', id)
        return if (path.isEmpty()) id.substringBefore(':') else path
    }

    fun open(ctx: Context, name: String, mime: String): Out {
        val tree = DlPrefs.treeUri(ctx)?.let { Uri.parse(it) }
        if (tree != null) {
            try {
                val doc = DocumentsContract.createDocument(ctx.contentResolver, treeRoot(tree), mime, name)
                val os = if (doc != null) ctx.contentResolver.openOutputStream(doc) else null
                if (doc != null && os != null) return Out(doc, os, true, ctx, null)
            } catch (_: Exception) { /* permission lost or folder gone: fall back to Downloads/VidGrab, and say so */ }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try { android.widget.Toast.makeText(ctx.applicationContext, R.string.dlset_folder_gone, android.widget.Toast.LENGTH_LONG).show() } catch (_: Exception) {}
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/VidGrab")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create download entry")
        val os = ctx.contentResolver.openOutputStream(uri)
        if (os == null) { try { ctx.contentResolver.delete(uri, null, null) } catch (_: Exception) {}; throw IllegalStateException("Could not write download") }
        return Out(uri, os, false, ctx, values)
    }

    /** A destination that is only a descriptor: the entry is created, but no stream is opened, so nothing truncates
     *  the file behind the writer's back. Used by the muxer, which needs a descriptor and not a stream. */
    class FdOut(val uri: Uri, val pfd: android.os.ParcelFileDescriptor, val saf: Boolean, private val ctx: Context, private val values: ContentValues?) {
        fun commit() {
            if (values != null) {
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                if (ctx.contentResolver.update(uri, values, null, null) <= 0) throw java.io.IOException("commit failed")
            }
        }
        fun abort() { try { if (saf) DocumentsContract.deleteDocument(ctx.contentResolver, uri) else ctx.contentResolver.delete(uri, null, null) } catch (_: Exception) {} }
    }

    fun openFdOnly(ctx: Context, name: String, mime: String): FdOut? {
        val tree = DlPrefs.treeUri(ctx)?.let { Uri.parse(it) }
        if (tree != null) {
            try {
                val doc = DocumentsContract.createDocument(ctx.contentResolver, treeRoot(tree), mime, name)
                val pfd = doc?.let { ctx.contentResolver.openFileDescriptor(it, "rw") }
                if (doc != null && pfd != null) return FdOut(doc, pfd, true, ctx, null)
                if (doc != null) { try { DocumentsContract.deleteDocument(ctx.contentResolver, doc) } catch (_: Exception) {} }
            } catch (_: Exception) { }
        }
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/VidGrab")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "rw")
            if (pfd == null) { try { ctx.contentResolver.delete(uri, null, null) } catch (_: Exception) {}; null }
            else FdOut(uri, pfd, false, ctx, values)
        } catch (_: Throwable) { null }
    }

    /** A writable descriptor on the same destination [open] would use, for a writer that needs a descriptor rather
     *  than a stream (MediaMuxer). Null when the platform refuses one, and the caller then copies as before. */
    fun openFd(ctx: Context, name: String, mime: String): Pair<android.os.ParcelFileDescriptor, Out>? {
        val out = try { open(ctx, name, mime) } catch (_: Throwable) { return null }
        val pfd = try { ctx.contentResolver.openFileDescriptor(out.uri, "rw") } catch (_: Throwable) { null }
        if (pfd == null) { try { out.stream.close() } catch (_: Throwable) {}; try { out.abort() } catch (_: Throwable) {}; return null }
        return pfd to out
    }

    /** The files directly inside the picked folder, for the Downloads page. */
    fun listTree(ctx: Context, tree: Uri): List<LibItem> {
        val out = mutableListOf<LibItem>()
        try {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            ctx.contentResolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val mime = c.getString(3)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val nm = c.getString(1) ?: continue
                    if (nm.startsWith(".") || nm.endsWith(".srt", true) || nm.endsWith(".vtt", true)) continue
                    out += LibItem(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)),
                        nm, c.getLong(2), mime, c.getLong(4) / 1000, saf = true)
                }
            }
        } catch (_: Exception) {}
        return out
    }
}
