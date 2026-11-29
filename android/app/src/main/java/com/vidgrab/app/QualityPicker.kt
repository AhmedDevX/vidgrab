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
import android.widget.Toast
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest

/** Glass quality picker used when a download starts from the YouTube tab. It lists the qualities
 *  and, once the link has been read, a Subtitles row. Reading the link starts when the picker opens,
 *  so the wait overlaps with choosing, and the download reuses the saved result. */
object QualityPicker {
    private const val ACCENT = 0xFFE3C99F.toInt()
    private const val SOFT = 0xFFD9CDBF.toInt()

    private fun label(act: Activity, q: Quality) = when (q.label) {
        "Best quality" -> act.getString(R.string.q_best_quality)
        "Audio MP3" -> act.getString(R.string.q_audio_mp3)
        "Audio M4A" -> act.getString(R.string.q_audio_m4a)
        else -> q.label
    }

    /** A glass row: frosted circle with an icon, then a title and a second line. */
    fun glassRow(act: android.content.Context, icon: Int, title: String, sub: String?, titleView: ((TextView) -> Unit)? = null,
                         subView: ((TextView) -> Unit)? = null): LinearLayout {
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
                    shape = GradientDrawable.OVAL; setColor(0x26FFFFFF); setStroke(px(1).coerceAtLeast(1), 0x59FFFFFF)
                }
            }
            circle.addView(ImageView(act).apply {
                setImageResource(icon); setColorFilter(ACCENT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER))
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
            if (selected) { setColor(0x33D9BC90); setStroke((1.8f * dp).toInt().coerceAtLeast(1), 0xFFD9BC90.toInt()) }
            else { setColor(0x1AFFFFFF); setStroke((1f * dp).toInt().coerceAtLeast(1), 0x33FFFFFF) }
        }
    }

    fun show(act: Activity, url: String, prefs: SharedPreferences, onStart: (Quality, SubSel?) -> Unit) {
        var info: SubInfo? = null
        var done = false
        var sel: SubSel? = null
        var qi = 0
        var pending: (() -> Unit)? = null
        var alive = true

        val parts = GlassDialog.build(
            act, act.getString(R.string.yt_pick_quality), null,
            act.getString(R.string.download), {
                alive = false
                val q = QUALITIES[qi]
                val start = { onStart(q, if (q.audioOnly) null else sel) }
                if (done || q.audioOnly) {
                    start()
                } else {
                    // The link is still being read: start as soon as it is, so it is read only once.
                    Toast.makeText(act, act.getString(R.string.subs_preparing), Toast.LENGTH_LONG).show()
                    pending = start
                }
            },
            act.getString(android.R.string.cancel), { alive = false },
        )
        val dp = act.resources.displayMetrics.density
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(act).apply { isVerticalScrollBarEnabled = false }
        scroll.addView(col)
        parts.body.addView(scroll, LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.heightPixels * 0.48f).toInt()))

        val rows = mutableListOf<View>()
        lateinit var subRow: LinearLayout
        var subValue: TextView? = null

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
        fun refresh() {
            rows.forEachIndexed { k, v -> setRowStyle(act, v, k == qi) }
            val audio = QUALITIES[qi].audioOnly
            subRow.visibility = if (audio || (done && info?.any != true)) View.GONE else View.VISIBLE
            subValue?.text = if (!done) act.getString(R.string.subs_checking) else describe(sel)
        }

        QUALITIES.forEachIndexed { i, q ->
            val r = glassRow(act, if (q.audioOnly) R.drawable.ic_note else R.drawable.ic_play, label(act, q),
                act.getString(if (q.audioOnly) R.string.q_audio_only else R.string.q_video_audio))
            r.setOnClickListener { qi = i; refresh() }
            rows += r; col.addView(r)
        }
        subRow = glassRow(act, R.drawable.ic_file, act.getString(R.string.subs_title), "") .also { setRowStyle(act, it, false) }
        subValue = ((subRow.getChildAt(1) as LinearLayout).getChildAt(1)) as TextView
        subRow.setOnClickListener {
            val i = info ?: return@setOnClickListener
            val entries = mutableListOf<Pair<String, () -> Unit>>()
            fun pick(codes: List<String>, kind: SubKind, original: Boolean, title: Int) {
                val labels = codes.map { Subs.languageName(it) + if (original) " (${act.getString(R.string.subs_auto_tag)})" else "" }
                AlertDialog.Builder(act).setTitle(title)
                    .setItems(labels.toTypedArray()) { _, w -> sel = SubSel(kind, codes[w]); refresh() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            entries += act.getString(R.string.subs_none) to { sel = null; refresh() }
            if (i.real.isNotEmpty()) entries += act.getString(R.string.subs_type_real) to
                { pick(Subs.sortedByName(i.real), SubKind.REAL, false, R.string.subs_type_real) }
            if (i.autoOrig.isNotEmpty()) entries += act.getString(R.string.subs_type_auto) to
                { pick(i.autoOrig, SubKind.AUTO, true, R.string.subs_type_auto) }
            if (i.autoTranslated.isNotEmpty()) entries += act.getString(R.string.subs_type_translated) to
                { pick(Subs.sortedByName(i.autoTranslated), SubKind.AUTO, false, R.string.subs_type_translated) }
            AlertDialog.Builder(act).setTitle(R.string.subs_title)
                .setItems(entries.map { it.first }.toTypedArray()) { _, w -> entries[w].second() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        col.addView(subRow)
        refresh()
        parts.dialog.show()

        // Read the link now (one yt-dlp run); the download reuses the saved result.
        Thread {
            var result: SubInfo? = null
            try {
                Engine.ensureInit(act)
                if (Engine.ready) {
                    fun read(fast: Boolean): String {
                        val req = YoutubeDLRequest(url)
                        Engine.jsRuntimeOption(act)?.let { req.addOption(it.first, it.second) }
                        if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                        req.addOption("--no-playlist")
                        req.addOption("--dump-json")
                        return YoutubeDL.getInstance().execute(req, null, null).out
                    }
                    val fast = Engine.fastModeEnabled(act)
                    val raw = try { read(fast) } catch (e: Exception) { if (fast) read(false) else throw e }
                    val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                    if (line != null) {
                        InfoCache.save(act, url, line)
                        result = try { Subs.parse(org.json.JSONObject(line)) } catch (_: Exception) { null }
                    }
                }
            } catch (_: Exception) {
            }
            act.runOnUiThread {
                done = true
                info = result
                sel = result?.let {
                    Subs.defaultFor(it, prefs.getBoolean("sub_auto", true), prefs.getString("sub_lang", "ar") ?: "ar",
                        prefs.getBoolean("sub_allow_auto", true))
                }
                if (alive && !act.isFinishing) refresh()
                pending?.invoke(); pending = null
            }
        }.start()
    }
}
