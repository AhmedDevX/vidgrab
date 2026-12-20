package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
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
import java.io.File

/** The video page opened from a YouTube search result or a playlist: the video plays right here (a single stream link read
 *  with yt-dlp, played by the in-app player) and the page offers Download, or just keep watching. */
object WatchPage {
    /** What to play: one link with picture and sound (or a video link plus a sound link) and the headers it needs. */
    private class Stream(val video: String, val audio: String?, val headers: Map<String, String>, val label: String = "")

    /** One way of reading the video for playback: which yt-dlp player client to ask, and whether Fast YouTube mode
     *  (android_vr) is used. A stream link only works with the client that produced it, so the client's name is kept
     *  next to its links and shows in the error line. */
    private class Way(val client: String?, val fast: Boolean, val name: String)

    /** Tried in order, and only when the one before it failed to play: the app's own setting first, then the clients
     *  YouTube still serves to yt-dlp. Which of them works today is a hypothesis, not a promise. */
    private val WAYS = listOf(
        Way(null, true, "fast"),
        Way(null, false, "normal"),
        Way("ios", false, "ios"),
        Way("tv", false, "tv"),
        Way("mweb", false, "mweb"),
        Way("web", false, "web"),
    )

    /** Runs [block] (a yt-dlp call) and stops that yt-dlp process when it has not finished after [ms]. Without a limit a client that
     *  never answers leaves the video page on its spinner forever; with it the next client is tried and the last error is shown. */
    private fun <T> bounded(pid: String, ms: Long, block: () -> T): T {
        val killer = Thread {
            try { Thread.sleep(ms); YoutubeDL.getInstance().destroyProcessById(pid) } catch (_: InterruptedException) {}
        }
        killer.isDaemon = true; killer.start()
        try { return block() } finally { killer.interrupt() }
    }

    /** The link's info JSON for one way of reading it. The saved one is used only for the default way (the quality sheet
     *  and the prefetch save it), because the download path reuses it and must never get a client experiment. */
    private fun readInfo(ctx: Context, url: String, way: Way, useCache: Boolean): String {
        Engine.ensureInit(ctx)
        if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
        val fast = way.fast && way.client == null && Engine.fastModeEnabled(ctx)
        if (useCache) InfoCache.fresh(ctx, url, fast)?.let { f ->
            try { val t = f.readText(); if (t.startsWith("{")) return t } catch (_: Exception) {}
        }
        val pid = "wi" + System.nanoTime()
        // A name lookup that fails inside the bundled Python is retried once with the IPv4 lookup only.
        val raw = Engine.dnsRetry(ctx, url) { ipv4 ->
            val req = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
            Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
            if (way.client != null) req.addOption("--extractor-args", "youtube:player_client=${way.client}")
            else if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
            req.addOption("--no-playlist"); req.addOption("--dump-json"); req.addOption("--no-warnings")
            req.addOption("--socket-timeout", "15")
            if (ipv4) req.addOption("--force-ipv4")
            bounded(pid, 40_000L) { YoutubeDL.getInstance().execute(req, pid, null).out }
        }
        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") } ?: throw IllegalStateException("No info")
        if (way.client == null) InfoCache.save(ctx, url, line, fast)
        return line
    }

    private fun headersOf(o: org.json.JSONObject?): Map<String, String> {
        val h = o?.optJSONObject("http_headers") ?: return emptyMap()
        val m = HashMap<String, String>()
        for (k in h.keys()) m[k] = h.optString(k)
        // The stream host wants to see it came from YouTube; yt-dlp's own headers usually carry it already.
        if (m.keys.none { it.equals("Referer", true) }) m["Referer"] = "https://www.youtube.com/"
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

    /** Last resort when no client's stream plays: save the video to the app's cache and play the file itself.
     *  Small (480p at most) and one file per link, removed after a day. */
    private fun saveLocally(ctx: Context, url: String): File? {
        val dir = File(ctx.cacheDir, "watch").apply { mkdirs() }
        val limit = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        dir.listFiles()?.forEach { if (it.lastModified() < limit) it.deleteRecursively() }
        val tag = "w" + Integer.toHexString(url.hashCode())
        dir.listFiles()?.firstOrNull { it.name.startsWith("$tag.") && it.length() > 4096 }?.let { return it }
        val pid = "ws" + System.nanoTime()
        Engine.dnsRetry(ctx, url) { ipv4 ->
            val req = YoutubeDLRequest(url)
            Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
            Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
            req.addOption("--no-playlist")
            req.addOption("-f", "bv*[height<=480][ext=mp4]+ba[ext=m4a]/b[height<=480]/b")
            req.addOption("--merge-output-format", "mp4")
            req.addOption("--socket-timeout", "20")
            req.addOption("--retries", "2")
            if (ipv4) req.addOption("--force-ipv4")
            req.addOption("-o", "$tag.%(ext)s".let { File(dir, it).absolutePath })
            bounded(pid, 150_000L) { YoutubeDL.getInstance().execute(req, pid, null) }
        }
        return dir.listFiles()?.filter { it.name.startsWith("$tag.") && !it.name.endsWith(".part") && it.length() > 4096 }
            ?.maxByOrNull { it.length() }
    }


    /** The YouTube page's own player in a WebView, used when no stream link could be read (YouTube often refuses the link
     *  reader with a "confirm you are not a bot" answer).
     *
     *  It loads the video's page on m.youtube.com, the same site and the same settings the app's own YouTube tab uses and
     *  plays, instead of an /embed iframe. The iframe was refused on the phone with YouTube error 152-4 ("this video is
     *  unavailable") even though the video plays on YouTube's site: an embed is a different player with its own rules
     *  (embedding allowed, origin and referrer, client). Hypothesis, not verified on a device: that the watch page avoids
     *  it. If the page itself fails to load, the iframe embed is tried as a second attempt. */
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    fun embedWeb(ctx: Context, item: FeedItem): android.webkit.WebView {
        val id = Regex("(?:v=|/shorts/|youtu\\.be/|/embed/)([A-Za-z0-9_-]{11})").find(item.url)?.groupValues?.get(1)
            ?: item.id.takeIf { it.length == 11 } ?: ""
        val web = android.webkit.WebView(ctx)
        web.setBackgroundColor(Color.BLACK)
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+\\s"), "")
        }
        try {
            android.webkit.CookieManager.getInstance().apply {
                setAcceptCookie(true); setAcceptThirdPartyCookies(web, true)
            }
        } catch (_: Throwable) { }
        web.webChromeClient = android.webkit.WebChromeClient()
        val embedHtml = "<html><body style='margin:0;background:#000'><iframe width='100%' height='100%' " +
            "style='position:absolute;inset:0;border:0' " +
            "src='https://www.youtube.com/embed/" + id + "?autoplay=1&playsinline=1&rel=0&modestbranding=1" +
            "&origin=https://www.youtube.com' " +
            "allow='autoplay; encrypted-media; picture-in-picture; fullscreen' allowfullscreen></iframe></body></html>"
        var triedEmbed = false
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): Boolean {
                val h = request.url.host ?: ""
                return !(h.endsWith("youtube.com") || h.endsWith("youtube-nocookie.com") || h.endsWith("google.com") || h.endsWith("gstatic.com") || h.endsWith("ytimg.com"))
            }

            override fun onReceivedError(view: android.webkit.WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceError) {
                // The watch page itself did not load (offline, refused): fall back to the plain embed once.
                if (request.isForMainFrame && !triedEmbed) {
                    triedEmbed = true
                    try { view.loadDataWithBaseURL("https://www.youtube.com/", embedHtml, "text/html", "utf-8", null) } catch (_: Throwable) { }
                }
            }
        }
        web.loadUrl("https://m.youtube.com/watch?v=" + id)
        return web
    }

    /** The same video opened in Sama Grab's own YouTube tab, which is a full YouTube page inside the app. */
    fun openInApp(ctx: Context, item: FeedItem) {
        try {
            ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .setAction(MainActivity.OPEN_YT_ACTION)
                .putExtra(MainActivity.OPEN_YT_EXTRA, item.url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: Exception) {
            // The tab could not be opened at all: hand the video to the YouTube app or the browser rather than doing nothing.
            openOnYoutube(ctx, item)
        }
    }

    /** The video's watch page opened in the YouTube app or the browser. */
    fun openOnYoutube(ctx: Context, item: FeedItem) {
        try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(item.url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    /** The playlist page's own player: the same client chain, drawn inside a PlayerView instead of a dialog. */
    class Inline(
        private val ctx: Context,
        private val pv: PlayerView,
        private val onState: (Int) -> Unit,
        private val onFail: (String) -> Unit,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private var player: ExoPlayer? = null
        private var cands: List<Stream> = emptyList()
        private var wayIdx = 0
        private var lastErr = ""
        private var busy = false
        private var url: String? = null
        private var t0 = 0L
        private var started = false
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private var watch: Runnable? = null

        /** Nothing played within this time: the YouTube page's own player takes the box instead of a spinner that never ends. */
        private fun armWatch() {
            watch?.let { main.removeCallbacks(it) }
            val r = Runnable {
                if (started) return@Runnable
                try { player?.release() } catch (_: Exception) {}
                player = null; pv.player = null
                onFail(lastErr.ifBlank { "timeout" })
            }
            watch = r
            main.postDelayed(r, 12_000L)
        }

        private fun disarm() { watch?.let { main.removeCallbacks(it) }; watch = null }

        fun play(target: String) {
            url = target; t0 = System.currentTimeMillis(); wayIdx = 0; cands = emptyList(); busy = false; lastErr = ""
            started = false; armWatch()
            resolve()
        }

        private fun resolve() {
            val target = url ?: return
            if (busy) return
            val way = (if (System.currentTimeMillis() - t0 > 12_000L) null else WAYS.getOrNull(wayIdx)) ?: run { onFail(lastErr); return }
            busy = true
            scope.launch {
                var err: String? = null
                val list = withContext(Dispatchers.IO) {
                    try { pickAll(readInfo(ctx, target, way, wayIdx == 0)) } catch (e: Exception) { err = e.message; null }
                }
                busy = false
                if (list == null) {
                    if (lastErr.isBlank()) lastErr = err ?: ""
                    wayIdx++; resolve(); return@launch
                }
                cands = list
                attach(0)
            }
        }

        private fun attach(i: Int) {
            val st = cands.getOrNull(i)
            if (st == null) { wayIdx++; resolve(); return }
            try { player?.release() } catch (_: Exception) {}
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
                    if (state == androidx.media3.common.Player.STATE_READY) { started = true; disarm() }
                    onState(state)
                }
                override fun onPlayerError(e: androidx.media3.common.PlaybackException) {
                    val code = (e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                    lastErr = st.label + ": " + e.errorCodeName + (if (code != null) " (HTTP $code)" else "")
                    if (i + 1 < cands.size) attach(i + 1) else { wayIdx++; resolve() }
                }
            })
            p.setMediaSource(src); p.prepare(); p.playWhenReady = true
        }

        fun release() {
            scope.cancel(); disarm()
            try { player?.release() } catch (_: Exception) {}
            player = null; pv.player = null
        }
    }

    fun show(ctx: Context, item: FeedItem, onDownload: (FeedItem) -> Unit, onClosed: (() -> Unit)? = null) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var player: ExoPlayer? = null
        val pv = PlayerView(ctx).apply { useController = false; setBackgroundColor(Color.BLACK) }
        val spin = ProgressBar(ctx)
        val msg = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(px(16), 0, px(16), 0) }
        val stage = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            addView(pv, FrameLayout.LayoutParams(-1, -1))
            addView(spin, FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER))
            addView(msg, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        val controls = GlassControls(ctx) { pv.player }
        stage.addView(controls.view, 1, FrameLayout.LayoutParams(-1, -1))
        fun fail(why: String?) {
            spin.visibility = View.GONE
            try { controls.hideNow() } catch (_: Exception) {}
            msg.text = ctx.getString(R.string.watch_failed) + (if (why.isNullOrBlank()) "" else "\n" + why.take(400))
            msg.visibility = View.VISIBLE
        }
        var cands: List<Stream> = emptyList()
        var wayIdx = 0
        var lastErr = ""
        var busy = false
        lateinit var play: (Int) -> Unit
        lateinit var nextWay: () -> Unit
        lateinit var load: () -> Unit

        fun listener(onState: (Int) -> Unit, onErr: (androidx.media3.common.PlaybackException) -> Unit) = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { onState(state) }
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { onErr(e) }
        }

        fun playFile(f: File) {
            try { player?.release() } catch (_: Exception) {}
            val src = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                androidx.media3.datasource.DefaultDataSource.Factory(ctx))
                .createMediaSource(MediaItem.fromUri(Uri.fromFile(f)))
            val p = ExoPlayer.Builder(ctx).setHandleAudioBecomingNoisy(true).build()
            player = p; pv.player = p
            p.addListener(listener({ state ->
                if (state == androidx.media3.common.Player.STATE_READY) spin.visibility = View.GONE
                else if (state == androidx.media3.common.Player.STATE_BUFFERING) spin.visibility = View.VISIBLE
            }) { e -> fail(lastErr.ifBlank { e.errorCodeName }) })
            p.setMediaSource(src); p.prepare(); p.playWhenReady = true
        }

        play = { i ->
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
            val client = WAYS.getOrNull(wayIdx)?.name ?: ""
            p.addListener(listener({ state ->
                if (state == androidx.media3.common.Player.STATE_READY) spin.visibility = View.GONE
                else if (state == androidx.media3.common.Player.STATE_BUFFERING) spin.visibility = View.VISIBLE
            }) { e ->
                // The cause carries the HTTP status; the error code alone says "bad HTTP status" without the number.
                val code = (e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                lastErr = (if (client == "fast" || client == "normal") "" else "$client ") + st.label + ": " +
                    e.errorCodeName + (if (code != null) " (HTTP $code)" else "")
                // Next option of this client first; then another client; the saved file is the last resort.
                if (i + 1 < cands.size) play(i + 1) else nextWay()
            })
            p.setMediaSource(src); p.prepare(); p.playWhenReady = true
        }

        var t0 = System.currentTimeMillis()
        var webView: android.webkit.WebView? = null
        lateinit var openYt: TextView
        lateinit var inApp: TextView
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var watch: Runnable? = null
        fun webPlay() {
            // No stream link could be read or played: the video opens in Sama Grab's own YouTube tab, where YouTube plays it
            // normally. The embedded player is no longer used here (it answered error 152-4 on the phone).
            try { player?.release() } catch (_: Exception) {}
            player = null; pv.player = null
            spin.visibility = View.GONE; msg.visibility = View.GONE; pv.visibility = View.GONE
            try { controls.hideNow() } catch (_: Exception) {}
            try { dlg.dismiss() } catch (_: Exception) {}
            openInApp(ctx, item)
        }

        /** A player that stays stuck buffering is not an error the player reports, so it is timed here too. */
        fun armWatch() {
            watch?.let { main.removeCallbacks(it) }
            val r = Runnable {
                val p = player
                if (p == null || (p.playbackState != androidx.media3.common.Player.STATE_READY && !p.isPlaying)) webPlay()
            }
            watch = r
            main.postDelayed(r, 12_000L)
        }

        nextWay = {
            wayIdx++
            // Every client is tried only for a short time; after about 45 seconds, or when all failed, the YouTube page's own player is used.
            if (wayIdx < WAYS.size && System.currentTimeMillis() - t0 < 12_000L) load() else webPlay()
        }

        load = load@{
            if (busy) return@load
            busy = true; armWatch()
            msg.visibility = View.GONE; spin.visibility = View.VISIBLE
            val way = WAYS[wayIdx]
            scope.launch {
                var err: String? = null
                val list = withContext(Dispatchers.IO) {
                    try { pickAll(readInfo(ctx, item.url, way, wayIdx == 0)) } catch (e: Exception) { err = e.message; null }
                }
                busy = false
                if (list == null) {
                    // Reading itself failed with this client: try the next one, and say so only when all are done.
                    if (err != null && lastErr.isBlank()) lastErr = (if (way.name == "fast" || way.name == "normal") "" else way.name + " ") + (err ?: "")
                    nextWay()
                    return@launch
                }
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
        openYt = btn(ctx.getString(R.string.watch_open_yt), false) { openOnYoutube(ctx, item) }.also { it.visibility = View.GONE }
        inApp = btn(ctx.getString(R.string.watch_in_app), true) { openInApp(ctx, item) }.also { it.visibility = View.GONE }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn(ctx.getString(R.string.watch_download), true) { onDownload(item) }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(8) })
            addView(inApp, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(8) })
            addView(openYt, LinearLayout.LayoutParams(0, px(48), 1f))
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
            try { controls.release() } catch (_: Exception) {}
            scope.cancel()
            try { player?.release() } catch (_: Exception) {}
            player = null; pv.player = null
            try { webView?.destroy() } catch (_: Exception) {}
            onClosed?.invoke()
        }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.show()
        load()
    }
}
