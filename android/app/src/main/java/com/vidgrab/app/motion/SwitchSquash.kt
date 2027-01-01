package com.vidgrab.app.motion

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.CompoundButton

/** Squash and stretch on a switch when it is toggled: it stretches along its length, squashes across
 *  it, then springs back. Presentation only: the switch's own checked state, listeners and saved
 *  value are untouched, and a switch that already carries a click listener is left exactly as it is. */
object SwitchSquash {
    fun apply(vararg switches: CompoundButton?) {
        switches.filterNotNull().forEach { apply(it) }
    }

    fun apply(sw: CompoundButton) {
        // A click listener is how the squash is triggered, because replacing the checked-change listener
        // would drop the app's own save-on-toggle handler. If one is already there, do not take its place.
        if (sw.hasOnClickListeners()) return
        sw.setOnClickListener { squash(sw) }
    }

    private fun squash(v: View) {
        v.animate().cancel()
        val sx = PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.14f, 0.98f, 1f)
        val sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.86f, 1.02f, 1f)
        ObjectAnimator.ofPropertyValuesHolder(v, sx, sy).apply {
            duration = 320
            interpolator = OvershootInterpolator(1.4f)
            start()
        }
    }
}
