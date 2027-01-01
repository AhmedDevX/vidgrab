package com.vidgrab.app.motion

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.TextView

/** The button that was tapped becomes the progress: its label changes to the percent, a light fill grows
 *  inside it, and it stops being a button until the job ends. Feed it the app's own progress figures; it
 *  never invents a number. */
class ButtonToProgress(private val button: TextView, private val label: String) {
    private val fill = FillDrawable()
    private var running = false
    private val restore = button.text

    val isRunning: Boolean get() = running

    fun begin() {
        if (running) return
        running = true
        button.isClickable = false
        button.isEnabled = false
        val old = button.foreground
        button.foreground = if (old == null) fill else android.graphics.drawable.LayerDrawable(arrayOf(old, fill))
        button.text = label
        fill.setPercent(0f)
        fill.start()
    }

    fun setPercent(percent: Float) {
        if (!running) return
        val p = percent.coerceIn(0f, 100f)
        fill.setPercent(p / 100f)
        button.text = label + " " + p.toInt() + "%"
    }

    fun finish() {
        if (!running) return
        running = false
        fill.stop()
        button.foreground = null
        button.text = restore
        button.isEnabled = true
        button.isClickable = true
    }

    /** A fill that sweeps while the percent is unknown and holds a real width once it is known. */
    private class FillDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4DFFFFFF }
        private val rect = RectF()
        private var percent = 0f
        private var known = false
        private var sweepPos = 0f
        private var animator: ValueAnimator? = null

        fun setPercent(p: Float) { known = true; percent = p; invalidateSelf() }

        fun start() {
            if (animator != null) return
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
                addUpdateListener { sweepPos = it.animatedValue as Float; if (!known) invalidateSelf() }
                start()
            }
        }

        fun stop() { animator?.cancel(); animator = null }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val r = b.height() / 2f
            if (known) {
                rect.set(b.left.toFloat(), b.top.toFloat(), b.left + b.width() * percent, b.bottom.toFloat())
                canvas.drawRoundRect(rect, r, r, paint)
            } else {
                val w = b.width() * 0.4f
                val x = b.left - w + (b.width() + w) * sweepPos
                rect.set(x, b.top.toFloat(), x + w, b.bottom.toFloat())
                canvas.save()
                canvas.clipRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                canvas.drawRoundRect(rect, r, r, paint)
                canvas.restore()
            }
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
