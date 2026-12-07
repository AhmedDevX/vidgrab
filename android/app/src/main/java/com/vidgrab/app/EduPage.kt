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

/** "Educational" tab: Languages, Programming, Tajweed, UCMAS (mental abacus for kids) and a few more courses. Every entry opens a
 *  YouTube playlist. The playlists were picked from YouTube search results by title, size and channel; they were not watched. */
class EduPage(
    private val ctx: Context,
    private val prefs: SharedPreferences,
    private val openPlaylist: (url: String, title: String, mode: String) -> Unit,
) {
    lateinit var root: View
    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private val ar get() = ctx.resources.configuration.locales[0].language == "ar"

    private class Item(val ar: String, val en: String, val id: String)
    private class Section(val title: Int, val note: Int?, val items: List<Item>)

    private val languages = listOf(
        Item("الإنجليزية", "English", "PLjcu8DN2DuL7Nu9GxjHkQMwdPBYeg00RD"),
        Item("الفرنسية", "French", "PL8tN7PSHumdSN2EAP5-ui59iBPysTYFl6"),
        Item("الإسبانية", "Spanish", "PLYCB_MBb9GaD83DeewhehJBRFO6EjlSBQ"),
        Item("الألمانية", "German", "PLwWPymR2s3Exd7n7tfRoFm6rJhxsIrykZ"),
        Item("الإيطالية", "Italian", "PL6FMzc-EcWf821aTUMwRe-GdeH1smggll"),
    )
    private val programming = listOf(
        Item("لغة C", "C language", "PLTk7ExzQvmFdEtCZ9_RJimAN7IC0DXRxx"),
        Item("لغة C++", "C++", "PL1DUmTEdeA6IUD9Gt5rZlQfbZyAWXd-oD"),
        Item("لغة C#", "C#", "PLNFDrRZdysFxcO03JtQeIMed4GHFc2YlT"),
        Item("بايثون", "Python", "PLHIfW1KZRIfnM9y0sQRwjVz2-IwvnEJep"),
        Item("HTML", "HTML", "PLJenKFyfxu65Jy8eGooUODo4GTc-w-N6n"),
        Item("CSS", "CSS", "PLGJ6BSN5kUxE0OhWE0BR9f8jCb06lCC11"),
        Item("جافا سكريبت", "JavaScript", "PLaqQ5zqnZfRnR_9lHY45pOeguuxCm8U0W"),
        Item("قواعد البيانات (SQL)", "Databases (SQL)", "PLfM2wZNebA2zROxUcAbGxNrpVZncsF3oD"),
    )
    private val tajweed = listOf(
        Item("أحكام التجويد - د. أيمن سويد", "Tajweed rules - Dr. Ayman Swaid", "PLJi21Zen45zQfA0unCRScc_PuUSh02gjl"),
        Item("تعليم أحكام التجويد كاملة برواية حفص", "Complete tajweed rules (Hafs)", "PLt32Iv8sUJWeiCvOy8PLvyIIEjtYBlWKx"),
        Item("سلسلة تعلم التجويد من الصفر", "Learn tajweed from zero", "PL4N2m6ehqPgohyI9tZRMoe5LPdt219fC2"),
    )
    private val ucmas = listOf(
        Item("UCMAS الحساب الذهني - المستوى الأول كامل", "UCMAS mental math - level 1", "PL280kpBzb99LePr1yYbsT6inNrEnKVnz1"),
        Item("كورس يوسي ماس للأطفال", "UCMAS course for kids", "PL-kS022_a7uRcKGVAz8oS42L8o_lLusjl"),
        Item("سلسلة تعلم الحساب الذهني للمبتدئين", "Mental abacus series for beginners", "PLQGFmQOEvi02F00yBeRTBDEcfoT3zanNM"),
    )
    private val more = listOf(
        Item("إكسل من الصفر", "Excel from zero", "PLXgiFqVp9e2P-vMTCAZzNcBz1ae2TLNN3"),
        Item("تعلم الشطرنج", "Learn chess", "PL3CAr9hfToBcxdI1qPGj7ssTtovW6jHe5"),
    )

    fun build() {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(px(24), px(16), px(24), px(16))
        }
        fun big(label: Int, sec: Section) = MaterialButton(ctx).apply {
            text = ctx.getString(label); textSize = 19f
            setIconResource(R.drawable.ic_edu); iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconSize = px(26); iconPadding = px(12)
            cornerRadius = px(30); minimumHeight = px(80)
            // Glass look: translucent fill, thin gold edge.
            backgroundTintList = android.content.res.ColorStateList.valueOf(Ui.surfaceHigh(ctx))
            strokeColor = android.content.res.ColorStateList.valueOf(Ui.gold(ctx)); strokeWidth = px(1)
            setTextColor(Ui.primaryText(ctx)); iconTint = android.content.res.ColorStateList.valueOf(Ui.gold(ctx))
            setOnClickListener { showSection(sec) }
        }
        val lp = { LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14) } }
        col.addView(big(R.string.edu_languages, Section(R.string.edu_languages, R.string.edu_note, languages)), lp())
        col.addView(big(R.string.edu_programming, Section(R.string.edu_programming, R.string.edu_note, programming)), lp())
        col.addView(big(R.string.edu_tajweed, Section(R.string.edu_tajweed, R.string.edu_note, tajweed)), lp())
        col.addView(big(R.string.edu_ucmas, Section(R.string.edu_ucmas, R.string.edu_ucmas_note, ucmas)), lp())
        col.addView(big(R.string.edu_more, Section(R.string.edu_more, R.string.edu_note, more)), lp())
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.deeny_change_mode); textSize = 13f
            setTextColor(Ui.secondaryText(ctx)); gravity = Gravity.CENTER
            setPadding(px(12), px(10), px(12), px(10))
            setOnClickListener {
                prefs.edit().remove(EDU_MODE).apply()
                android.widget.Toast.makeText(ctx, ctx.getString(R.string.deeny_mode_reset), android.widget.Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, -2))
        root = ScrollView(ctx).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(col) }
    }

    /** Watch online or download, asked once for the whole tab. */
    private fun askMode(title: String, then: (String) -> Unit) {
        val m = prefs.getString(EDU_MODE, null)
        if (m != null) { then(m); return }
        GlassDialog.build(ctx, title, ctx.getString(R.string.deeny_ask_body),
            ctx.getString(R.string.deeny_ask_download), { prefs.edit().putString(EDU_MODE, "download").apply(); then("download") },
            ctx.getString(R.string.deeny_ask_online), { prefs.edit().putString(EDU_MODE, "online").apply(); then("online") },
            positiveIcon = R.drawable.ic_download, negativeIcon = R.drawable.ic_play).dialog.show()
    }

    private fun showSection(sec: Section) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), px(4), px(14), px(24)) }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(10), px(16), px(8))
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10)); setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(px(46), px(46)))
        head.addView(TextView(ctx).apply {
            text = ctx.getString(sec.title); textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx)); maxLines = 1
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val page = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.background(ctx); fitsSystemWindows = true
            addView(head)
            addView(ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        sec.note?.let { n ->
            body.addView(TextView(ctx).apply {
                text = ctx.getString(n); textSize = 12f; setTextColor(Ui.secondaryText(ctx)); setPadding(px(8), px(8), px(8), px(10))
            })
        }
        sec.items.forEach { item ->
            val label = if (ar) item.ar else item.en
            body.addView(TextView(ctx).apply {
                text = label; textSize = 18f; setTextColor(Ui.primaryText(ctx))
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(px(16), px(16), px(16), px(16))
                background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(Ui.surface(ctx)); setStroke(px(1), Ui.stroke(ctx)) }
                setOnClickListener { askMode(label) { mode -> openPlaylist("https://www.youtube.com/playlist?list=" + item.id, label, mode) } }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
        }
        dlg.setContentView(page)
        dlg.window?.setLayout(-1, -1)
        dlg.show()
    }

    companion object { const val EDU_MODE = "edu_mode" }
}
