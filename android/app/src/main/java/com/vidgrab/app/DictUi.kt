package com.vidgrab.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Glass dialog for the bundled offline dictionary: type a word (Arabic, Egyptian or English)
 *  and matching entries appear as you type. Works fully offline. */
object DictUi {
    fun show(ctx: Context, initial: String = "") {
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val parts = GlassDialog.build(ctx, ctx.getString(R.string.dict_title),
            ctx.getString(R.string.dict_hint), null, null, ctx.getString(R.string.help_close), null)
        val input = EditText(ctx).apply {
            hint = ctx.getString(R.string.dict_hint_word)
            setHintTextColor(0x80FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 16f
            setSingleLine()
            background = GradientDrawable().apply {
                cornerRadius = 14 * dp; setColor(0x22FFFFFF); setStroke(px(1), 0x33FFFFFF)
            }
            setPadding(px(14), 0, px(14), 0)
            setText(initial)
            setSelection(initial.length)
        }
        val status = TextView(ctx).apply { textSize = 12f; setTextColor(0xFFD9CDBF.toInt()); setPadding(px(2), px(6), 0, 0) }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(col)
        }
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.35f).toInt()
        parts.body.addView(input, LinearLayout.LayoutParams(-1, px(46)))
        parts.body.addView(status)
        parts.body.addView(sv, LinearLayout.LayoutParams(-1, maxH).apply { topMargin = px(6) })
        parts.body.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.dict_credit); textSize = 11f; setTextColor(0x99FFFFFF.toInt())
            setPadding(0, px(8), 0, 0)
        })

        val handler = Handler(Looper.getMainLooper())
        var pending: Runnable? = null
        fun render(rows: List<Dict.Line>, query: String) {
            col.removeAllViews()
            if (query.isBlank()) { status.text = ""; return }
            if (rows.isEmpty()) { status.text = ctx.getString(R.string.dict_none); return }
            status.text = ctx.getString(R.string.dict_count, rows.size)
            for (r in rows) {
                val line = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(4), px(8), px(4), px(8))
                }
                line.addView(TextView(ctx).apply {
                    text = r.display + if (r.egyptian) "  " + ctx.getString(R.string.dict_egyptian) else ""
                    textSize = 15f; paint.isFakeBoldText = true; setTextColor(0xFFE3C99F.toInt())
                }, LinearLayout.LayoutParams(0, -2, 1f))
                line.addView(TextView(ctx).apply {
                    text = r.gloss; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.END
                }, LinearLayout.LayoutParams(0, -2, 1.4f).apply { marginStart = px(10) })
                col.addView(line)
            }
        }
        fun schedule() {
            pending?.let { handler.removeCallbacks(it) }
            val r = Runnable { render(Dict.lookup(ctx, input.text.toString()), input.text.toString().trim()) }
            pending = r
            handler.postDelayed(r, 220)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { schedule() }
        })
        if (initial.isNotBlank()) schedule()
        parts.dialog.show()
        input.post {
            input.requestFocus()
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }
}
