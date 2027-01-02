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
    private const val NAME = "wagha-crash.txt"

    fun file(ctx: Context) = File(ctx.filesDir, NAME)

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

    /** "1.6.65-test (10665)": the build as the phone itself knows it, name and the number an update is compared by.
     *  Both are read from PackageManager every time, so neither can go stale inside the app. */
    fun appVersion(ctx: Context): String = try {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        (info.versionName ?: "?") + " (" + info.longVersionCode + ")"
    } catch (_: Throwable) { "? (-1)" }

    /** The clock time a log file was written, so a file that is a build or a day old says so instead of looking current. */
    fun now(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    private fun device(ctx: Context): String {
        // The name alone was not enough: a -test build and the release it became can share a name, and the number is
        // what a phone compares before it installs. Read from PackageManager, which always answers for the installed
        // build, so a log can never claim a version the phone does not have.
        val web = try {
            android.webkit.WebView.getCurrentWebViewPackage()?.let { it.packageName + " " + it.versionName } ?: "none"
        } catch (_: Throwable) { "?" }
        return "app: " + appVersion(ctx) +
            "\nandroid: " + Build.VERSION.RELEASE + " (sdk " + Build.VERSION.SDK_INT + ")" +
            "\ndevice: " + Build.MANUFACTURER + " " + Build.MODEL +
            "\nabi: " + Build.SUPPORTED_ABIS.joinToString(",") +
            // The engine's own version, so a log says which yt-dlp produced it instead of leaving it to be guessed.
            "\nytdlp: " + Engine.version(ctx) +
            "\nwebview: " + web + "\n"
    }

    fun saveNamed(ctx: Context, name: String, text: String) = save(ctx, text, name, false)

    private fun save(ctx: Context, text: String, NAME: String = CrashLog.NAME, keepInternal: Boolean = true) {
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
