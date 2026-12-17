package com.vidgrab.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore

/** Copies a file that is already saved into the folder the user picked in Settings, and leaves the original alone.
 *
 *  The copy is written under a temporary name ("<name>.part") and only renamed to the real name after the last byte
 *  has landed and the byte count matches the source. A cancelled or failed copy deletes its temporary document, so a
 *  half file never appears in the user's folder under a real name; if the process dies mid-copy the ".part" document
 *  is left behind and [cleanPartials] removes it the next time the Downloads tab is opened.
 */
object CopyFile {
    private const val PART = ".part"

    /** True when the app has a folder to copy into (the SAF tree picked in Settings). */
    fun hasFolder(ctx: Context) = DlPrefs.treeUri(ctx) != null

    fun cleanPartials(ctx: Context) {
        val tree = DlPrefs.treeUri(ctx)?.let { Uri.parse(it) } ?: return
        try {
            // The same listing the Downloads page uses for that folder; only the temporary copies are touched.
            for (f in SaveTarget.listTree(ctx, tree)) {
                if (f.name.endsWith(PART)) try { DocumentsContract.deleteDocument(ctx.contentResolver, f.uri) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    /** Copies [item] into the picked folder. [done] is called on the main thread with a plain result sentence. */
    fun copy(ctx: Context, item: LibItem, done: (Boolean, String) -> Unit) {
        val tree = DlPrefs.treeUri(ctx)?.let { Uri.parse(it) }
        if (tree == null) { done(false, ctx.getString(R.string.lib_copy_no_folder)); return }
        Thread {
            var out: SaveTarget.Out? = null
            val tmpName = item.name + PART
            try {
                val src = ctx.contentResolver.openInputStream(item.uri) ?: throw IllegalStateException("unreadable")
                out = SaveTarget.open(ctx, tmpName, item.mime ?: "application/octet-stream")
                var written = 0L
                src.use { i -> out.stream.use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = i.read(buf)
                        if (n <= 0) break
                        o.write(buf, 0, n); written += n
                    }
                } }
                // The last byte is in and the count matches the source: only now does it get its real name.
                if (item.size > 0 && written != item.size) throw java.io.IOException("size mismatch")
                out.commit()
                val real = rename(ctx, out.uri, item.name)
                if (!real) throw java.io.IOException("rename failed")
                android.os.Handler(android.os.Looper.getMainLooper()).post { done(true, ctx.getString(R.string.lib_copy_done, SaveTarget.folderLabel(tree))) }
            } catch (t: Throwable) {
                // A failed copy leaves nothing behind: the temporary document goes with it.
                try { out?.abort() } catch (_: Exception) {}
                android.os.Handler(android.os.Looper.getMainLooper()).post { done(false, ctx.getString(R.string.lib_copy_failed)) }
            }
        }.start()
    }

    private fun rename(ctx: Context, uri: Uri, name: String): Boolean = try {
        if (uri.authority?.contains("media") == true) {
            val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
            ctx.contentResolver.update(uri, v, null, null) > 0
        } else {
            DocumentsContract.renameDocument(ctx.contentResolver, uri, name) != null
        }
    } catch (_: Exception) { false }
}
