package com.vidgrab.app.motion

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout

/** The search icon opens into the whole search bar. The bar's views are the app's own views, moved
 *  into a row at start-up (same instances, same ids), so everything the page already does with the
 *  box keeps working; only the width is animated. */
object SearchExpand {
    fun attach(card: LinearLayout, input: EditText, expanded: Boolean = false) {
        val ctx: Context = card.context
        val dp = ctx.resources.displayMetrics.density
        val row = input.parent?.parent as? LinearLayout ?: return
        if (row.childCount < 2) return
        val field = input.parent as? View ?: return

        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val index = row.indexOfChild(field)
        val others = ArrayList<View>()
        // Every view that shared the row travels with the field, so nothing is lost from the tree
        // (the page looks its search button up by id later).
        for (i in 0 until row.childCount) others.add(row.getChildAt(i))
        // Anything that shared the row with the field (the search button) belongs in the bar.
        row.removeAllViews()
        row.addView(bar, LinearLayout.LayoutParams(0, -2, 1f))
        var first = true
        for (v in others) {
            if (first) { bar.addView(v, LinearLayout.LayoutParams(0, -2, 1f)); first = false }
            else bar.addView(v, LinearLayout.LayoutParams(-2, -2))
        }

        val icon = ImageView(ctx).apply {
            setImageResource(com.vidgrab.app.R.drawable.ic_search)
            setColorFilter(com.vidgrab.app.Ui.secondaryText(ctx))
            contentDescription = ctx.getString(com.vidgrab.app.R.string.search_hint)
            isClickable = true
            isFocusable = true
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
        }
        row.addView(icon, 0, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))

        fun setExpanded(open: Boolean, animate: Boolean) {
            val lp = bar.layoutParams as LinearLayout.LayoutParams
            val parentW = row.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
            val target = (parentW - (44 * dp).toInt()).coerceAtLeast(0)
            if (!animate) {
                lp.weight = if (open) 1f else 0f
                lp.width = 0
                bar.layoutParams = lp
                bar.visibility = if (open) View.VISIBLE else View.INVISIBLE
                icon.alpha = if (open) 0f else 1f
                return
            }
            if (open) {
                bar.visibility = View.VISIBLE
                icon.animate().alpha(0f).setDuration(120).start()
                lp.weight = 0f
                val from = if (lp.width > 0) lp.width else 0
                lp.width = from
                bar.layoutParams = lp
                ValueAnimator.ofInt(from, target).apply {
                    duration = 300
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { lp.width = it.animatedValue as Int; bar.layoutParams = lp }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            lp.weight = 1f; lp.width = 0; bar.layoutParams = lp
                        }
                    })
                    start()
                }
                input.requestFocus()
            } else {
                lp.weight = 0f
                val from = if (bar.width > 0) bar.width else target
                lp.width = from
                bar.layoutParams = lp
                icon.animate().alpha(1f).setDuration(180).start()
                ValueAnimator.ofInt(from, 0).apply {
                    duration = 240
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { lp.width = it.animatedValue as Int; bar.layoutParams = lp }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) { bar.visibility = View.INVISIBLE }
                    })
                    start()
                }
            }
        }

        icon.setOnClickListener {
            val opening = bar.visibility != View.VISIBLE
            setExpanded(opening, true)
            if (!opening) input.clearFocus()
        }
        setExpanded(expanded, false)
        // The field opening is the point of the effect, so a focus arriving from anywhere expands it too.
        input.setOnFocusChangeListener { _, has -> if (has && bar.visibility != View.VISIBLE) setExpanded(true, true) }
        if (index >= 0) row.requestLayout()
    }

    /** The same effect for a search field that sits straight on a page instead of inside a card: a search icon
     *  at its start, and the field itself growing out of it. One tap opens it and puts the cursor in it, so it is
     *  one tap to typing; tapping the icon again closes it and clears nothing the user typed. */
    fun attachInline(page: ViewGroup, input: EditText) {
        val ctx = input.context
        val dp = ctx.resources.displayMetrics.density
        val at = page.indexOfChild(input)
        if (at < 0) return
        val lp = input.layoutParams
        page.removeView(input)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = ImageView(ctx).apply {
            setImageResource(com.vidgrab.app.R.drawable.ic_search)
            setColorFilter(com.vidgrab.app.Ui.secondaryText(ctx))
            contentDescription = ctx.getString(com.vidgrab.app.R.string.search_files)
            isClickable = true
            isFocusable = true
            val pad = (10 * dp).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val iconLp = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt())
        row.addView(icon, iconLp)
        val fieldLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT)
        row.addView(input, fieldLp)
        page.addView(row, at, lp)

        fun setOpen(open: Boolean, animate: Boolean) {
            // The space the field has is the row it lives in, not the page: the row is already inset by the page's own
            // margins, so aiming at the page width made the bar wider than its slot and it ran past the right edge.
            // The icon slot closes as the field opens, so the bar grows out of the icon instead of sliding out from
            // behind it and leaving an empty 44dp gap at the start.
            val slot = (44 * dp).toInt()
            val full = (row.width.takeIf { it > 0 } ?: (page.width - slot)).coerceAtLeast(0)
            if (!animate) {
                iconLp.width = if (open) 0 else slot
                icon.layoutParams = iconLp
                icon.alpha = if (open) 0f else 1f
                icon.visibility = if (open) View.GONE else View.VISIBLE
                fieldLp.weight = if (open) 1f else 0f
                fieldLp.width = 0
                input.layoutParams = fieldLp
                input.visibility = if (open) View.VISIBLE else View.INVISIBLE
                return
            }
            if (open) {
                input.visibility = View.VISIBLE
                icon.visibility = View.VISIBLE
                icon.animate().alpha(0f).setDuration(120).start()
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 300
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        iconLp.width = (slot * (1f - f)).toInt()
                        icon.layoutParams = iconLp
                        fieldLp.weight = 0f
                        fieldLp.width = (full * f).toInt()
                        input.layoutParams = fieldLp
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            iconLp.width = 0
                            icon.layoutParams = iconLp
                            icon.visibility = View.GONE
                            fieldLp.weight = 1f
                            fieldLp.width = 0
                            input.layoutParams = fieldLp
                        }
                    })
                    start()
                }
                input.requestFocus()
            } else {
                icon.visibility = View.VISIBLE
                icon.animate().alpha(1f).setDuration(180).start()
                val from = input.width.coerceAtLeast(0)
                ValueAnimator.ofFloat(1f, 0f).apply {
                    duration = 240
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        fieldLp.weight = 0f
                        fieldLp.width = (from * f).toInt()
                        input.layoutParams = fieldLp
                        iconLp.width = (slot * (1f - f)).toInt()
                        icon.layoutParams = iconLp
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            input.visibility = View.INVISIBLE
                            fieldLp.width = 0
                            input.layoutParams = fieldLp
                            iconLp.width = slot
                            icon.layoutParams = iconLp
                        }
                    })
                    start()
                }
                input.clearFocus()
            }
        }
        icon.setOnClickListener { setOpen(input.visibility != View.VISIBLE, true) }
        setOpen(false, false)
    }
}
