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
    private val TABS = listOf(R.string.chan_videos to "videos", R.string.chan_shorts to "shorts", R.string.chan_playlists to "playlists")

    fun show(ctx: Context, channelId: String, name: String, avatar: String?, onDownload: (FeedItem) -> Unit, onPlaylist: (FeedItem) -> Unit) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        // Downloading from this page closes it so the quality sheet and the download page are in view.
        val feed = FeedView(ctx, 0, { dlg.dismiss(); onDownload(it) }, { dlg.dismiss(); onPlaylist(it) }, {},
            onOpen = { item -> WatchPage.show(ctx, item, { dlg.dismiss(); onDownload(it) }) })
        val cache = HashMap<String, List<FeedItem>>()
        var sel = 0
        val tabViews = ArrayList<TextView>()
        fun paint() = tabViews.forEachIndexed { i, t ->
            t.setTextColor(if (i == sel) Ui.gold(ctx) else Ui.secondaryText(ctx))
        }
        fun load(i: Int) {
            sel = i; paint()
            val key = TABS[i].second
            cache[key]?.let { feed.showList(it); return }
            feed.showList(null)
            scope.launch {
                val list = try {
                    withContext(Dispatchers.IO) {
                        // Videos and Shorts: the quick public channel call first; yt-dlp when it gives nothing (and for Playlists).
                        (if (key == "videos") Innertube.anonChannel(channelId, "EgZ2aWRlb3PyBgQKAjoA")
                         else if (key == "shorts") Innertube.anonChannel(channelId, "EgZzaG9ydHPyBgUKA5oBAA%3D%3D") else null)
                            ?: FeedSource.parse(FeedSource.fetchRaw(ctx, "https://www.youtube.com/channel/$channelId/$key", 30))
                    }
                } catch (_: Exception) { emptyList() }
                if (list.isNotEmpty()) cache[key] = list
                if (sel == i) feed.showList(list)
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
            addView(feed.root, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dlg.setContentView(col)
        dlg.setOnDismissListener { scope.cancel(); feed.destroy() }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.show()
        load(0)
    }
}
