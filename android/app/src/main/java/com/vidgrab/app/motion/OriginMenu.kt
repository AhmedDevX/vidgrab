package com.vidgrab.app.motion

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.vidgrab.app.R
import com.vidgrab.app.Ui

/** A menu that opens out of the point that was pressed instead of the middle of the screen: it grows
 *  from the touch point, stays inside the window, and closes on a tap outside. The rows are the app's
 *  own glass rows, so it reads like the rest of the app. */
object OriginMenu {
    class Entry(val icon: Int, val label: String, val danger: Boolean = false, val action: () -> Unit)

    fun show(anchor: View, touchX: Int, touchY: Int, entries: List<Entry>): PopupWindow? {
        if (entries.isEmpty()) return null
        val ctx: Context = anchor.context
        val dp = ctx.resources.displayMetrics.density
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 22 * dp
                setColor(Ui.sheetFill(ctx))
                setStroke((1.1f * dp).toInt().coerceAtLeast(1), Ui.strokeStrong(ctx))
            }
        }
        val pop = PopupWindow(card, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        pop.isOutsideTouchable = true
        pop.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pop.elevation = 14f * dp
        for (e in entries) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding((16 * dp).toInt(), (12 * dp).toInt(), (22 * dp).toInt(), (12 * dp).toInt())
                minimumWidth = (196 * dp).toInt()
            }
            val circle = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Ui.stroke(ctx))
                }
            }
            circle.addView(ImageView(ctx).apply {
                setImageResource(e.icon)
                setColorFilter(if (e.danger) 0xFFFFB4A8.toInt() else Ui.gold(ctx))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()))
            row.addView(circle, LinearLayout.LayoutParams((30 * dp).toInt(), (30 * dp).toInt()))
            row.addView(TextView(ctx).apply {
                text = e.label
                textSize = 15f
                maxLines = 1
                setTextColor(if (e.danger) 0xFFFFB4A8.toInt() else Ui.strongText(ctx))
                setPadding((12 * dp).toInt(), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.setOnClickListener { pop.dismiss(); e.action() }
            card.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        // Grow from the press: pivot at the point inside the popup, then scale and fade in.
        card.alpha = 0f
        card.scaleX = 0.7f
        card.scaleY = 0.7f
        card.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val screenW = ctx.resources.displayMetrics.widthPixels
        val screenH = ctx.resources.displayMetrics.heightPixels
        val w = card.measuredWidth
        val h = card.measuredHeight
        val x = (touchX - w / 2).coerceIn(0, (screenW - w).coerceAtLeast(0))
        val y = (touchY - (12 * dp).toInt()).coerceIn(0, (screenH - h).coerceAtLeast(0))
        card.pivotX = (touchX - x).toFloat().coerceIn(0f, w.toFloat())
        card.pivotY = 0f
        pop.showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
        // The animation has to start once the popup's own window exists: started straight after showAtLocation the
        // card has no parent yet, the animator is dropped, and the menu appeared at full size with no motion.
        pop.contentView.post {
            pop.contentView.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(220).setInterpolator(Spring.soft).start()
        }
        return pop
    }

    /** Convenience: opens from the pressed view's own centre. */
    fun showFrom(anchor: View, entries: List<Entry>): PopupWindow? {
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        return show(anchor, loc[0] + anchor.width / 2, loc[1] + anchor.height / 2, entries)
    }
}
