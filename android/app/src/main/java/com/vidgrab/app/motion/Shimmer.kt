package com.vidgrab.app.motion

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator

/** A loading placeholder that breathes: the grey block with a light band sweeping across it. It replaces
 *  the plain grey drawable on a skeleton row; nothing else about the row changes. */
class ShimmerDrawable(private val radius: Float, private val base: Int, private val highlight: Int) : Drawable() {
    private val block = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = base }
    private val band = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clip = Path()
    private var pos = 0f
    private var animator: ValueAnimator? = null

    private val sweep = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { pos = it.animatedValue as Float; invalidateSelf() }
    }

    fun start() { if (animator == null) { animator = sweep; if (!sweep.isStarted) sweep.start() else sweep.resume() } }
    fun stop() { sweep.pause(); animator = null }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        canvas.drawRoundRect(rect, radius, radius, block)
        val bandW = b.width() * 0.55f
        val x = b.left - bandW + (b.width() + bandW) * pos
        band.shader = LinearGradient(x, 0f, x + bandW, 0f,
            intArrayOf(0x00FFFFFF, highlight, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        canvas.save()
        clip.reset(); clip.addRoundRect(rect, radius, radius, Path.Direction.CW); canvas.clipPath(clip)
        canvas.drawRect(x.coerceAtMost(b.right.toFloat()) - bandW, b.top.toFloat(), x + bandW, b.bottom.toFloat(), band)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { block.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { block.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
