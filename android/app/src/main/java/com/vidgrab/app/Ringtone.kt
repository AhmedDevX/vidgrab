package com.vidgrab.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast

/** Makes a song the phone's ringtone. Android needs the "Modify system settings" permission (WRITE_SETTINGS) for this; it can only be
 *  granted by the user on a system screen, so the first time a dialog explains it and opens that screen. */
object Ringtone {
    /** Starts the flow for one song: permission first (dialog, then the system screen), else the copy + set runs in the background. */
    fun set(ctx: Context, uri: Uri, name: String, mimeHint: String?) {
        if (!android.provider.Settings.System.canWrite(ctx)) {
            GlassDialog.build(ctx, ctx.getString(R.string.ringtone_set), ctx.getString(R.string.ringtone_perm),
                ctx.getString(R.string.ringtone_open), {
                    try {
                        Toast.makeText(ctx, R.string.ringtone_perm_back, Toast.LENGTH_LONG).show()
                        ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }, ctx.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check).dialog.show()
            return
        }
        val main = Handler(Looper.getMainLooper())
        // First the choice: the whole song, or a part (start + length). The part needs an mp3 or aac/m4a song.
        chooseRange(ctx, uri) { startMs, lenMs -> Thread {
            var useUri = uri; var useName = name
            if (lenMs > 0) {
                val cut = trim(ctx, uri, startMs, lenMs)
                if (cut != null) { useUri = Uri.fromFile(cut); useName = name.substringBeforeLast('.') + " (ringtone)." + cut.extension }
                else main.post { Toast.makeText(ctx, R.string.ringtone_trim_na, Toast.LENGTH_LONG).show() }
            }
            val ok = apply(ctx, useUri, useName, if (useUri === uri) mimeHint else null)
            main.post {
                if (ok) Toast.makeText(ctx, ctx.getString(R.string.ringtone_done, name), Toast.LENGTH_LONG).show()
                else Toast.makeText(ctx, R.string.ringtone_fail, Toast.LENGTH_LONG).show()
            }
        }.start() }
    }

    private fun fmt(ms: Long) = String.format(java.util.Locale.US, "%d:%02d", ms / 60000, (ms / 1000) % 60)

    /** Asks for the part to use. Calls back with lenMs = 0 for the whole song. Falls back to the whole song when the length is unknown. */
    private fun chooseRange(ctx: Context, uri: Uri, go: (Long, Long) -> Unit) {
        val total = try {
            val r = android.media.MediaMetadataRetriever()
            r.setDataSource(ctx, uri)
            val d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            r.release(); d
        } catch (_: Exception) { 0L }
        if (total < 5000L || ctx !is android.app.Activity) { go(0, 0); return }
        val dp = ctx.resources.displayMetrics.density
        val maxLen = minOf(total, 40_000L)
        var start = 0L; var len = minOf(30_000L, total)
        var stopPrev: () -> Unit = {}
        val info = android.widget.TextView(ctx).apply { textSize = 15f }
        fun upd() { info.text = ctx.getString(R.string.ringtone_range, fmt(start), fmt(len)) }
        val sStart = android.widget.SeekBar(ctx).apply { max = ((total - 1000L) / 1000L).toInt() }
        val sLen = android.widget.SeekBar(ctx).apply { max = (maxLen / 1000L).toInt(); progress = (len / 1000L).toInt() }
        sStart.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: android.widget.SeekBar?, p: Int, u: Boolean) { if (u) stopPrev(); start = p * 1000L; if (start + len > total) len = (total - start).coerceAtLeast(1000L); sLen.progress = (len / 1000L).toInt(); upd() }
            override fun onStartTrackingTouch(b: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(b: android.widget.SeekBar?) {}
        })
        sLen.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: android.widget.SeekBar?, p: Int, u: Boolean) { if (u) stopPrev(); len = (p.coerceAtLeast(1)) * 1000L; if (start + len > total) { start = (total - len).coerceAtLeast(0L); sStart.progress = (start / 1000L).toInt() }; upd() }
            override fun onStartTrackingTouch(b: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(b: android.widget.SeekBar?) {}
        })
        upd()
        // Preview: plays the chosen part from the song itself, then stops. Press again after moving the sliders to hear the new part.
        var player: android.media.MediaPlayer? = null
        val stopper = Handler(Looper.getMainLooper())
        val previewBtn = android.widget.Button(ctx).apply { isAllCaps = false; text = ctx.getString(R.string.ringtone_preview) }
        fun stopPreview() {
            stopper.removeCallbacksAndMessages(null)
            try { player?.stop() } catch (_: Exception) {}
            try { player?.release() } catch (_: Exception) {}
            player = null
            previewBtn.text = ctx.getString(R.string.ringtone_preview)
        }
        previewBtn.setOnClickListener {
            if (player != null) { stopPreview(); return@setOnClickListener }
            try {
                val mp = android.media.MediaPlayer()
                mp.setDataSource(ctx, uri)
                mp.setOnPreparedListener { m ->
                    m.seekTo(start.toInt())
                    m.start()
                    stopper.postDelayed({ stopPreview() }, len)
                }
                mp.setOnErrorListener { _, _, _ -> stopPreview(); true }
                mp.setOnCompletionListener { stopPreview() }
                player = mp
                previewBtn.text = ctx.getString(R.string.ringtone_preview_stop)
                mp.prepareAsync()
            } catch (_: Exception) { stopPreview() }
        }
        stopPrev = { stopPreview() }
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), 0)
            addView(info); addView(sStart); addView(sLen); addView(previewBtn)
        }
        val parts = GlassDialog.build(ctx, ctx.getString(R.string.ringtone_trim_title), null,
            ctx.getString(R.string.ringtone_use_part), { go(start, len) },
            ctx.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(box, android.widget.LinearLayout.LayoutParams(-1, -2))
        parts.body.addView(GlassDialog.button(ctx, ctx.getString(R.string.ringtone_use_whole), false, R.drawable.ic_note) {
            parts.dialog.dismiss(); go(0, 0)
        }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { topMargin = (8 * dp).toInt() })
        parts.dialog.setOnDismissListener { stopPreview() }
        parts.dialog.show()
    }

    /** Cuts [startMs, startMs+lenMs) out of an mp3 (frames copied as they are) or an aac/m4a song (re-wrapped, not re-encoded).
     *  Returns the new file in the app cache, or null when the format is not supported or anything fails. */
    private fun trim(ctx: Context, uri: Uri, startMs: Long, lenMs: Long): java.io.File? {
        val ex = android.media.MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            var idx = -1; var fmt: android.media.MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(android.media.MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { idx = i; fmt = f; break }
            }
            if (idx < 0 || fmt == null) return null
            val mime = fmt.getString(android.media.MediaFormat.KEY_MIME) ?: return null
            val dir = java.io.File(ctx.cacheDir, "ringtone").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            ex.selectTrack(idx)
            val startUs = startMs * 1000L; val endUs = (startMs + lenMs) * 1000L
            ex.seekTo(startUs, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buf = java.nio.ByteBuffer.allocate(256 * 1024)
            when (mime) {
                "audio/mpeg" -> {
                    val out = java.io.File(dir, "cut.mp3")
                    var wrote = 0L
                    out.outputStream().use { o ->
                        while (true) {
                            buf.clear()
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0 || ex.sampleTime > endUs) break
                            o.write(buf.array(), 0, n); wrote += n
                            ex.advance()
                        }
                    }
                    return if (wrote > 0) out else null
                }
                "audio/mp4a-latm" -> {
                    val out = java.io.File(dir, "cut.m4a")
                    val mux = android.media.MediaMuxer(out.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    val t = mux.addTrack(fmt)
                    mux.start()
                    val info = android.media.MediaCodec.BufferInfo()
                    var first = -1L; var wrote = 0
                    while (true) {
                        buf.clear()
                        val n = ex.readSampleData(buf, 0)
                        val ts = ex.sampleTime
                        if (n < 0 || ts > endUs) break
                        if (first < 0) first = ts
                        info.set(0, n, ts - first, android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        mux.writeSampleData(t, buf, info); wrote++
                        ex.advance()
                    }
                    try { mux.stop() } catch (_: Exception) { return null }
                    mux.release()
                    return if (wrote > 0) out else null
                }
                else -> return null
            }
        } catch (_: Throwable) {
            return null
        } finally {
            try { ex.release() } catch (_: Throwable) {}
        }
    }

    /** Blocking: copy the song into Ringtones/SamaGrab once (reused later), then make that copy the default ringtone. */
    private fun apply(ctx: Context, uri: Uri, name: String, mimeHint: String?): Boolean {
        try {
            val res = ctx.contentResolver
            val ext = name.substringAfterLast('.', "").lowercase()
            val mime = when (ext) {
                "mp3" -> "audio/mpeg"; "m4a", "mp4" -> "audio/mp4"; "aac" -> "audio/aac"
                "ogg", "opus" -> "audio/ogg"; "wav" -> "audio/x-wav"; "flac" -> "audio/flac"
                "webm" -> "audio/webm"; else -> mimeHint?.takeIf { it.startsWith("audio/") } ?: "audio/mpeg"
            }
            val dir = android.os.Environment.DIRECTORY_RINGTONES + "/SamaGrab"
            val audio = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            var dest: Uri? = null
            res.query(audio, arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.DISPLAY_NAME}=? AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
                arrayOf(name, "$dir%"), null)?.use { c ->
                if (c.moveToFirst()) dest = ContentUris.withAppendedId(audio, c.getLong(0))
            }
            if (dest == null) {
                val cv = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                    put(MediaStore.Audio.Media.TITLE, name.substringBeforeLast('.'))
                    put(MediaStore.Audio.Media.MIME_TYPE, mime)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, dir)
                    put(MediaStore.Audio.Media.IS_RINGTONE, 1)
                    put(MediaStore.Audio.Media.IS_NOTIFICATION, 0)
                    put(MediaStore.Audio.Media.IS_ALARM, 0)
                    put(MediaStore.Audio.Media.IS_MUSIC, 0)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val created = res.insert(audio, cv)
                if (created != null) {
                    res.openInputStream(uri)?.use { input -> res.openOutputStream(created)?.use { out -> input.copyTo(out) } }
                    res.update(created, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
                    dest = created
                }
            }
            val d = dest ?: return false
            android.media.RingtoneManager.setActualDefaultRingtoneUri(ctx, android.media.RingtoneManager.TYPE_RINGTONE, d)
            return true
        } catch (_: Exception) { return false }
    }
}
