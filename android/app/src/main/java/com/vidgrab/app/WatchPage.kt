package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The video page opened from a YouTube search result: the video plays right here (a single stream link read with yt-dlp,
 *  played by the in-app player) and the page offers Download, or just keep watching. */
object WatchPage {
    /** One playable link (picture + sound together) for a video page, or throws. */
    private fun streamUrl(ctx: Context, url: String, fast: Boolean): String {
        Engine.ensureInit(ctx)
        if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
        val req = YoutubeDLRequest(url)
        Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
        Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
        if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
        req.addOption("--no-playlist"); req.addOption("--no-warnings")
        req.addOption("-f", "best[ext=mp4][height<=720]/best[ext=mp4]/best")
        req.addOption("-g")
        req.addOption("--socket-timeout", "15")
        val out = YoutubeDL.getInstance().execute(req, null, null).out
        return out.lines().map { it.trim() }.firstOrNull { it.startsWith("http") }
            ?: throw IllegalStateException("No stream link")
    }

    fun show(ctx: Context, item: FeedItem, onDownload: (FeedItem) -> Unit, onClosed: (() -> Unit)? = null) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var player: ExoPlayer? = null
        val pv = PlayerView(ctx).apply { useController = true; setBackgroundColor(Color.BLACK) }
        val spin = ProgressBar(ctx)
        val msg = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(px(16), 0, px(16), 0) }
        val stage = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            addView(pv, FrameLayout.LayoutParams(-1, -1))
            addView(spin, FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER))
            addView(msg, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        fun load() {
            msg.visibility = View.GONE; spin.visibility = View.VISIBLE
            scope.launch {
                val link = withContext(Dispatchers.IO) {
                    try { streamUrl(ctx, item.url, Engine.fastModeEnabled(ctx)) } catch (_: Exception) {
                        try { streamUrl(ctx, item.url, false) } catch (_: Exception) { null }
                    }
                }
                spin.visibility = View.GONE
                if (link == null) { msg.text = ctx.getString(R.string.watch_failed); msg.visibility = View.VISIBLE; return@launch }
                // Anything playing in the mini-player is replaced by this video.
                PlaybackBridge.player?.let { try { it.pause() } catch (_: Exception) {} }
                val p = ExoPlayer.Builder(ctx).setHandleAudioBecomingNoisy(true).build()
                player = p; pv.player = p
                p.setMediaItem(MediaItem.fromUri(link)); p.prepare(); p.playWhenReady = true
            }
        }
        val title = TextView(ctx).apply { text = item.title; textSize = 17f; setTextColor(Ui.primaryText(ctx)); maxLines = 3 }
        val chan = TextView(ctx).apply {
            text = item.channel + (if (item.channelId.isNotEmpty()) "  ›" else ""); textSize = 14f; setTextColor(Ui.gold(ctx))
            if (item.channelId.isNotEmpty()) setOnClickListener {
                ChannelPage.show(ctx, item.channelId, item.channel, item.avatar, { dlg.dismiss(); onDownload(it) }, { })
            }
        }
        fun btn(label: String, filled: Boolean, go: () -> Unit) = TextView(ctx).apply {
            text = label; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(if (filled) Color.BLACK else Ui.gold(ctx))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = px(24).toFloat()
                if (filled) setColor(Ui.gold(ctx)) else { setColor(Color.TRANSPARENT); setStroke(px(1), Ui.gold(ctx)) }
            }
            isClickable = true; setOnClickListener { go() }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn(ctx.getString(R.string.watch_download), true) { dlg.dismiss(); onDownload(item) }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(8) })
            addView(btn(ctx.getString(R.string.watch_close), false) { dlg.dismiss() }, LinearLayout.LayoutParams(0, px(48), 1f))
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background(ctx)
            fitsSystemWindows = true
            addView(stage, LinearLayout.LayoutParams(-1, (ctx.resources.displayMetrics.widthPixels * 9 / 16)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; setPadding(px(16), px(14), px(16), px(8))
                addView(title); addView(chan, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(8) })
            })
            addView(row, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(8), px(16), 0) })
        }
        dlg.setContentView(col)
        dlg.setOnDismissListener {
            scope.cancel()
            try { player?.release() } catch (_: Exception) {}
            player = null; pv.player = null
            onClosed?.invoke()
        }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.show()
        load()
    }
}
