package com.vidgrab.app.motion

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** One indicator that travels between places (the bottom bar's tabs) instead of each place drawing its
 *  own. It is placed from the two views' window positions, which is exact whatever padding or nesting
 *  sits between them: the first version measured inside the card and put the pill in the corner. */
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

    /** Moves the pill onto [target]'s centre inside [container]. Returns false when the target has not been
     *  laid out yet, so the caller can keep its own mark until the pill can really be placed. */
    fun place(container: ViewGroup, row: View, target: View, widthPx: Int, heightPx: Int, animate: Boolean): Boolean {
        if (target.width <= 0 || target.height <= 0) return false
        // Measured inside the bar, from the row that holds the tabs to the cell that was chosen. Window coordinates
        // were the wrong instrument: the bar slides in with the page, and the pill came out above the tabs and clipped.
        val x = row.left + target.left + (target.width - widthPx) / 2f
        val y = row.top + target.top + (target.height - heightPx) / 2f
        if (view.parent == null) {
            container.addView(view, 0, FrameLayout.LayoutParams(widthPx, heightPx))
            view.translationX = x
            view.translationY = y
            placed = true
            return true
        }
        if (!animate || !placed) {
            view.animate().cancel()
            view.translationX = x
            view.translationY = y
            placed = true
            return true
        }
        view.animate().translationX(x).translationY(y).setDuration(340).setInterpolator(Spring.glide).start()
        return true
    }
}
