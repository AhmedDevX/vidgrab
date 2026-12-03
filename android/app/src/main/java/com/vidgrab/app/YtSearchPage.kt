package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The YouTube search, opened from the search bar at the top of the YouTube tab: a box with suggestions while typing and
 *  the results as the same big video cards (with channel pages), read with yt-dlp's own search. */
object YtSearchPage {
    fun show(ctx: Context, onDownload: (FeedItem) -> Unit, onPlaylist: (FeedItem) -> Unit) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val feed = FeedView(ctx, 0, { dlg.dismiss(); onDownload(it) }, { dlg.dismiss(); onPlaylist(it) }, {},
            onOpen = { item -> WatchPage.show(ctx, item, { dlg.dismiss(); onDownload(it) }) })
        val input = EditText(ctx).apply {
            hint = ctx.getString(R.string.search_hint); setSingleLine(); textSize = 16f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(Ui.primaryText(ctx)); setHintTextColor(Ui.secondaryText(ctx))
        }
        val sugBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        var seq = 0
        var skip = false
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var pending: Runnable? = null
        fun hideSug() { seq++; pending?.let { handler.removeCallbacks(it) }; sugBox.removeAllViews(); sugBox.visibility = View.GONE }
        fun run(q: String) {
            val t = q.trim(); if (t.isEmpty()) return
            hideSug()
            FeedSource.noteQuery(ctx, t)
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(input.windowToken, 0)
            feed.showList(null)
            scope.launch {
                val list = try {
                    withContext(Dispatchers.IO) { Innertube.anonSearch(t)?.first ?: FeedSource.parse(FeedSource.fetchRaw(ctx, FeedSource.searchUrl(t, 30), 30)) }
                } catch (_: Exception) { emptyList() }
                feed.showList(list)
            }
        }
        input.setOnEditorActionListener { _, _, _ -> run(input.text.toString()); true }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                if (skip) return
                pending?.let { handler.removeCallbacks(it) }
                val t = e?.toString()?.trim() ?: ""
                if (t.length < 2) { hideSug(); return }
                val my = ++seq
                val r = Runnable {
                    scope.launch {
                        val list = withContext(Dispatchers.IO) { Suggest.fetch(t) }
                        if (my != seq) return@launch
                        sugBox.removeAllViews()
                        list.forEach { sug ->
                            sugBox.addView(TextView(ctx).apply {
                                text = sug; textSize = 15.5f; maxLines = 1; setTextColor(Ui.primaryText(ctx))
                                setPadding(px(18), px(10), px(18), px(10))
                                setOnClickListener { skip = true; input.setText(sug); input.setSelection(sug.length); skip = false; run(sug) }
                            }, LinearLayout.LayoutParams(-1, -2))
                        }
                        sugBox.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
                    }
                }
                pending = r
                handler.postDelayed(r, 350)
            }
        })
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(10), px(6), px(6))
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10))
            contentDescription = ctx.getString(android.R.string.cancel)
            setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(px(48), px(48)))
        head.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_search); setColorFilter(Ui.gold(ctx))
            setPadding(px(12), px(12), px(12), px(12))
            contentDescription = ctx.getString(R.string.search_button)
            setOnClickListener { run(input.text.toString()) }
        }, LinearLayout.LayoutParams(px(48), px(48)))
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background(ctx)
            fitsSystemWindows = true
            addView(head); addView(sugBox)
            addView(feed.root, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dlg.setContentView(col)
        dlg.setOnDismissListener { scope.cancel(); feed.destroy() }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        input.requestFocus()
    }
}
