package com.vidgrab.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The seven full-screen player faces. One view per shape, laid over the player, driven by the same
 * ExoPlayer through PlaybackBridge, coloured by the song's own palette.
 *
 * Nothing here owns playback: it reads position and playing state on a tick and calls back for
 * play/pause, seek, next, previous and close, so the existing service, queue and notifications keep
 * working exactly as they do for the built-in layout.
 */
class PlayerFace(private val ctx: Context, val shape: Int, private val title: String) {

    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()

    var onBack: (() -> Unit)? = null
    var onPlayPause: (() -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    var onNext: (() -> Unit)? = null
    var onPrev: (() -> Unit)? = null

    private var pal: Skin.Pal = Skin.themeFallback(ctx)
    private var art: Bitmap? = null
    private var playing = true

    private var titleView: TextView? = null
    private var timeView: TextView? = null
    private var playView: ImageView? = null
    private var wave: WaveView? = null
    private var dial: DialView? = null
    private var fill: View? = null
    private var track: View? = null
    private var artView: ImageView? = null

    val view: View = when (shape) {
        2 -> halves()
        3 -> vinyl()
        4 -> queue()
        5 -> waveform()
        6 -> device()
        7 -> minimal()
        else -> glass()
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = PlaybackBridge.player
            if (p != null) {
                playing = p.isPlaying
                playView?.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
                val dur = runCatching { p.duration }.getOrDefault(0L)
                val pos = runCatching { p.currentPosition }.getOrDefault(0L)
                val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
                timeView?.text = fmt(pos) + "  ·  " + fmt(dur)
                wave?.played = frac; wave?.invalidate()
                dial?.fraction = frac; dial?.invalidate()
                fill?.let { f ->
                    val w = track?.width ?: 0
                    if (w > 0) {
                        val lp = f.layoutParams as FrameLayout.LayoutParams
                        lp.width = (w * frac).toInt()
                        f.layoutParams = lp
                    }
                }
            }
            view.postDelayed(this, 500)
        }
    }

    init { view.postDelayed(tick, 500) }

    /** Called by the activity once the cover and its colour are known. */
    fun setCover(bmp: Bitmap?, p: Skin.Pal) {
        pal = p
        art = bmp
        artView?.setImageBitmap(bmp)
        artView?.visibility = if (bmp != null) View.VISIBLE else View.GONE
        titleView?.setTextColor(p.ink)
        timeView?.setTextColor(p.sub)
        wave?.accent = p.accent; wave?.muted = p.track; wave?.needle = p.ink
        dial?.accent = p.accent; dial?.ring = p.track; dial?.face = p.card; dial?.edge = p.cardStroke
        playView?.setColorFilter(p.ink)
    }

    // ------------------------------------------------------------------ pieces
    private fun top(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(6), px(10), px(6), px(6))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(pal.ink)
            setPadding(px(12), px(12), px(12), px(12))
            setOnClickListener { onBack?.invoke() }
        })
        addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_more)
            setColorFilter(pal.sub)
            setPadding(px(12), px(12), px(12), px(12))
        })
    }

    private fun artSquare(size: Int, radius: Int) = FrameLayout(ctx).apply {
        background = GradientDrawable().apply {
            cornerRadius = radius * dp
            setColor(pal.card)
            setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
        }
        clipToOutline = true
        val iv = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        artView = iv
        addView(iv, FrameLayout.LayoutParams(-1, -1))
        layoutParams = LinearLayout.LayoutParams(size, size)
    }

    private fun seekLine(h: Int): FrameLayout {
        val t = FrameLayout(ctx).apply { background = GradientDrawable().apply { setColor(pal.track) } }
        val f = View(ctx).apply { background = GradientDrawable().apply { setColor(pal.accent) } }
        t.addView(f, FrameLayout.LayoutParams(0, px(h)))
        track = t; fill = f
        return t
    }

    private fun glyph(res: Int, size: Int, color: Int, onClick: (() -> Unit)? = null) = ImageView(ctx).apply {
        setImageResource(res)
        setColorFilter(color)
        setPadding(px(8), px(8), px(8), px(8))
        layoutParams = LinearLayout.LayoutParams(px(size + 16), px(size + 16))
        if (onClick != null) setOnClickListener { onClick() }
    }

    private fun transport(center: Int = 64) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(glyph(R.drawable.ic_shuffle, 20, pal.sub))
        addView(glyph(R.drawable.ic_prev, 26, pal.ink) { onPrev?.invoke() })
        val ring = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.accent) }
            layoutParams = LinearLayout.LayoutParams(px(center), px(center)).apply { marginStart = px(16); marginEnd = px(16) }
        }
        playView = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_pause)
            setColorFilter(pal.onAccent)
            setPadding(px(14), px(14), px(14), px(14))
            setOnClickListener { onPlayPause?.invoke() }
        }
        ring.addView(playView, FrameLayout.LayoutParams(-1, -1))
        addView(ring)
        addView(glyph(R.drawable.ic_next, 26, pal.ink) { onNext?.invoke() })
        addView(glyph(R.drawable.ic_repeat, 20, pal.sub))
    }

    private fun titleBlock(size: Float = 21f) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        titleView = TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(pal.ink)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(titleView)
        timeView = TextView(ctx).apply {
            text = "0:00  ·  0:00"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(pal.sub)
            setPadding(0, px(6), 0, 0)
        }
        addView(timeView)
    }

    // ------------------------------------------------------------------ 1 glass
    private fun glass(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.top, pal.bottom))
        }
        col.addView(top())
        val mid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(28), px(20), px(28), 0)
        }
        mid.addView(artSquare(px(230), 24))
        mid.addView(titleBlock(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(26) })
        mid.addView(seekLine(4), LinearLayout.LayoutParams(-1, px(4)).apply { topMargin = px(26) })
        mid.addView(transport(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(22) })
        col.addView(mid, LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    // ------------------------------------------------------------------ 2 halves
    private fun halves(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.top, pal.bottom))
        }
        col.addView(top())
        col.addView(artSquare(px(320), 0), LinearLayout.LayoutParams(-1, 0, 1f).apply { margins(px(20), px(8), px(20), 0) })
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(22), px(24), px(28))
            background = GradientDrawable().apply {
                cornerRadius = 26 * dp
                setColor(pal.card)
                setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(12), px(12), px(18)) }
        }
        card.addView(titleBlock())
        card.addView(seekLine(4), LinearLayout.LayoutParams(-1, px(4)).apply { topMargin = px(20) })
        card.addView(transport(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) })
        col.addView(card)
        return col
    }

    // ------------------------------------------------------------------ 3 vinyl
    private fun vinyl(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.top, pal.bottom))
        }
        col.addView(top(), LinearLayout.LayoutParams(-1, -2))
        val disc = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.card) }
            layoutParams = LinearLayout.LayoutParams(px(300), px(300)).apply { topMargin = px(30) }
        }
        val inner = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.bottom) }
        }
        disc.addView(inner, FrameLayout.LayoutParams(px(236), px(236), Gravity.CENTER))
        val iv = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        artView = iv
        inner.addView(iv, FrameLayout.LayoutParams(-1, -1))
        dial = DialView(ctx).apply {
            accent = pal.accent; ring = pal.track; face = Color.TRANSPARENT; edge = Color.TRANSPARENT
            onCenter = { onPlayPause?.invoke() }
            onSeek = { f -> onSeek?.invoke(f) }
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        disc.addView(dial)
        col.addView(disc)
        col.addView(titleBlock(20f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(22) })
        col.addView(transport(60), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) })
        return col
    }

    // ------------------------------------------------------------------ 4 queue
    private fun queue(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.top, pal.bottom))
        }
        col.addView(top())
        val now = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
            background = GradientDrawable().apply {
                cornerRadius = 20 * dp
                setColor(pal.card)
                setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(8), px(16), px(10)) }
        }
        now.addView(artSquare(px(64), 14))
        val txt = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, 0, 0) }
        txt.addView(titleBlock(16f), LinearLayout.LayoutParams(-1, -2))
        now.addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(now)
        col.addView(seekLine(3), LinearLayout.LayoutParams(-1, px(3)).apply { margins(px(20), 0, px(20), 0) })
        col.addView(transport(60), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) })
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    // ------------------------------------------------------------------ 5 waveform
    private fun waveform(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), 0, px(18), px(24))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.top, pal.bottom))
        }
        col.addView(top())
        col.addView(titleBlock(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) })
        val plate = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(20), px(18), px(18))
            background = GradientDrawable().apply {
                cornerRadius = 26 * dp
                setColor(pal.card)
                setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) }
        }
        wave = WaveView(ctx).apply {
            accent = pal.accent; muted = pal.track; needle = pal.ink
            onSeek = { f -> onSeek?.invoke(f) }
        }
        plate.addView(wave, LinearLayout.LayoutParams(-1, px(120)))
        plate.addView(transport(62), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20) })
        col.addView(plate)
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    // ------------------------------------------------------------------ 6 device
    private fun device(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), 0, px(18), px(24))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.top, pal.bottom))
        }
        col.addView(top())
        val plate = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(18))
            background = GradientDrawable().apply {
                cornerRadius = 40 * dp
                setColor(pal.card)
                setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, px(8), 0, px(4)) }
        }
        val screen = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(18), px(18), px(16))
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setColor(pal.bottom)
                setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
            }
        }
        screen.addView(titleBlock(17f))
        screen.addView(seekLine(4), LinearLayout.LayoutParams(-1, px(4)).apply { topMargin = px(20) })
        plate.addView(screen)
        plate.addView(transport(58), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) })
        dial = DialView(ctx).apply {
            accent = pal.accent; ring = pal.track; face = pal.bottom; edge = pal.cardStroke
            onCenter = { onPlayPause?.invoke() }
            onSeek = { f -> onSeek?.invoke(f) }
        }
        plate.addView(dial, LinearLayout.LayoutParams(px(150), px(150)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(16) })
        col.addView(plate)
        return col
    }

    // ------------------------------------------------------------------ 7 minimal
    private fun minimal(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(32), 0, px(32), px(48))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.top, pal.bottom))
        }
        col.addView(top(), LinearLayout.LayoutParams(-1, -2))
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(titleBlock(23f))
        col.addView(seekLine(2), LinearLayout.LayoutParams(-1, px(2)).apply { topMargin = px(56) })
        val times = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(10), 0, 0)
        }
        timeView = TextView(ctx).apply {
            text = "0:00  ·  0:00"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(pal.sub)
        }
        times.addView(timeView)
        col.addView(times)
        val tr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, px(30), 0, 0)
        }
        tr.addView(glyph(R.drawable.ic_prev, 25, pal.ink) { onPrev?.invoke() })
        playView = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_pause)
            setColorFilter(pal.ink)
            setPadding(px(18), px(18), px(18), px(18))
            setOnClickListener { onPlayPause?.invoke() }
        }
        tr.addView(playView)
        tr.addView(glyph(R.drawable.ic_next, 25, pal.ink) { onNext?.invoke() })
        col.addView(tr)
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    private fun fmt(ms: Long): String {
        if (ms <= 0) return "0:00"
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}

private fun LinearLayout.LayoutParams.margins(l: Int, t: Int, r: Int, b: Int) {
    setMargins(l, t, r, b)
}
