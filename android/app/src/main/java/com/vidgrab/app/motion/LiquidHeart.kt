package com.vidgrab.app.motion

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.DecelerateInterpolator

/** The like heart, filled as a liquid: a gold heart wells up inside the outline with a ring rippling
 *  out of it. It draws over the app's own heart image and takes no touches. */
class LiquidHeart(context: Context, private val tint: Int) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * resources.displayMetrics.density; color = tint }
    private val heart = Path()
    private var level = 0f        // 0 = empty, 1 = full
    private var ripple = 0f       // 0..1 ring radius
    private var ringAlpha = 0f

    init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** Fills the heart when liked, drains it when unliked. */
    fun pop(on: Boolean) {
        animate().cancel()
        val target = if (on) 1f else 0f
        val start = level
        android.animation.ValueAnimator.ofFloat(start, target).apply {
            duration = 320
            interpolator = Spring.soft
            addUpdateListener { level = (it.animatedValue as Float).coerceIn(0f, 1f); invalidate() }
            start()
        }
        if (on) {
            ripple = 0.4f; ringAlpha = 0.9f
            animate().setDuration(0).withEndAction(null).start()
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 520
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    ripple = 0.4f + 0.6f * t
                    ringAlpha = 0.9f * (1f - t)
                    invalidate()
                }
                start()
            }
        }
        scaleX = 1f; scaleY = 1f
        animate().scaleX(if (on) 1.18f else 0.92f).scaleY(if (on) 1.18f else 0.92f).setDuration(140)
            .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(Spring.soft).start() }
            .start()
    }

    private fun buildHeart(w: Float, h: Float) {
        heart.reset()
        val cx = w / 2f
        val top = h * 0.14f
        val bottom = h * 0.9f
        val r = w * 0.27f
        heart.moveTo(cx, bottom)
        heart.cubicTo(cx - w * 0.52f, h * 0.56f, cx - w * 0.46f, top, cx - r * 0.55f, top)
        heart.cubicTo(cx - r * 0.2f, top, cx, h * 0.24f, cx, h * 0.3f)
        heart.cubicTo(cx, h * 0.24f, cx + r * 0.2f, top, cx + r * 0.55f, top)
        heart.cubicTo(cx + w * 0.46f, top, cx + w * 0.52f, h * 0.56f, cx, bottom)
        heart.close()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        buildHeart(w, h)
        if (ringAlpha > 0f) {
            ring.alpha = (ringAlpha * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(w / 2f, h / 2f, (w / 2f) * ripple, ring)
        }
        if (level > 0f) {
            fill.alpha = (255 * level).toInt().coerceIn(0, 255)
            canvas.save()
            // The liquid rises from the bottom of the heart.
            val clipTop = h * (1f - level)
            canvas.clipRect(0f, clipTop, w, h)
            canvas.drawPath(heart, fill)
            canvas.restore()
        }
    }
}
