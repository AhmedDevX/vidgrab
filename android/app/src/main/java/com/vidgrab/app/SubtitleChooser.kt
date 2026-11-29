package com.vidgrab.app

import android.content.Context
import android.widget.LinearLayout
import android.widget.ScrollView

/** Glass chooser for subtitles, used on the Download page and in the YouTube quality picker.
 *  Step 1: None / Subtitles / Auto-generated captions / Auto-translated. Step 2: the language list. */
object SubtitleChooser {
    private fun list(ctx: Context, title: String, rows: List<Pair<String, () -> Unit>>, tall: Boolean) {
        val parts = GlassDialog.build(ctx, title, null, null, null, null, null)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        for ((label, action) in rows) {
            val r = QualityPicker.glassRow(ctx, R.drawable.ic_file, label, null)
            QualityPicker.setRowStyle(ctx, r, false)
            r.setOnClickListener { parts.dialog.dismiss(); action() }
            col.addView(r)
        }
        val sv = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(col) }
        val maxH = (ctx.resources.displayMetrics.heightPixels * (if (tall) 0.55f else 0.45f)).toInt()
        // Short lists wrap; long lists (translations) scroll inside a fixed height.
        val h = if (rows.size > 6) maxH else LinearLayout.LayoutParams.WRAP_CONTENT
        parts.body.addView(sv, LinearLayout.LayoutParams(-1, h))
        parts.dialog.show()
    }

    fun show(ctx: Context, info: SubInfo, onPick: (SubSel?) -> Unit) {
        fun langs(codes: List<String>, kind: SubKind, original: Boolean, title: Int) {
            val rows = codes.map { c ->
                (Subs.languageName(c) + if (original) " (${ctx.getString(R.string.subs_auto_tag)})" else "") to
                    { onPick(SubSel(kind, c)) }
            }
            list(ctx, ctx.getString(title), rows, true)
        }
        val steps = mutableListOf<Pair<String, () -> Unit>>()
        steps += ctx.getString(R.string.subs_none) to { onPick(null) }
        if (info.real.isNotEmpty()) steps += ctx.getString(R.string.subs_type_real) to
            { langs(Subs.sortedByName(info.real), SubKind.REAL, false, R.string.subs_type_real) }
        if (info.autoOrig.isNotEmpty()) steps += ctx.getString(R.string.subs_type_auto) to
            { langs(info.autoOrig, SubKind.AUTO, true, R.string.subs_type_auto) }
        if (info.autoTranslated.isNotEmpty()) steps += ctx.getString(R.string.subs_type_translated) to
            { langs(Subs.sortedByName(info.autoTranslated), SubKind.AUTO, false, R.string.subs_type_translated) }
        list(ctx, ctx.getString(R.string.subs_title), steps, false)
    }
}
