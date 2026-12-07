package com.vidgrab.app

import android.content.Context
import android.widget.LinearLayout

/** A glass popup list: each entry has a frosted circle icon, same look as the quality picker. */
object GlassMenu {
    class Entry(val icon: Int, val label: String, val danger: Boolean = false, val selected: Boolean = false, val colorIcon: Boolean = false, val action: () -> Unit)

    class SheetRow(val label: String, val active: Boolean, val arrow: String?, val action: () -> Unit)

    /** A bottom sheet that slides up over a dimmed screen (drag it down or tap outside to close). The active row is gold
     *  and can carry a small direction arrow. */
    fun showSheet(ctx: Context, title: String, rows: List<SheetRow>) {
        val dp = ctx.resources.displayMetrics.density
        val dlg = try { com.google.android.material.bottomsheet.BottomSheetDialog(ctx) } catch (_: Exception) {
            show(ctx, title, rows.map { r -> Entry(R.drawable.ic_order, r.label, false, r.active, false, r.action) }); return
        }
        val rad = 28 * dp
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (10 * dp).toInt(), 0, (24 * dp).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadii = floatArrayOf(rad, rad, rad, rad, 0f, 0f, 0f, 0f); setColor(Ui.sheetFill(ctx)); setStroke(dp.toInt().coerceAtLeast(1), Ui.strokeMid(ctx))
            }
        }
        col.addView(android.view.View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 3 * dp; setColor(Ui.strokeStrong(ctx)) }
        }, LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL; bottomMargin = (12 * dp).toInt() })
        col.addView(android.widget.TextView(ctx).apply {
            text = title; textSize = 20f; paint.isFakeBoldText = true; setTextColor(android.graphics.Color.WHITE)
            setPadding((24 * dp).toInt(), (4 * dp).toInt(), (24 * dp).toInt(), (10 * dp).toInt())
        })
        for (r in rows) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((24 * dp).toInt(), 0, (24 * dp).toInt(), 0); isClickable = true; isFocusable = true
                val tv = android.util.TypedValue(); ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                if (tv.resourceId != 0) foreground = ctx.getDrawable(tv.resourceId)
            }
            row.addView(android.widget.TextView(ctx).apply {
                text = r.label; textSize = 16.5f; maxLines = 1
                paint.isFakeBoldText = r.active
                setTextColor(if (r.active) Ui.gold(ctx) else android.graphics.Color.WHITE)
                textAlignment = android.view.View.TEXT_ALIGNMENT_VIEW_START
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (r.active && r.arrow != null) row.addView(android.widget.TextView(ctx).apply {
                text = r.arrow; textSize = 20f; paint.isFakeBoldText = true; setTextColor(Ui.gold(ctx))
            })
            row.setOnClickListener { dlg.dismiss(); r.action() }
            col.addView(row, LinearLayout.LayoutParams(-1, (54 * dp).toInt()))
        }
        dlg.setContentView(col)
        dlg.setOnShowListener {
            dlg.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            dlg.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        dlg.show()
    }

    fun show(ctx: Context, title: String, entries: List<Entry>) {
        val parts = GlassDialog.build(ctx, title, null, null, null, null, null)
        val dp = ctx.resources.displayMetrics.density
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        for (e in entries) {
            val row = QualityPicker.glassRow(ctx, e.icon, e.label, null, titleView = {
                if (e.danger) it.setTextColor(0xFFFFB4A8.toInt())
            }, colorIcon = e.colorIcon)
            QualityPicker.setRowStyle(ctx, row, e.selected)
            row.setOnClickListener { parts.dialog.dismiss(); e.action() }
            col.addView(row)
        }
        parts.body.addView(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * dp).toInt() })
        parts.dialog.show()
    }
}
