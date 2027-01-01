package com.vidgrab.app.motion

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.TextView

/** A dangerous button that fills while the finger stays on it and confirms when the fill is complete.
 *  While it fills the label changes to the hint, so the hold is not a hidden gesture. A quick tap still
 *  does what the button did before, so a flow that worked by tapping cannot lock the user out. */
object HoldToConfirm {
    const val DEFAULT_MS = 700L

    fun apply(view: View, holdMs: Long = DEFAULT_MS, tapStillConfirms: Boolean = true, hint: String? = null) {
        val fill = FillDrawable()
        val old = view.foreground
        view.foreground = if (old == null) fill else LayerDrawable(arrayOf(old, fill))
        val textView = view as? TextView
        val originalLabel = textView?.text
        var downAt = 0L
        var animator: ValueAnimator? = null
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = SystemClock.uptimeMillis()
                    fill.setProgress(0f)
                    if (hint != null && textView != null && originalLabel != null) {
                        textView.text = hint
                        textView.alpha = 0.85f
                    }
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    animator?.cancel()
                    animator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = holdMs
                        interpolator = LinearInterpolator()
                        addUpdateListener { fill.setProgress(it.animatedValue as Float) }
                        start()
                    }
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val inside = e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height
                    if (!inside) { cancel(animator, fill, textView, originalLabel); animator = null }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancel(animator, fill, textView, originalLabel)
                    animator = null
                    false
                }
                MotionEvent.ACTION_UP -> {
                    val held = SystemClock.uptimeMillis() - downAt
                    val complete = animator != null && held >= holdMs
                    animator?.cancel()
                    animator = null
                    if (textView != null && originalLabel != null) {
                        textView.text = originalLabel
                        textView.alpha = 1f
                    }
                    if (complete) {
                        fill.setProgress(1f)
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        v.performClick()
                        true
                    } else {
                        fill.setProgress(0f)
                        if (tapStillConfirms) false else { v.performClick(); true }
                    }
                }
                else -> false
            }
        }
    }

    private fun cancel(animator: ValueAnimator?, fill: FillDrawable, tv: TextView?, label: CharSequence?) {
        animator?.cancel()
        fill.setProgress(0f)
        if (tv != null && label != null) {
            tv.text = label
            tv.alpha = 1f
        }
    }

    /** The fill: a light that grows from the left edge with a bright leading edge, so it reads as a
     *  progress and not as a pressed tint. */
    private class FillDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59FFFFFF }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt() }
        private val rect = RectF()
        private var progress = 0f

        fun setProgress(p: Float) {
            val v = p.coerceIn(0f, 1f)
            if (v == progress) return
            progress = v
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            if (progress <= 0f) return
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val r = b.height() / 2f
            val right = b.left + b.width() * progress
            rect.set(b.left.toFloat(), b.top.toFloat(), right, b.bottom.toFloat())
            canvas.drawRoundRect(rect, r, r, paint)
            if (progress < 0.995f) {
                canvas.drawRect(right - 1.5f, b.top + b.height() * 0.15f, right + 1.5f,
                    b.bottom - b.height() * 0.15f, edge)
            }
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            edge.alpha = alpha
        }

        override fun setColorFilter(cf: android.graphics.ColorFilter?) {
            paint.colorFilter = cf
            edge.colorFilter = cf
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
