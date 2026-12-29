package com.vidgrab.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The seven mini-player shapes. One bar is built once from the pref and then re-bound every second,
 * so switching shape in Settings rebuilds it and nothing else changes.
 *
 * Every colour comes from [Skin.Pal], which comes from the song's cover, so the bar changes with the
 * track on all seven and reads correctly in both themes.
 */
class MiniBar(private val ctx: Context, val shape: Int) {

    data class State(
        val title: String,
        val art: Bitmap?,
        val playing: Boolean,
        val posMs: Long,
        val durMs: Long,
        val shuffle: Boolean,
        val pal: Skin.Pal
    )

    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()

    val root: View

    private var titleView: TextView? = null
    private var timeView: TextView? = null
    private var artView: ImageView? = null
    private var artBox: View? = null
    private var playView: ImageView? = null
    private var shufView: ImageView? = null
    private var wave: WaveView? = null
    private var progressFill: View? = null
    private var progressTrack: View? = null
    private var dial: DialView? = null
    private var plate: View? = null
    private var screen: View? = null
    private var lastPal: Skin.Pal? = null

    var onTap: (() -> Unit)? = null
    var onLongTap: (() -> Unit)? = null
    var onPlay: (() -> Unit)? = null
    var onShuffle: (() -> Unit)? = null

    init {
        root = when (shape) {
            0 -> classic()
            1 -> flatStrip()
            2 -> pill()
            3 -> card()
            4 -> artStrip()
            5 -> waveBar()
            6 -> device()
            7 -> minimal()
            else -> flatStrip()
        }
        root.setOnClickListener { onTap?.invoke() }
        root.setOnLongClickListener { onLongTap?.invoke(); true }
    }

    // ---------------------------------------------------------------- helpers
    private fun tv(text: String, size: Float, color: Int, bold: Boolean = true) = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun icon(res: Int, color: Int, size: Int = 22, pad: Int = 8) = ImageView(ctx).apply {
        setImageResource(res)
        setColorFilter(color)
        setPadding(px(pad), px(pad), px(pad), px(pad))
        layoutParams = LinearLayout.LayoutParams(px(size + pad * 2), px(size + pad * 2))
    }

    private fun roundRect(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * dp
        if (stroke != null) setStroke(px(1).coerceAtLeast(1), stroke)
    }

    private fun artTile(size: Int, radius: Int, pal: Skin.Pal) = FrameLayout(ctx).apply {
        background = roundRect(pal.card, radius.toFloat(), pal.cardStroke)
        clipToOutline = true
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_note); setColorFilter(pal.sub)
        }, FrameLayout.LayoutParams(px(size / 2), px(size / 2), Gravity.CENTER))
        val img = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        addView(img, FrameLayout.LayoutParams(-1, -1))
        artView = img
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    private fun bar(bottomMargin: Int = 0): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(14), 0, px(14), 0)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(px(12), px(2), px(12), px(6 + bottomMargin))
        }
    }

    private fun progressLine(height: Int, pal: Skin.Pal, radius: Float): FrameLayout {
        val track = FrameLayout(ctx).apply { background = roundRect(pal.track, radius) }
        val fill = View(ctx).apply { background = roundRect(pal.accent, radius) }
        track.addView(fill, FrameLayout.LayoutParams(0, px(height)))
        progressTrack = track; progressFill = fill
        return track
    }

    // ---------------------------------------------------------------- 0 the bar the app already had
    private fun classic(): View {
        val row = bar()
        row.setPadding(px(12), px(10), px(12), px(10))
        row.background = GradientDrawable().apply {
            cornerRadius = 30 * dp
            colors = intArrayOf(Ui.goldLight(ctx), Ui.goldDeep(ctx))
            orientation = GradientDrawable.Orientation.LEFT_RIGHT
        }
        row.elevation = 12 * dp
        val artBox = FrameLayout(ctx).apply { background = Ui.tile(ctx); clipToOutline = true }
        artBox.addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_note); setColorFilter(Ui.ink(ctx)) },
            FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER))
        val img = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        artBox.addView(img, FrameLayout.LayoutParams(-1, -1))
        artView = img
        row.addView(artBox, LinearLayout.LayoutParams(px(56), px(56)))
        titleView = tv("", 16f, Ui.ink(ctx)).apply { setPadding(px(10), 0, 0, 0) }
        row.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        shufView = icon(R.drawable.ic_shuffle, Ui.ink(ctx), 22, 8).apply { setOnClickListener { onShuffle?.invoke() } }
        row.addView(shufView)
        playView = icon(R.drawable.ic_pause, Ui.ink(ctx), 22, 8).apply { setOnClickListener { onPlay?.invoke() } }
        row.addView(playView)
        root0 = row
        return row
    }

    // ---------------------------------------------------------------- 1 flat strip
    private fun flatStrip(): View {
        val pal = Skin.themeFallback(ctx)
        val row = bar()
        row.background = GradientDrawable().apply {
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            colors = intArrayOf(pal.card, pal.card)
            cornerRadius = 0f
            setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
        }
        row.addView(artTile(44, 10, pal))
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), 0, px(10), 0)
        }
        titleView = tv("", 14.5f, pal.ink)
        col.addView(titleView, LinearLayout.LayoutParams(-1, -2))
        val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        line.addView(progressLine(2, pal, 1f), LinearLayout.LayoutParams(0, px(2), 1f))
        timeView = tv("", 10.5f, pal.sub, false).apply { setPadding(px(8), 0, 0, 0) }
        line.addView(timeView)
        col.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        row.addView(col, LinearLayout.LayoutParams(0, px(56), 1f))
        playView = icon(R.drawable.ic_pause, pal.ink, 22, 6).apply { setOnClickListener { onPlay?.invoke() } }
        row.addView(playView)
        root0 = row
        return row
    }

    // ---------------------------------------------------------------- 2 glass pill
    private fun pill(): View {
        val pal = Skin.themeFallback(ctx)
        val row = bar()
        row.setPadding(px(10), px(9), px(10), px(9))
        row.background = roundRect(pal.card, 28f, pal.cardStroke)
        row.elevation = 10 * dp
        row.addView(artTile(46, 23, pal))
        titleView = tv("", 15f, pal.ink).apply { setPadding(px(12), 0, px(8), 0) }
        row.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        // play inside a progress ring: the ring is a dial the user can also drag to seek
        val ringBox = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(px(2).coerceAtLeast(1), pal.track)
            }
        }
        val dv = DialView(ctx).apply {
            accent = pal.accent; this.ring = pal.track; face = Color.TRANSPARENT; edge = Color.TRANSPARENT
            onCenter = { onPlay?.invoke() }
        }
        dial = dv
        ringBox.addView(dv, FrameLayout.LayoutParams(-1, -1))
        playView = icon(R.drawable.ic_pause, pal.ink, 16, 2)
        ringBox.addView(playView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        row.addView(ringBox, LinearLayout.LayoutParams(px(48), px(48)))
        root0 = row
        return row
    }

    // ---------------------------------------------------------------- 3 two-row card
    private fun card(): View {
        val pal = Skin.themeFallback(ctx)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(11), px(14), px(11))
            background = roundRect(pal.card, 18f, pal.cardStroke)
            elevation = 8 * dp
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(2), px(12), px(6)) }
        }
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(artTile(40, 20, pal))
        titleView = tv("", 14.5f, pal.ink).apply { setPadding(px(11), 0, 0, 0) }
        top.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        timeView = tv("", 11f, pal.sub, false)
        top.addView(timeView)
        col.addView(top)
        val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bottom.addView(progressLine(3, pal, 2f), LinearLayout.LayoutParams(0, px(3), 1f))
        shufView = icon(R.drawable.ic_shuffle, pal.sub, 17, 7).apply {
            setPadding(px(12), px(7), px(12), px(7))
            setOnClickListener { onShuffle?.invoke() }
        }
        bottom.addView(shufView)
        playView = icon(R.drawable.ic_pause, pal.onAccent, 15, 8).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.accent) }
            setOnClickListener { onPlay?.invoke() }
        }
        bottom.addView(playView)
        col.addView(bottom, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        root0 = col
        return col
    }

    // ---------------------------------------------------------------- 4 art strip
    private fun artStrip(): View {
        val pal = Skin.themeFallback(ctx)
        // The artwork is the bar: the cover fills it, a veil keeps the text readable, the cover sits sharp at the edge.
        val frame = FrameLayout(ctx).apply {
            background = roundRect(pal.card, 16f, pal.cardStroke)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(2), px(12), px(6)) }
            elevation = 8 * dp
        }
        val fill = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.55f }
        artBox = fill
        frame.addView(fill, FrameLayout.LayoutParams(-1, -1))
        val veil = View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(pal.top and 0x00FFFFFF, pal.top or 0xC0000000.toInt()))
        }
        frame.addView(veil, FrameLayout.LayoutParams(-1, -1))
        val overlay = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), 0, px(14), 0)
        }
        titleView = tv("", 14.5f, pal.ink)
        overlay.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        playView = icon(R.drawable.ic_pause, pal.ink, 22, 6).apply { setOnClickListener { onPlay?.invoke() } }
        overlay.addView(playView)
        val cover = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true }
        artView = cover
        val holder = FrameLayout(ctx).apply {
            background = roundRect(pal.cardStroke, 10f)
            clipToOutline = true
            addView(cover, FrameLayout.LayoutParams(-1, -1))
        }
        overlay.addView(holder, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(10) })
        frame.addView(overlay, FrameLayout.LayoutParams(-1, px(66)))
        root0 = frame
        return frame
    }

    // ---------------------------------------------------------------- 5 waveform
    private fun waveBar(): View {
        val pal = Skin.themeFallback(ctx)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(9), px(14), px(10))
            background = roundRect(pal.card, 18f, pal.cardStroke)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(2), px(12), px(6)) }
            elevation = 8 * dp
        }
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleView = tv("", 14.5f, pal.ink)
        top.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        shufView = icon(R.drawable.ic_shuffle, pal.sub, 16, 6).apply { setOnClickListener { onShuffle?.invoke() } }
        top.addView(shufView)
        playView = icon(R.drawable.ic_pause, pal.ink, 20, 6).apply { setOnClickListener { onPlay?.invoke() } }
        top.addView(playView)
        col.addView(top)
        wave = WaveView(ctx).apply {
            accent = pal.accent
            muted = pal.track
            needle = pal.ink
            onSeek = { f -> onSeekFraction?.invoke(f) }
        }
        col.addView(wave, LinearLayout.LayoutParams(-1, px(34)).apply { topMargin = px(8) })
        root0 = col
        return col
    }

    // ---------------------------------------------------------------- 6 device
    private fun device(): View {
        val pal = Skin.themeFallback(ctx)
        val plate = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(10), px(12), px(10))
            background = roundRect(pal.card, 22f, pal.cardStroke)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(2), px(12), px(6)) }
            elevation = 8 * dp
        }
        this.plate = plate
        val screen = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(8), px(12), px(9))
            background = roundRect(pal.bottom, 14f, pal.cardStroke)
        }
        titleView = tv("", 13.5f, pal.ink)
        screen.addView(titleView, LinearLayout.LayoutParams(-1, -2))
        screen.addView(progressLine(3, pal, 2f), LinearLayout.LayoutParams(-1, px(3)).apply { topMargin = px(9) })
        timeView = tv("", 9.5f, pal.sub, false).apply { setPadding(0, px(6), 0, 0) }
        screen.addView(timeView)
        plate.addView(screen, LinearLayout.LayoutParams(0, -2, 1f))
        val controls = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        shufView = icon(R.drawable.ic_shuffle, pal.sub, 15, 6).apply { setOnClickListener { onShuffle?.invoke() } }
        controls.addView(shufView)
        playView = icon(R.drawable.ic_pause, pal.onAccent, 15, 8).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.accent) }
            setOnClickListener { onPlay?.invoke() }
        }
        controls.addView(playView)
        plate.addView(controls, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10) })
        root0 = plate
        return plate
    }

    // ---------------------------------------------------------------- 7 minimal
    private fun minimal(): View {
        val pal = Skin.themeFallback(ctx)
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(2), 0, px(6)) }
        }
        val line = FrameLayout(ctx).apply { background = GradientDrawable().apply { setColor(pal.track) } }
        val fill = View(ctx).apply { background = GradientDrawable().apply { setColor(pal.accent) } }
        line.addView(fill, FrameLayout.LayoutParams(0, px(2)))
        progressTrack = line; progressFill = fill
        wrap.addView(line, LinearLayout.LayoutParams(-1, px(2)))
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(9), px(16), px(9))
        }
        titleView = tv("", 14.5f, pal.ink)
        row.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        timeView = tv("", 10.5f, pal.sub, false).apply { setPadding(px(10), 0, 0, 0) }
        row.addView(timeView)
        playView = icon(R.drawable.ic_pause, pal.ink, 21, 6).apply { setOnClickListener { onPlay?.invoke() } }
        row.addView(playView)
        wrap.addView(row, LinearLayout.LayoutParams(-1, -2))
        root0 = wrap
        return wrap
    }

    private var root0: View? = null
    var onSeekFraction: ((Float) -> Unit)? = null

    // ---------------------------------------------------------------- binding
    fun bind(s: State) {
        val p = s.pal
        if (p != lastPal) { lastPal = p; restyle(p) }
        titleView?.text = s.title
        val frac = if (s.durMs > 0) (s.posMs.toFloat() / s.durMs).coerceIn(0f, 1f) else 0f
        timeView?.text = fmt(s.posMs) + " / " + fmt(s.durMs)
        playView?.setImageResource(if (s.playing) R.drawable.ic_pause else R.drawable.ic_play)
        shufView?.alpha = if (s.shuffle) 1f else 0.45f
        dial?.fraction = frac
        wave?.setData(waveValues(s.title), frac)
        progressFill?.let { f ->
            val w = progressTrack?.width ?: 0
            if (w > 0) {
                val lp = f.layoutParams as FrameLayout.LayoutParams
                lp.width = (w * frac).toInt()
                f.layoutParams = lp
            }
        }
        s.art?.let { bmp ->
            if (artView?.drawable == null || artView?.tag != s.title) {
                artView?.tag = s.title
                artView?.setImageBitmap(bmp)
                artView?.visibility = View.VISIBLE
            }
            (artBox as? ImageView)?.setImageBitmap(bmp)
        }
    }

    private fun restyle(p: Skin.Pal) {
        if (shape == 0) {
            // The original bar keeps the theme's own gold, not the song's colour: it is the bar he already knows.
            root0?.background = GradientDrawable().apply {
                cornerRadius = 30 * dp
                colors = intArrayOf(Ui.goldLight(ctx), Ui.goldDeep(ctx))
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
            }
            titleView?.setTextColor(Ui.ink(ctx))
            return
        }
        when (shape) {
            1 -> { root0?.background = GradientDrawable().apply { setColor(p.card); setStroke(px(1).coerceAtLeast(1), p.cardStroke) } }
            2 -> { root0?.background = roundRect(p.card, 28f, p.cardStroke) }
            3 -> { root0?.background = roundRect(p.card, 18f, p.cardStroke) }
            5 -> { root0?.background = roundRect(p.card, 18f, p.cardStroke) }
            6 -> { root0?.background = roundRect(p.card, 22f, p.cardStroke) }
            4 -> { root0?.background = roundRect(p.card, 16f, p.cardStroke) }
            7 -> { root0?.background = GradientDrawable().apply { setColor(p.bottom) } }
        }
        titleView?.setTextColor(p.ink)
        timeView?.setTextColor(p.sub)
        (playView?.background as? GradientDrawable)?.setColor(p.accent)
        wave?.accent = p.accent; wave?.muted = p.track; wave?.needle = p.ink
    }

    private fun fmt(ms: Long): String {
        if (ms <= 0) return "0:00"
        val total = ms / 1000
        return "%d:%02d".format(total / 60, total % 60)
    }

    /** The song's envelope when it is ready, a neutral shape until then. */
    private fun waveValues(title: String): FloatArray {
        val cached = waveCache[title]
        return cached ?: FloatArray(48) { i -> 0.25f + 0.5f * Math.abs(Math.sin(i * 0.7)).toFloat() }
    }

    companion object {
        val waveCache = HashMap<String, FloatArray>()
    }
}
