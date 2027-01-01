package com.vidgrab.app.motion

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** One indicator that travels between places (the bottom bar's tabs) instead of each place drawing its
 *  own. It sits behind the row it belongs to and slides to the chosen child. */
class PillIndicator(context: Context, private val fill: Int, private val edge: Int) {
    val view: View = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke(context.resources.displayMetrics.density.toInt().coerceAtLeast(1), edge)
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private var placed = false

    /** Moves the pill onto [target]'s centre inside [container]. Call after layout; animate=false to snap. */
    fun place(container: ViewGroup, target: View, widthPx: Int, heightPx: Int, animate: Boolean) {
        val rect = Rect()
        try { container.offsetDescendantRectToMyCoords(target, rect) } catch (_: Exception) { return }
        val x = rect.exactCenterX() - widthPx / 2f
        val y = rect.exactCenterY() - heightPx / 2f
        if (view.parent == null) {
            container.addView(view, 0, FrameLayout.LayoutParams(widthPx, heightPx))
            view.translationX = x; view.translationY = y
            placed = true
            return
        }
        if (!animate || !placed) { view.animate().cancel(); view.translationX = x; view.translationY = y; placed = true; return }
        view.animate().translationX(x).translationY(y).setDuration(340).setInterpolator(Spring.glide).start()
    }
}
