package com.vidgrab.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator

/** Rounded progress bar with a sand gradient fill that glides to each new value and carries a moving shine. */
class GlowProgress(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clip = Path()
    private var shown = 0f
    private var shinePos = 0f
    private var glide: ValueAnimator? = null
    private val sweep = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1300; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { shinePos = it.animatedValue as Float; invalidate() }
    }

    private var indeterminate = false

    /** The bar never draws shorter than this, so a download that has just started (0%) still shows a live bar
     *  instead of an empty track. 5 dp: visible at any density, small enough not to look like progress. */
    private val minFillPx = 5 * dp

    /** While true (preparing, merging...) a soft block sweeps across the bar instead of a percent. */
    fun setIndeterminate(on: Boolean) {
        if (indeterminate != on) { indeterminate = on; invalidate() }
    }

    private var lastTarget = -1f

    /** Percent 0..100. Animates from the value shown now; repeating the same value is free, so
     *  per-second progress ticks do not restart the glide animation when nothing moved. */
    fun setTarget(percent: Float) {
        val t = percent.coerceIn(0f, 100f)
        if (t == lastTarget) return
        lastTarget = t
        glide?.cancel()
        glide = ValueAnimator.ofFloat(shown, t).apply {
            duration = 380; interpolator = DecelerateInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); sweep.start() }
    override fun onDetachedFromWindow() { sweep.cancel(); glide?.cancel(); super.onDetachedFromWindow() }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (10 * dp).toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = h / 2
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, r, r, track)
        if (indeterminate) {
            val bw = w * 0.38f
            val x = -bw + (w + bw) * shinePos
            rect.set(x.coerceAtLeast(0f), 0f, (x + bw).coerceAtMost(w), h)
            if (rect.width() <= 0f) return
            fill.shader = LinearGradient(x, 0f, x + bw, 0f,
                intArrayOf(Ui.alpha(Ui.goldTop(context), 0), Ui.goldTop(context), Ui.goldDeep(context), Ui.alpha(Ui.goldDeep(context), 0)), null, Shader.TileMode.CLAMP)
            c.save()
            clip.reset(); clip.addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW); c.clipPath(clip)
            c.drawRect(rect, fill)
            c.restore()
            return
        }
        // At least a stub of fill at any percentage, so a download that has just started reads as alive rather
        // than as an empty track. It is a floor on the drawn bar only; the percentage text is the real figure.
        val fw = (w * shown / 100f).coerceAtLeast(minFillPx)
        if (fw <= 0f) return
        fill.shader = LinearGradient(0f, 0f, fw, 0f, Ui.goldTop(context), Ui.goldDeep(context), Shader.TileMode.CLAMP)
        rect.set(0f, 0f, fw, h)
        c.save()
        clip.reset(); clip.addRoundRect(rect, r, r, Path.Direction.CW); c.clipPath(clip)
        c.drawRect(rect, fill)
        val bw = 60 * dp
        val x = -bw + (fw + bw) * shinePos
        shine.shader = LinearGradient(x, 0f, x + bw, 0f,
            intArrayOf(0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        c.drawRect(rect, shine)
        c.restore()
    }
}
