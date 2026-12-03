package com.vidgrab.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** Small image loader for the feed cards: memory cache, three background threads, down-sampled decoding.
 *  A view that was recycled before its download started is skipped (checked by the url tag). */
object Img {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 10).toInt().coerceIn(4 shl 20, 40 shl 20)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun load(view: ImageView, url: String?, maxW: Int) {
        view.tag = url
        if (url == null) { view.setImageDrawable(null); return }
        val hit = cache.get(url)
        if (hit != null) { view.setImageBitmap(hit); return }
        view.setImageDrawable(null)
        pool.execute {
            if (view.tag != url) return@execute
            val bmp = fetch(url, maxW) ?: return@execute
            cache.put(url, bmp)
            main.post { if (view.tag == url) view.setImageBitmap(bmp) }
        }
    }

    private fun fetch(url: String, maxW: Int): Bitmap? = try {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 10000 }
        val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1
        while (o.outWidth / (s * 2) >= maxW) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2)
    } catch (_: Exception) { null }
}

/** One card in a feed: a video, or a playlist/album when [playlist] is true. */
data class FeedItem(
    val id: String, val title: String, val channel: String, val durationSec: Long, val views: Long,
    val url: String, val thumb: String?, val playlist: Boolean,
    val avatar: String? = null, val viewsText: String = "", val list: Boolean = false,
    val channelId: String = "",
)

/** Feed data from yt-dlp's own search (no login, no cookies). Results are kept on disk so a tab opens at once. */
object FeedSource {
    fun parse(raw: String): List<FeedItem> {
        val out = ArrayList<FeedItem>()
        for (line in raw.lineSequence()) {
            val t = line.trim()
            if (!t.startsWith("{")) continue
            try {
                val o = JSONObject(t)
                val id = o.optString("id", ""); val title = o.optString("title", "")
                if (id.isEmpty() || title.isEmpty()) continue
                var url = o.optString("url", "")
                val pl = o.optString("_type") == "playlist" || o.optString("ie_key") == "YoutubeTab" ||
                    (url.contains("list=") && !url.contains("watch?v="))
                if (!url.startsWith("http")) url = if (pl) "https://www.youtube.com/playlist?list=$id" else "https://www.youtube.com/watch?v=$id"
                val dur = if (o.has("duration") && !o.isNull("duration")) o.optDouble("duration", 0.0).toLong() else 0L
                val views = if (o.has("view_count") && !o.isNull("view_count")) o.optLong("view_count", 0L) else 0L
                val ch = o.optString("channel", "").ifEmpty { o.optString("uploader", "") }
                var thumb: String? = null
                val th = o.optJSONArray("thumbnails")
                if (th != null && th.length() > 0) {
                    var best: String? = null; var bestD = Int.MAX_VALUE
                    for (i in 0 until th.length()) {
                        val e = th.optJSONObject(i) ?: continue
                        val u = e.optString("url", ""); if (!u.startsWith("http")) continue
                        val w = e.optInt("width", 0)
                        val d = if (w > 0) Math.abs(w - 640) else 5000
                        if (d < bestD) { bestD = d; best = u }
                    }
                    thumb = best
                }
                if (thumb == null && !pl) thumb = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
                out += FeedItem(id, title, ch, dur, views, url, thumb, pl, channelId = o.optString("channel_id", "").takeIf { it.startsWith("UC") } ?: "")
            } catch (_: Exception) {}
        }
        return out
    }

    fun fetchRaw(ctx: Context, source: String, count: Int): String {
        Engine.ensureInit(ctx)
        if (!Engine.ready) throw IllegalStateException("Engine failed: ${Engine.error}")
        val req = YoutubeDLRequest(source)
        Engine.jsRuntimeOption(ctx)?.let { req.addOption(it.first, it.second) }
        Engine.cacheDirOption(ctx).let { req.addOption(it.first, it.second) }
        req.addOption("--flat-playlist"); req.addOption("--dump-json"); req.addOption("--no-warnings")
        req.addOption("--playlist-end", count.toString())
        req.addOption("--socket-timeout", "15")
        return YoutubeDL.getInstance().execute(req, null, null).out
    }

    fun searchUrl(q: String, count: Int) = "ytsearch$count:$q"
    fun playlistSearchUrl(q: String) = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8") + "&sp=EgIQAw%3D%3D"

    private fun file(ctx: Context, key: String) = File(File(ctx.cacheDir, "feeds").apply { mkdirs() }, "$key.txt")
    fun saveCache(ctx: Context, key: String, raw: String) {
        try { file(ctx, key).writeText(System.currentTimeMillis().toString() + "\n" + raw) } catch (_: Exception) {}
    }
    fun clearPersonal(ctx: Context) {
        for (k in listOf("pyt", "pmusic", "psubc", "psubv")) try { file(ctx, k).delete() } catch (_: Exception) {}
    }
    /** The saved raw lines and their age in ms, or null. */
    fun readCache(ctx: Context, key: String): Pair<String, Long>? = try {
        val f = file(ctx, key)
        if (!f.exists()) null else {
            val t = f.readText(); val nl = t.indexOf('\n')
            Pair(t.substring(nl + 1), System.currentTimeMillis() - t.substring(0, nl).toLong())
        }
    } catch (_: Exception) { null }

    /** The last few searches the user typed (kept on the phone) steer the YouTube feed. */
    fun noteQuery(ctx: Context, q: String) {
        val p = ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        val list = (p.getString("feed_queries", "") ?: "").split('\n').filter { it.isNotBlank() && it != q }.toMutableList()
        list.add(0, q.trim())
        p.edit().putString("feed_queries", list.take(5).joinToString("\n")).apply()
    }
    fun lastQuery(ctx: Context): String? =
        (ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getString("feed_queries", "") ?: "").split('\n').firstOrNull { it.isNotBlank() }

    fun compact(n: Long): String = when {
        n >= 1_000_000_000L -> "%.1fB".format(n / 1e9)
        n >= 1_000_000L -> "%.1fM".format(n / 1e6)
        n >= 1_000L -> "%.1fK".format(n / 1e3)
        else -> n.toString()
    }
}

/** One scrolling feed (YouTube, Music or Subscriptions tab). Lazy: RecyclerView with recycled cards. */
class FeedView(
    private val ctx: Context,
    private val kind: Int,                       // 0 YouTube, 1 Music, 2 Subscriptions
    private val onDownload: (FeedItem) -> Unit,
    private val onPlaylist: (FeedItem) -> Unit,
    private val onSignIn: () -> Unit,
    /** When set, tapping the card itself opens the video here; the round download button still goes to [onDownload]. */
    private val onOpen: ((FeedItem) -> Unit)? = null,
) {
    private sealed class Row {
        class Video(val item: FeedItem) : Row()
        class Header(val text: String) : Row()
        class Shelf(val items: List<FeedItem>) : Row()
        class Line(val item: FeedItem) : Row()
        class Msg(val text: String, val button: String?, val action: (() -> Unit)?) : Row()
        class Note(val text: String, val button: String?, val action: (() -> Unit)?) : Row()
        class Avatars(val chans: List<Innertube.Chan>) : Row()
    }

    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val rows = ArrayList<Row>()
    private var loading = false
    private var loadedAt = 0L
    private var albums: List<FeedItem>? = null
    private var songs: List<FeedItem>? = null
    private val ar get() = ctx.resources.configuration.locales[0].language == "ar"

    private val rv = RecyclerView(ctx).apply {
        layoutManager = LinearLayoutManager(ctx)
        setHasFixedSize(false)
        overScrollMode = View.OVER_SCROLL_NEVER
        clipToPadding = false
        setPadding(0, px(4), 0, px(12))
        itemAnimator = null
    }
    val root = FrameLayout(ctx).apply {
        if (kind == 0) {
            // The YouTube tab has its own search bar at the top; it opens the YouTube search page.
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val bar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16), 0, px(16), 0)
                background = GradientDrawable().apply {
                    cornerRadius = px(24).toFloat(); setColor(ctx.getColor(R.color.card_fill))
                    setStroke(px(1), ctx.getColor(R.color.card_stroke))
                }
                isClickable = true
                contentDescription = ctx.getString(R.string.search_hint)
                setOnClickListener { YtSearchPage.show(ctx, onDownload, onPlaylist) }
                addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_search); setColorFilter(Ui.gold(ctx)) }, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(12) })
                addView(TextView(ctx).apply { text = ctx.getString(R.string.search_hint); textSize = 15f; setTextColor(Ui.secondaryText(ctx)) })
            }
            col.addView(bar, LinearLayout.LayoutParams(-1, px(48)).apply { setMargins(px(14), px(8), px(14), px(4)) })
            col.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(col, FrameLayout.LayoutParams(-1, -1))
        } else addView(rv, FrameLayout.LayoutParams(-1, -1))
    }

    init { rv.adapter = Adapter() }

    fun destroy() { scope.cancel() }

    private var personal = false
    private var note: String? = null
    private var noteButton: String? = null
    private var noteAction: (() -> Unit)? = null
    private var sections: List<Innertube.Section>? = null
    private var chans: List<Innertube.Chan> = emptyList()
    private var chanSel: String? = null
    private var chanVideos: List<FeedItem>? = null

    /** Called after sign-in, sign-out or the Settings switch: forget what is shown and read again. */
    fun reset() {
        rows.clear(); videos = emptyList(); albums = null; songs = null; sections = null; chans = emptyList()
        chanSel = null; chanVideos = null; note = null; loadedAt = 0L
        rv.adapter?.notifyDataSetChanged()
    }

    private fun pKey() = when (kind) { 0 -> "pyt"; 1 -> "pmusic"; else -> "psubv" }

    fun ensureLoaded(force: Boolean = false) {
        if (loading) return
        if (!force && rows.isNotEmpty() && rows.none { it is Row.Msg } && System.currentTimeMillis() - loadedAt < 30 * 60_000L) return
        personal = YtAuth.enabled(ctx) && YtAuth.signedIn()
        note = null; noteButton = null; noteAction = null
        if (!personal) {
            if (kind == 2) {
                rows.clear()
                rows += if (!YtAuth.enabled(ctx)) Row.Msg(ctx.getString(R.string.feed_personal_off), null, null)
                else Row.Msg(ctx.getString(R.string.feed_sub_signin), ctx.getString(R.string.feed_signin_btn)) { onSignIn() }
                rv.adapter?.notifyDataSetChanged(); return
            }
            if (!YtAuth.enabled(ctx)) note = ctx.getString(R.string.feed_personal_off)
            else { note = ctx.getString(R.string.feed_general_signin); noteButton = ctx.getString(R.string.feed_signin_btn); noteAction = { onSignIn() } }
        }
        loading = true
        scope.launch {
            // Saved results first, so the tab is not empty while the fresh ones are read.
            if (rows.isEmpty()) {
                val cached = withContext(Dispatchers.IO) { loadFromCache() }
                if (cached) show()
            }
            val cachedAge = withContext(Dispatchers.IO) { FeedSource.readCache(ctx, if (personal) pKey() else key(0))?.second } ?: Long.MAX_VALUE
            if (!force && rows.isNotEmpty() && rows.none { it is Row.Msg } && cachedAge < 30 * 60_000L) { show(); loading = false; return@launch }
            if (rows.isEmpty()) { rows += Row.Msg(ctx.getString(R.string.feed_loading), null, null); rv.adapter?.notifyDataSetChanged() }
            var failure: String? = null
            if (personal) {
                try { withContext(Dispatchers.IO) { fetchPersonal() }; loadedAt = System.currentTimeMillis() }
                catch (e: Exception) {
                    failure = e.message ?: e.toString()
                    if (kind == 2) {
                        // Subscriptions have no general version: say what went wrong and offer a retry.
                        if (chans.isEmpty() && videos.isEmpty()) {
                            rows.clear(); rows += Row.Msg(ctx.getString(R.string.feed_personal_failed, failure), ctx.getString(R.string.feed_retry)) { ensureLoaded(true) }
                            rv.adapter?.notifyDataSetChanged()
                        } else show()
                        loading = false; return@launch
                    }
                    // Stable fallback: the plain yt-dlp search lists, with the reason shown.
                    personal = false
                    note = ctx.getString(R.string.feed_personal_failed, failure)
                    noteButton = ctx.getString(R.string.feed_retry); noteAction = { ensureLoaded(true) }
                    failure = null
                }
            }
            if (!personal && kind != 2) {
                if (rows.none { it !is Row.Msg }) { videos = emptyList(); albums = null; songs = null; sections = null }
                try {
                    withContext(Dispatchers.IO) { fetchFresh() }
                    loadedAt = System.currentTimeMillis()
                } catch (e: Exception) { failure = e.message ?: e.toString() }
            }
            if (failure != null && albums == null && songs == null && sections == null && !hasVideos()) {
                rows.clear()
                rows += Row.Msg(ctx.getString(R.string.feed_failed), ctx.getString(R.string.feed_retry)) { ensureLoaded(true) }
                rv.adapter?.notifyDataSetChanged()
            } else show()
            loading = false
        }
    }

    private var videos: List<FeedItem> = emptyList()
    private fun hasVideos() = videos.isNotEmpty()
    private fun key(i: Int) = if (kind == 0) "yt" else "music$i"

    private fun seed(): String = when (kind) {
        0 -> FeedSource.lastQuery(ctx) ?: ctx.getString(R.string.feed_seed_yt)
        else -> ctx.getString(R.string.feed_seed_music)
    }

    private fun loadFromCache(): Boolean {
        if (personal) {
            try {
                when (kind) {
                    0 -> FeedSource.readCache(ctx, "pyt")?.let { videos = Innertube.videos(JSONObject(it.first)) }
                    1 -> FeedSource.readCache(ctx, "pmusic")?.let { sections = Innertube.musicSections(JSONObject(it.first)).takeIf { l -> l.isNotEmpty() } }
                    else -> {
                        FeedSource.readCache(ctx, "psubc")?.let { chans = Innertube.channels(JSONObject(it.first)) }
                        FeedSource.readCache(ctx, "psubv")?.let { videos = Innertube.videos(JSONObject(it.first)) }
                    }
                }
            } catch (_: Exception) {}
            return hasVideos() || sections != null || chans.isNotEmpty()
        }
        if (kind == 0) { FeedSource.readCache(ctx, key(0))?.let { videos = FeedSource.parse(it.first).ifEmpty { try { Innertube.videos(JSONObject(it.first.trim())) } catch (_: Exception) { emptyList() } } } }
        else {
            FeedSource.readCache(ctx, "music0")?.let { albums = FeedSource.parse(it.first).filter { x -> x.playlist } }
            FeedSource.readCache(ctx, "music1")?.let { songs = FeedSource.parse(it.first).filter { x -> !x.playlist } }
        }
        return hasVideos() || albums != null || songs != null
    }

    /** Runs on a background thread: the signed-in user's own lists. Throws a short reason when nothing usable came back. */
    private fun fetchPersonal() {
        when (kind) {
            0 -> {
                val j = Innertube.browse(false, "FEwhat_to_watch")
                val l = Innertube.videos(j)
                if (l.isEmpty()) throw IllegalStateException(ctx.getString(R.string.feed_reason_empty))
                FeedSource.saveCache(ctx, "pyt", j.toString()); videos = l
            }
            1 -> {
                val j = Innertube.browse(true, "FEmusic_home")
                val sec = Innertube.musicSections(j)
                if (sec.isEmpty()) throw IllegalStateException(ctx.getString(R.string.feed_reason_empty))
                FeedSource.saveCache(ctx, "pmusic", j.toString()); sections = sec
            }
            else -> {
                var err: Exception? = null
                try {
                    val j = Innertube.browse(false, "FEchannels")
                    val c = Innertube.channels(j)
                    if (c.isNotEmpty()) { FeedSource.saveCache(ctx, "psubc", j.toString()); chans = c; scope.launch { if (rows.none { it is Row.Video }) show() } }
                } catch (e: Exception) { err = e }
                try {
                    val j = Innertube.browse(false, "FEsubscriptions")
                    val l = Innertube.videos(j)
                    if (l.isNotEmpty()) { FeedSource.saveCache(ctx, "psubv", j.toString()); videos = l }
                } catch (e: Exception) { if (err == null) err = e }
                if (chans.isEmpty() && videos.isEmpty()) throw err ?: IllegalStateException(ctx.getString(R.string.feed_reason_empty))
            }
        }
    }

    /** Runs on a background thread. The Music tab reads its two sections one after the other and shows each as it arrives. */
    private fun fetchFresh() {
        if (kind == 0) {
            // First the quick public search (about one request); yt-dlp's search only when that gives nothing.
            Innertube.anonSearch(seed())?.let { (l, raw) -> FeedSource.saveCache(ctx, key(0), raw); videos = l; return }
            val raw = FeedSource.fetchRaw(ctx, FeedSource.searchUrl(seed(), 20), 20)
            val list = FeedSource.parse(raw)
            if (list.isEmpty()) throw IllegalStateException("empty")
            FeedSource.saveCache(ctx, key(0), raw); videos = list
        } else {
            var err: Exception? = null
            // Albums and songs are read at the same time (before: one after the other).
            val albumJob = Thread {
                try {
                    val raw = FeedSource.fetchRaw(ctx, FeedSource.playlistSearchUrl(seed() + " album"), 12)
                    val l = FeedSource.parse(raw).filter { it.playlist }
                    if (l.isNotEmpty()) { FeedSource.saveCache(ctx, "music0", raw); albums = l }
                } catch (e: Exception) { if (err == null) err = e }
            }.apply { start() }
            try {
                val raw = FeedSource.fetchRaw(ctx, FeedSource.searchUrl(seed() + " official music video", 20), 20)
                val l = FeedSource.parse(raw).filter { !it.playlist }
                if (l.isNotEmpty()) { FeedSource.saveCache(ctx, "music1", raw); songs = l; scope.launch { show() } }
            } catch (e: Exception) { err = e }
            try { albumJob.join() } catch (_: Exception) {}
            if (albums == null && songs == null) throw err ?: IllegalStateException("empty")
        }
    }

    private fun pickChannel(c: Innertube.Chan) {
        if (chanSel == c.id) { chanSel = null; chanVideos = null; show(); return }
        chanSel = c.id; chanVideos = null; show()
        val id = c.id
        scope.launch {
            val list = try {
                withContext(Dispatchers.IO) { FeedSource.parse(FeedSource.fetchRaw(ctx, "https://www.youtube.com/channel/$id/videos", 20)) }
            } catch (_: Exception) { emptyList() }
            if (chanSel == id) { chanVideos = list; show() }
        }
    }

    /** Channel page use: shows the given list (null = loading) instead of a feed. */
    fun showList(list: List<FeedItem>?) {
        chanSel = null; note = null
        if (list == null) { rows.clear(); rows += Row.Msg(ctx.getString(R.string.feed_loading), null, null); rv.adapter?.notifyDataSetChanged(); return }
        videos = list
        if (list.isEmpty()) { rows.clear(); rows += Row.Msg(ctx.getString(R.string.feed_failed), null, null); rv.adapter?.notifyDataSetChanged(); return }
        show()
    }

    private fun openChannel(item: FeedItem) {
        if (item.channelId.isEmpty()) return
        ChannelPage.show(ctx, item.channelId, item.channel, item.avatar, onDownload, onPlaylist)
    }

    private fun show() {
        rows.clear()
        note?.let { rows += Row.Note(it, noteButton, noteAction) }
        when (kind) {
            0 -> videos.forEach { rows += Row.Video(it) }
            1 -> {
                val sec = sections
                if (personal && sec != null) {
                    for (s in sec) {
                        if (s.title.isNotEmpty()) rows += Row.Header(s.title)
                        if (s.items.all { it.list }) s.items.take(10).forEach { rows += Row.Line(it) } else rows += Row.Shelf(s.items)
                    }
                } else {
                    albums?.takeIf { it.isNotEmpty() }?.let { rows += Row.Header(ctx.getString(R.string.feed_albums)); rows += Row.Shelf(it) }
                    songs?.takeIf { it.isNotEmpty() }?.let { rows += Row.Header(ctx.getString(R.string.feed_songs)); it.forEach { s -> rows += Row.Line(s) } }
                }
            }
            else -> {
                if (chans.isNotEmpty()) rows += Row.Avatars(chans)
                if (chanSel == null) videos.forEach { rows += Row.Video(it) }
                else {
                    val cv = chanVideos
                    if (cv == null) rows += Row.Msg(ctx.getString(R.string.feed_loading), null, null)
                    else if (cv.isEmpty()) rows += Row.Msg(ctx.getString(R.string.feed_failed), null, null)
                    else cv.forEach { rows += Row.Video(it) }
                }
            }
        }
        rv.adapter?.notifyDataSetChanged()
        // Read the first three videos' info in the background (Wi-Fi only, setting on) so tapping one is quick.
        rows.asSequence().mapNotNull { (it as? Row.Video)?.item ?: (it as? Row.Line)?.item }
            .filter { !it.playlist && !it.list }.take(3).forEach { Prefetch.enqueue(ctx, it.url) }
    }

    // ---------------------------------------------------------------- cards

    private fun sub(item: FeedItem): String {
        val parts = ArrayList<String>()
        if (item.channel.isNotEmpty()) parts += item.channel
        if (item.views > 0) parts += ctx.getString(R.string.feed_views, FeedSource.compact(item.views))
        else if (item.viewsText.isNotEmpty()) parts += item.viewsText
        return parts.joinToString("  \u00b7  ")
    }

    private fun roundOutline(r: Float) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
    }

    private fun placeholder(r: Float) = GradientDrawable().apply { cornerRadius = r; setColor(0x22808080) }

    private fun dlIcon(): ImageView = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_download); setColorFilter(Ui.primaryText(ctx))
        setPadding(px(10), px(10), px(10), px(10))
        contentDescription = ctx.getString(R.string.download)
    }

    private class Holder(v: View) : RecyclerView.ViewHolder(v) {
        var thumb: ImageView? = null; var title: TextView? = null; var sub: TextView? = null
        var badge: TextView? = null; var avatar: ImageView? = null; var dl: View? = null; var btn: TextView? = null
        var shelf: RecyclerView? = null
    }

    private fun videoCard(): Holder {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tf = FrameLayout(ctx)
        val thumb = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; background = placeholder(px(14).toFloat())
            outlineProvider = roundOutline(px(14).toFloat()); clipToOutline = true
        }
        tf.addView(thumb, FrameLayout.LayoutParams(-1, -1))
        val badge = TextView(ctx).apply {
            textSize = 11.5f; paint.isFakeBoldText = true; setTextColor(0xFFFFFFFF.toInt())
            setPadding(px(6), px(2), px(6), px(2))
            background = GradientDrawable().apply { cornerRadius = px(6).toFloat(); setColor(0xB3000000.toInt()) }
        }
        tf.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(px(8), px(8), px(8), px(8)) })
        col.addView(tf, LinearLayout.LayoutParams(-1, 0).also { it.height = px(200) })
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val avatar = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
            clipToOutline = true
        }
        row.addView(avatar, LinearLayout.LayoutParams(px(40), px(40)).apply { marginEnd = px(12) })
        val tx = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(ctx).apply {
            textSize = 15f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        val sub = TextView(ctx).apply {
            textSize = 12.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.secondaryText(ctx))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        tx.addView(title); tx.addView(sub)
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        val dl = dlIcon()
        row.addView(dl, LinearLayout.LayoutParams(px(44), px(44)))
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        col.layoutParams = RecyclerView.LayoutParams(-1, -2)
        col.setPadding(px(14), px(8), px(10), px(14))
        return Holder(col).also { it.thumb = thumb; it.title = title; it.sub = sub; it.badge = badge; it.avatar = avatar; it.dl = dl }
    }

    private fun lineRow(): Holder {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(7), px(6), px(7)); layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        val thumb = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; background = placeholder(px(10).toFloat())
            outlineProvider = roundOutline(px(10).toFloat()); clipToOutline = true
        }
        row.addView(thumb, LinearLayout.LayoutParams(px(64), px(64)).apply { marginEnd = px(12) })
        val tx = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(ctx).apply {
            textSize = 15f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        val sub = TextView(ctx).apply {
            textSize = 12.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.secondaryText(ctx))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        tx.addView(title); tx.addView(sub)
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        val dl = dlIcon()
        row.addView(dl, LinearLayout.LayoutParams(px(44), px(44)))
        return Holder(row).also { it.thumb = thumb; it.title = title; it.sub = sub; it.dl = dl }
    }

    private fun headerRow(): Holder {
        val t = TextView(ctx).apply {
            textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx))
            setPadding(px(16), px(16), px(16), px(6)); layoutParams = RecyclerView.LayoutParams(-1, -2)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        return Holder(t).also { it.title = t }
    }

    private fun msgRow(): Holder {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(28), px(48), px(28), px(24)); layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        val t = TextView(ctx).apply { textSize = 15f; gravity = Gravity.CENTER; setTextColor(Ui.secondaryText(ctx)) }
        col.addView(t)
        val b = TextView(ctx).apply {
            textSize = 15f; paint.isFakeBoldText = true; setTextColor(Ui.ink(ctx)); gravity = Gravity.CENTER
            setPadding(px(24), px(12), px(24), px(12))
            background = GradientDrawable().apply { cornerRadius = px(26).toFloat(); setColor(Ui.gold(ctx)) }
        }
        col.addView(b, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(18) })
        return Holder(col).also { it.title = t; it.btn = b }
    }

    private fun shelfRow(): Holder {
        val inner = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
            overScrollMode = View.OVER_SCROLL_NEVER; clipToPadding = false
            setPadding(px(14), 0, px(14), 0); itemAnimator = null
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            // A shelf keeps its own sideways drags while it can still scroll that way; at its end the tab swipe takes over.
            var sx = 0f
            addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { sx = e.x; rv.parent?.requestDisallowInterceptTouchEvent(true) }
                        MotionEvent.ACTION_MOVE -> {
                            val dir = if (e.x < sx) 1 else -1
                            if (!rv.canScrollHorizontally(dir)) rv.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    return false
                }
            })
        }
        return Holder(inner).also { it.shelf = inner }
    }

    private fun noteRow(): Holder {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(8), px(14), px(8)); layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        val t = TextView(ctx).apply {
            textSize = 13f; setTextColor(Ui.secondaryText(ctx)); textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        val b = TextView(ctx).apply {
            textSize = 13.5f; paint.isFakeBoldText = true; setTextColor(Ui.ink(ctx)); gravity = Gravity.CENTER
            setPadding(px(16), px(8), px(16), px(8))
            background = GradientDrawable().apply { cornerRadius = px(20).toFloat(); setColor(Ui.gold(ctx)) }
        }
        row.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10) })
        return Holder(row).also { it.title = t; it.btn = b }
    }

    private fun avatarAdapter(list: List<Innertube.Chan>) = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = list.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int): Holder {
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = RecyclerView.LayoutParams(px(76), -2); setPadding(px(4), px(8), px(4), px(8))
            }
            val ring = FrameLayout(ctx)
            val img = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; background = placeholder(px(26).toFloat())
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
                clipToOutline = true
            }
            ring.addView(img, FrameLayout.LayoutParams(px(52), px(52), Gravity.CENTER))
            col.addView(ring, LinearLayout.LayoutParams(px(60), px(60)))
            val name = TextView(ctx).apply {
                textSize = 11.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER
                setTextColor(Ui.secondaryText(ctx))
            }
            col.addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4) })
            return Holder(col).also { it.thumb = img; it.title = name; it.dl = ring }
        }
        override fun onBindViewHolder(h: Holder, i: Int) {
            val c = list[i]
            h.title?.text = c.title
            Img.load(h.thumb!!, c.avatar, 120)
            val on = chanSel == c.id
            h.dl?.background = if (on) GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(px(2), Ui.gold(ctx)) } else null
            h.itemView.setOnClickListener { pickChannel(c) }
        }
    }

    private fun cardAdapter(items: List<FeedItem>) = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int): Holder {
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; layoutParams = RecyclerView.LayoutParams(px(160), -2)
                setPadding(0, 0, px(12), 0)
            }
            val thumb = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; background = placeholder(px(12).toFloat())
                outlineProvider = roundOutline(px(12).toFloat()); clipToOutline = true
            }
            col.addView(thumb, LinearLayout.LayoutParams(px(148), px(148)))
            val title = TextView(ctx).apply {
                textSize = 14f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            col.addView(title, LinearLayout.LayoutParams(px(148), -2).apply { topMargin = px(8) })
            val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val sub = TextView(ctx).apply {
                textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.secondaryText(ctx))
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            bottom.addView(sub, LinearLayout.LayoutParams(0, -2, 1f))
            val dl = dlIcon()
            bottom.addView(dl, LinearLayout.LayoutParams(px(40), px(40)))
            col.addView(bottom, LinearLayout.LayoutParams(px(148), -2))
            return Holder(col).also { it.thumb = thumb; it.title = title; it.sub = sub; it.dl = dl }
        }
        override fun onBindViewHolder(h: Holder, i: Int) {
            val item = items[i]
            h.title?.text = item.title
            h.sub?.text = item.channel
            Img.load(h.thumb!!, item.thumb, 400)
            val go = View.OnClickListener { if (item.playlist) onPlaylist(item) else onDownload(item) }
            h.itemView.setOnClickListener(go); h.dl?.setOnClickListener(go)
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Video -> 0; is Row.Header -> 1; is Row.Shelf -> 2; is Row.Line -> 3; is Row.Msg -> 4; is Row.Note -> 5; is Row.Avatars -> 6
        }
        override fun onCreateViewHolder(p: ViewGroup, t: Int): Holder = when (t) {
            0 -> videoCard(); 1 -> headerRow(); 2, 6 -> shelfRow(); 3 -> lineRow(); 5 -> noteRow(); else -> msgRow()
        }
        override fun onBindViewHolder(h: Holder, pos: Int) {
            when (val r = rows[pos]) {
                is Row.Video -> {
                    val item = r.item
                    h.title?.text = item.title; h.sub?.text = sub(item)
                    h.badge?.text = Search.formatDuration(item.durationSec); h.badge?.visibility = if (item.durationSec > 0) View.VISIBLE else View.GONE
                    // Only the channel's real picture; no letter placeholder when there is none.
                    h.avatar?.visibility = if (item.avatar != null) View.VISIBLE else View.GONE
                    h.avatar?.let { Img.load(it, item.avatar, 100) }
                    Img.load(h.thumb!!, item.thumb, 720)
                    val go = View.OnClickListener { if (item.playlist) onPlaylist(item) else onDownload(item) }
                    val open = View.OnClickListener { if (item.playlist) onPlaylist(item) else (onOpen ?: onDownload).invoke(item) }
                    h.itemView.setOnClickListener(open); h.dl?.setOnClickListener(go)
                    // Channel picture and channel name open that channel's page.
                    val toChan = if (item.channelId.isNotEmpty()) View.OnClickListener { openChannel(item) } else null
                    h.avatar?.setOnClickListener(toChan); h.avatar?.isClickable = toChan != null
                    h.sub?.setOnClickListener(toChan); h.sub?.isClickable = toChan != null
                    // Finger down: start reading this video's info a moment before the tap completes.
                    h.itemView.setOnTouchListener { _, ev ->
                        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && !item.playlist) Prefetch.enqueue(ctx, item.url)
                        false
                    }
                }
                is Row.Header -> h.title?.text = r.text
                is Row.Shelf -> h.shelf?.adapter = cardAdapter(r.items)
                is Row.Line -> {
                    val item = r.item
                    h.title?.text = item.title; h.sub?.text = sub(item)
                    Img.load(h.thumb!!, item.thumb, 200)
                    val go = View.OnClickListener { onDownload(item) }
                    h.itemView.setOnClickListener(go); h.dl?.setOnClickListener(go)
                }
                is Row.Avatars -> h.shelf?.adapter = avatarAdapter(r.chans)
                is Row.Note -> {
                    h.title?.text = r.text
                    h.btn?.visibility = if (r.button == null) View.GONE else View.VISIBLE
                    h.btn?.text = r.button
                    h.btn?.setOnClickListener { r.action?.invoke() }
                }
                is Row.Msg -> {
                    h.title?.text = r.text
                    h.btn?.visibility = if (r.button == null) View.GONE else View.VISIBLE
                    h.btn?.text = r.button
                    h.btn?.setOnClickListener { r.action?.invoke() }
                }
            }
        }
    }
}

/** The inner tabs of the Download page: Search | YouTube | Music | Subscriptions, with a gold underline.
 *  Sideways swipes move between them; at the first/last one the main page swipe takes over. */
class DownloadTabs(
    private val ctx: Context,
    onDownload: (String) -> Unit,
    private val onPlaylist: (String) -> Unit,
    private val onSignIn: () -> Unit,
    onOpen: ((FeedItem) -> Unit)? = null,
) {
    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private lateinit var inner: PagerHost
    private val feeds = listOf(
        FeedView(ctx, 0, { onDownload(it.url) }, { onPlaylist(it.url) }, onSignIn, onOpen),
        FeedView(ctx, 1, { onDownload(it.url) }, { onPlaylist(it.url) }, onSignIn),
        FeedView(ctx, 2, { onDownload(it.url) }, { onPlaylist(it.url) }, onSignIn, onOpen),
    )
    private val labels = listOf(R.string.dl_tab_search, R.string.dl_tab_youtube, R.string.dl_tab_music, R.string.dl_tab_sub)
    private val tabViews = ArrayList<TextView>()
    private lateinit var indicator: View
    private var selected = 0

    fun hasNeighbor(p: Int): Boolean = inner.hasNeighbor(p)
    fun destroy() { feeds.forEach { it.destroy() } }
    /** After sign-in, sign-out or the Settings switch: every personal tab reads again when it is next shown. */
    fun refreshPersonal() {
        feeds.forEach { it.reset() }
        if (selected > 0) feeds[selected - 1].ensureLoaded(true)
    }

    fun attach(page: LinearLayout, scroll: View) {
        page.removeView(scroll)
        val strip = FrameLayout(ctx)
        val tabs = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        labels.forEachIndexed { i, r ->
            val t = TextView(ctx).apply {
                text = ctx.getString(r); textSize = 15f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
                setPadding(px(4), px(12), px(4), px(14)); isClickable = true
                setOnClickListener { if (selected == i) feeds.getOrNull(i - 1)?.ensureLoaded(true) else select(i, false) }
            }
            tabViews += t
            tabs.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        strip.addView(tabs, FrameLayout.LayoutParams(-1, -2))
        indicator = View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = px(2).toFloat(); setColor(Ui.gold(ctx)) }
        }
        strip.addView(indicator, FrameLayout.LayoutParams(px(28), px(3), Gravity.LEFT or Gravity.BOTTOM))
        page.addView(strip, 0, LinearLayout.LayoutParams(-1, -2))
        inner = PagerHost(ctx, null).apply {
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            feeds.forEach { f -> addView(f.root, FrameLayout.LayoutParams(-1, -1).also { }); f.root.visibility = View.GONE }
            pages = listOf(scroll) + feeds.map { it.root }
            current = 0
            onSettle = { idx -> select(idx, true) }
        }
        page.addView(inner, LinearLayout.LayoutParams(-1, 0, 1f))
        strip.post { paintTabs(false) }
    }

    fun select(i: Int, fromPager: Boolean) {
        if (!fromPager && i != selected) {
            val old = inner.pages[inner.current]; val nw = inner.pages[i]
            old.visibility = View.GONE; nw.visibility = View.VISIBLE
            nw.alpha = 0f; nw.animate().alpha(1f).setDuration(180).start()
        }
        selected = i; inner.current = i
        paintTabs(true)
        // Reading a feed waits until the tab is shown, so opening the app and swiping stay light.
        if (i > 0) feeds[i - 1].ensureLoaded()
    }

    private fun paintTabs(animate: Boolean) {
        tabViews.forEachIndexed { i, t -> t.setTextColor(if (i == selected) Ui.gold(ctx) else Ui.secondaryText(ctx)) }
        val t = tabViews[selected]
        if (t.width == 0) { t.post { paintTabs(false) }; return }
        val x = (t.left + (t.width - px(28)) / 2).toFloat()
        if (animate) indicator.animate().translationX(x).setDuration(200).start() else indicator.translationX = x
    }
}
