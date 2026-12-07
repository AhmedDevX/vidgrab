package com.vidgrab.app

import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Look of a home-screen widget: background colour and opacity, text colour, accent colour and size. Changes apply to the widget at once. */
class WidgetStyleActivity : AppCompatActivity() {
    private var kind = WidgetStyle.KIND_TASBIH
    private lateinit var look: WidgetStyle.Look
    private var bg = 0; private var alpha = 0; private var text = 0; private var accent = 0; private var scale = 100
    /** Repaints the live preview at the top after every change. */
    private var previewUpdate: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        kind = intent?.getStringExtra(EXTRA_KIND) ?: WidgetStyle.KIND_TASBIH
        load()
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(12), px(16), px(28)) }
        fun label(t: String) = TextView(this).apply {
            text = t; textSize = 15f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@WidgetStyleActivity)); setPadding(px(4), px(16), px(4), px(8))
        }
        body.addView(TextView(this).apply {
            text = getString(if (kind == WidgetStyle.KIND_TASBIH) R.string.ws_title_tasbih else R.string.ws_title_prayer)
            textSize = 20f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(this@WidgetStyleActivity)); setPadding(px(4), px(8), px(4), px(4))
        })
        body.addView(TextView(this).apply {
            text = getString(R.string.ws_hint); textSize = 13f
            setTextColor(Ui.secondaryText(this@WidgetStyleActivity)); setPadding(px(4), 0, px(4), px(4))
        })
        // ---- live preview: a small copy of the widget that follows every change on this screen
        val previewBg = GradientDrawable().apply { cornerRadius = px(24).toFloat() }
        val pvName = TextView(this).apply {
            text = getString(if (kind == WidgetStyle.KIND_TASBIH) R.string.ws_pv_tasbih else R.string.ws_pv_prayer)
            paint.isFakeBoldText = true; gravity = Gravity.CENTER
        }
        val pvChip = TextView(this).apply {
            text = getString(if (kind == WidgetStyle.KIND_TASBIH) R.string.ws_pv_count else R.string.ws_pv_time)
            paint.isFakeBoldText = true; gravity = Gravity.CENTER
            setPadding(px(14), px(6), px(14), px(6))
        }
        val pvHint = TextView(this).apply { text = getString(R.string.ws_pv_hint); gravity = Gravity.CENTER }
        val preview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = previewBg
            setPadding(px(18), px(16), px(18), px(16))
            addView(pvName, LinearLayout.LayoutParams(-1, -2))
            addView(pvChip, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(8) })
            addView(pvHint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }
        fun paintPreview() {
            previewBg.setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(bg or 0xFF000000.toInt(), alpha.coerceIn(0, 255)))
            previewBg.setStroke(px(1).coerceAtLeast(1), Ui.stroke(this@WidgetStyleActivity))
            pvName.setTextColor(text)
            pvHint.setTextColor(androidx.core.graphics.ColorUtils.setAlphaComponent(text, 0xCC))
            pvChip.setTextColor(accent)
            pvChip.background = GradientDrawable().apply {
                cornerRadius = px(14).toFloat()
                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 0x2E))
                setStroke(px(1).coerceAtLeast(1), androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 0x99))
            }
            val f = scale / 100f
            pvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * f)
            pvChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f * f)
            pvHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * f)
        }
        // The prayer preview is the real widget layout, filled the same way the home-screen widget is, so it looks identical.
        var prayerPreview: (() -> Unit)? = null
        val prayerView: android.view.View? = if (kind == WidgetStyle.KIND_PRAYER) {
            val wv = layoutInflater.inflate(R.layout.widget_prayer, null)
            val bgv = wv.findViewById<android.widget.ImageView>(R.id.pw_bg)
            val placeV = wv.findViewById<TextView>(R.id.pw_place)
            val clockV = wv.findViewById<TextView>(R.id.pw_clock)
            val nextV = wv.findViewById<TextView>(R.id.pw_ar)
            val leftV = wv.findViewById<android.widget.Chronometer>(R.id.pw_left)
            val nextTimeV = wv.findViewById<TextView>(R.id.pw_next_time)
            val gearV = wv.findViewById<android.widget.ImageView>(R.id.pw_gear)
            val nameIds = intArrayOf(R.id.pw_n0, R.id.pw_n1, R.id.pw_n2, R.id.pw_n3, R.id.pw_n4)
            val timeIds = intArrayOf(R.id.pw_t0, R.id.pw_t1, R.id.pw_t2, R.id.pw_t3, R.id.pw_t4)
            val info = try { PrayerWidget.nextInfo(this) } catch (_: Throwable) { null }
            val fmt = java.text.SimpleDateFormat("h:mm", java.util.Locale.getDefault())
            placeV.text = try { PrayerWidget.place(this).name } catch (_: Throwable) { "" }
            if (info != null) {
                nextV.text = getString(PrayerWidget.prayerNameId(info.second))
                nextTimeV.text = fmt.format(java.util.Date(info.first[info.second]))
                leftV.isCountDown = true
                leftV.base = android.os.SystemClock.elapsedRealtime() + (info.third - System.currentTimeMillis())
                leftV.start()
                for (i in 0 until 5) {
                    wv.findViewById<TextView>(nameIds[i]).text = getString(PrayerWidget.prayerNameId(i))
                    wv.findViewById<TextView>(timeIds[i]).text = fmt.format(java.util.Date(info.first[i]))
                }
            }
            prayerPreview = {
                bgv.setColorFilter(bg or 0xFF000000.toInt())
                bgv.imageAlpha = alpha.coerceIn(0, 255)
                val f = scale / 100f
                fun sz(v: TextView, base: Float) = v.setTextSize(TypedValue.COMPLEX_UNIT_SP, base * f)
                placeV.setTextColor(text); sz(placeV, 13f)
                clockV.setTextColor(text); sz(clockV, 13f)
                nextV.setTextColor(text); sz(nextV, 34f)
                leftV.setTextColor(text); sz(leftV, 26f)
                nextTimeV.setTextColor(accent); sz(nextTimeV, 15f)
                for (i in 0 until 5) {
                    val nv: TextView = wv.findViewById(nameIds[i])
                    val tv: TextView = wv.findViewById(timeIds[i])
                    nv.setTextColor(accent); sz(nv, 11f)
                    tv.setTextColor(text); sz(tv, 12f)
                }
                gearV.setColorFilter(accent)
            }
            wv
        } else null

        previewUpdate = { paintPreview(); prayerPreview?.invoke() }
        body.addView(TextView(this).apply {
            text = getString(R.string.ws_preview); textSize = 13f; paint.isFakeBoldText = true
            setTextColor(Ui.secondaryText(this@WidgetStyleActivity)); setPadding(px(4), px(12), px(4), px(6))
        })
        if (prayerView != null) {
            // Same proportions as the home-screen widget (roughly 250 x 140 dp), so what he sees is what he gets.
            body.addView(prayerView, LinearLayout.LayoutParams(-1, px(150)))
        } else {
            body.addView(preview, LinearLayout.LayoutParams(-1, -2))
        }
        paintPreview()
        prayerPreview?.invoke()

        fun swatches(colors: IntArray, current: () -> Int, onPick: (Int) -> Unit): LinearLayout {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val views = ArrayList<View>()
            fun mark() { views.forEachIndexed { i, v ->
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(colors[i])
                    setStroke(px(if (colors[i] == current()) 3 else 1), if (colors[i] == current()) Ui.gold(this@WidgetStyleActivity) else Ui.strokePill(this@WidgetStyleActivity))
                }
            } }
            colors.forEach { c ->
                val v = View(this).apply { setOnClickListener { onPick(c); mark() } }
                views += v
                row.addView(v, LinearLayout.LayoutParams(0, px(36), 1f).apply { setMargins(px(3), 0, px(3), 0) })
            }
            mark()
            return row
        }
        fun slider(min: Int, max: Int, value: Int, onChange: (Int) -> Unit) = SeekBar(this).apply {
            this.max = max - min; progress = value - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) onChange(p + min) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        body.addView(label(getString(R.string.ws_bg)))
        body.addView(swatches(WidgetStyle.BG, { bg }) { bg = it; apply() })
        body.addView(label(getString(R.string.ws_opacity)))
        body.addView(slider(40, 255, alpha) { alpha = it; apply() })
        body.addView(label(getString(R.string.ws_text)))
        body.addView(swatches(WidgetStyle.TEXT, { text }) { text = it; apply() })
        body.addView(label(getString(R.string.ws_accent)))
        body.addView(swatches(WidgetStyle.ACCENT, { accent }) { accent = it; apply() })
        body.addView(label(getString(R.string.ws_size)))
        body.addView(slider(60, 180, scale) { scale = it; apply() })
        body.addView(TextView(this).apply {
            text = getString(R.string.ws_resize_note); textSize = 12.5f
            setTextColor(Ui.secondaryText(this@WidgetStyleActivity)); setPadding(px(4), px(8), px(4), px(4))
        })
        fun pill(t: String, gold: Boolean, go: () -> Unit) = TextView(this).apply {
            text = t; textSize = 17f; gravity = Gravity.CENTER
            setTextColor(if (gold) android.graphics.Color.BLACK else Ui.primaryText(this@WidgetStyleActivity))
            paint.isFakeBoldText = gold
            background = GradientDrawable().apply {
                cornerRadius = px(22).toFloat()
                if (gold) setColor(Ui.gold(this@WidgetStyleActivity)) else { setColor(Ui.surfaceHigh(this@WidgetStyleActivity)); setStroke(px(1), 0x66D9BC90) }
            }
            setPadding(px(16), px(14), px(16), px(14)); setOnClickListener { go() }
        }
        body.addView(pill(getString(R.string.ws_reset), false) { WidgetStyle.reset(this, kind); refresh(); recreate() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20) })
        body.addView(pill(getString(R.string.ws_done), true) { finish() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.background(this@WidgetStyleActivity); fitsSystemWindows = true
            addView(ScrollView(this@WidgetStyleActivity).apply { isVerticalScrollBarEnabled = false; addView(body) }, LinearLayout.LayoutParams(-1, -1))
        })
    }

    private fun load() {
        look = WidgetStyle.look(this, kind)
        bg = look.bg; alpha = look.alpha; text = look.text; accent = look.accent; scale = look.scale
    }

    private fun apply() {
        WidgetStyle.save(this, kind, WidgetStyle.Look(bg, alpha, text, accent, scale))
        previewUpdate?.invoke()
        refresh()
    }

    private fun refresh() {
        if (kind == WidgetStyle.KIND_TASBIH) TasbihWidget.refreshAll(this) else PrayerWidget.refreshAll(this)
    }

    companion object { const val EXTRA_KIND = "kind" }
}
