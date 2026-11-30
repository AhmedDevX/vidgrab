package com.vidgrab.app

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/** Press feedback for a button: it shrinks a little while pressed, springs back on release, and shows a light ripple. */
object Press {
    fun apply(v: View, round: Boolean = false) {
        val mask = GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); if (round) shape = GradientDrawable.OVAL else cornerRadius = 1000f }
        v.foreground = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask)
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(OvershootInterpolator(2f)).start()
            }
            false
        }
    }
}
