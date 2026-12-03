package com.vidgrab.app

import android.app.AlertDialog
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.security.MessageDigest

/**
 * Startup self-check: the installed app must carry the project's own release certificate.
 * It is off (always passes) when no fingerprint was built in (local and debug builds), when the app is
 * debuggable, and whenever the certificate cannot be read, so it never locks out a normal install.
 * It only closes the app on a definite mismatch. This is a deterrent against casual repackaged copies,
 * not a hard protection: anyone who edits the app can also remove this check.
 */
object CertCheck {
    /** True when the app is a repackaged copy: a fingerprint is built in and none of the signers matches it. */
    fun repackaged(ctx: Context): Boolean = try {
        val expected = ctx.getString(R.string.release_cert_sha256).replace(":", "").replace(" ", "").lowercase()
            .split(",").map { it.trim() }.filter { it.length == 64 }
        if (expected.isEmpty()) false
        else if (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) false
        else {
            val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            val signers = if (info == null) null else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
            if (signers == null || signers.isEmpty()) false
            else {
                // The current signer is the last of the history; with several signers every one must be ours.
                val check = if (info!!.hasMultipleSigners()) signers.toList() else listOf(signers.last())
                !check.all { s ->
                    val h = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
                    h in expected
                }
            }
        }
    } catch (_: Throwable) { false }

    /** Shows the notice and closes the app when it is closed. */
    fun showAndClose(act: android.app.Activity) {
        try {
            val parts = GlassDialog.build(act, act.getString(R.string.cert_bad_title), act.getString(R.string.cert_bad_body),
                act.getString(android.R.string.ok), { act.finishAndRemoveTask() }, null, null, cancelable = false, positiveIcon = R.drawable.ic_check)
            parts.dialog.setOnDismissListener { act.finishAndRemoveTask() }
            parts.dialog.show()
        } catch (_: Throwable) { act.finishAndRemoveTask() }
    }
}
