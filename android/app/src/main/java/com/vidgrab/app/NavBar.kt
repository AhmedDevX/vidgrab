package com.vidgrab.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

/** Floating bottom bar: a rounded-rectangle glass card with a thin translucent
 *  border. Only the selected item shows its label. This is layering and
 *  transparency only; there is no real blur. */
class NavBar(
    private val context: Context,
    private val items: List<Item>,
    private val onSelect: (Int) -> Unit,
) {
    data class Item(val id: Int, val icon: Int, val label: Int)

    val view: MaterialCardView
    private val row = LinearLayout(context)
    private val cells = mutableListOf<LinearLayout>()
    private var selected = -1
    /** One indicator that travels between the tabs instead of each tab drawing its own circle. */
    private var pill: com.vidgrab.app.motion.PillIndicator? = null

    private fun color(attr: Int, fallback: Int) = MaterialColors.getColor(context, attr, fallback)

    init {
        val dp = context.resources.displayMetrics.density
        val surface = color(com.google.android.material.R.attr.colorSurface, Color.DKGRAY)
        val outline = color(com.google.android.material.R.attr.colorOutline, Color.GRAY)
        // Floating rounded-rectangle glass bar. The tint and the border follow the theme; no real blur,
        // just a translucent fill so the page colour shows through.
        val theme = Ui.themeName(context)
        val light = theme == "light"
        val fill = when (theme) {
            "light" -> 0xB8FFFFFF.toInt()
            "glass" -> 0x33FFFFFF
            "sky" -> 0xF212151E.toInt()
            else -> 0x26FFFFFF
        }
        val edge = if (light) 0x26000000 else if (theme == "sky") 0xFF14202A.toInt() else 0x38FFFFFF
        view = MaterialCardView(context).apply {
            radius = 28 * dp
            cardElevation = 0f
            setCardBackgroundColor(fill)
            strokeColor = edge
            strokeWidth = dp.toInt().coerceAtLeast(1)
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt()) }
        }
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding((2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), (10 * dp).toInt())
        items.forEachIndexed { i, it ->
            val cell = LinearLayout(context).apply {
                id = it.id
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = context.getString(it.label)
                setPadding((2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
                setOnClickListener { select(i) }
            }
            val icon = ImageView(context).apply {
                setImageResource(it.icon)
                tag = "icon"
            }
            // Each icon sits on a round frosted-glass circle.
            val circle = FrameLayout(context).apply {
                tag = "circle"
                background = glassCircle(false, Color.WHITE)
            }
            circle.addView(icon, FrameLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt(), Gravity.CENTER))
            cell.addView(circle, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
            val label = TextView(context).apply {
                text = context.getString(it.label)
                textSize = 10f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                tag = "label"
                setPadding(0, (3 * dp).toInt(), 0, 0)
                paint.isFakeBoldText = true
            }
            cell.addView(label, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            cells += cell
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        view.addView(row)
        // Re-place the pill when the bar is laid out again (rotation, a different width).
        row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val t = cells.getOrNull(selected)?.findViewWithTag<View>("circle") ?: return@addOnLayoutChangeListener
            val d = context.resources.displayMetrics.density
            view.post { pill?.place(view, row, t, (44 * d).toInt(), (44 * d).toInt(), false) }
        }
    }

    private fun glassCircle(on: Boolean, accent: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        val d = context.resources.displayMetrics.density
        if (on) {
            setColor(ColorUtils.setAlphaComponent(accent, 0x38))
            setStroke(d.toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(accent, 0x99))
        } else {
            setColor(if (Ui.sky(context)) 0xFF1B1E27.toInt() else 0x1AFFFFFF)
            setStroke(d.toInt().coerceAtLeast(1), if (Ui.sky(context)) 0xFF14202A.toInt() else 0x2EFFFFFF)
        }
    }

    fun select(index: Int) {
        if (index == selected) { onSelect(index); return }   // re-tap or programmatic return shows the page again
        paint(index)
        onSelect(index)
    }

    /** Mark a place as selected without running its action: used when a page was opened another way. */
    fun highlight(index: Int) {
        if (index == selected) return
        paint(index)
    }

    private fun paint(index: Int) {
        selected = index
        val primary = color(androidx.appcompat.R.attr.colorPrimary, Color.BLUE)
        // The bar's own background decides what reads on it. In the light theme the bar is a near-white card, and
        // Ui.navInactive is the grey that reads on a dark one, so the icons and labels were grey on white - visible
        // on a screenshot, nearly gone on a phone in daylight. His own report: the bar was unreadable in that theme.
        val onLightBar = Ui.themeName(context) == "light"
        val inactive = if (onLightBar) 0xFF57504A.toInt() else Ui.navInactive(context)
        val active = if (onLightBar) Ui.goldDeep(context) else primary
        val d = context.resources.displayMetrics.density
        val indicator = pill ?: com.vidgrab.app.motion.PillIndicator(
            context,
            ColorUtils.setAlphaComponent(active, if (onLightBar) 0x40 else 0x38),
            ColorUtils.setAlphaComponent(active, if (onLightBar) 0xBB else 0x99)
        ).also { pill = it }
        val target = cells.getOrNull(index)?.findViewWithTag<View>("circle") ?: cells.getOrNull(index)
        val w = (44 * d).toInt()
        // The pill is placed from the real window positions. Until that succeeds the cell keeps its own
        // circle, so a placement that cannot be computed can never leave the bar with no mark on it.
        val placed = target != null && indicator.place(view, row, target, w, w, true)
        cells.forEachIndexed { i, cell ->
            val on = i == index
            val icon = cell.findViewWithTag<ImageView>("icon")
            val label = cell.findViewWithTag<TextView>("label")
            // One mark, never two: once the pill has really been placed the cell draws nothing of its own, and
            // until then it keeps the accent circle so the bar can never be left with no indication at all.
            cell.findViewWithTag<View>("circle").background = when {
                on && placed -> GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }
                on -> glassCircle(true, active)
                else -> glassCircle(false, active)
            }
            icon.setColorFilter(if (on) active else inactive)
            label.setTextColor(if (on) active else inactive)
            icon.animate().scaleX(if (on) 1.15f else 1f).scaleY(if (on) 1.15f else 1f).setDuration(160).start()
        }
        if (target != null && !placed) view.post { indicator.place(view, row, target, w, w, false) }
    }
}
