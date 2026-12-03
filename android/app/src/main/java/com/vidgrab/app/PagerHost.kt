package com.vidgrab.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Hosts the main tab pages. A horizontal drag moves between them with the finger: the current
 *  page and its neighbour follow the drag, then settle on the nearer one. Children that handle
 *  their own horizontal moves (WebView, chip rows, the player hub's SwipeScroll) keep them via
 *  requestDisallowInterceptTouchEvent, which ViewGroup honours before onInterceptTouchEvent runs. */
class PagerHost(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {

    var pages: List<View> = emptyList()
    var current = 0
    var swipeEnabled = true
    var onSettle: ((Int) -> Unit)? = null
    /** Asked with (current page, finger side +1 = left / -1 = right): true when that page still has an inner page to move to,
     *  so this host must leave the drag alone. Decided here from state, not from a flag the child sets mid-drag. */
    var innerHandles: ((Int, Int) -> Boolean)? = null   // runs the tab's normal entry actions after the move

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var delta = 0        // index step (-1/+1), already resolved for layout direction
    private var phys = 0         // physical side the neighbour sits on (-1 = left, +1 = right)
    private var vel: VelocityTracker? = null

    private val rtl get() = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    /** True while a page is sliding into place: touches in that moment are swallowed so a stray tap cannot open an item. */
    private var settling = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (settling) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; dragging = false
                vel?.recycle(); vel = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                vel?.addMovement(ev)
                if (!dragging && swipeEnabled) {
                    val dx = ev.x - downX; val dy = ev.y - downY
                    if (abs(dx) > slop && abs(dx) > abs(dy) * 1.3f) {
                        val p = if (dx < 0) 1 else -1           // finger left reveals the page on the right
                        val d = if (rtl) -p else p
                        if (innerHandles?.invoke(current, p) == true) return super.onInterceptTouchEvent(ev)
                        if (current + d in pages.indices) {
                            dragging = true; delta = d; phys = p
                            return true
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { vel?.recycle(); vel = null }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (settling) return true
        if (!dragging) return false
        val w = width.toFloat()
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                vel?.addMovement(ev)
                place(ev.x - downX)
            }
            MotionEvent.ACTION_UP -> {
                vel?.addMovement(ev)
                vel?.computeCurrentVelocity(1000)
                val vx = vel?.xVelocity ?: 0f
                vel?.recycle(); vel = null
                val dx = ev.x - downX
                val fling = if (phys == 1) vx < -800 else vx > 800
                val far = if (phys == 1) dx < -w / 4 else dx > w / 4
                settle(if (far || fling) current + delta else current)
            }
            MotionEvent.ACTION_CANCEL -> { vel?.recycle(); vel = null; settle(current) }
        }
        return true
    }

    /** True when a neighbouring page exists on the side the finger drags towards (p: +1 finger left, -1 finger right). */
    fun hasNeighbor(p: Int): Boolean = current + (if (rtl) -p else p) in pages.indices

    private val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

    /** The two moving pages are drawn from a GPU layer while they slide, so a heavy page is not re-drawn every frame. */
    private fun layer(v: View, on: Boolean) { v.setLayerType(if (on) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE, null) }

    private fun place(dx: Float) {
        val w = width.toFloat()
        val next = pages[current + delta]
        if (next.visibility != View.VISIBLE) { layer(pages[current], true); layer(next, true) }
        next.visibility = View.VISIBLE
        pages[current].translationX = dx
        next.translationX = phys * w + dx
    }

    private fun settle(target: Int) {
        dragging = false
        settling = true
        postDelayed({ settling = false }, 700)   // safety net if an animation is cancelled
        val w = width.toFloat()
        val cur = pages[current]
        val next = pages[current + delta]
        // The time follows the distance still to travel, so a short flick and a long drag both end softly.
        val goNext = target != current
        val left = if (goNext) w - abs(cur.translationX) else abs(cur.translationX)
        val dur = (200 + 180 * (left / w).coerceIn(0f, 1f)).toLong()
        if (goNext) {
            cur.animate().translationX(-phys * w).setDuration(dur).setInterpolator(ease).start()
            next.animate().translationX(0f).setDuration(dur).setInterpolator(ease).withEndAction {
                cur.visibility = View.GONE
                cur.translationX = 0f
                next.translationX = 0f
                layer(cur, false); layer(next, false)
                settling = false
                // The tab's own refresh work runs after the slide has finished, not in its last frame.
                post { onSettle?.invoke(target) }
            }.start()
        } else {
            cur.animate().translationX(0f).setDuration(dur).setInterpolator(ease).start()
            next.animate().translationX(phys * w).setDuration(dur).setInterpolator(ease).withEndAction {
                next.visibility = View.GONE
                next.translationX = 0f
                layer(cur, false); layer(next, false)
                settling = false
            }.start()
        }
    }
}
