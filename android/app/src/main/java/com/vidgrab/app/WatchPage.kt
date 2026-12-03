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
    /** What to play: one link with picture and sound (or a video link plus a sound link) and the headers it needs. */
    private class Stream(val video: String, val audio: String?, val headers: Map<String, String>, val label: String = "")

    /** The link's info JSON: the saved one (the quality sheet and the prefetch save it) or a fresh read, which is then saved
     *  so Download from this page does not read the link again. */
    private fun readInfo(ctx: Context, url: String, normalClient: Boolean = false): String {
        Engine.ensureInit(ctx)
        if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
        val fast0 = Engine.fastModeEnabled(ctx) && !normalClient
        if (normalClient) InfoCache.drop(ctx, url)
        InfoCache.fresh(ctx, url, fast0)?.let { f -> try { val t = f.readText(); if (t.startsWith("{")) return t } catch (_: Exception) {} }
        fun read(fast: Boolean): String {
            val req = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
            Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
            if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
            req.addOption("--no-playlist"); req.addOption("--dump-json"); req.addOption("--no-warnings")
            req.addOption("--socket-timeout", "15")
            return YoutubeDL.getInstance().execute(req, null, null).out
        }
        var used = fast0
        val raw = try { read(fast0) } catch (e: Exception) { if (fast0) { used = false; read(false) } else throw e }
        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") } ?: throw IllegalStateException("No info")
        InfoCache.save(ctx, url, line, used)
        return line
    }

    private fun headersOf(o: org.json.JSONObject?): Map<String, String> {
        val h = o?.optJSONObject("http_headers") ?: return emptyMap()
        val m = HashMap<String, String>()
        for (k in h.keys()) m[k] = h.optString(k)
        return m
    }

    /** Playable options in the order to try them: combined picture+sound streams (best near 720p first), then
     *  video-only plus audio-only merged, then the plain link of the info. */
    private fun pickAll(json: String): List<Stream> {
        val root = org.json.JSONObject(json)
        val arr = root.optJSONArray("formats") ?: org.json.JSONArray()
        class F(val o: org.json.JSONObject) {
            val url = o.optString("url"); val h = o.optInt("height", 0)
            val v = o.optString("vcodec", "none") != "none"; val a = o.optString("acodec", "none") != "none"
            val ok = url.startsWith("http") && !o.optString("protocol").contains("m3u8") && !o.optString("protocol").contains("dash")
        }
        val all = (0 until arr.length()).map { F(arr.getJSONObject(it)) }.filter { it.ok }
        fun score(f: F) = (if (f.h in 1..720) f.h else if (f.h > 720) 720 - (f.h - 720) / 10 else 0) + (if (f.o.optString("ext") == "mp4") 1 else 0)
        val out = ArrayList<Stream>()
        for (f in all.filter { it.v && it.a }.sortedByDescending { score(it) }.take(2)) out += Stream(f.url, null, headersOf(f.o), "combined ${f.h}p")
        val v = all.filter { it.v && !it.a && it.o.optString("ext") == "mp4" }.sortedByDescending { score(it) }.take(2)
        val a = all.filter { it.a && !it.v }.maxByOrNull { it.o.optDouble("abr", 0.0) + (if (it.o.optString("ext") == "m4a") 1 else 0) }
        if (a != null) for (x in v) out += Stream(x.url, a.url, headersOf(x.o), "video ${x.h}p + audio")
        val top = root.optString("url")
        if (top.startsWith("http") && out.none { it.video == top }) out += Stream(top, null, headersOf(root), "plain link")
        if (out.isEmpty()) throw IllegalStateException("No playable stream in the info")
        return out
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
        fun fail(why: String?) {
            spin.visibility = View.GONE
            msg.text = ctx.getString(R.string.watch_failed) + (if (why.isNullOrBlank()) "" else "\n" + why.take(300))
            msg.visibility = View.VISIBLE
        }
        var cands: List<Stream> = emptyList()
        var triedNormal = false
        var lastErr = ""
        fun play(i: Int) {
            val st = cands[i]
            try { player?.release() } catch (_: Exception) {}
            // The stream links belong to the client that read them: send the same headers (user-agent) yt-dlp would.
            val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true).setDefaultRequestProperties(st.headers)
            st.headers["User-Agent"]?.let { http.setUserAgent(it) }
            val pf = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(http)
            val src = if (st.audio == null) pf.createMediaSource(MediaItem.fromUri(st.video))
            else androidx.media3.exoplayer.source.MergingMediaSource(
                pf.createMediaSource(MediaItem.fromUri(st.video)), pf.createMediaSource(MediaItem.fromUri(st.audio)))
            val p = ExoPlayer.Builder(ctx).setHandleAudioBecomingNoisy(true).build()
            player = p; pv.player = p
            p.addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == androidx.media3.common.Player.STATE_READY) spin.visibility = View.GONE
                    else if (state == androidx.media3.common.Player.STATE_BUFFERING) spin.visibility = View.VISIBLE
                }
                override fun onPlayerError(e: androidx.media3.common.PlaybackException) {
                    val http = (e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                    lastErr = "${st.label}: ${e.errorCodeName}" + (if (http != null) " (HTTP $http)" else "")
                    // Try the next option; when all fail, read the link once more with the normal client, then give up with the exact error.
                    if (i + 1 < cands.size) { play(i + 1); return }
                    if (!triedNormal) {
                        triedNormal = true
                        scope.launch {
                            val again = withContext(Dispatchers.IO) { try { pickAll(readInfo(ctx, item.url, true)) } catch (_: Exception) { null } }
                            if (again == null) fail(lastErr) else { cands = again; play(0) }
                        }
                    } else fail(lastErr)
                }
            })
            p.setMediaSource(src); p.prepare(); p.playWhenReady = true
        }
        fun load() {
            msg.visibility = View.GONE; spin.visibility = View.VISIBLE
            scope.launch {
                var err: String? = null
                val list = withContext(Dispatchers.IO) {
                    try { pickAll(readInfo(ctx, item.url)) } catch (e: Exception) { err = e.message; null }
                }
                if (list == null) { fail(err); return@launch }
                // Anything playing in the mini-player is replaced by this video.
                PlaybackBridge.player?.let { try { it.pause() } catch (_: Exception) {} }
                cands = list; play(0)
            }
        }
        val title = TextView(ctx).apply { text = item.title; textSize = 17f; setTextColor(Ui.primaryText(ctx)); maxLines = 3 }
        val chan = TextView(ctx).apply {
            text = item.channel + (if (item.channelId.isNotEmpty()) "  ›" else ""); textSize = 14f; setTextColor(Ui.gold(ctx))
            if (item.channelId.isNotEmpty()) setOnClickListener {
                ChannelPage.show(ctx, item.channelId, item.channel, item.avatar, { onDownload(it) }, { })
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
            addView(btn(ctx.getString(R.string.watch_download), true) { onDownload(item) }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(8) })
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
