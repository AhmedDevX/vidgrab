package com.vidgrab.app

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes any crash to a small text file, both inside the app and in Download/VidGrab/wagha-crash.txt, so a phone
 * that closes the moment the app opens can still say why. Nothing is uploaded anywhere: the file only leaves the
 * phone when the user sends it.
 */
object CrashLog {
    // WAGHA 2 writes wagha2-crash.txt: both apps share Download/VidGrab, and one shared name
    // made it impossible to tell which app a crash file came from.
    private fun name(ctx: Context) = if (ctx.packageName.endsWith(".twin")) "wagha2-crash.txt" else "wagha-crash.txt"

    fun file(ctx: Context) = File(ctx.filesDir, name(ctx))

    fun read(ctx: Context): String? = try { file(ctx).takeIf { it.exists() }?.readText() } catch (_: Throwable) { null }

    /** Notes a startup problem that is not a Java crash (for example the certificate check refusing to run). */
    fun note(ctx: Context, text: String) = try { save(ctx, text + "\n\n" + device(ctx)) } catch (_: Throwable) {}

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { write(app, t, e) } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    fun write(ctx: Context, t: Thread, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        save(ctx, "time: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) +
            "\nthread: " + t.name + "\n\n" + sw.toString() + "\n" + device(ctx))
    }

    fun deviceInfo(ctx: Context): String = device(ctx)

    private fun device(ctx: Context): String {
        val version = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
        } catch (_: Throwable) { "?" }
        val web = try {
            android.webkit.WebView.getCurrentWebViewPackage()?.let { it.packageName + " " + it.versionName } ?: "none"
        } catch (_: Throwable) { "?" }
        return "app: " + version +
            "\nandroid: " + Build.VERSION.RELEASE + " (sdk " + Build.VERSION.SDK_INT + ")" +
            "\ndevice: " + Build.MANUFACTURER + " " + Build.MODEL +
            "\nabi: " + Build.SUPPORTED_ABIS.joinToString(",") +
            "\nwebview: " + web + "\n"
    }

    fun saveNamed(ctx: Context, name: String, text: String) = save(ctx, text, name, false)

    private fun save(ctx: Context, text: String, NAME: String? = null, keepInternal: Boolean = true) {
        val NAME = NAME ?: name(ctx)
        if (keepInternal) try { file(ctx).writeText(text) } catch (_: Throwable) {}
        // Also in Download/VidGrab so it can be found and sent from the phone's own Files app.
        try {
            val res = ctx.contentResolver
            val dir = "Download/VidGrab"
            res.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " + MediaStore.MediaColumns.DISPLAY_NAME + " = ?",
                arrayOf("$dir%", NAME), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    try {
                        res.delete(
                            android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)),
                            null, null,
                        )
                    } catch (_: Throwable) {}
                }
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, NAME)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            res.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            res.update(uri, done, null, null)
        } catch (_: Throwable) {}
    }
}
