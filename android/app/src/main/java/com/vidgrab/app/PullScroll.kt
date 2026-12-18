package com.vidgrab.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ScrollView

/**
 * A ScrollView that reports a downward drag made while it is already at the top as a pull-to-refresh.
 *
 * The gesture is the same one the Downloads list uses, so the whole app behaves alike: pull down at the top, the page
 * says it is refreshing, and what happens next is a real rescan and re-query by the page that owns this view, not a
 * redraw of the list it already holds.
 */
class PullScroll : ScrollView {
    // The two constructors Android's layout inflater looks up by name. Without the (Context, AttributeSet) one the
    // inflater throws NoSuchMethodException and the whole layout fails, which closed the app on launch in 1.6.18-test.
    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle)


    /** What a pull asks for. Set by the page; a page without one simply scrolls as before. */
    var onPull: (() -> Unit)? = null

    private var downY = 0f
    private var downX = 0f
    private var armed = false
    private val dp = resources.displayMetrics.density

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = ev.y; downX = ev.x; armed = false }
            MotionEvent.ACTION_MOVE -> {
                if (!armed && scrollY <= 0) {
                    val dy = ev.y - downY
                    if (dy > 56 * dp && kotlin.math.abs(ev.x - downX) < 40 * dp) armed = true
                }
            }
            MotionEvent.ACTION_CANCEL -> armed = false
            MotionEvent.ACTION_UP -> if (armed) {
                armed = false
                post { onPull?.invoke() }
            }
        }
        return super.onTouchEvent(ev)
    }
}
