package com.vidgrab.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * One full-screen player face. Seven of them, one per shape, laid over the player in place of the
 * built-in layout and driven by the same ExoPlayer through [PlaybackBridge], coloured by the song's
 * own palette from [Skin].
 *
 * Nothing here owns playback. It reads position and playing state on a tick and calls back for
 * play/pause, seek, next, previous, lyrics, speed, shuffle, the play mode, the song menu and the
 * queue, so the service, the notification and the queue keep working exactly as they do for the
 * built-in layout.
 */
class PlayerFace(private val ctx: Context, val shape: Int, private var song: String) {

    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()

    // ---------------------------------------------------------------- callbacks
    var onBack: (() -> Unit)? = null
    var onPlayPause: (() -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    var onNext: (() -> Unit)? = null
    var onPrev: (() -> Unit)? = null
    var onMore: (() -> Unit)? = null
    var onQueue: (() -> Unit)? = null
    var onPlayAt: ((Int) -> Unit)? = null
    var onShuffle: (() -> Unit)? = null
    var onCycleMode: (() -> Unit)? = null

    // ---------------------------------------------------------------- state
    private var pal: Skin.Pal = Skin.themeFallback(ctx)
    private var playing = true
    private var shuffleOn = false
    private var mode = 1                       // PlayerActivity.MODE_ORDER
    private var speedIdx = 0
    private var queueNames: List<String> = emptyList()
    private var queueIdx = -1
    private var lyricLines: List<Covers.Line> = emptyList()
    private val lyricViews = ArrayList<TextView>()
    private var lyricIdx = -1
    private var lyricsOpen = false

    // ---------------------------------------------------------------- views
    private var content: View? = null
    private var titleView: TextView? = null
    private var timeView: TextView? = null
    private var playView: ImageView? = null
    private var shufView: ImageView? = null
    private var modeView: ImageView? = null
    private var speedView: TextView? = null
    private var wave: WaveView? = null
    private var dial: DialView? = null
    private var fill: View? = null
    private var track: View? = null
    private var artView: ImageView? = null
    private var volFill: View? = null
    private var volTrack: View? = null
    private var queueList: LinearLayout? = null
    private var queueScroll: ScrollView? = null
    private var lyricsRoot: FrameLayout? = null
    private var lyricsList: LinearLayout? = null
    private var lyricsTitle: TextView? = null
    private var lyricsEmpty: TextView? = null
    private var lyricsScroll: ScrollView? = null

    // ---------------------------------------------------------------- root
    val view: FrameLayout = FrameLayout(ctx).also { root ->
        val c = when (shape) {
            2 -> halves()
            3 -> vinyl()
            4 -> queue()
            5 -> waveform()
            6 -> device()
            7 -> minimal()
            else -> glass()
        }
        content = c
        root.addView(c, FrameLayout.LayoutParams(-1, -1))
        val ly = buildLyrics()
        lyricsRoot = ly
        root.addView(ly, FrameLayout.LayoutParams(-1, -1))
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!view.isAttachedToWindow) return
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
                setFill(frac)
                refreshVolume()
                if (lyricsOpen) updateLyrics(pos)
            }
            view.postDelayed(this, 500)
        }
    }

    init { view.postDelayed(tick, 500) }

    // ---------------------------------------------------------------- from the activity
    /** Called once the cover and its colour are known: the screen wears the song. */
    fun setCover(bmp: Bitmap?, p: Skin.Pal) {
        pal = p
        artView?.setImageBitmap(bmp)
        artView?.visibility = if (bmp != null) View.VISIBLE else View.GONE
        content?.background = Skin.background(p)
        titleView?.setTextColor(p.ink)
        timeView?.setTextColor(p.sub)
        wave?.accent = p.accent; wave?.muted = p.track; wave?.needle = p.ink
        dial?.accent = p.accent; dial?.ring = p.track; dial?.face = p.card; dial?.edge = p.cardStroke
        playView?.setColorFilter(p.ink)
        speedView?.setTextColor(p.sub)
        lyricsTitle?.setTextColor(p.ink)
        if (lyricsOpen) paintLyrics()
    }

    /** A new song in the same face: the title changes, everything else follows on the tick. */
    fun setSong(name: String) {
        song = name
        titleView?.text = name
        lyricsTitle?.text = name
        if (lyricsOpen) paintLyrics()
    }

    /** Shuffle and play mode as the activity keeps them, so the buttons show the state that is really on. */
    fun setModes(shuffle: Boolean, m: Int) {
        shuffleOn = shuffle
        mode = m
        shufView?.alpha = if (shuffle) 1f else 0.45f
        shufView?.setColorFilter(if (shuffle) pal.accent else pal.sub)
        modeView?.setImageResource(
            when (m) {
                0 -> R.drawable.ic_repeat          // repeat one
                4 -> R.drawable.ic_queue_repeat    // repeat all
                2 -> R.drawable.ic_shuffle         // shuffle
                3 -> R.drawable.ic_once            // play once
                else -> R.drawable.ic_order        // in order
            })
        modeView?.setColorFilter(if (m == 1) pal.sub else pal.accent)
    }

    /** The queue for the next-up face. */
    fun setQueue(names: List<String>, idx: Int) {
        queueNames = names
        queueIdx = idx
        rebuildQueue()
    }

    /** The words for this song, already parsed by the activity. */
    fun setLyrics(lines: List<Covers.Line>) {
        lyricLines = lines
        if (lyricsOpen) paintLyrics()
    }

    /**
     * A downward drag that starts here belongs to this face (the words scroll, the next-up list scrolls),
     * not to the player's swipe-away. The activity asks before it starts pulling the screen down.
     */
    fun blocksPull(x: Float, y: Float): Boolean {
        if (lyricsOpen) return true
        val sc = queueScroll ?: return false
        val r = android.graphics.Rect()
        if (!sc.getGlobalVisibleRect(r)) return false
        return r.contains(x.toInt(), y.toInt())
    }

    /** True when the words were open and have just been closed, so Back can close them instead of leaving. */
    fun closeLyricsIfOpen(): Boolean {
        if (!lyricsOpen) return false
        lyricsRoot?.visibility = View.GONE
        lyricsOpen = false
        return true
    }

    // ---------------------------------------------------------------- pieces
    private fun bg() = Skin.background(pal)

    private fun column() = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = bg()
    }

    private fun top(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(6), px(10), px(6), px(6))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(pal.ink)
            setPadding(px(12), px(12), px(12), px(12))
            contentDescription = ctx.getString(android.R.string.cancel)
            setOnClickListener { onBack?.invoke() }
        })
        addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_more)
            setColorFilter(pal.sub)
            setPadding(px(12), px(12), px(12), px(12))
            contentDescription = ctx.getString(R.string.song_options)
            setOnClickListener { onMore?.invoke() }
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

    /** The seek line: a track with an accent fill, draggable anywhere along it. */
    private fun seekLine(h: Int): FrameLayout {
        val t = FrameLayout(ctx).apply { background = GradientDrawable().apply { setColor(pal.track) } }
        val f = View(ctx).apply { background = GradientDrawable().apply { setColor(pal.accent) } }
        t.addView(f, FrameLayout.LayoutParams(0, px(h)))
        t.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    val w = v.width.coerceAtLeast(1)
                    onSeek?.invoke((e.x / w).coerceIn(0f, 1f))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
        track = t; fill = f
        return t
    }

    /** The volume line: the phone's own music volume, dragged along the same kind of track. */
    private fun volumeLine(): FrameLayout {
        val t = FrameLayout(ctx).apply { background = GradientDrawable().apply { setColor(pal.track) } }
        val f = View(ctx).apply { background = GradientDrawable().apply { setColor(pal.sub) } }
        t.addView(f, FrameLayout.LayoutParams(0, px(2)))
        t.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    setVolume((e.x / v.width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
        volTrack = t; volFill = f
        refreshVolume()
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
        shufView = glyph(R.drawable.ic_shuffle, 20, pal.sub) { onShuffle?.invoke() }
        shufView?.alpha = if (shuffleOn) 1f else 0.45f
        shufView?.contentDescription = ctx.getString(R.string.mode_shuffle)
        addView(shufView)
        addView(glyph(R.drawable.ic_prev, 26, pal.ink) { onPrev?.invoke() })
        val ring = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.accent) }
            layoutParams = LinearLayout.LayoutParams(px(center), px(center)).apply { marginStart = px(12); marginEnd = px(12) }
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
        modeView = glyph(R.drawable.ic_order, 20, pal.sub) { onCycleMode?.invoke() }
        modeView?.contentDescription = ctx.getString(R.string.mode_order)
        addView(modeView)
    }

    /**
     * The row every face ends with: the words, the speed and the queue. Without it a shape could show a
     * song but not reach the things the built-in player offers.
     */
    private fun actionRow() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(glyph(R.drawable.ic_note, 20, pal.sub) { openLyrics() }.apply {
            contentDescription = ctx.getString(R.string.lyrics_btn)
        })
        speedView = TextView(ctx).apply {
            text = "1x"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(pal.sub)
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            contentDescription = ctx.getString(R.string.player_speed)
            setOnClickListener { cycleSpeed() }
        }
        addView(speedView, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(18); marginEnd = px(18) })
        addView(glyph(R.drawable.ic_queue_order, 20, pal.sub) { onQueue?.invoke() }.apply {
            contentDescription = ctx.getString(R.string.queue_title)
        })
    }

    private fun titleBlock(size: Float = 21f) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        titleView = TextView(ctx).apply {
            text = song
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

    private fun plate(radius: Float) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = radius * dp
            setColor(pal.card)
            setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
        }
    }

    // ---------------------------------------------------------------- 1 glass
    private fun glass(): View {
        val col = column()
        col.addView(top())
        val mid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(28), px(20), px(28), 0)
        }
        mid.addView(artSquare(px(220), 24))
        mid.addView(titleBlock(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(24) })
        mid.addView(seekLine(4), LinearLayout.LayoutParams(-1, px(4)).apply { topMargin = px(24) })
        mid.addView(transport(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20) })
        mid.addView(actionRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        col.addView(mid, LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    // ---------------------------------------------------------------- 2 halves
    private fun halves(): View {
        val col = column()
        col.addView(top())
        col.addView(artSquare(px(300), 0), LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(px(20), px(8), px(20), 0) })
        val card = plate(26f).apply {
            setPadding(px(24), px(22), px(24), px(20))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(12), px(12), px(18)) }
        }
        card.addView(titleBlock())
        card.addView(seekLine(4), LinearLayout.LayoutParams(-1, px(4)).apply { topMargin = px(20) })
        card.addView(transport(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) })
        card.addView(actionRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        col.addView(card)
        return col
    }

    // ---------------------------------------------------------------- 3 vinyl
    private fun vinyl(): View {
        val col = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(top(), LinearLayout.LayoutParams(-1, -2))
        val disc = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.card) }
            layoutParams = LinearLayout.LayoutParams(px(280), px(280)).apply { topMargin = px(20) }
        }
        val inner = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.bottom) }
        }
        disc.addView(inner, FrameLayout.LayoutParams(px(220), px(220), Gravity.CENTER))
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
        col.addView(titleBlock(20f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) })
        col.addView(transport(60), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        col.addView(actionRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    // ---------------------------------------------------------------- 4 queue
    private fun queue(): View {
        val col = column()
        col.addView(top())
        val now = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(14), px(14), px(14))
            background = GradientDrawable().apply {
                cornerRadius = 20 * dp
                setColor(pal.card)
                setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(8), px(16), px(10)) }
        }
        now.addView(artSquare(px(60), 14))
        val txt = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, 0, 0) }
        txt.addView(titleBlock(16f), LinearLayout.LayoutParams(-1, -2))
        now.addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(now)
        col.addView(seekLine(3), LinearLayout.LayoutParams(-1, px(3)).apply { setMargins(px(20), 0, px(20), 0) })
        col.addView(transport(60), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        val head = TextView(ctx).apply {
            text = ctx.getString(R.string.queue_next)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(pal.sub)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(px(20), px(18), px(20), px(6))
        }
        col.addView(head)
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        queueList = list
        val scroll = ScrollView(ctx).apply { addView(list) }
        queueScroll = scroll
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(actionRow(), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(6), 0, px(12)) })
        rebuildQueue()
        return col
    }

    private fun rebuildQueue() {
        val list = queueList ?: return
        list.removeAllViews()
        if (queueNames.isEmpty()) {
            list.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.queue_none)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(pal.sub)
                setPadding(px(20), px(6), px(20), px(6))
            })
            return
        }
        // The next few after the one playing, and nothing before it: this face answers "what comes now".
        val from = (queueIdx + 1).coerceIn(0, queueNames.size)
        val to = (from + 30).coerceAtMost(queueNames.size)
        if (from >= to) {
            list.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.queue_end)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(pal.sub)
                setPadding(px(20), px(6), px(20), px(6))
            })
            return
        }
        for (i in from until to) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(20), px(10), px(20), px(10))
                isClickable = true
                setOnClickListener { onPlayAt?.invoke(i) }
            }
            row.addView(TextView(ctx).apply {
                text = (i - from + 1).toString()
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(pal.accent)
                width = px(26)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            row.addView(TextView(ctx).apply {
                text = queueNames.getOrElse(i) { "" }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(pal.ink)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(row)
        }
    }

    // ---------------------------------------------------------------- 5 waveform
    private fun waveform(): View {
        val col = column().apply { setPadding(px(18), 0, px(18), px(18)) }
        col.addView(top())
        col.addView(titleBlock(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        val p = plate(26f).apply {
            setPadding(px(18), px(20), px(18), px(16))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) }
        }
        wave = WaveView(ctx).apply {
            accent = pal.accent; muted = pal.track; needle = pal.ink
            onSeek = { f -> onSeek?.invoke(f) }
        }
        p.addView(wave, LinearLayout.LayoutParams(-1, px(110)))
        p.addView(transport(62), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) })
        p.addView(actionRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        col.addView(p)
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        loadWave()
        return col
    }

    private fun loadWave() {
        val uri = PlaybackBridge.uri
        if (uri.isEmpty()) return
        Skin.waveAsync(ctx, uri, 48) { v ->
            wave?.values = v
            wave?.invalidate()
        }
    }

    // ---------------------------------------------------------------- 6 device
    private fun device(): View {
        val col = column().apply { setPadding(px(18), 0, px(18), px(16)) }
        col.addView(top())
        val plate = plate(40f).apply {
            setPadding(px(16), px(16), px(16), px(16))
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, px(8), 0, px(4)) }
        }
        val screen = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(16), px(18), px(14))
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setColor(pal.bottom)
                setStroke(px(1).coerceAtLeast(1), pal.cardStroke)
            }
        }
        screen.addView(titleBlock(17f))
        screen.addView(seekLine(4), LinearLayout.LayoutParams(-1, px(4)).apply { topMargin = px(16) })
        plate.addView(screen)
        dial = DialView(ctx).apply {
            accent = pal.accent; ring = pal.track; face = pal.bottom; edge = pal.cardStroke
            onCenter = { onPlayPause?.invoke() }
            onSeek = { f -> onSeek?.invoke(f) }
        }
        plate.addView(dial, LinearLayout.LayoutParams(px(140), px(140)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(12) })
        plate.addView(transport(58), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        plate.addView(actionRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4) })
        col.addView(plate)
        return col
    }

    // ---------------------------------------------------------------- 7 minimal
    private fun minimal(): View {
        val col = column().apply { setPadding(px(32), 0, px(32), px(28)) }
        col.addView(top(), LinearLayout.LayoutParams(-1, -2))
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        titleView = TextView(ctx).apply {
            text = song
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
            setTextColor(pal.ink)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(titleView, LinearLayout.LayoutParams(-1, -2))
        col.addView(seekLine(2), LinearLayout.LayoutParams(-1, px(2)).apply { topMargin = px(40) })
        val times = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(10), 0, 0)
        }
        timeView = TextView(ctx).apply {
            text = "0:00  ·  0:00"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(pal.sub)
        }
        times.addView(timeView, LinearLayout.LayoutParams(0, -2, 1f))
        times.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_volume)
            setColorFilter(pal.sub)
            setPadding(px(6), px(6), px(10), px(6))
        }, LinearLayout.LayoutParams(px(30), px(30)))
        times.addView(volumeLine(), LinearLayout.LayoutParams(0, px(2), 1f))
        col.addView(times)
        val tr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, px(26), 0, 0)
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
        col.addView(actionRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) })
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    // ---------------------------------------------------------------- lyrics
    private fun buildLyrics(): FrameLayout {
        val root = FrameLayout(ctx).apply { visibility = View.GONE }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg()
            setPadding(px(22), px(14), px(22), px(20))
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(pal.ink)
            setPadding(px(12), px(12), px(12), px(12))
            contentDescription = ctx.getString(android.R.string.cancel)
            setOnClickListener { closeLyricsIfOpen() }
        })
        lyricsTitle = TextView(ctx).apply {
            text = song
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(pal.ink)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(10), 0, 0, 0)
        }
        head.addView(lyricsTitle, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(head)
        lyricsEmpty = TextView(ctx).apply {
            text = ctx.getString(R.string.lyrics_none)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(pal.sub)
            gravity = Gravity.CENTER
            setPadding(0, px(40), 0, 0)
            visibility = View.GONE
        }
        col.addView(lyricsEmpty, LinearLayout.LayoutParams(-1, -2))
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(18), 0, px(40)) }
        lyricsList = list
        val scroll = ScrollView(ctx).apply { addView(list) }
        lyricsScroll = scroll
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    private fun openLyrics() {
        paintLyrics()
        lyricsRoot?.visibility = View.VISIBLE
        lyricsOpen = true
        val p = PlaybackBridge.player
        if (p != null) updateLyrics(runCatching { p.currentPosition }.getOrDefault(0L))
    }

    private fun paintLyrics() {
        val list = lyricsList ?: return
        list.removeAllViews()
        lyricViews.clear()
        lyricIdx = -1
        val empty = lyricLines.isEmpty()
        lyricsEmpty?.visibility = if (empty) View.VISIBLE else View.GONE
        lyricsScroll?.visibility = if (empty) View.GONE else View.VISIBLE
        if (empty) return
        for (l in lyricLines) {
            val v = TextView(ctx).apply {
                text = l.text.ifEmpty { "..." }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(pal.sub)
                setPadding(0, px(8), 0, px(8))
            }
            lyricViews.add(v)
            list.addView(v)
        }
    }

    private fun updateLyrics(posMs: Long) {
        if (lyricViews.isEmpty()) return
        var idx = -1
        for (i in lyricLines.indices) if (lyricLines[i].ms <= posMs) idx = i else break
        if (idx == lyricIdx) return
        lyricIdx = idx
        lyricViews.forEachIndexed { i, v ->
            v.setTextColor(if (i == idx) pal.ink else pal.sub)
            v.setTypeface(v.typeface, if (i == idx) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        if (idx >= 0) {
            val v = lyricViews[idx]
            lyricsScroll?.smoothScrollTo(0, (v.top - px(120)).coerceAtLeast(0))
        }
    }

    // ---------------------------------------------------------------- small helpers
    private fun setFill(frac: Float) {
        val f = fill ?: return
        val w = track?.width ?: 0
        if (w <= 0) return
        val lp = f.layoutParams as FrameLayout.LayoutParams
        val want = (w * frac).toInt()
        if (lp.width != want) {
            lp.width = want
            f.layoutParams = lp
        }
    }

    private fun audio() = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private fun setVolume(frac: Float) {
        val am = audio() ?: return
        val max = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(1).coerceAtLeast(1)
        val v = (frac * max).toInt().coerceIn(0, max)
        try { am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } catch (_: Exception) { }
        refreshVolume()
    }

    private fun refreshVolume() {
        val f = volFill ?: return
        val am = audio() ?: return
        val max = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(1).coerceAtLeast(1)
        val cur = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        val w = volTrack?.width ?: 0
        if (w <= 0) return
        val lp = f.layoutParams as FrameLayout.LayoutParams
        val want = (w * (cur.toFloat() / max)).toInt().coerceIn(0, w)
        if (lp.width != want) {
            lp.width = want
            f.layoutParams = lp
        }
    }

    private fun cycleSpeed() {
        val speeds = PlayerActivity.SPEEDS
        speedIdx = (speedIdx + 1) % speeds.size
        PlaybackBridge.player?.let { runCatching { it.setPlaybackSpeed(speeds[speedIdx]) } }
        speedView?.text = speeds[speedIdx].toString().removeSuffix(".0") + "x"
    }

    private fun fmt(ms: Long): String {
        if (ms <= 0) return "0:00"
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}
