package com.vidgrab.app

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.ui.PlayerView
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Channel avatar pictures, keyed by channel id, kept for the session. */
private val avatarCache = HashMap<String, android.graphics.Bitmap>()

/** The channel's avatar: the og:image of the channel page. Any failure leaves the letter that is already there, so this
 *  can never make the header worse. Runs off the main thread and reports back on it. */
private fun loadChannelAvatar(channelId: String, onReady: (android.graphics.Bitmap) -> Unit) {
    if (channelId.isBlank()) return
    avatarCache[channelId]?.let { onReady(it); return }
    Thread {
        var bmp: android.graphics.Bitmap? = null
        try {
            val c = java.net.URL("https://www.youtube.com/channel/" + channelId).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            val html = c.inputStream.bufferedReader().use { it.readText().take(400_000) }
            c.disconnect()
            val pic = Regex("<meta property=\"og:image\" content=\"([^\"]+)\"").find(html)?.groupValues?.get(1)
            if (pic != null) {
                val i = java.net.URL(pic).openConnection() as java.net.HttpURLConnection
                i.connectTimeout = 8000; i.readTimeout = 8000
                bmp = android.graphics.BitmapFactory.decodeStream(i.inputStream)
                i.disconnect()
            }
        } catch (_: Throwable) { }
        val b = bmp
        if (b != null) avatarCache[channelId] = b
        android.os.Handler(android.os.Looper.getMainLooper()).post { if (b != null) onReady(b) }
    }.start()
}

/** One playlist as the app needs it: its name, its channel and its videos. The videos are read with one yt-dlp request that
 *  prints one JSON line per video AS it is read, so rows can appear while the rest is still coming. The result is kept
 *  in memory and on disk, so reopening shows the list at once and refreshes it in the background. */
object PlaylistData {
    class Info(val title: String, val channel: String, val channelId: String, val description: String, val items: List<FeedItem>)

    private val memo = ConcurrentHashMap<String, Info>()
    private const val KEEP = 24
    private const val MAX_AGE_MS = 21L * 24 * 60 * 60 * 1000

    fun cached(url: String): Info? = memo[url]

    private fun file(ctx: Context, url: String): java.io.File {
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return java.io.File(java.io.File(ctx.cacheDir, "pl").apply { mkdirs() }, "$h.json")
    }

    /** The last full read of this playlist (memory, else disk), however old it is: it is shown at once and then refreshed. */
    fun cachedAny(ctx: Context, url: String): Info? {
        memo[url]?.let { return it }
        return try {
            val f = file(ctx, url)
            if (!f.isFile || System.currentTimeMillis() - f.lastModified() > MAX_AGE_MS) return null
            val o = org.json.JSONObject(f.readText())
            val arr = o.getJSONArray("items")
            val items = ArrayList<FeedItem>()
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val id = e.getString("id")
                items += FeedItem(id, e.getString("t"), e.optString("c"), e.optLong("d"), e.optLong("v"),
                    "https://www.youtube.com/watch?v=$id", e.optString("th").ifBlank { null }, false, channelId = o.optString("cid"))
            }
            if (items.isEmpty()) null else Info(o.optString("title"), o.optString("channel"), o.optString("cid"), "", items).also { memo[url] = it }
        } catch (_: Exception) { null }
    }

    private fun save(ctx: Context, url: String, info: Info) {
        try {
            val o = org.json.JSONObject()
            o.put("title", info.title); o.put("channel", info.channel); o.put("cid", info.channelId)
            val arr = org.json.JSONArray()
            for (it in info.items) arr.put(org.json.JSONObject().put("id", it.id).put("t", it.title).put("c", it.channel)
                .put("d", it.durationSec).put("v", it.views).put("th", it.thumb ?: ""))
            o.put("items", arr)
            val dir = file(ctx, url).parentFile
            dir?.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)?.forEach { it.delete() }
            file(ctx, url).writeText(o.toString())
        } catch (_: Exception) {}
    }

    private fun entry(o: org.json.JSONObject, channel: String, channelId: String): FeedItem? {
        val id = o.optString("id", ""); val t = o.optString("title", "")
        if (id.isEmpty() || t.isEmpty()) return null
        var thumb: String? = null
        val th = o.optJSONArray("thumbnails")
        if (th != null && th.length() > 0) {
            var best: String? = null; var bestD = Int.MAX_VALUE
            for (k in 0 until th.length()) {
                val e = th.optJSONObject(k) ?: continue
                val u = e.optString("url", ""); if (!u.startsWith("http")) continue
                val w = e.optInt("width", 0)
                val d = if (w > 0) Math.abs(w - 640) else 5000
                if (d < bestD) { bestD = d; best = u }
            }
            thumb = best
        }
        if (thumb == null) thumb = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
        val dur = if (o.has("duration") && !o.isNull("duration")) o.optDouble("duration", 0.0).toLong() else 0L
        val views = if (o.has("view_count") && !o.isNull("view_count")) o.optLong("view_count", 0L) else 0L
        val ch = channel.ifBlank { o.optString("channel", "").ifBlank { o.optString("uploader", "") } }
        return FeedItem(id, t, ch, dur, views, "https://www.youtube.com/watch?v=$id", thumb, false, channelId = channelId)
    }

    /** Reads the playlist; [onUpdate] gets the list so far (called from the reading thread, about every 300 ms) while
     *  videos arrive. Returns the full list. */
    fun stream(ctx: Context, url: String, onUpdate: (Info) -> Unit): Info {
        Engine.ensureInit(ctx)
        if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
        val req = YoutubeDLRequest(url)
        Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
        Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
        // One JSON line per video, printed as each is read (the single-JSON form prints nothing until the end).
        req.addOption("--flat-playlist"); req.addOption("--dump-json"); req.addOption("--no-warnings")
        req.addOption("--playlist-end", "200")
        req.addOption("--socket-timeout", "15")
        val items = ArrayList<FeedItem>()
        val seen = HashSet<String>()
        var title = ""; var channel = ""; var channelId = ""
        var lastPush = 0L; var pushedCount = 0
        fun snapshot() = Info(title, channel, channelId, "", ArrayList(items))
        fun take(line: String) {
            val t = line.trim()
            if (!t.startsWith("{")) return
            try {
                val o = org.json.JSONObject(t)
                if (title.isEmpty()) title = o.optString("playlist_title", "").ifBlank { o.optString("playlist", "") }
                if (channel.isEmpty()) channel = o.optString("playlist_channel", "").ifBlank { o.optString("playlist_uploader", "") }
                if (channelId.isEmpty()) channelId = o.optString("playlist_channel_id", "").ifBlank { o.optString("playlist_uploader_id", "") }
                val it = entry(o, channel, channelId) ?: return
                if (!seen.add(it.id)) return
                synchronized(items) { items.add(it) }
            } catch (_: Exception) {}
        }
        val res = YoutubeDL.getInstance().execute(req, null) { _, _, line ->
            take(line)
            val now = android.os.SystemClock.elapsedRealtime()
            val n = synchronized(items) { items.size }
            if (n > pushedCount && (pushedCount == 0 && n >= 1 || now - lastPush >= 300)) {
                lastPush = now; pushedCount = n
                try { onUpdate(synchronized(items) { snapshot() }) } catch (_: Exception) {}
            }
        }
        // Lines the callback did not deliver (if any) are taken from the full output.
        res.out.lineSequence().forEach { take(it) }
        if (items.isEmpty()) throw IllegalStateException("No playlist info")
        val info = snapshot()
        memo[url] = info
        save(ctx, url, info)
        return info
    }

    /** Whole read in one go (no streaming), for callers that only want the result. */
    fun get(ctx: Context, url: String): Info {
        memo[url]?.let { if (it.items.isNotEmpty()) return it }
        return stream(ctx, url) { }
    }
}

/** A playlist page in the reference app's layout: its own player on top with a fullscreen button, the channel and a
 *  short description, Download all with an audio-only button and a menu, then the playlist's name and its videos as
 *  rows. Tapping a row plays it right there; its download arrow opens the quality sheet. */
object PlaylistPage {
    fun show(
        ctx: Context,
        url: String,
        name: String,
        thumb: String?,
        onDownload: (FeedItem) -> Unit,
        onOpen: ((FeedItem) -> Unit)? = null,
        onStartAll: ((List<FeedItem>, Quality) -> Unit)? = null,
    ) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val gold = Ui.gold(ctx)
        val soft = Ui.secondaryText(ctx)
        fun round(bg: Int, r: Int) = GradientDrawable().apply { cornerRadius = r.toFloat(); setColor(bg) }

        var info: PlaylistData.Info? = null
        var current: FeedItem? = null
        lateinit var playInline: (FeedItem) -> Unit
        // Stops the page's own player (inline or the web view) before anything else takes the screen, so no sound
        // keeps playing under a hidden box when the video opens in its own tab.
        lateinit var stopPagePlayer: () -> Unit
        // Tapping a video opens it in WAGHA's own YouTube tab, the way YouTube opens inside the app. The embedded
        // player is not used for this any more: YouTube refuses it with error 152-4 on the phone.
        val rows = VideoRows(ctx, onOpen = { item ->
            // Tapping a video: stop this page's player, close the page, then open WAGHA's own YouTube tab. Back
            // from the tab lands on the playlist page again instead of a page still playing the old video.
            try { stopPagePlayer() } catch (_: Exception) {}
            try { dlg.dismiss() } catch (_: Exception) {}
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try { WatchPage.openInApp(ctx, item) } catch (_: Exception) {}
            }, 150)
        }, onDownload = { item -> onDownload(item) })

        // ---- the page's own player
        val pv = PlayerView(ctx).apply { useController = false; setBackgroundColor(android.graphics.Color.BLACK) }
        val spin = ProgressBar(ctx).apply { visibility = View.GONE }
        // Videos open in WAGHA's own YouTube tab now, so the page has no player of its own to show: the box stays
        // hidden instead of sitting there black with dead controls.
        val playerBox = FrameLayout(ctx).apply { setBackgroundColor(android.graphics.Color.BLACK); visibility = View.GONE }
        var webView: android.webkit.WebView? = null
        var controls: GlassControls? = null
        fun dropWeb() {
            webView?.let { try { playerBox.removeView(it); it.destroy() } catch (_: Exception) {} }
            webView = null; pv.visibility = View.VISIBLE
            try { controls?.show() } catch (_: Exception) {}
        }
        val ytPill = TextView(ctx).apply {
            text = ctx.getString(R.string.watch_open_yt); textSize = 12.5f
            setTextColor(android.graphics.Color.WHITE); gravity = Gravity.CENTER
            background = round(0xCC000000.toInt(), px(16))
            setPadding(px(12), px(6), px(12), px(6)); visibility = View.GONE
            setOnClickListener { current?.let { WatchPage.openOnYoutube(ctx, it) } }
        }
        val inAppPill = TextView(ctx).apply {
            text = ctx.getString(R.string.watch_in_app); textSize = 12.5f
            setTextColor(android.graphics.Color.BLACK); gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            background = round(Ui.gold(ctx), px(16))
            setPadding(px(12), px(6), px(12), px(6))
            setOnClickListener { current?.let { WatchPage.openInApp(ctx, it) } }
        }
        val pillRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE
            addView(inAppPill, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
            addView(ytPill, LinearLayout.LayoutParams(-2, -2))
        }
        val inline = WatchPage.Inline(ctx, pv, { state ->
            spin.visibility = if (state == androidx.media3.common.Player.STATE_BUFFERING) View.VISIBLE else View.GONE
        }) { _ ->
            // No stream link played: the YouTube page's own player takes over in the same box instead of a spinner that never ends.
            spin.visibility = View.GONE
            pillRow.visibility = View.VISIBLE
            val cur = current
            if (cur != null && webView == null) {
                pv.visibility = View.GONE
                // The overlay would sit on top of the embedded player and eat its taps, so it goes away with ours.
                try { controls?.hideNow() } catch (_: Exception) {}
                val w = WatchPage.embedWeb(ctx, cur); webView = w
                playerBox.addView(w, 0, FrameLayout.LayoutParams(-1, -1))
            }
        }
        playerBox.addView(pv, FrameLayout.LayoutParams(-1, -1))
        val glass = GlassControls(ctx) { pv.player }
        controls = glass
        playerBox.addView(glass.view, FrameLayout.LayoutParams(-1, -1))
        playerBox.addView(pillRow, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.BOTTOM).apply { setMargins(px(10), 0, 0, px(10)) })
        playerBox.addView(spin, FrameLayout.LayoutParams(px(36), px(36), Gravity.CENTER))
        playerBox.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(0xFFFFFFFF.toInt())
            setBackground(round(0x66000000, px(18)))
            setPadding(px(7), px(7), px(7), px(7))
            contentDescription = ctx.getString(android.R.string.cancel)
            setOnClickListener { dlg.dismiss() }
        }, FrameLayout.LayoutParams(px(34), px(34), Gravity.START or Gravity.TOP).apply { setMargins(px(10), px(10), 0, 0) })
        playerBox.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_expand); setColorFilter(0xFFFFFFFF.toInt())
            setBackground(round(0x66000000, px(18)))
            setPadding(px(7), px(7), px(7), px(7))
            contentDescription = ctx.getString(R.string.watch_fullscreen)
            setOnClickListener {
                val it0 = current ?: info?.items?.firstOrNull() ?: return@setOnClickListener
                try { inline.release() } catch (_: Exception) {}
                WatchPage.show(ctx, it0, { onDownload(it) }) { }
            }
        }, FrameLayout.LayoutParams(px(34), px(34), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(10), px(10)) })

        playInline = { item ->
            current = item
            dropWeb(); pillRow.visibility = View.GONE
            rows.setPlaying(item.url)
            spin.visibility = View.VISIBLE
            PlaybackBridge.player?.let { try { it.pause() } catch (_: Exception) {} }
            inline.play(item.url)
        }
        stopPagePlayer = {
            try { inline.release() } catch (_: Exception) {}
            dropWeb()
            try { controls?.release() } catch (_: Exception) {}
            spin.visibility = View.GONE
            rows.setPlaying(null)
        }

        // ---- header: channel, description, buttons
        val avatar = TextView(ctx).apply {
            text = ""; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.BLACK)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(gold) }
        }
        val chanName = TextView(ctx).apply { textSize = 13.5f; setTextColor(Ui.primaryText(ctx)); maxLines = 1 }
        val desc = TextView(ctx).apply {
            textSize = 12.5f; setTextColor(soft); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(14), px(12), px(14), px(6))
        }
        val avatarImg = ImageView(ctx).apply {
            visibility = View.GONE
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                    o.setOval(0, 0, v.width, v.height)
                }
            }
        }
        head.addView(FrameLayout(ctx).apply {
            addView(avatar, FrameLayout.LayoutParams(-1, -1))
            addView(avatarImg, FrameLayout.LayoutParams(-1, -1))
        }, LinearLayout.LayoutParams(px(38), px(38)).apply { topMargin = px(2) })
        head.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), 0, 0, 0)
            addView(chanName); addView(desc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(3) })
        }, LinearLayout.LayoutParams(0, -2, 1f))

        val all = TextView(ctx).apply {
            text = ctx.getString(R.string.pl_page_all); textSize = 15f; gravity = Gravity.CENTER
            paint.isFakeBoldText = true; setTextColor(android.graphics.Color.BLACK)
            background = round(gold, px(24)); isClickable = true
            setOnClickListener {
                val list = info?.items ?: return@setOnClickListener
                if (list.isEmpty()) return@setOnClickListener
                PlaylistSheet.show(ctx, url, info?.title ?: name, QualityPrefs.current(ctx)) { chosen, q ->
                    onStartAll?.invoke(chosen, q)
                }
            }
        }
        val audio = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_headphones); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10))
            contentDescription = ctx.getString(R.string.pl_audio_all)
            isClickable = true
            setOnClickListener {
                val list = info?.items ?: return@setOnClickListener
                if (list.isEmpty()) return@setOnClickListener
                PlaylistSheet.show(ctx, url, info?.title ?: name, QUALITIES[5]) { chosen, q -> onStartAll?.invoke(chosen, q) }
            }
        }
        val more = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10))
            contentDescription = ctx.getString(R.string.pl_sort)
            isClickable = true
            setOnClickListener {
                val items = listOf(
                    GlassMenu.Entry(R.drawable.ic_link, ctx.getString(R.string.pl_copy_link)) {
                        try {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("WAGHA", url))
                            android.widget.Toast.makeText(ctx, R.string.support_copied, android.widget.Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {}
                    },
                    GlassMenu.Entry(R.drawable.ic_play, ctx.getString(R.string.pl_open_yt)) {
                        try {
                            ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Exception) {}
                    },
                )
                GlassMenu.show(ctx, info?.title ?: name, items)
            }
        }
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(6), px(10), px(8))
            addView(all, LinearLayout.LayoutParams(0, px(44), 1f))
            addView(audio, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(6) })
            addView(more, LinearLayout.LayoutParams(px(44), px(44)))
        }

        val titleView = TextView(ctx).apply {
            textSize = 15.5f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx))
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(px(14), px(10), px(14), 0)
            text = if (name.isBlank()) ctx.getString(R.string.pl_page_title) else name
        }
        val countView = TextView(ctx).apply {
            textSize = 12f; setTextColor(soft); setPadding(px(14), px(3), px(14), px(4))
        }

        val page = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background(ctx)
            fitsSystemWindows = true
        }
        val scroll = PullScroll(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(playerBox, LinearLayout.LayoutParams(-1, ctx.resources.displayMetrics.widthPixels * 9 / 16))
                addView(head); addView(buttons); addView(titleView); addView(countView); addView(rows.root)
            })
        }
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        dlg.setContentView(page)
        dlg.setOnDismissListener { scope.cancel(); try { controls?.release() } catch (_: Exception) {}; try { inline.release() } catch (_: Exception) {}; try { webView?.destroy() } catch (_: Exception) {} }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.show()

        // The page opens with the last list it read (instantly), or placeholders; the list is then read again and videos
        // are added row by row as they arrive.
        var shown = 0
        fun render(got: PlaylistData.Info, final: Boolean, withRows: Boolean = true) {
            info = got
            if (got.title.isNotBlank() && name.isBlank()) titleView.text = got.title
            chanName.text = got.channel.ifBlank { got.title }
            avatar.text = (got.channel.ifBlank { got.title }).take(1).uppercase()
            desc.text = got.description.lines().firstOrNull { it.isNotBlank() }?.take(180)
                ?: ctx.getString(R.string.pl_page_videos_meta, got.items.size, got.channel)
            countView.text = ctx.getString(R.string.pl_page_videos_meta, got.items.size, got.channel)
            if (!withRows) return
            if (shown == 0) {
                rows.show(got.items.map { VideoRows.Row.Video(it) }); shown = got.items.size
            } else if (got.items.size > shown) {
                rows.append(got.items.drop(shown).map { VideoRows.Row.Video(it) }); shown = got.items.size
            }
        }
        val cachedInfo = PlaylistData.cachedAny(ctx, url)
        if (cachedInfo != null) {
            render(cachedInfo, false)
            loadChannelAvatar(cachedInfo.channelId) { bmp ->
                try { avatarImg.setImageBitmap(bmp); avatarImg.visibility = View.VISIBLE } catch (_: Exception) {}
            }
        } else {
            rows.show(listOf(VideoRows.Row.Skeleton))
            spin.visibility = View.VISIBLE
        }
        val mainH = android.os.Handler(android.os.Looper.getMainLooper())
        // The fetch is a function so a pull can ask for it again: same request, same rows, no reopening the page.
        fun reload() {
        scope.launch {
            var failed = false
            val got = withContext(Dispatchers.IO) {
                try {
                    PlaylistData.stream(ctx, url) { part ->
                        // Streamed rows are only used while there is no earlier list on screen; a cached list is replaced once, at the end.
                        if (cachedInfo == null) mainH.post { if (dlg.isShowing) { spin.visibility = View.GONE; render(part, false) } }
                    }
                } catch (_: Exception) { failed = true; null }
            }
            spin.visibility = View.GONE
            if (got == null) {
                if (cachedInfo == null && shown == 0) {
                    rows.show(listOf(VideoRows.Row.Note(ctx.getString(R.string.pl_page_empty))))
                    countView.text = ""
                }
                return@launch
            }
            render(got, true, withRows = cachedInfo == null)
            if (cachedInfo != null && (cachedInfo.items.size != got.items.size || cachedInfo.items.map { it.id } != got.items.map { it.id })) {
                rows.show(got.items.map { VideoRows.Row.Video(it) }); shown = got.items.size
            }
            // The channel's real picture replaces the letter when it can be read; if it cannot, the letter stays.
            loadChannelAvatar(got.channelId) { bmp ->
                try { avatarImg.setImageBitmap(bmp); avatarImg.visibility = View.VISIBLE } catch (_: Exception) {}
            }
        }
        }
        reload()
        // A pull asks the same fetch again, now that reload() exists to call.
        scroll.onPull = { try { reload() } catch (_: Throwable) { } }
    }
}

/** The quality a download starts with when the sheet does not ask: the last one picked in the quality sheet. */
object QualityPrefs {
    fun current(ctx: Context): Quality {
        val i = ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getInt("last_q", 2)
        return QUALITIES[i.coerceIn(0, QUALITIES.size - 1)]
    }
}
