package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A full-screen channel page: picture and name on top, then Videos | Shorts | Playlists read with yt-dlp
 *  from the channel's own address. Cards download (or open a playlist) like everywhere else. */
object ChannelPage {
    private val memo = java.util.concurrent.ConcurrentHashMap<String, List<FeedItem>>()
    /** Channel tab parameters for the public request, plain base64 text (not percent-encoded). */
    private val PARAMS = mapOf("videos" to "EgZ2aWRlb3PyBgQKAjoA", "shorts" to "EgZzaG9ydHPyBgUKA5oBAA==", "playlists" to "EglwbGF5bGlzdHPyBgQKAkIA")
    private val TABS = listOf(R.string.chan_videos to "videos", R.string.chan_shorts to "shorts", R.string.chan_playlists to "playlists")

    fun show(ctx: Context, channelId: String, name: String, avatar: String?, onDownload: (FeedItem) -> Unit, onPlaylist: (FeedItem) -> Unit) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        // Downloading from this page closes it so the quality sheet and the download page are in view.
        val feed = FeedView(ctx, 0, { onDownload(it) }, { dlg.dismiss(); onPlaylist(it) }, {},
            onOpen = { item -> WatchPage.show(ctx, item, { onDownload(it) }) })
        val cache = HashMap<String, List<FeedItem>>()
        var sel = 0
        val tabViews = ArrayList<TextView>()
        fun paint() = tabViews.forEachIndexed { i, t ->
            t.setTextColor(if (i == sel) Ui.gold(ctx) else Ui.secondaryText(ctx))
        }
        // Read one tab: the quick public request first (Videos, Shorts and Playlists), yt-dlp only when that gives nothing.
        fun fetchTab(key: String): List<FeedItem> {
            memo[channelId + key]?.let { return it }
            val quick = Innertube.anonChannel(channelId, PARAMS.getValue(key), key)
            val list = quick ?: FeedSource.parse(FeedSource.fetchRaw(ctx, "https://www.youtube.com/channel/$channelId/$key", 30))
            if (list.isNotEmpty()) memo[channelId + key] = list
            return list
        }
        fun load(i: Int) {
            sel = i; paint()
            val key = TABS[i].second
            cache[key]?.let { feed.showList(it); return }
            memo[channelId + key]?.let { cache[key] = it; feed.showList(it); return }
            feed.showList(null)
            scope.launch {
                val list = try { withContext(Dispatchers.IO) { fetchTab(key) } } catch (_: Exception) { emptyList() }
                if (list.isNotEmpty()) cache[key] = list
                if (sel == i) feed.showList(list)
                // Once the first tab is on screen, the other two are read quietly so a swipe or tap finds them ready.
                if (i == 0) for (k in listOf("shorts", "playlists")) scope.launch {
                    try { withContext(Dispatchers.IO) { fetchTab(k) }.let { if (it.isNotEmpty()) cache[k] = it } } catch (_: Exception) {}
                }
            }
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(10), px(16), px(6))
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10))
            contentDescription = ctx.getString(android.R.string.cancel)
            setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(px(48), px(48)))
        if (avatar != null) {
            val pic = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
                clipToOutline = true
            }
            Img.load(pic, avatar, 200)
            head.addView(pic, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(4); marginEnd = px(12) })
        }
        head.addView(TextView(ctx).apply {
            text = name; textSize = 19f; paint.isFakeBoldText = true; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val tabs = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        TABS.forEachIndexed { i, (r, _) ->
            val t = TextView(ctx).apply {
                text = ctx.getString(r); textSize = 15f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
                setPadding(px(4), px(12), px(4), px(12)); isClickable = true
                setOnClickListener { if (sel != i) load(i) }
            }
            tabViews += t
            tabs.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background(ctx)
            fitsSystemWindows = true
            addView(head); addView(tabs)
            addView(SwipeFrame(ctx) { dir -> val n = sel + dir; if (n in TABS.indices) load(n) }.apply { addView(feed.root, FrameLayout.LayoutParams(-1, -1)) },
                LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dlg.setContentView(col)
        dlg.setOnDismissListener { scope.cancel(); feed.destroy() }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.show()
        load(0)
    }
}

/** Wraps a list and turns a clear sideways swipe into a page change (+1 next tab, -1 previous), left to right aware. */
class SwipeFrame(ctx: Context, private val onSwipe: (Int) -> Unit) : FrameLayout(ctx) {
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private var x0 = 0f; private var y0 = 0f; private var dragging = false; private var done = false
    override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; dragging = false; done = false }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dx = e.x - x0; val dy = e.y - y0
                if (!dragging && Math.abs(dx) > slop * 3 && Math.abs(dx) > Math.abs(dy) * 2) dragging = true
            }
        }
        return dragging
    }
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_MOVE -> {
                val dx = e.x - x0
                if (!done && Math.abs(dx) > resources.displayMetrics.density * 80) {
                    done = true
                    val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
                    // Finger moving left = next tab in a left-to-right layout; the opposite in a right-to-left one.
                    onSwipe(if ((dx < 0) != rtl) 1 else -1)
                }
            }
        }
        return true
    }
}
