package com.vidgrab.app

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * After a reinstall the app loses sight of the files it downloaded. They are still in Download/VidGrab, but Android's
 * Download collection only shows an app the entries that app created, and a new installation created none, so the
 * Downloads list comes up empty while the phone still holds every file. They come back the moment a folder is picked
 * in Settings > Downloads > Folder, which is what this points at.
 *
 * Said once: the check runs on the first launch after an install, which the app can tell apart because the flag it
 * sets lives in its own preferences and those do not survive an uninstall.
 */
object RestoreHint {
    /** The folder the app saves into by default. */
    private const val FOLDER = "VidGrab"

    /** Pure: say it when this install can see nothing and the folder is still there. */
    fun shouldShow(ownFiles: Int, folderExists: Boolean, folderFiles: Int): Boolean =
        ownFiles == 0 && (folderFiles > 0 || folderExists)

    /** Runs off the main thread; [say] is called on it. */
    fun maybeShow(ctx: Context, say: (String) -> Unit) {
        Thread {
            val own = try { LibraryPage.query(ctx).size } catch (_: Throwable) { return@Thread }
            if (own != 0) return@Thread
            val dir = try {
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
            } catch (_: Throwable) { return@Thread }
            // The folder's own files are only listable when this install still owns them; the folder itself being
            // there is what tells us this phone has used WAGHA before.
            val files = try { dir.listFiles()?.count { it.isFile && !it.name.startsWith(".") } ?: 0 } catch (_: Throwable) { 0 }
            val exists = try { dir.isDirectory } catch (_: Throwable) { false }
            if (!shouldShow(own, exists, files)) return@Thread
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try { say(ctx.getString(R.string.restore_hint)) } catch (_: Throwable) {}
            }
        }.start()
    }
}
