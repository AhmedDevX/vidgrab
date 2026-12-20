package com.vidgrab.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * Sama Grab's own video controls, drawn over the player in the glass style: a gold round play button with two glass
 * circles for 10 seconds back and forward, and a translucent pill under them with the times and a thin seek bar.
 * It replaces ExoPlayer's own controller (the player is created with useController = false), so the look is ours.
 * It polls the player four times a second instead of holding listeners, so it works with whichever player is set.
 */
class GlassControls(
    private val ctx: Context,
    private val playerProvider: () -> androidx.media3.common.Player?,
) {
    val view = FrameLayout(ctx)
    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val playBtn = ImageView(ctx)
    private val seek = SeekBar(ctx)
    private val posText = TextView(ctx)
    private val durText = TextView(ctx)
    private var dragging = false
    private var shown = true
    private var released = false
    /** True while something else (the embedded YouTube player) owns the box, so the overlay must stay away. */
    private var detached = false
    private lateinit var center: LinearLayout
    private lateinit var bottom: LinearLayout

    private fun circle(fill: Int, stroke: Int, size: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setStroke(px(1).coerceAtLeast(1), stroke)
    }

    private fun roundRect(fill: Int, radius: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = px(radius).toFloat()
        setColor(fill)
        setStroke(px(1).coerceAtLeast(1), stroke)
    }

    private fun time(ms: Long): String {
        if (ms <= 0) return "00:00"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun icon(res: Int, size: Int, tint: Int, bg: GradientDrawable?, flip: Boolean = false): ImageView =
        ImageView(ctx).apply {
            setImageResource(res)
            setColorFilter(tint)
            background = bg
            rotation = if (flip) 180f else 0f
            val pad = if (size >= px(56)) px(16) else px(10)
            setPadding(pad, pad, pad, pad)
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = px(10); marginEnd = px(10)
            }
        }

    init {
        val gold = Ui.gold(ctx)
        val white = Color.WHITE

        val rewind = icon(R.drawable.ic_replay, px(46), white, circle(Ui.stroke(ctx), Ui.strokeStrong(ctx), px(46)))
        val forward = icon(R.drawable.ic_replay, px(46), white, circle(Ui.stroke(ctx), Ui.strokeStrong(ctx), px(46)), flip = true)
        playBtn.setImageResource(R.drawable.ic_play)
        playBtn.setColorFilter(0xFF1E1A16.toInt())
        playBtn.background = circle(gold, Ui.strokePill(ctx), px(64))
        playBtn.setPadding(px(18), px(18), px(18), px(18))
        playBtn.isClickable = true
        playBtn.layoutParams = LinearLayout.LayoutParams(px(64), px(64)).apply {
            marginStart = px(12); marginEnd = px(12)
        }

        center = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(rewind); addView(playBtn); addView(forward)
        }

        bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundRect(0x66101418, 20, Ui.stroke(ctx))
            setPadding(px(14), px(8), px(14), px(8))
        }
        val times = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        posText.apply { setTextColor(white); textSize = 12f; paint.isFakeBoldText = true; text = "00:00" }
        durText.apply { setTextColor(0xB3FFFFFF.toInt()); textSize = 12f; text = "00:00" }
        times.addView(posText, LinearLayout.LayoutParams(-2, -2))
        times.addView(View(ctx), LinearLayout.LayoutParams(0, px(1), 1f))
        times.addView(durText, LinearLayout.LayoutParams(-2, -2))
        seek.apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(gold)
            thumbTintList = android.content.res.ColorStateList.valueOf(gold)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Ui.strokeStrong(ctx))
            setPadding(0, 0, 0, 0)
        }
        bottom.addView(times, LinearLayout.LayoutParams(-1, -2))
        bottom.addView(seek, LinearLayout.LayoutParams(-1, px(26)))

        val scrim = View(ctx).apply { setBackgroundColor(0x33000000) }
        view.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        view.addView(center, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        view.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(px(12), 0, px(12), px(12)) })

        // Tapping the picture shows or hides the controls; playing hides them by itself after a few seconds.
        scrim.isClickable = true
        scrim.setOnClickListener {
            if (playerProvider() == null) return@setOnClickListener
            if (shown) hide() else show(auto = true)
        }

        playBtn.setOnClickListener {
            val p = playerProvider() ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
            show(auto = true)
        }
        rewind.setOnClickListener {
            val p = playerProvider() ?: return@setOnClickListener
            p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0)); show(auto = true)
        }
        forward.setOnClickListener {
            val p = playerProvider() ?: return@setOnClickListener
            val d = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
            p.seekTo((p.currentPosition + 10_000).coerceAtMost(d)); show(auto = true)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val p = playerProvider() ?: return
                val d = p.duration
                if (d > 0) posText.text = time(d * progress / 1000L)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                dragging = false
                val p = playerProvider() ?: return
                val d = p.duration
                if (d > 0) p.seekTo(d * (sb?.progress ?: 0) / 1000L)
                show(auto = true)
            }
        })
        show(auto = false)
        tick()
    }

    private fun tick() {
        if (released) return
        val p = playerProvider()
        // No player (for example the YouTube page's own player has taken the box): the overlay must not sit on top
        // of it, because its full-size tap catcher would swallow every touch meant for that player.
        if (p == null) { if (view.visibility == View.VISIBLE) hideNow() } else if (detached) show(auto = true)
        if (p != null) {
            val playing = p.isPlaying
            playBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            val d = p.duration.takeIf { it > 0 } ?: 0L
            if (!dragging) {
                val position = p.currentPosition.coerceAtLeast(0L)
                seek.progress = if (d > 0) (position * 1000 / d).toInt() else 0
                posText.text = time(position)
            }
            durText.text = time(d)
        }
        main.postDelayed({ tick() }, 250L)
    }

    fun show(auto: Boolean = false) {
        shown = true; detached = false
        view.visibility = View.VISIBLE
        center.visibility = View.VISIBLE; bottom.visibility = View.VISIBLE
        view.animate().alpha(1f).setDuration(140).start()
        view.isClickable = true
        main.removeCallbacks(hideRun)
        if (auto) main.postDelayed(hideRun, 4_000L)
    }

    private val hideRun = Runnable { if (playerProvider()?.isPlaying == true) hide() }

    fun hide() {
        shown = false
        main.removeCallbacks(hideRun)
        // Fade out, then take the buttons off the screen so they cannot eat a tap meant for the picture. The overlay
        // itself stays in place, invisible, so a tap on the picture still brings the controls back.
        view.animate().alpha(0f).setDuration(180).withEndAction {
            if (!shown) { center.visibility = View.INVISIBLE; bottom.visibility = View.INVISIBLE }
        }.start()
    }

    /** Take the overlay off screen at once, without a fade: used when something else (an embedded player) owns the box. */
    fun hideNow() {
        shown = false; detached = true
        main.removeCallbacks(hideRun)
        view.animate().cancel()
        view.alpha = 0f
        view.visibility = View.GONE
        center.visibility = View.INVISIBLE; bottom.visibility = View.INVISIBLE
    }

    fun release() {
        released = true
        main.removeCallbacks(hideRun)
        main.removeCallbacksAndMessages(null)
    }
}
