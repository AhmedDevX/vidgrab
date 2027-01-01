package com.vidgrab.app.motion

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator
import android.widget.TextView

/** The button that was tapped becomes the progress: its label turns into the percent and a fill grows
 *  inside the same pill, in place. The fill is drawn as part of the button's own background, so it can
 *  never end up behind the button's shape (a foreground drawable did, and nothing showed on the phone).
 *  It only ever shows figures the app publishes; it never invents progress. */
class ButtonToProgress(private val button: TextView, private val label: String) {
    private val originalBackground: Drawable? = button.background
    private val originalText: CharSequence = button.text
    private val fill = FillDrawable()
    private var running = false

    val isRunning: Boolean get() = running

    fun begin() {
        if (running) return
        running = true
        button.isClickable = false
        button.isEnabled = false
        button.background = Overlay(originalBackground, fill)
        button.text = label
        fill.setPercent(0f)
        fill.start()
    }

    fun setPercent(percent: Float) {
        if (!running) return
        val p = percent.coerceIn(0f, 100f)
        fill.setPercent(p / 100f)
        button.text = label + "  " + p.toInt() + "%"
    }

    fun finish() {
        if (!running) return
        running = false
        fill.stop()
        button.background = originalBackground
        button.text = originalText
        button.isEnabled = true
        button.isClickable = true
    }

    /** Draws the button's own shape first and the fill on top of it, inside the same bounds. */
    private class Overlay(private val base: Drawable?, private val top: Drawable) : Drawable() {
        init {
            base?.callback = this
            top.callback = this
        }

        override fun draw(canvas: Canvas) {
            base?.draw(canvas)
            top.draw(canvas)
        }

        override fun onBoundsChange(bounds: Rect) {
            base?.bounds = bounds
            top.bounds = bounds
        }

        override fun setAlpha(alpha: Int) {
            base?.alpha = alpha
            top.alpha = alpha
        }

        override fun setColorFilter(cf: ColorFilter?) {
            base?.colorFilter = cf
            top.colorFilter = cf
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun setCallback(cb: Callback?) {
            super.setCallback(cb)
            base?.callback = cb
            top.callback = cb
        }
    }

    private class FillDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF }
        private val rect = RectF()
        private var percent = 0f
        private var known = false
        private var sweepPos = 0f
        private var animator: ValueAnimator? = null

        fun setPercent(p: Float) {
            known = true
            percent = p
            invalidateSelf()
        }

        fun start() {
            if (animator != null) return
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    sweepPos = it.animatedValue as Float
                    if (!known) invalidateSelf()
                }
                start()
            }
        }

        fun stop() {
            animator?.cancel()
            animator = null
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val r = b.height() / 2f
            canvas.save()
            canvas.clipRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
            if (known) {
                val right = b.left + b.width() * percent
                rect.set(b.left.toFloat(), b.top.toFloat(), right, b.bottom.toFloat())
                canvas.drawRoundRect(rect, r, r, paint)
                if (percent > 0.01f && percent < 0.99f) {
                    canvas.drawRect(right - 1.5f, b.top + b.height() * 0.18f, right + 1.5f,
                        b.bottom - b.height() * 0.18f, edge)
                }
            } else {
                val w = b.width() * 0.42f
                val x = b.left - w + (b.width() + w) * sweepPos
                rect.set(x, b.top.toFloat(), x + w, b.bottom.toFloat())
                canvas.drawRoundRect(rect, r, r, paint)
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            edge.alpha = alpha
        }

        override fun setColorFilter(cf: ColorFilter?) {
            paint.colorFilter = cf
            edge.colorFilter = cf
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
