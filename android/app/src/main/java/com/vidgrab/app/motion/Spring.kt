package com.vidgrab.app.motion

import android.view.animation.AnticipateOvershootInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator

/** The few motion curves the kit uses, so every effect settles the same way. No animation library:
 *  these are the platform interpolators the app already uses (Press.kt). */
object Spring {
    /** Comes in fast, overshoots a little, settles: for things that grow or arrive. */
    val soft: Interpolator = OvershootInterpolator(1.2f)

    /** For an indicator sliding between two places. */
    val glide: Interpolator = OvershootInterpolator(0.7f)

    /** For a fill or a fade that must not overshoot. */
    val out: Interpolator = DecelerateInterpolator()

    /** A small pull-back before the move: for a squash that winds up first. */
    val wind: Interpolator = AnticipateOvershootInterpolator(1.1f)
}
