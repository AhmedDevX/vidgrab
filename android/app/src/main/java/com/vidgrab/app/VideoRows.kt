package com.vidgrab.app

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The row list shared by the channel page and the playlist page, in the reference app's layout: a 16:9 picture
 *  on the left with the length at its bottom right, a two-line title, a grey line under it and a download arrow at
 *  the row's bottom right. A playlist row adds a dark strip on the picture with its video count, and the row that is
 *  playing is marked with a dot and an equaliser on the picture. */
class VideoRows(
    private val ctx: Context,
    private val onOpen: (FeedItem) -> Unit,
    private val onDownload: (FeedItem) -> Unit,
    private val onPlaylistOpen: ((FeedItem) -> Unit)? = null,
) {
    sealed class Row {
        class Video(val item: FeedItem) : Row()
        class Playlist(val item: FeedItem) : Row()
        class Featured(val item: FeedItem) : Row()
        class Header(val text: String) : Row()
        class Note(val text: String) : Row()
        /** Grey placeholder rows while a list is being read, so the page appears at once. */
        object Skeleton : Row()
    }

    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private val rows = ArrayList<Row>()
    private var playing: String? = null
    private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    val root = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipToPadding = false
        addView(col, LinearLayout.LayoutParams(-1, -2))
    }

    fun show(list: List<Row>) {
        val wasSkeleton = rows.isNotEmpty() && rows[0] is Row.Skeleton
        rows.clear(); rows.addAll(list)
        // Placeholder to content is a handover, not a jump: the skeletons fade out under the real rows.
        if (wasSkeleton && list.isNotEmpty() && list[0] !is Row.Skeleton) crossFade() else paint()
    }

    /** Fades the skeleton rows out while the real rows fade in on top of them. */
    private fun crossFade() {
        val old = ArrayList<View>()
        for (i in 0 until col.childCount) old.add(col.getChildAt(i))
        for (v in old) v.animate().alpha(0f).setDuration(200).start()
        lazyPics.clear()
        for (r in rows) {
            val v = build(r)
            v.alpha = 0f
            col.addView(v)
            v.animate().alpha(1f).setDuration(260).setStartDelay(80).start()
        }
        col.postDelayed({ for (v in old) col.removeView(v) }, 300)
        scheduleLoad()
    }

    /** Adds rows at the end without rebuilding the ones already on screen (used while a list is still arriving). */
    fun append(list: List<Row>) {
        if (list.isEmpty()) return
        if (rows.size == 1 && rows[0] is Row.Skeleton) { show(list); return }
        rows.addAll(list)
        for (r in list) col.addView(build(r))
        scheduleLoad()
    }

    // Pictures load only for rows near the screen, as the list is scrolled, instead of all of a 200-row list at once
    // (those queued up and the rows on screen waited behind the ones far below).
    private class LazyPic(val pic: ImageView, val url: String?, val w: Int, var done: Boolean = false)
    private val lazyPics = ArrayList<LazyPic>()
    private val scrollListener = android.view.ViewTreeObserver.OnScrollChangedListener { loadVisible() }

    init {
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                try { v.viewTreeObserver.addOnScrollChangedListener(scrollListener) } catch (_: Exception) {}
                scheduleLoad()
            }
            override fun onViewDetachedFromWindow(v: View) {
                try { v.viewTreeObserver.removeOnScrollChangedListener(scrollListener) } catch (_: Exception) {}
            }
        })
    }

    private fun lazyThumb(pic: ImageView, url: String?, w: Int) { lazyPics.add(LazyPic(pic, url, w)) }

    private fun scheduleLoad() { root.post { loadVisible() } }

    private fun loadVisible() {
        val h = ctx.resources.displayMetrics.heightPixels
        val loc = IntArray(2)
        for (l in lazyPics) {
            if (l.done || !l.pic.isAttachedToWindow) continue
            l.pic.getLocationOnScreen(loc)
            if (loc[1] < h * 2 && loc[1] > -h) { l.done = true; Img.load(l.pic, l.url, l.w) }
        }
    }

    /** Marks the row whose video is playing in the page's own player (null clears it). */
    fun setPlaying(url: String?) {
        if (playing == url) return
        playing = url; paint()
    }

    fun scrollTop() { try { root.scrollTo(0, 0) } catch (_: Exception) {} }

    private fun build(r: Row): View = when (r) {
        is Row.Video -> videoRow(r.item)
        is Row.Playlist -> playlistRow(r.item)
        is Row.Featured -> featuredRow(r.item)
        is Row.Header -> headerRow(r.text)
        is Row.Note -> noteRow(r.text)
        is Row.Skeleton -> skeletonRow()
    }

    private fun paint() {
        col.removeAllViews()
        lazyPics.clear()
        for (r in rows) col.addView(build(r))
        scheduleLoad()
    }

    private fun round(bg: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = radius.toFloat(); setColor(bg)
    }

    /** A loading block that breathes instead of sitting still. */
    private fun shimmer(radius: Int): com.vidgrab.app.motion.ShimmerDrawable =
        com.vidgrab.app.motion.ShimmerDrawable(radius.toFloat(), Ui.surface(ctx), 0x33FFFFFF).apply { start() }

    private fun corner(box: FrameLayout, radius: Int) {
        box.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, radius.toFloat()) }
        }
        box.clipToOutline = true
    }

    /** The 16:9 picture with its length badge; [playlist] adds the dark strip with the count. */
    private fun thumb(item: FeedItem, width: Int, playlist: Boolean): FrameLayout {
        val box = FrameLayout(ctx).apply { background = round(Ui.surfaceSoft(ctx), px(10)) }
        corner(box, px(10))
        val pic = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(pic, FrameLayout.LayoutParams(-1, -1))
        lazyThumb(pic, item.thumb, width.coerceAtLeast(200))
        if (playlist) {
            // Dark strip on the right of the picture: how many videos it holds, and a list mark.
            val strip = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setBackgroundColor(0xB3000000.toInt())
                setPadding(px(2), px(5), px(2), px(5))
            }
            strip.addView(TextView(ctx).apply {
                text = if (item.views > 0) FeedSource.compact(item.views) else ""
                textSize = 10f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER
            })
            strip.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_note); setColorFilter(0xFFFFFFFF.toInt())
                setPadding(px(3), px(5), px(3), 0)
            }, LinearLayout.LayoutParams(px(15), px(17)))
            box.addView(strip, FrameLayout.LayoutParams(px(24), -1, Gravity.END))
        } else if (item.durationSec > 0) {
            box.addView(TextView(ctx).apply {
                text = Search.formatDuration(item.durationSec)
                textSize = 10.5f; setTextColor(0xFFFFFFFF.toInt())
                setBackground(round(0xCC000000.toInt(), px(4)))
                setPadding(px(5), px(1), px(5), px(2))
            }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(5), px(5)) })
        }
        if (playing != null && playing == item.url) {
            // Equaliser mark on the picture of the row that is playing.
            box.addView(TextView(ctx).apply {
                text = "\u266B"; textSize = 11f; setTextColor(android.graphics.Color.BLACK)
                setBackground(round(Ui.gold(ctx), px(4)))
                setPadding(px(5), px(1), px(5), px(2))
            }, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.TOP).apply { setMargins(px(5), px(5), 0, 0) })
        }
        return box
    }

    private fun arrow(on: () -> Unit): ImageView = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_download); setColorFilter(Ui.primaryText(ctx))
        setPadding(px(8), px(8), px(8), px(8))
        contentDescription = ctx.getString(R.string.watch_download)
        isClickable = true; isFocusable = true
        setOnClickListener { on() }
    }

    /** One video row: picture, title, grey line, download arrow at the bottom right. */
    private fun videoRow(item: FeedItem): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(12), px(7), px(8), px(7))
            isClickable = true; isFocusable = true
            background = if (playing == item.url) round(Ui.alpha(Ui.gold(ctx), 0x1F), px(12)) else null
            setOnClickListener { onOpen(item) }
        }
        val tw = px(140)
        row.addView(thumb(item, tw, false), LinearLayout.LayoutParams(tw, tw * 9 / 16).apply { topMargin = px(2) })
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), 0, px(4), 0) }
        c.addView(TextView(ctx).apply {
            text = item.title; textSize = 13.5f; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Ui.primaryText(ctx)); setLineSpacing(0f, 1.05f)
        })
        val meta = ArrayList<String>()
        if (item.durationSec > 0) meta += Search.formatDuration(item.durationSec)
        if (item.views > 0) meta += ctx.getString(R.string.feed_views, FeedSource.compact(item.views))
        else if (item.viewsText.isNotEmpty()) meta += item.viewsText
        if (meta.isNotEmpty()) c.addView(TextView(ctx).apply {
            text = meta.joinToString("  \u00B7  "); textSize = 11.5f
            setTextColor(Ui.secondaryText(ctx)); maxLines = 1
            setPadding(0, px(4), 0, 0)
        })
        row.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(arrow { onDownload(item) }, LinearLayout.LayoutParams(px(38), px(38)).apply { gravity = Gravity.BOTTOM })
        return row
    }

    /** A playlist row: the same picture with the count strip, the name, "Playlist" in grey, download arrow. */
    private fun playlistRow(item: FeedItem): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(12), px(7), px(8), px(7))
            isClickable = true; isFocusable = true
            setOnClickListener { (onPlaylistOpen ?: onOpen)(item) }
        }
        val tw = px(140)
        row.addView(thumb(item, tw, true), LinearLayout.LayoutParams(tw, tw * 9 / 16).apply { topMargin = px(2) })
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), 0, px(4), 0) }
        c.addView(TextView(ctx).apply {
            text = item.title; textSize = 13.5f; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
        })
        c.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.pl_page_title); textSize = 11.5f
            setTextColor(Ui.secondaryText(ctx)); setPadding(0, px(4), 0, 0)
        })
        row.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(arrow { onDownload(item) }, LinearLayout.LayoutParams(px(38), px(38)).apply { gravity = Gravity.BOTTOM })
        return row
    }

    /** The channel Home tab's one big video. */
    private fun featuredRow(item: FeedItem): View {
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(6), px(12), px(8))
            isClickable = true; isFocusable = true
            setOnClickListener { onOpen(item) }
        }
        val w = ctx.resources.displayMetrics.widthPixels - px(24)
        val box = FrameLayout(ctx).apply { background = round(Ui.surfaceSoft(ctx), px(12)) }
        corner(box, px(12))
        val pic = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(pic, FrameLayout.LayoutParams(-1, -1))
        lazyThumb(pic, item.thumb, 720)
        if (item.durationSec > 0) box.addView(TextView(ctx).apply {
            text = Search.formatDuration(item.durationSec); textSize = 11f; setTextColor(0xFFFFFFFF.toInt())
            setBackground(round(0xCC000000.toInt(), px(4))); setPadding(px(5), px(1), px(5), px(2))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(6), px(6)) })
        c.addView(box, LinearLayout.LayoutParams(-1, w * 9 / 16))
        c.addView(TextView(ctx).apply {
            text = item.title; textSize = 14.5f; paint.isFakeBoldText = true; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
            setPadding(px(2), px(8), px(2), 0)
        })
        val meta = ArrayList<String>()
        if (item.durationSec > 0) meta += Search.formatDuration(item.durationSec)
        if (item.views > 0) meta += ctx.getString(R.string.feed_views, FeedSource.compact(item.views))
        if (meta.isNotEmpty()) c.addView(TextView(ctx).apply {
            text = meta.joinToString("  \u00B7  "); textSize = 11.5f; setTextColor(Ui.secondaryText(ctx))
            setPadding(px(2), px(4), px(2), 0)
        })
        return c
    }

    private fun headerRow(text: String): View = TextView(ctx).apply {
        this.text = text; textSize = 15f; paint.isFakeBoldText = true
        setTextColor(Ui.primaryText(ctx))
        setPadding(px(14), px(14), px(14), px(6))
    }

    /** One grey placeholder row: a picture block, two lines, a download-arrow block. */
    private fun skeletonRow(): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(12), px(7), px(8), px(7))
        }
        val tw = px(140)
        row.addView(View(ctx).apply { background = shimmer(px(10)) }, LinearLayout.LayoutParams(tw, tw * 9 / 16))
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(6), px(4), 0) }
        c.addView(View(ctx).apply { background = shimmer(px(4)) }, LinearLayout.LayoutParams(-1, px(11)))
        c.addView(View(ctx).apply { background = shimmer(px(4)) }, LinearLayout.LayoutParams(px(90), px(11)).apply { topMargin = px(8) })
        row.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    private fun noteRow(text: String): View = TextView(ctx).apply {
        this.text = text; textSize = 13f; setTextColor(Ui.secondaryText(ctx))
        gravity = Gravity.CENTER; setPadding(px(20), px(30), px(20), px(30))
    }
}
