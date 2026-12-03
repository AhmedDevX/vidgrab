package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A playlist page: the playlist's name and cover, a Download all button, and its videos as cards, each one
 *  playable or downloadable on its own. Opened from a channel's Playlists tab, from search results and from
 *  the Music tab's album cards. Reading it is one flat yt-dlp request, kept in memory so reopening is instant. */
object PlaylistPage {
    private val memo = java.util.concurrent.ConcurrentHashMap<String, List<FeedItem>>()

    private fun read(ctx: Context, url: String): List<FeedItem> {
        memo[url]?.let { return it }
        val raw = FeedSource.fetchRaw(ctx, url, 200)
        val list = FeedSource.parse(raw).filter { it.url != url }
        if (list.isNotEmpty()) memo[url] = list
        return list
    }

    fun show(
        ctx: Context,
        url: String,
        name: String,
        thumb: String?,
        onDownload: (FeedItem) -> Unit,
        onOpen: ((FeedItem) -> Unit)? = null,
        onDownloadAll: ((List<FeedItem>) -> Unit)? = null,
    ) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var items: List<FeedItem> = emptyList()
        val feed = FeedView(ctx, 2, { onDownload(it) }, { inner -> show(ctx, inner.url, inner.title, inner.thumb, onDownload, onOpen, onDownloadAll) }, {},
            onOpen = { item -> onOpen?.invoke(item) ?: WatchPage.show(ctx, item, { onDownload(it) }) })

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
        val cover = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, px(10).toFloat()) } }
            clipToOutline = true
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(10).toFloat(); setColor(0x1AFFFFFF) }
        }
        if (thumb != null) {
            Img.load(cover, thumb, 300)
            head.addView(cover, LinearLayout.LayoutParams(px(52), px(52)).apply { marginStart = px(4); marginEnd = px(12) })
        }
        val titleView = TextView(ctx).apply {
            text = if (name.isBlank()) ctx.getString(R.string.pl_page_title) else name
            textSize = 19f; paint.isFakeBoldText = true; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
        }
        val countView = TextView(ctx).apply { textSize = 12.5f; setTextColor(Ui.secondaryText(ctx)) }
        head.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView); addView(countView, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(3) })
        }, LinearLayout.LayoutParams(0, -2, 1f))

        // One button for the whole list; the per-video download icon stays on every card.
        val all = TextView(ctx).apply {
            text = ctx.getString(R.string.pl_page_all); textSize = 15f; gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.BLACK)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(24).toFloat(); setColor(Ui.gold(ctx)) }
            isClickable = true
            visibility = View.GONE
            setOnClickListener { if (items.isNotEmpty()) onDownloadAll?.invoke(items) }
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background(ctx)
            fitsSystemWindows = true
            addView(head)
            addView(all, LinearLayout.LayoutParams(-1, px(46)).apply { setMargins(px(16), px(4), px(16), px(10)) })
            addView(feed.root, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dlg.setContentView(col)
        dlg.setOnDismissListener { scope.cancel(); feed.destroy() }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.show()

        feed.showList(null)
        scope.launch {
            val list = try { withContext(Dispatchers.IO) { read(ctx, url) } } catch (_: Exception) { emptyList() }
            items = list
            if (list.isEmpty()) {
                feed.showList(emptyList())
                countView.text = ctx.getString(R.string.pl_page_empty)
            } else {
                countView.text = ctx.getString(R.string.pl_page_count, list.size)
                all.visibility = if (onDownloadAll != null) View.VISIBLE else View.GONE
                feed.showList(list)
            }
        }
    }
}
