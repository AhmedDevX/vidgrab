package com.vidgrab.app

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContentValues
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * The screen for one transfer over the internet, in two roles.
 *
 * Send: pick a file, and the app shows one line of text to give the other phone. Paste the line it gives back, tap connect,
 * and the file goes. Receive: paste the line from the sender, give the line the app makes back, and the file lands in
 * Downloads/VidGrab.
 *
 * The two lines are the whole of the pairing. There is no server that knows the two phones exist, nothing to sign up for,
 * and nothing to pay for; the cost is that a person moves two strings between the phones, which is why each one is a
 * single line with a copy button.
 */
object NetShareUi {

    private fun dp(ctx: Context, n: Int) = (n * ctx.resources.displayMetrics.density).toInt()

    private fun card(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(ctx, 22), dp(ctx, 22), dp(ctx, 22), dp(ctx, 18))
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Ui.sheetTop(ctx), Ui.sheetBottom(ctx))).apply {
            cornerRadius = 30 * ctx.resources.displayMetrics.density
            setStroke(dp(ctx, 1).coerceAtLeast(1), Ui.strokeStrong(ctx))
        }
    }

    private fun title(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text; textSize = 19f; paint.isFakeBoldText = true
        setTextColor(Ui.primaryText(ctx))
    }

    private fun body(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text; textSize = 13.5f
        setTextColor(Ui.secondaryText(ctx))
        setPadding(0, dp(ctx, 6), 0, dp(ctx, 10))
    }

    private fun action(ctx: Context, label: String, primary: Boolean, onClick: () -> Unit) = Button(ctx).apply {
        text = label; isAllCaps = false; textSize = 15f; paint.isFakeBoldText = true
        minHeight = dp(ctx, 48); minimumHeight = dp(ctx, 48)
        setTextColor(if (primary) Ui.ink(ctx) else Ui.primaryText(ctx))
        background = GradientDrawable().apply {
            cornerRadius = 18 * ctx.resources.displayMetrics.density
            if (primary) {
                colors = intArrayOf(Ui.goldTop(ctx), Ui.goldDeep(ctx))
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
            } else {
                setColor(0x00000000)
                setStroke(dp(ctx, 1).coerceAtLeast(1), Ui.goldTop(ctx))
            }
        }
        setOnClickListener { onClick() }
    }

    private fun show(ctx: Context, view: View, cancelable: Boolean = true): Dialog {
        val d = Dialog(ctx)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val scroll = ScrollView(ctx).apply { addView(view) }
        d.setContentView(scroll)
        d.window?.setBackgroundDrawableResource(android.R.color.transparent)
        d.setCancelable(cancelable)
        d.show()
        d.window?.setLayout(
            (ctx.resources.displayMetrics.widthPixels * 0.92f).toInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        return d
    }

    /** The first screen: which side of the transfer this phone is. */
    fun open(activity: androidx.activity.ComponentActivity, onSend: () -> Unit) {
        val col = card(activity)
        col.addView(title(activity, activity.getString(R.string.net_title)))
        col.addView(body(activity, activity.getString(R.string.net_hint)))
        col.addView(action(activity, activity.getString(R.string.net_send_role), true) { onSend() },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(activity, 10) })
        col.addView(action(activity, activity.getString(R.string.net_recv_role), false) { receive(activity) },
            LinearLayout.LayoutParams(-1, -2))
        show(activity, col)
    }

    /** Sender: make the offer, show it, take the answer, then stream the file. */
    fun send(activity: androidx.activity.ComponentActivity, uri: Uri) {
        val ctx = activity.applicationContext
        val rtc = Rtc(ctx)
        val col = card(activity)
        val heading = title(activity, activity.getString(R.string.net_send_role))
        val status = body(activity, activity.getString(R.string.net_making_code))
        val mine = EditText(activity).apply {
            isSingleLine = false; maxLines = 4; textSize = 12f
            setTextColor(Ui.primaryText(activity)); setHintTextColor(Ui.secondaryText(activity))
            hint = activity.getString(R.string.net_code_mine)
        }
        val copy = action(activity, activity.getString(R.string.net_copy), false) {
            copyToClipboard(activity, mine.text.toString())
        }
        val theirs = EditText(activity).apply {
            isSingleLine = false; maxLines = 4; textSize = 12f
            setTextColor(Ui.primaryText(activity)); setHintTextColor(Ui.secondaryText(activity))
            hint = activity.getString(R.string.net_paste_theirs)
        }
        val connect = action(activity, activity.getString(R.string.net_connect), true) {
            val text = theirs.text.toString()
            activity.lifecycleScope.launch {
                try {
                    rtc.acceptAnswer(Signal.decode(text))
                    status.text = activity.getString(R.string.net_waiting)
                    if (!rtc.awaitOpen()) {
                        status.text = activity.getString(R.string.net_failed)
                        return@launch
                    }
                    status.text = activity.getString(R.string.net_sending)
                    NetShareService.start(activity, activity.getString(R.string.net_sending))
                    val resolver = activity.contentResolver
                    val name = nameOf(activity, uri)
                    val size = sizeOf(activity, uri)
                    resolver.openInputStream(uri)?.use { input ->
                        rtc.send(name, size, input)
                    }
                    status.text = activity.getString(R.string.net_done)
                    NetShareService.stop(activity)
                } catch (e: Signal.Bad) {
                    status.text = e.message
                } catch (t: Throwable) {
                    android.util.Log.e("WAGHA", "the transfer could not start", t)
                    status.text = activity.getString(R.string.net_failed) + " " + (t.message ?: t.javaClass.simpleName)
                }
            }
        }
        connect.isEnabled = false
        col.addView(heading)
        col.addView(status)
        col.addView(mine, LinearLayout.LayoutParams(-1, -2))
        col.addView(copy, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 8) })
        col.addView(body(activity, activity.getString(R.string.net_paste_answer_hint)))
        col.addView(theirs, LinearLayout.LayoutParams(-1, -2))
        col.addView(connect, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 10) })
        val dialog = show(activity, col, cancelable = false)

        rtc.onProgress = { p ->
            activity.runOnUiThread { status.text = activity.getString(R.string.net_progress, p.percent) }
        }
        activity.lifecycleScope.launch {
            try {
                val offer = rtc.offer()
                mine.setText(Signal.encode(offer))
                status.text = activity.getString(R.string.net_code_ready)
                connect.isEnabled = true
            } catch (t: Throwable) {
                android.util.Log.e("WAGHA", "the pairing code could not be made", t)
                status.text = activity.getString(R.string.net_failed) + " " + (t.message ?: t.javaClass.simpleName)
            }
        }
        dialog.setOnDismissListener { rtc.close() }
    }

    /** Receiver: take the offer, answer it, then write what arrives. */
    fun receive(activity: androidx.activity.ComponentActivity) {
        val ctx = activity.applicationContext
        val rtc = Rtc(ctx)
        val col = card(activity)
        val status = body(activity, activity.getString(R.string.net_paste_offer_hint))
        val theirs = EditText(activity).apply {
            isSingleLine = false; maxLines = 4; textSize = 12f
            setTextColor(Ui.primaryText(activity)); setHintTextColor(Ui.secondaryText(activity))
            hint = activity.getString(R.string.net_paste_theirs)
        }
        val mine = EditText(activity).apply {
            isSingleLine = false; maxLines = 4; textSize = 12f; visibility = View.GONE
            setTextColor(Ui.primaryText(activity)); setHintTextColor(Ui.secondaryText(activity))
        }
        val copy = action(activity, activity.getString(R.string.net_copy), false) {
            copyToClipboard(activity, mine.text.toString())
        }
        copy.visibility = View.GONE
        val start = action(activity, activity.getString(R.string.net_connect), true) {
            val text = theirs.text.toString()
            activity.lifecycleScope.launch {
                try {
                    val answer = rtc.answer(Signal.decode(text))
                    mine.setText(Signal.encode(answer))
                    mine.visibility = View.VISIBLE
                    copy.visibility = View.VISIBLE
                    status.text = activity.getString(R.string.net_give_answer)
                    NetShareService.start(activity, activity.getString(R.string.net_receiving))
                    if (rtc.awaitOpen()) status.text = activity.getString(R.string.net_receiving)
                    else status.text = activity.getString(R.string.net_failed)
                } catch (e: Signal.Bad) {
                    status.text = e.message
                } catch (t: Throwable) {
                    android.util.Log.e("WAGHA", "the transfer could not be answered", t)
                    status.text = activity.getString(R.string.net_failed) + " " + (t.message ?: t.javaClass.simpleName)
                }
            }
        }
        col.addView(title(activity, activity.getString(R.string.net_recv_role)))
        col.addView(status)
        col.addView(theirs, LinearLayout.LayoutParams(-1, -2))
        col.addView(start, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 10) })
        col.addView(mine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 10) })
        col.addView(copy, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 6) })
        val dialog = show(activity, col, cancelable = false)

        rtc.onFile = { name, size ->
            status.post { status.text = activity.getString(R.string.net_receiving) }
            openSink(activity, name, size)
        }
        rtc.onFileDone = { name ->
            status.post { status.text = activity.getString(R.string.net_saved, name) }
            NetShareService.stop(activity)
        }
        rtc.onError = { message ->
            status.post { status.text = message }
        }
        rtc.onProgress = { p ->
            activity.runOnUiThread { status.text = activity.getString(R.string.net_progress, p.percent) }
        }
        dialog.setOnDismissListener { rtc.close() }
    }

    private fun copyToClipboard(ctx: Context, text: String) {
        if (text.isBlank()) return
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("WAGHA", text))
    }

    private fun nameOf(activity: Activity, uri: Uri): String {
        var name = "file"
        activity.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: name
        }
        return name
    }

    private fun sizeOf(activity: Activity, uri: Uri): Long {
        var size = 0L
        activity.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) size = c.getLong(0)
        }
        return size
    }

    /**
     * Where the received bytes go: the same Downloads/VidGrab folder everything else uses, through MediaStore so the file
     * is indexed the moment it lands. A name already taken gets " (2)" rather than overwriting someone's file.
     */
    private fun openSink(activity: Activity, name: String, size: Long): OutputStream? {
        val safe = name.replace('/', '_').ifBlank { "file" }
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safe)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(safe))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VidGrab")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = activity.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri == null) null else resolver.openOutputStream(uri)?.let { out ->
                    object : java.io.FilterOutputStream(out) {
                        override fun close() {
                            super.close()
                            resolver.update(uri, ContentValues().apply {
                                put(MediaStore.MediaColumns.IS_PENDING, 0)
                            }, null, null)
                        }
                    }
                }
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "VidGrab")
                dir.mkdirs()
                var f = File(dir, safe)
                var n = 2
                while (f.exists()) {
                    val dot = safe.lastIndexOf('.')
                    val base = if (dot > 0) safe.substring(0, dot) else safe
                    val ext = if (dot > 0) safe.substring(dot) else ""
                    f = File(dir, "$base ($n)$ext")
                    n++
                }
                FileOutputStream(f)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}
