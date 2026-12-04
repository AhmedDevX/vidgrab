package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import org.json.JSONArray

/** "Deeny" tab: three big buttons. Azkar and the Quran text are bundled in the app (no internet needed).
 *  The Shaarawy button opens the official channel, streaming or downloading, as the user chooses. */
class DeenyPage(
    private val ctx: Context,
    private val prefs: SharedPreferences,
    private val onShaarawyOnline: () -> Unit,
    private val onShaarawyDownload: () -> Unit,
) {
    lateinit var root: View
    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    fun build() {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(px(24), px(24), px(24), px(24))
        }
        fun big(label: Int, onClick: () -> Unit) = MaterialButton(ctx).apply {
            text = ctx.getString(label); textSize = 20f
            setIconResource(R.drawable.ic_deeny); iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconSize = px(28); iconPadding = px(12)
            cornerRadius = px(30); minimumHeight = px(96)
            // Glass look: translucent fill, thin gold edge.
            backgroundTintList = android.content.res.ColorStateList.valueOf(0x26FFFFFF)
            strokeColor = android.content.res.ColorStateList.valueOf(Ui.gold(ctx)); strokeWidth = px(1)
            setTextColor(Ui.primaryText(ctx)); iconTint = android.content.res.ColorStateList.valueOf(Ui.gold(ctx))
            setOnClickListener { onClick() }
        }
        col.addView(big(R.string.deeny_azkar) { showAzkarList() },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
        col.addView(big(R.string.deeny_quran) { showSurahList() },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
        col.addView(big(R.string.deeny_shaarawy) { openShaarawy() }, LinearLayout.LayoutParams(-1, -2))
        val change = TextView(ctx).apply {
            text = ctx.getString(R.string.deeny_change_mode); textSize = 13f
            setTextColor(Ui.secondaryText(ctx)); gravity = Gravity.CENTER
            setPadding(px(12), px(12), px(12), px(12))
            visibility = if (mode() == null) View.GONE else View.VISIBLE
            setOnClickListener { prefs.edit().remove(MODE_KEY).apply(); visibility = View.GONE }
        }
        changeLink = change
        col.addView(change, LinearLayout.LayoutParams(-1, -2))
        root = ScrollView(ctx).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(col) }
    }

    private var changeLink: TextView? = null
    private fun mode(): String? = prefs.getString(MODE_KEY, null)

    // ------------------------------------------------------------- Shaarawy
    private fun openShaarawy() {
        fun go(m: String) {
            prefs.edit().putString(MODE_KEY, m).apply()
            changeLink?.visibility = View.VISIBLE
            if (m == "download") onShaarawyDownload() else onShaarawyOnline()
        }
        when (mode()) {
            "download" -> onShaarawyDownload()
            "online" -> onShaarawyOnline()
            else -> GlassDialog.build(ctx, ctx.getString(R.string.deeny_ask_title), ctx.getString(R.string.deeny_ask_body),
                ctx.getString(R.string.deeny_ask_download), { go("download") },
                ctx.getString(R.string.deeny_ask_online), { go("online") },
                positiveIcon = R.drawable.ic_download, negativeIcon = R.drawable.ic_play).dialog.show()
        }
    }

    // ------------------------------------------------------------- shared full-screen sheet
    private fun screen(title: String, extra: ((LinearLayout) -> Unit)? = null): Pair<Dialog, LinearLayout> {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(14), px(4), px(14), px(24))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(10), px(16), px(8))
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(px(46), px(46)))
        head.addView(TextView(ctx).apply {
            text = title; textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        extra?.invoke(head)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.background(ctx); fitsSystemWindows = true
            addView(head)
            addView(ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dlg.setContentView(col)
        dlg.window?.setLayout(-1, -1)
        return dlg to body
    }

    private fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(16), px(14), px(16), px(14))
        background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(0x1FFFFFFF) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) }
    }

    private fun toArabicDigits(n: Int): String = n.toString().map { '\u0660' + (it - '0') }.joinToString("")

    private fun failed(body: LinearLayout) {
        body.removeAllViews()
        body.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.page_failed); textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Ui.secondaryText(ctx)); setPadding(px(16), px(32), px(16), px(32))
        })
    }

    // ------------------------------------------------------------- Azkar
    private class Zikr(val text: String, val count: Int)
    private class Cat(val title: String, val items: List<Zikr>)

    private fun loadAzkar(): List<Cat> {
        val txt = ctx.assets.open("azkar.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONArray(txt)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val a = o.getJSONArray("a")
            Cat(o.getString("t"), (0 until a.length()).map { j ->
                val z = a.getJSONObject(j); Zikr(z.getString("x"), z.optInt("n", 1).coerceAtLeast(1))
            })
        }
    }

    private fun showAzkarList() {
        val (dlg, body) = screen(ctx.getString(R.string.deeny_azkar))
        dlg.show()
        Thread {
            val cats = try { loadAzkar() } catch (e: Throwable) { CrashLog.write(ctx, Thread.currentThread(), e); null }
            ui.post {
                if (cats == null) { failed(body); return@post }
                cats.forEach { c ->
                    body.addView(TextView(ctx).apply {
                        text = c.title; textSize = 18f; setTextColor(Ui.primaryText(ctx))
                        gravity = Gravity.CENTER_VERTICAL or Gravity.START
                        setPadding(px(16), px(16), px(16), px(16))
                        background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(0x1FFFFFFF) }
                        setOnClickListener { showCategory(c) }
                    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
                }
                body.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.azkar_credit); textSize = 12f
                    setTextColor(Ui.secondaryText(ctx)); setPadding(px(8), px(12), px(8), px(8))
                })
            }
        }.start()
    }

    private fun showCategory(c: Cat) {
        val (dlg, body) = screen(c.title)
        c.items.forEach { z ->
            val card = card()
            card.addView(TextView(ctx).apply {
                text = z.text; textSize = 20f; setLineSpacing(0f, 1.35f)
                setTextColor(Ui.primaryText(ctx)); gravity = Gravity.CENTER_HORIZONTAL
                textDirection = View.TEXT_DIRECTION_RTL; setTextIsSelectable(true)
            }, LinearLayout.LayoutParams(-1, -2))
            var left = z.count
            val pill = TextView(ctx).apply {
                textSize = 16f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
                setTextColor(android.graphics.Color.BLACK)
                background = GradientDrawable().apply { cornerRadius = px(22).toFloat(); setColor(Ui.gold(ctx)) }
                setPadding(px(22), px(8), px(22), px(8))
            }
            fun refresh() {
                pill.text = if (left <= 0) "\u2713" else "\u00D7 ${toArabicDigits(left)}"
                pill.alpha = if (left <= 0) 0.5f else 1f
            }
            refresh()
            pill.setOnClickListener { if (left > 0) { left--; refresh() } else { left = z.count; refresh() } }
            card.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(10) })
            body.addView(card)
        }
        dlg.show()
    }

    // ------------------------------------------------------------- Quran
    private class Surah(val n: Int, val name: String, val ayat: Int)

    private fun loadSurahs(): List<Surah> =
        ctx.assets.open("surahs.txt").bufferedReader(Charsets.UTF_8).useLines { ls ->
            ls.filter { it.isNotBlank() }.map { l -> val p = l.split("|"); Surah(p[0].toInt(), p[1], p[2].toInt()) }.toList()
        }

    private fun showSurahList() {
        val (dlg, body) = screen(ctx.getString(R.string.deeny_quran))
        dlg.show()
        Thread {
            val list = try { loadSurahs() } catch (e: Throwable) { CrashLog.write(ctx, Thread.currentThread(), e); null }
            ui.post {
                if (list == null) { failed(body); return@post }
                list.forEach { s ->
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(px(16), px(14), px(16), px(14))
                        background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(0x1FFFFFFF) }
                        setOnClickListener { showSurah(s) }
                    }
                    row.addView(TextView(ctx).apply {
                        text = toArabicDigits(s.n); textSize = 15f; setTextColor(Ui.gold(ctx)); paint.isFakeBoldText = true
                        gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(px(44), -2))
                    row.addView(TextView(ctx).apply {
                        text = s.name; textSize = 20f; setTextColor(Ui.primaryText(ctx))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.quran_ayat, toArabicDigits(s.ayat)); textSize = 13f
                        setTextColor(Ui.secondaryText(ctx))
                    })
                    body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
                }
                body.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.quran_credit); textSize = 12f
                    setTextColor(Ui.secondaryText(ctx)); setPadding(px(8), px(12), px(8), px(8))
                })
            }
        }.start()
    }

    private fun showSurah(s: Surah) {
        var size = prefs.getInt("quran_size", 24)
        val text = TextView(ctx).apply {
            textSize = size.toFloat(); setLineSpacing(0f, 1.7f); setTextColor(Ui.primaryText(ctx))
            textDirection = View.TEXT_DIRECTION_RTL; layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.START; setTextIsSelectable(true)
            this.text = "..."
        }
        fun sizeBtn(label: String, delta: Int) = TextView(ctx).apply {
            this.text = label; textSize = 16f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
            setTextColor(Ui.primaryText(ctx))
            background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(0x26FFFFFF) }
            setOnClickListener {
                size = (size + delta).coerceIn(16, 44); text.textSize = size.toFloat()
                prefs.edit().putInt("quran_size", size).apply()
            }
        }
        val (dlg, body) = screen(s.name) { head ->
            head.addView(sizeBtn("A\u2212", -2), LinearLayout.LayoutParams(px(46), px(36)).apply { marginEnd = px(8) })
            head.addView(sizeBtn("A+", 2), LinearLayout.LayoutParams(px(46), px(36)))
        }
        body.addView(text, LinearLayout.LayoutParams(-1, -2))
        dlg.show()
        Thread {
            val out = try { surahText(s) } catch (e: Throwable) { CrashLog.write(ctx, Thread.currentThread(), e); null }
            ui.post { if (out == null) failed(body) else text.text = out }
        }.start()
    }

    /** Verses are shown as they are in the file; only the opening Bismillah that the file puts in front of verse 1
     *  is moved onto its own line, and verse numbers are added between the verses. */
    private fun surahText(s: Surah): CharSequence {
        val sb = StringBuilder()
        var basmala: String? = null
        ctx.assets.open("quran_uthmani.txt").bufferedReader(Charsets.UTF_8).useLines { ls ->
            val prefix = "${s.n}|"
            for (l in ls) {
                if (l.startsWith("1|1|")) basmala = l.substring(4)
                if (!l.startsWith(prefix)) continue
                val p = l.split("|", limit = 3)
                var v = p[2]
                val b = basmala
                if (p[1] == "1" && s.n != 1 && b != null && v.startsWith("$b ")) {
                    sb.append(b).append("\n"); v = v.substring(b.length + 1)
                }
                sb.append(v).append(" \uFD3F").append(toArabicDigits(p[1].toInt())).append("\uFD3E ")
            }
        }
        return sb.toString().trim()
    }

    companion object {
        const val MODE_KEY = "deeny_shaarawy_mode"
        const val SHAARAWY_CHANNEL_ID = "UCijSEIUA72pyzSNOf_lx5ng"
    }
}
