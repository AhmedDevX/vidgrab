package com.vidgrab.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Reading every song and video on the phone through Android's media index (MediaStore),
 *  so the app is not limited to the files it downloaded itself.
 *  Off until the user turns it on in Settings > Downloads and grants the media permission. */
object DeviceMedia {
    private fun p(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    /** Android 13 and newer split the old storage permission into audio and video. */
    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun granted(c: Context): Boolean = permissions().all {
        androidx.core.content.ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED
    }

    fun enabled(c: Context): Boolean = p(c).getBoolean("scan_media", false)
    fun setEnabled(c: Context, on: Boolean) { p(c).edit().putBoolean("scan_media", on).apply() }

    /** Files the user removed from the list: hidden by their content uri, never deleted from the phone. */
    fun hidden(c: Context): Set<String> = p(c).getStringSet("scan_hidden", emptySet()) ?: emptySet()
    fun hide(c: Context, uri: String) {
        p(c).edit().putStringSet("scan_hidden", hidden(c) + uri).apply()
    }
}
