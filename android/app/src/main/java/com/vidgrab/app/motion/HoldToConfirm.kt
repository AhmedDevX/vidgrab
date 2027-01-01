package com.vidgrab.app.motion

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator

/** A dangerous button that fills while the finger stays on it and confirms when the fill is complete.
 *  A quick tap still does what the button did before, so a flow that worked by tapping cannot lock the
 *  user out; the hold is an extra, deliberate path. Purely visual and additive: the button's own click
 *  listener is the thing that runs, through performClick(). */
object HoldToConfirm {
    const val DEFAULT_MS = 700L

    fun apply(view: View, holdMs: Long = DEFAULT_MS, tapStillConfirms: Boolean = true) {
        val fill = FillDrawable()
        val old = view.foreground
        view.foreground = if (old == null) fill else LayerDrawable(arrayOf(old, fill))
        var downAt = 0L
        var animator: ValueAnimator? = null
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = SystemClock.uptimeMillis()
                    fill.setProgress(0f)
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
                    // A finger that slides off the button cancels the hold, the way a swipe-away does elsewhere.
                    val inside = e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height
                    if (!inside) { animator?.cancel(); animator = null; fill.setProgress(0f) }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    animator?.cancel(); animator = null; fill.setProgress(0f)
                    false
                }
                MotionEvent.ACTION_UP -> {
                    val held = SystemClock.uptimeMillis() - downAt
                    val complete = animator != null && held >= holdMs
                    animator?.cancel(); animator = null
                    if (complete) {
                        fill.setProgress(1f)
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        // Consume this one: the fill already did the confirming, and letting the touch
                        // continue would run the click a second time.
                        v.performClick()
                        true
                    } else {
                        fill.setProgress(0f)
                        // A short tap keeps the old behaviour when the screen asks for it.
                        if (tapStillConfirms) false else { v.performClick(); true }
                    }
                }
                else -> false
            }
        }
    }

    /** The fill itself: a soft light that grows from the left edge across the button. */
    private class FillDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3DFFFFFF }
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
            rect.set(b.left.toFloat(), b.top.toFloat(), b.left + b.width() * progress, b.bottom.toFloat())
            canvas.drawRoundRect(rect, r, r, paint)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
