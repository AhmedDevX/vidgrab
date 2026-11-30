package com.vidgrab.app

import android.content.Context
import android.widget.LinearLayout

/** A glass popup list: each entry has a frosted circle icon, same look as the quality picker. */
object GlassMenu {
    class Entry(val icon: Int, val label: String, val danger: Boolean = false, val selected: Boolean = false, val action: () -> Unit)

    fun show(ctx: Context, title: String, entries: List<Entry>) {
        val parts = GlassDialog.build(ctx, title, null, null, null, null, null)
        val dp = ctx.resources.displayMetrics.density
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        for (e in entries) {
            val row = QualityPicker.glassRow(ctx, e.icon, e.label, null, titleView = {
                if (e.danger) it.setTextColor(0xFFFFB4A8.toInt())
            })
            QualityPicker.setRowStyle(ctx, row, e.selected)
            row.setOnClickListener { parts.dialog.dismiss(); e.action() }
            col.addView(row)
        }
        parts.body.addView(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * dp).toInt() })
        parts.dialog.show()
    }
}
