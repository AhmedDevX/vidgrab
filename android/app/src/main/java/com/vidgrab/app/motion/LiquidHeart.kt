package com.vidgrab.app.motion

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.DecelerateInterpolator

/** The like heart, filled as a liquid: a gold heart wells up inside the outline, a ring ripples out of
 *  it, and the whole mark bounces once. It draws over the app's own heart image and takes no touches. */
class LiquidHeart(context: Context, private val tint: Int) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * resources.displayMetrics.density
        color = tint
    }
    private val heart = Path()
    private var level = 0f
    private var ripple = 0f
    private var ringAlpha = 0f
    private var pump = 1f

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Fills the heart when liked, drains it when unliked. */
    fun pop(on: Boolean) {
        animate().cancel()
        ValueAnimator.ofFloat(level, if (on) 1f else 0f).apply {
            duration = 300
            interpolator = Spring.soft
            addUpdateListener {
                level = (it.animatedValue as Float).coerceIn(0f, 1f)
                invalidate()
            }
            start()
        }
        ValueAnimator.ofFloat(if (on) 0.72f else 1.1f, 1f).apply {
            duration = 380
            interpolator = Spring.soft
            addUpdateListener {
                pump = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        if (on) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 560
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    ripple = 0.35f + 0.75f * t
                    ringAlpha = 1f - t
                    invalidate()
                }
                start()
            }
        }
    }

    private fun buildHeart(w: Float, h: Float) {
        heart.reset()
        val cx = w / 2f
        val top = h * 0.16f
        val bottom = h * 0.86f
        heart.moveTo(cx, bottom)
        heart.cubicTo(cx - w * 0.5f, h * 0.58f, cx - w * 0.46f, top, cx - w * 0.24f, top)
        heart.cubicTo(cx - w * 0.08f, top, cx, h * 0.24f, cx, h * 0.32f)
        heart.cubicTo(cx, h * 0.24f, cx + w * 0.08f, top, cx + w * 0.24f, top)
        heart.cubicTo(cx + w * 0.46f, top, cx + w * 0.5f, h * 0.58f, cx, bottom)
        heart.close()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        buildHeart(w, h)
        if (ringAlpha > 0f) {
            ring.alpha = (ringAlpha * 220).toInt().coerceIn(0, 255)
            canvas.drawCircle(w / 2f, h / 2f, (w / 2f) * ripple, ring)
        }
        if (level > 0f) {
            fill.alpha = (255 * level).toInt().coerceIn(0, 255)
            canvas.save()
            // The liquid rises from the bottom of the heart.
            canvas.clipRect(0f, h * (1f - level), w, h)
            canvas.scale(pump, pump, w / 2f, h / 2f)
            canvas.drawPath(heart, fill)
            canvas.restore()
        }
    }
}
