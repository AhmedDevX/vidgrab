package com.vidgrab.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/** Hue/saturation colour wheel. Brightness is set separately (value 0 = black). */
class ColorWheelView(context: Context) : View(context) {
    private val hsv = floatArrayOf(30f, 0.5f, 1f)
    private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val satPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE }
    private val ringShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 7f; color = Color.BLACK }
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    var onChange: ((Int) -> Unit)? = null

    val color: Int get() = Color.HSVToColor(hsv)

    fun setColor(c: Int) {
        Color.colorToHSV(c, hsv)
        invalidate()
    }

    fun setBrightness(v: Float) {
        hsv[2] = v.coerceIn(0f, 1f)
        invalidate()
        onChange?.invoke(color)
    }

    val brightness: Float get() = hsv[2]

    override fun onMeasure(w: Int, h: Int) {
        val size = min(MeasureSpec.getSize(w), (300 * resources.displayMetrics.density).toInt())
        setMeasuredDimension(size, size)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        cx = w / 2f; cy = h / 2f; radius = min(w, h) / 2f - 8f
        val hues = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }
        wheelPaint.shader = SweepGradient(cx, cy, hues, null)
        satPaint.shader = RadialGradient(cx, cy, radius, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawCircle(cx, cy, radius, wheelPaint)
        canvas.drawCircle(cx, cy, radius, satPaint)
        // darken the wheel as brightness goes down
        dimPaint.color = Color.argb(((1f - hsv[2]) * 255).toInt(), 0, 0, 0)
        canvas.drawCircle(cx, cy, radius, dimPaint)
        val a = Math.toRadians(hsv[0].toDouble())
        val r = hsv[1] * radius
        val px = cx + (r * Math.cos(a)).toFloat()
        val py = cy + (r * Math.sin(a)).toFloat()
        canvas.drawCircle(px, py, 14f, ringShadow)
        canvas.drawCircle(px, py, 14f, ring)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        val dx = e.x - cx
        val dy = e.y - cy
        var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (deg < 0) deg += 360f
        hsv[0] = deg
        hsv[1] = (hypot(dx, dy) / radius).coerceIn(0f, 1f)
        invalidate()
        onChange?.invoke(color)
        return true
    }
}
