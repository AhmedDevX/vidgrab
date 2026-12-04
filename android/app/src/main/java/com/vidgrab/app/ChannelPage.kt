package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A channel page in the reference app's layout: back arrow and channel name, a sideways-scrolling strip of plain text
 *  tabs with a short underline under the active one, and the videos as rows (picture, title, grey line, download
 *  arrow). Tabs we have a data source for are shown: Home, Videos, Shorts, Live and Playlists. */
object ChannelPage {
    private val memo = java.util.concurrent.ConcurrentHashMap<String, List<FeedItem>>()
    /** Channel tab parameters for the public request, plain base64 text (not percent-encoded). */
    private val PARAMS = mapOf("videos" to "EgZ2aWRlb3PyBgQKAjoA", "shorts" to "EgZzaG9ydHPyBgUKA5oBAA==", "playlists" to "EglwbGF5bGlzdHPyBgQKAkIA")
    private val TABS = listOf(
        R.string.chan_home to "home",
        R.string.chan_videos to "videos",
        R.string.chan_shorts to "shorts",
        R.string.chan_live to "live",
        R.string.chan_playlists to "playlists",
    )

    fun show(
        ctx: Context,
        channelId: String,
        name: String,
        avatar: String?,
        onDownload: (FeedItem) -> Unit,
        onPlaylist: (FeedItem) -> Unit,
        onPlaylistDownload: ((FeedItem) -> Unit)? = null,
    ) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val gold = Ui.gold(ctx)
        val rows = VideoRows(
            ctx,
            onOpen = { item -> WatchPage.show(ctx, item, { onDownload(it) }) },
            onDownload = { item -> if (item.playlist) (onPlaylistDownload ?: onPlaylist)(item) else onDownload(item) },
            onPlaylistOpen = { item -> onPlaylist(item) },
        )
        val cache = HashMap<String, List<FeedItem>>()
        var sel = 0
        lateinit var load: (Int) -> Unit

        // ---- top bar: back arrow and the channel's name, nothing else
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(8), px(16), px(2))
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10))
            contentDescription = ctx.getString(android.R.string.cancel)
            setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(px(46), px(46)))
        if (avatar != null) {
            val pic = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
                clipToOutline = true
            }
            Img.load(pic, avatar, 160)
            head.addView(pic, LinearLayout.LayoutParams(px(34), px(34)).apply { marginEnd = px(10) })
        }
        head.addView(TextView(ctx).apply {
            text = name; textSize = 17.5f; paint.isFakeBoldText = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
        }, LinearLayout.LayoutParams(0, -2, 1f))

        // ---- tab strip: plain words that run off the edge, a short gold line under the active one
        val tabRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val tabViews = ArrayList<TextView>()
        val underlines = ArrayList<View>()
        val strip = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            addView(tabRow)
        }
        TABS.forEachIndexed { i, (r, _) ->
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                setPadding(px(11), px(9), px(11), 0)
                setOnClickListener { if (sel != i) load(i) }
            }
            val t = TextView(ctx).apply {
                text = ctx.getString(r); textSize = 15f; paint.isFakeBoldText = true
                setTextColor(Ui.secondaryText(ctx))
                // one line, never wrapped or clipped: the width is the measured width of the whole word
                maxLines = 1; setHorizontallyScrolling(true); ellipsize = null; includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(Math.ceil(paint.measureText(text.toString()).toDouble()).toInt() + px(4), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val line = View(ctx).apply {
                background = GradientDrawable().apply { cornerRadius = px(2).toFloat(); setColor(gold) }
                visibility = View.INVISIBLE
            }
            cell.addView(t)
            cell.addView(line, LinearLayout.LayoutParams(px(20), px(2)).apply { topMargin = px(7) })
            tabViews += t; underlines += line
            tabRow.addView(cell)
        }
        fun paint() {
            tabViews.forEachIndexed { i, t ->
                t.setTextColor(if (i == sel) Ui.primaryText(ctx) else Ui.secondaryText(ctx))
                underlines[i].visibility = if (i == sel) View.VISIBLE else View.INVISIBLE
            }
        }

        // ---- one tab's videos: the quick public request first, yt-dlp only when that gives nothing
        fun fetchTab(key: String): List<FeedItem> {
            memo[channelId + key]?.let { return it }
            val quick = if (key in PARAMS) Innertube.anonChannel(channelId, PARAMS.getValue(key), key) else null
            val path = when (key) {
                "home" -> "featured"
                "live" -> "streams"
                else -> key
            }
            val list = quick ?: FeedSource.parse(FeedSource.fetchRaw(ctx, "https://www.youtube.com/channel/$channelId/$path", 30))
            if (list.isNotEmpty()) memo[channelId + key] = list
            return list
        }

        fun rowsFor(key: String, list: List<FeedItem>): List<VideoRows.Row> = when {
            list.isEmpty() -> listOf(VideoRows.Row.Note(
                ctx.getString(if (key == "live") R.string.chan_live_empty else R.string.chan_none)))
            key == "playlists" -> list.map { VideoRows.Row.Playlist(it) }
            key == "home" -> {
                val out = ArrayList<VideoRows.Row>()
                out += VideoRows.Row.Featured(list.first())
                if (list.size > 1) {
                    out += VideoRows.Row.Header(ctx.getString(R.string.chan_for_you))
                    list.drop(1).forEach { out += VideoRows.Row.Video(it) }
                }
                out
            }
            else -> list.map { VideoRows.Row.Video(it) }
        }

        load = { i ->
            sel = i; paint()
            val key = TABS[i].second
            val ready = cache[key] ?: memo[channelId + key]?.also { cache[key] = it }
            if (ready != null) {
                rows.show(rowsFor(key, ready)); rows.scrollTop()
            } else {
            rows.show(listOf(VideoRows.Row.Skeleton))
            scope.launch {
                val list = try { withContext(Dispatchers.IO) { fetchTab(key) } } catch (_: Exception) { emptyList() }
                if (list.isNotEmpty()) cache[key] = list
                if (sel == i) { rows.show(rowsFor(key, list)); rows.scrollTop() }
                // Once the first tab is on screen the others are read quietly, so a swipe finds them ready.
                if (i == 0) for (k in listOf("videos", "shorts", "playlists")) scope.launch {
                    try { withContext(Dispatchers.IO) { fetchTab(k) }.let { if (it.isNotEmpty()) cache[k] = it } } catch (_: Exception) {}
                }
            }
            }
        }

        val page = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background(ctx)
            fitsSystemWindows = true
            addView(head)
            addView(strip, LinearLayout.LayoutParams(-1, -2))
            addView(SwipeFrame(ctx) { dir -> val n = sel + dir; if (n in TABS.indices) load(n) }.apply {
                addView(rows.root, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dlg.setContentView(page)
        dlg.setOnDismissListener { scope.cancel() }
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
