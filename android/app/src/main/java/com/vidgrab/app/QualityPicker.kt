package com.vidgrab.app

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest

/** Glass quality picker used when a download starts from the YouTube tab. It lists the qualities
 *  and, once the link has been read, a Subtitles row. Reading the link starts when the picker opens,
 *  so the wait overlaps with choosing, and the download reuses the saved result. */
object QualityPicker {
    private const val SOFT = 0xFFD9CDBF.toInt()

    private fun label(act: Activity, q: Quality) = when (q.label) {
        "Best quality" -> act.getString(R.string.q_best_quality)
        "Audio MP3" -> act.getString(R.string.q_audio_mp3)
        "Audio M4A" -> act.getString(R.string.q_audio_m4a)
        else -> q.label
    }

    /** A glass row: frosted circle with an icon, then a title and a second line. */
    fun glassRow(act: android.content.Context, icon: Int, title: String, sub: String?, titleView: ((TextView) -> Unit)? = null,
                         subView: ((TextView) -> Unit)? = null, colorIcon: Boolean = false): LinearLayout {
        val dp = act.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        return LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            setPadding(px(10), px(8), px(14), px(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) }
            val circle = FrameLayout(act).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(Ui.surfaceHigh(act)); setStroke(px(1).coerceAtLeast(1), 0x59FFFFFF)
                }
            }
            circle.addView(ImageView(act).apply {
                setImageResource(icon)
                if (!colorIcon) setColorFilter(Ui.goldLight(act))   // a real app icon keeps its own colours
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(if (colorIcon) px(38) else px(20), if (colorIcon) px(38) else px(20), Gravity.CENTER))
            addView(circle, LinearLayout.LayoutParams(px(42), px(42)))
            val tx = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            tx.addView(TextView(act).apply {
                text = title; textSize = 16f; paint.isFakeBoldText = true; setTextColor(0xFFFFFFFF.toInt())
                titleView?.invoke(this)
            })
            if (sub != null) tx.addView(TextView(act).apply {
                text = sub; textSize = 12.5f; setTextColor(SOFT); subView?.invoke(this)
            })
            addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12) })
        }
    }

    fun setRowStyle(act: android.content.Context, row: View, selected: Boolean) {
        val dp = act.resources.displayMetrics.density
        row.background = GradientDrawable().apply {
            cornerRadius = 26 * dp
            if (selected) { setColor(Ui.alpha(Ui.gold(act), 0x33)); setStroke((1.8f * dp).toInt().coerceAtLeast(1), Ui.gold(act)) }
            else { setColor(Ui.surfaceFaint(act)); setStroke((1f * dp).toInt().coerceAtLeast(1), Ui.stroke(act)) }
        }
    }

    /** One option row of the sheet: icon, title, size (filled in once the link is read), radio circle. */
    private class Opt(val view: LinearLayout, val size: TextView, val radio: FrameLayout)

    /** The second line of one quality row: the size of the exact streams that will be fetched. When the read has
     *  nothing at that height the row says the tallest height the video does have instead of a bare dash, so a
     *  quality is never picked as if it would be saved at a height the site does not offer.
     *  [topAny] is the tallest picture in any codec (0 when unknown: the list itself then decides).
     *  One definition for every quality list: this sheet and the list on the main screen both call it. */
    fun rowSizeText(act: android.content.Context, fmts: List<Fmt>, q: Quality, seconds: Long, topAny: Int): String {
        val pick = SizeEstimate.pickFor(fmts, q.format, q.audioOnly, q.audioFormat, seconds)
        if (pick != null) return pick.bytes?.let { SizeEstimate.format(it) } ?: "\u2014"
        val cap = SizeEstimate.maxHeightOf(q.format)
        val top = if (topAny > 0) topAny else (fmts.filter { it.hasVideo }.maxOfOrNull { it.height } ?: 0)
        if (q.audioOnly || cap == null || top <= 0) return "\u2014"
        return act.getString(R.string.q_top_available, minOf(top, cap))
    }

    fun show(act: Activity, url: String, prefs: SharedPreferences, onStart: (Quality, SubSel?, Boolean) -> Unit) {
        var info: SubInfo? = null
        var done = false
        var sel: SubSel? = null
        var refresh: () -> Unit = {}
        var qi = prefs.getInt("last_q", 2).coerceIn(0, QUALITIES.size - 1)
        var alive = true
        val dp = act.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val gold = Ui.gold(act)

        val dlg = com.google.android.material.bottomsheet.BottomSheetDialog(act)
        val rad = 28 * dp
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(10), px(20), px(20))
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(rad, rad, rad, rad, 0f, 0f, 0f, 0f); setColor(Ui.sheetFill(act)); setStroke(dp.toInt().coerceAtLeast(1), Ui.strokeMid(act))
            }
        }
        col.addView(View(act).apply { background = GradientDrawable().apply { cornerRadius = 3 * dp; setColor(Ui.strokeStrong(act)) } },
            LinearLayout.LayoutParams(px(40), px(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(12) })
        col.addView(TextView(act).apply {
            text = act.getString(R.string.dl_video_as); textSize = 20f; paint.isFakeBoldText = true; setTextColor(0xFFFFFFFF.toInt())
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6) })
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(act).apply { isVerticalScrollBarEnabled = false; addView(list) }
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val opts = HashMap<Int, Opt>()
        val sizeTexts = arrayOfNulls<String>(QUALITIES.size)
        lateinit var subRow: LinearLayout
        var subValue: TextView? = null

        fun section(text: String, into: LinearLayout) = into.addView(TextView(act).apply {
            this.text = text; textSize = 13.5f; setTextColor(SOFT); textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14); bottomMargin = px(2) })

        fun opt(idx: Int, title: String, into: LinearLayout) {
            val q = QUALITIES[idx]
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isClickable = true; isFocusable = true; setPadding(0, px(2), 0, px(2))
            }
            row.addView(ImageView(act).apply {
                setImageResource(if (q.audioOnly) R.drawable.ic_note else R.drawable.ic_play); setColorFilter(SOFT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(14) })
            row.addView(TextView(act).apply {
                text = title; textSize = 16f; setTextColor(0xFFFFFFFF.toInt()); textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val size = TextView(act).apply { textSize = 13.5f; setTextColor(SOFT); layoutDirection = View.LAYOUT_DIRECTION_LTR }
            row.addView(size, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(12); marginStart = px(8) })
            val radio = FrameLayout(act)
            radio.addView(ImageView(act).apply { setImageResource(R.drawable.ic_check); setColorFilter(Ui.ink(act)); tag = "tick" },
                FrameLayout.LayoutParams(px(14), px(14), Gravity.CENTER))
            row.addView(radio, LinearLayout.LayoutParams(px(24), px(24)))
            into.addView(row, LinearLayout.LayoutParams(-1, px(52)))
            row.setOnClickListener { qi = idx; prefs.edit().putInt("last_q", idx).apply(); refresh() }
            opts[idx] = Opt(row, size, radio)
        }

        section(act.getString(R.string.sec_music), list)
        opt(6, act.getString(R.string.q_fast), list)
        opt(5, act.getString(R.string.q_classic_mp3), list)
        section(act.getString(R.string.sec_video), list)
        opt(4, act.getString(R.string.q_fast_360), list)
        opt(2, act.getString(R.string.q_high_720), list)
        val more = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = if (qi in listOf(0, 1, 3)) View.VISIBLE else View.GONE }
        for (i in listOf(0, 1, 3)) opt(i, label(act, QUALITIES[i]), more)
        val moreRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; isClickable = true; isFocusable = true
            setOnClickListener { more.visibility = if (more.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        moreRow.addView(TextView(act).apply { text = act.getString(R.string.more_formats); textSize = 16f; setTextColor(0xFFFFFFFF.toInt()) },
            LinearLayout.LayoutParams(0, -2, 1f))
        moreRow.addView(TextView(act).apply { text = act.getString(R.string.more_all) + "  \u203A"; textSize = 14f; setTextColor(SOFT) })
        list.addView(moreRow, LinearLayout.LayoutParams(-1, px(52)).apply { topMargin = px(8) })
        list.addView(more)

        fun describe(s: SubSel?): String {
            if (s == null) return act.getString(R.string.subs_none)
            val name = Subs.languageName(s.lang)
            val i = info
            return when {
                s.kind == SubKind.REAL -> name
                i != null && s.lang in i.autoOrig -> "$name (${act.getString(R.string.subs_auto_tag)})"
                else -> "$name (${act.getString(R.string.subs_translated_tag)})"
            }
        }
        fun refreshImpl() {
            opts.forEach { (i, o) ->
                val on = i == qi
                o.radio.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (on) setColor(gold) else { setColor(0); setStroke(px(2), Ui.strokePill(act)) }
                }
                o.radio.findViewWithTag<View>("tick").visibility = if (on) View.VISIBLE else View.INVISIBLE
            }
            val audio = QUALITIES[qi].audioOnly
            subRow.visibility = if (audio || (done && info?.any != true)) View.GONE else View.VISIBLE
            subValue?.text = if (!done) act.getString(R.string.subs_checking) else describe(sel) + "  \u00b7  " + act.getString(R.string.subs_tap_change)
        }
        refresh = ::refreshImpl
        subRow = glassRow(act, R.drawable.ic_file, act.getString(R.string.subs_title), "").also { setRowStyle(act, it, false) }
        subValue = ((subRow.getChildAt(1) as LinearLayout).getChildAt(1)) as TextView
        subRow.setOnClickListener {
            val i = info ?: return@setOnClickListener
            SubtitleChooser.show(act, i) { sel = it; refresh() }
        }
        list.addView(subRow)

        val btn = TextView(act).apply {
            text = act.getString(R.string.download); textSize = 17f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
            setTextColor(Ui.ink(act)); isClickable = true; isFocusable = true
            background = GradientDrawable().apply { cornerRadius = px(28).toFloat(); setColor(gold) }
            setOnClickListener {
                alive = false
                val q = QUALITIES[qi]
                // Start the download now, whether or not this sheet has finished its own read: the row has to
                // appear at the tap, not after an extraction. The read below still fills the size rows and the
                // subtitle list, and the service reuses it when it is there. When no subtitle was picked and
                // subtitles are saved automatically, the service makes that choice from the read it needs anyway.
                // Only when this sheet has not concluded the subtitle question itself: if its read finished and he
                // picked no subtitles, that choice stands. Tapped before the read ends, it takes the same choice the
                // sheet would have made, whether that is the automatic target language or the always-save rule.
                val auto = !q.audioOnly && !done && sel == null &&
                    (prefs.getBoolean("sub_auto", true) || prefs.getBoolean("sub_save_always", true))
                onStart(q, if (q.audioOnly) null else sel, auto)
                dlg.dismiss()
            }
        }
        col.addView(btn, LinearLayout.LayoutParams(-1, px(54)).apply { topMargin = px(14) })
        dlg.setContentView(col)
        dlg.setOnShowListener {
            dlg.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            dlg.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        dlg.setOnDismissListener { alive = false }
        refresh()
        // While the read is running the rows show a placeholder, never a guess.
        opts.values.forEach { it.size.text = "\u2026" }
        dlg.show()

        // Sizes first, from YouTube's own numbers: one small player request gives every stream with its exact byte size,
        // so the rows fill in a few hundred milliseconds and do not wait for yt-dlp to start and read the page.
        // The yt-dlp read below still runs, for the subtitle list; it only fills the sizes when this one came back empty.
        val sizesFromPlayer = java.util.concurrent.atomic.AtomicBoolean(false)
        // A TikTok link is read here, in one page request, and that read is the whole sheet: the site has no subtitle
        // list to wait for and the download takes the same streams. The gate lets the yt-dlp read below know whether
        // this one answered, instead of both starting and the second one spending seconds to say nothing.
        val ttLink = TikTok.isTikTok(url)
        val ttGate = java.util.concurrent.CountDownLatch(1)
        Thread {
            try {
                if (ttLink) {
                    val ti = try { TikTok.cached(url) ?: TikTok.read(act, url) } catch (_: Throwable) { null }
                    val texts = ti?.let {
                        try {
                            val fmts = TikTok.fmts(it)
                            Array(QUALITIES.size) { i -> rowSizeText(act, fmts, QUALITIES[i], it.seconds, it.topHeight) }
                        } catch (_: Exception) { null }
                    }
                    if (ti != null && texts != null) {
                        sizesFromPlayer.set(true)
                        act.runOnUiThread {
                            if (alive && !act.isFinishing) {
                                texts.forEachIndexed { i, t -> opts[i]?.size?.text = t.replace(' ', '\u00A0') }
                                // Nothing is left to wait for, so the subtitle row stops saying it is checking.
                                done = true; info = null; sel = null; refresh()
                            }
                        }
                    }
                    return@Thread
                }
                val fi = try { YtFast.info(url) } catch (_: Exception) { null } ?: return@Thread
                val texts = try {
                    val fmts = YtFast.fmts(fi)
                    Array(QUALITIES.size) { i -> rowSizeText(act, fmts, QUALITIES[i], fi.seconds, fi.topHeight) }
                } catch (_: Exception) { return@Thread }
                sizesFromPlayer.set(true)
                act.runOnUiThread {
                    if (alive && !act.isFinishing) texts.forEachIndexed { i, t -> opts[i]?.size?.text = t.replace(' ', '\u00A0') }
                }
            } finally {
                ttGate.countDown()
            }
        }.start()

        // Read the link now (one yt-dlp run); the download reuses the saved result.
        Thread {
            var result: SubInfo? = null
            // A TikTok link whose own read answered needs no extractor: the sizes are on screen and there is no
            // subtitle list to fill in, so starting Python here would only compete with the download for the phone.
            if (ttLink) {
                try { ttGate.await(8, java.util.concurrent.TimeUnit.SECONDS) } catch (_: InterruptedException) {}
                if (sizesFromPlayer.get()) {
                    act.runOnUiThread {
                        done = true; info = null; sel = null
                        if (alive && !act.isFinishing) refresh()
                    }
                    return@Thread
                }
            }
            try {
                // A saved read is used before the engine is even started: starting it can take seconds on its own.
                val fastNow = Engine.fastModeEnabled(act)
                val savedLine = try { InfoCache.fresh(act, url, fastNow)?.readText()?.lineSequence()?.map { it.trim() }?.firstOrNull { it.startsWith("{") } } catch (_: Exception) { null }
                if (savedLine == null) Engine.ensureInit(act)
                if (savedLine != null || Engine.ready) {
                    fun read(fast: Boolean, ipv4: Boolean = false): String {
                        val req = YoutubeDLRequest(url)
                        Engine.jsRuntimeOption(act)?.let { req.addOption(it.first, it.second) }
                        Engine.cacheDirOption(act).let { req.addOption(it.first, it.second) }
                        if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                        req.addOption("--no-playlist")
                        req.addOption("--dump-json")
                        if (ipv4) req.addOption("--force-ipv4")
                        return YoutubeDL.getInstance().execute(req, null, null).out
                    }
                    val fast = Engine.fastModeEnabled(act)
                    var usedFast = fast
                    // A read saved moments ago (prefetch or an earlier open) makes this instant.
                    val cachedLine = savedLine
                    val line = cachedLine ?: run {
                        // A name lookup that fails inside the engine is retried once with the IPv4 lookup only.
                        val raw = try { Engine.dnsRetry(act, url) { ipv4 -> read(fast, ipv4) } }
                            catch (e: Exception) {
                                if (fast) { usedFast = false; Engine.dnsRetry(act, url) { ipv4 -> read(false, ipv4) } } else throw e
                            }
                        raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                    }
                    if (line != null) {
                        if (cachedLine == null) InfoCache.save(act, url, line, usedFast)
                        result = try { Subs.parse(org.json.JSONObject(line)) } catch (_: Exception) { null }
                        // Estimated size next to each quality, from the same read.
                        try {
                            val json = org.json.JSONObject(line)
                            val dur = json.optDouble("duration", 0.0).let { if (it.isNaN()) 0L else it.toLong() }
                            val arr = json.optJSONArray("formats")
                            val fmts = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }.map { SizeEstimate.fromJson(it) }
                            if (!sizesFromPlayer.get()) QUALITIES.forEachIndexed { i, q ->
                                // The size of the exact streams the download will fetch (video + audio added together), with ~.
                                // When the list has no size for them the row shows a dash, never a made-up number.
                                sizeTexts[i] = rowSizeText(act, fmts, q, dur, 0)
                            }
                        } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {
            }
            act.runOnUiThread {
                done = true
                info = result
                sel = result?.let {
                    Subs.autoChoice(it, prefs.getBoolean("sub_auto", true), prefs.getString("sub_lang", "ar") ?: "ar",
                        prefs.getBoolean("sub_allow_auto", true), prefs.getBoolean("sub_save_always", true))
                }
                if (alive && !act.isFinishing) {
                    sizeTexts.forEachIndexed { i, t -> opts[i]?.size?.text = t?.replace(' ', '\u00A0') ?: "" }
                    refresh()
                }
            }
        }.start()
    }
}
