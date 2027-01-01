package com.vidgrab.app.motion

import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/** A button that leans toward the finger: while it is pressed the button shifts a little toward the
 *  point of contact and springs back when the finger lifts. It never consumes the touch, so the
 *  button's own click still fires, and the shift is a translation only (layout and hit area unchanged). */
object Magnetic {
    fun apply(view: View, reachDp: Float = 10f, strength: Float = 0.22f) {
        val dp = view.resources.displayMetrics.density
        val maxShift = reachDp * dp
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val cx = v.width / 2f
                    val cy = v.height / 2f
                    var dx = (e.x - cx) * strength
                    var dy = (e.y - cy) * strength
                    dx = dx.coerceIn(-maxShift, maxShift)
                    dy = dy.coerceIn(-maxShift, maxShift)
                    v.animate().translationX(dx).translationY(dy).setDuration(90).start()
                    false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().translationX(0f).translationY(0f).setDuration(260)
                        .setInterpolator(OvershootInterpolator(1.6f)).start()
                    false
                }
                else -> false
            }
        }
    }
}
