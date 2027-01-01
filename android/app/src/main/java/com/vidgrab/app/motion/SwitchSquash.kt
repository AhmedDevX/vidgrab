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
        // Big enough to see on a 52 dp switch: a 1.1x nudge read as nothing on his phone.
        val sx = PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.26f, 0.96f, 1f)
        val sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.76f, 1.03f, 1f)
        ObjectAnimator.ofPropertyValuesHolder(v, sx, sy).apply {
            duration = 380
            interpolator = OvershootInterpolator(1.6f)
            start()
        }
    }
}
