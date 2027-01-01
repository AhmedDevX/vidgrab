package com.vidgrab.app.motion

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup

/** Cards lean with the scroll: while the list is moving the rows tilt a few degrees the way the finger
 *  throws them, then settle flat when it stops. It only reads the scroll position and sets rotation, so
 *  it cannot change what the list does. */
object VelocityTilt {
    fun attach(scroller: View, maxDeg: Float = 4.5f) {
        val content = (scroller as? ViewGroup)?.getChildAt(0) as? ViewGroup ?: return
        val density = scroller.resources.displayMetrics.density
        val handler = Handler(Looper.getMainLooper())
        var lastY = scroller.scrollY
        val settle = Runnable {
            for (i in 0 until content.childCount) {
                val c = content.getChildAt(i)
                c.animate().rotationX(0f).setDuration(260).setInterpolator(Spring.out).start()
            }
        }
        scroller.viewTreeObserver.addOnScrollChangedListener {
            val y = scroller.scrollY
            val delta = y - lastY
            lastY = y
            if (delta == 0) return@addOnScrollChangedListener
            val v = (delta.coerceIn(-90, 90) / 90f) * maxDeg
            for (i in 0 until content.childCount) {
                val c = content.getChildAt(i)
                c.cameraDistance = 12000f * density
                c.rotationX = -v
            }
            handler.removeCallbacks(settle)
            handler.postDelayed(settle, 110)
        }
    }
}
