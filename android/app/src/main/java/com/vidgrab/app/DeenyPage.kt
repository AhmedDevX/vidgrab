package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import org.json.JSONArray
import java.io.File
import kotlin.math.abs

/** "Deeny" tab: Azkar (one at a time with a tasbih ring), the Quran as swipeable mushaf pages, Sheikh Al-Shaarawy's
 *  hadith talks and kids' stories. Azkar and the Quran text are bundled (no internet). Videos come from YouTube. */
class DeenyPage(
    private val ctx: Context,
    private val prefs: SharedPreferences,
    private val openPlaylist: (url: String, title: String, mode: String) -> Unit,
    private val openChannel: (id: String, name: String, mode: String) -> Unit,
    private val pickPdf: () -> Unit,
    private val downloadMp3: (urls: List<String>, names: List<String>) -> Unit,
) {
    lateinit var root: View
    private val dp = ctx.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    fun build() {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(px(24), px(16), px(24), px(16))
        }
        fun big(label: Int, onClick: () -> Unit) = MaterialButton(ctx).apply {
            text = ctx.getString(label); textSize = 19f
            setIconResource(R.drawable.ic_deeny); iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconSize = px(26); iconPadding = px(12)
            cornerRadius = px(30); minimumHeight = px(80)
            // Glass look: translucent fill, thin gold edge.
            backgroundTintList = android.content.res.ColorStateList.valueOf(Ui.surfaceHigh(ctx))
            strokeColor = android.content.res.ColorStateList.valueOf(Ui.gold(ctx)); strokeWidth = px(1)
            setTextColor(Ui.primaryText(ctx)); iconTint = android.content.res.ColorStateList.valueOf(Ui.gold(ctx))
            setOnClickListener { onClick() }
        }
        val lp = { LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14) } }
        col.addView(big(R.string.deeny_azkar) { showAzkarList() }, lp())
        col.addView(big(R.string.deeny_quran) { openQuran() }, lp())
        col.addView(big(R.string.deeny_shaarawy) { askMode(SHAARAWY_MODE, R.string.deeny_shaarawy) { showHadithList(it) } }, lp())
        col.addView(big(R.string.deeny_kids) { askMode(KIDS_MODE, R.string.deeny_kids) { showKidsChannels(it) } }, lp())
        col.addView(big(R.string.deeny_reminder) { showReminderSettings() }, lp())
        val change = TextView(ctx).apply {
            text = ctx.getString(R.string.deeny_change_mode); textSize = 13f
            setTextColor(Ui.secondaryText(ctx)); gravity = Gravity.CENTER
            setPadding(px(12), px(10), px(12), px(10))
            setOnClickListener {
                prefs.edit().remove(SHAARAWY_MODE).remove(KIDS_MODE).apply()
                android.widget.Toast.makeText(ctx, ctx.getString(R.string.deeny_mode_reset), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        col.addView(change, LinearLayout.LayoutParams(-1, -2))
        root = ScrollView(ctx).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(col) }
    }


    // ------------------------------------------------------------- dhikr and ayah reminders
    /** On/off, how often, and what to show. The reminder itself is a normal notification (see DhikrReminder). */
    private fun showReminderSettings() {
        val p = ctx.getSharedPreferences(DhikrReminder.PREFS, Context.MODE_PRIVATE)
        val dlg = Dialog(ctx)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(18), px(20), px(16))
            background = glassBg(26)
        }
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.deeny_reminder); textSize = 19f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(ctx)); setPadding(0, 0, 0, px(6))
        })
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.dhikr_note); textSize = 12.5f; setTextColor(Ui.secondaryText(ctx))
            setPadding(0, 0, 0, px(12))
        })
        val onValue = TextView(ctx)
        val minValue = TextView(ctx)
        val kindValue = TextView(ctx)
        val lookValue = TextView(ctx)
        val exactValue = TextView(ctx)
        val batteryValue = TextView(ctx)
        fun refreshValues() {
            onValue.text = ctx.getString(if (p.getBoolean(DhikrReminder.KEY_ON, false)) R.string.dhikr_on else R.string.dhikr_off)
            minValue.text = ctx.getString(R.string.dhikr_minutes_value, DhikrReminder.minutes(ctx))
            kindValue.text = ctx.getString(when (DhikrReminder.content(ctx)) {
                "azkar" -> R.string.dhikr_azkar
                "ayat" -> R.string.dhikr_ayat
                DhikrReminder.CONTENT_VOICE -> R.string.dhikr_voice
                else -> R.string.dhikr_both
            })
            lookValue.text = ctx.getString(if (DhikrReminder.card(ctx)) R.string.dhikr_look_card else R.string.dhikr_look_banner)
            exactValue.text = ctx.getString(if (DhikrReminder.exactAllowed(ctx)) R.string.dhikr_exact_on else R.string.dhikr_exact_off)
            batteryValue.text = ctx.getString(if (DhikrReminder.ignoringBattery(ctx)) R.string.dhikr_battery_on else R.string.dhikr_battery_off)
        }
        fun line(label: String, value: TextView, go: () -> Unit) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(14), px(14), px(14), px(14)); isClickable = true
                background = GradientDrawable().apply {
                    cornerRadius = px(16).toFloat(); setColor(Ui.faint(ctx)); setStroke(px(1), Ui.strokeSoft(ctx))
                }
                setOnClickListener { go(); refreshValues() }
            }
            row.addView(TextView(ctx).apply {
                text = label; textSize = 15f; setTextColor(Ui.primaryText(ctx))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            value.apply { textSize = 15f; paint.isFakeBoldText = true; setTextColor(Ui.gold(ctx)) }
            row.addView(value, LinearLayout.LayoutParams(-2, -2))
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        }
        line(ctx.getString(R.string.dhikr_state), onValue) {
            val on = !p.getBoolean(DhikrReminder.KEY_ON, false)
            p.edit().putBoolean(DhikrReminder.KEY_ON, on).apply()
            if (on) { askNotifyPermission(); DhikrReminder.askExact(ctx); DhikrReminder.scheduleNext(ctx) } else DhikrReminder.cancel(ctx)
        }
        // Whether the phone lets the reminder be on time, and the way to allow it. Without this the permission was
        // asked for by nobody and the reminder fell back to an inexact alarm with no sign of why.
        line(ctx.getString(R.string.dhikr_exact), exactValue) { DhikrReminder.askExact(ctx) }
        // The other half of the same problem: an exact alarm still does not ring if the phone has stopped the app. The
        // row is the switch he can flip; the line under it is the part Android cannot do for him on this phone.
        line(ctx.getString(R.string.dhikr_battery), batteryValue) { DhikrReminder.askBattery(ctx) }
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.dhikr_battery_hint); textSize = 12f
            setTextColor(Ui.secondaryText(ctx)); setPadding(px(4), px(8), px(4), 0)
        })
        line(ctx.getString(R.string.dhikr_interval), minValue) {
            val list = DhikrReminder.INTERVALS
            val i = list.indexOf(DhikrReminder.minutes(ctx)).coerceAtLeast(0)
            p.edit().putInt(DhikrReminder.KEY_MINUTES, list[(i + 1) % list.size]).apply()
            if (p.getBoolean(DhikrReminder.KEY_ON, false)) DhikrReminder.scheduleNext(ctx)
        }
        line(ctx.getString(R.string.dhikr_content), kindValue) {
            val next = when (DhikrReminder.content(ctx)) {
                "azkar" -> "ayat"
                "ayat" -> "both"
                "both" -> DhikrReminder.CONTENT_VOICE
                else -> "azkar"
            }
            p.edit().putString(DhikrReminder.KEY_CONTENT, next).apply()
            // The voice reminder is asked for every five minutes, so picking it sets that interval with it.
            if (next == DhikrReminder.CONTENT_VOICE) {
                p.edit().putInt(DhikrReminder.KEY_MINUTES, 5).apply()
                if (p.getBoolean(DhikrReminder.KEY_ON, false)) DhikrReminder.scheduleNext(ctx)
            }
        }
        line(ctx.getString(R.string.dhikr_look), lookValue) {
            p.edit().putBoolean(DhikrReminder.KEY_CARD, !DhikrReminder.card(ctx)).apply()
        }
        refreshValues()
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.dhikr_try); textSize = 13.5f; gravity = Gravity.CENTER
            setTextColor(Ui.gold(ctx)); paint.isFakeBoldText = true
            setPadding(px(10), px(14), px(10), px(14)); isClickable = true
            setOnClickListener { DhikrReminder.notifyNow(ctx) }
        }, LinearLayout.LayoutParams(-1, -2))
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.dhikr_done); textSize = 16f; gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.BLACK); paint.isFakeBoldText = true
            background = GradientDrawable().apply { cornerRadius = px(22).toFloat(); setColor(Ui.gold(ctx)) }
            setPadding(px(16), px(12), px(16), px(12)); setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        dlg.setContentView(ScrollView(ctx).apply { addView(col) })
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.show()
    }

    /** Notifications are what the reminder is; Android 13+ asks the user the first time. */
    private fun askNotifyPermission() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                val act = ctx as? android.app.Activity ?: return
                if (act.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    androidx.core.app.ActivityCompat.requestPermissions(act, arrayOf("android.permission.POST_NOTIFICATIONS"), 4121)
            }
        } catch (_: Throwable) { }
    }

    // ------------------------------------------------------------- download or online, asked once per button
    private fun askMode(key: String, title: Int, then: (String) -> Unit) {
        val m = prefs.getString(key, null)
        if (m != null) { then(m); return }
        GlassDialog.build(ctx, ctx.getString(title), ctx.getString(R.string.deeny_ask_body),
            ctx.getString(R.string.deeny_ask_download), { prefs.edit().putString(key, "download").apply(); then("download") },
            ctx.getString(R.string.deeny_ask_online), { prefs.edit().putString(key, "online").apply(); then("online") },
            positiveIcon = R.drawable.ic_download, negativeIcon = R.drawable.ic_play).dialog.show()
    }

    // ------------------------------------------------------------- shared full-screen sheet
    private fun screen(title: String, extra: ((LinearLayout) -> Unit)? = null, scroll: Boolean = true): Pair<Dialog, LinearLayout> {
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
            id = View.generateViewId(); tag = "title"
            text = title; textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx)); maxLines = 1
        }, LinearLayout.LayoutParams(0, -2, 1f))
        extra?.invoke(head)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.background(ctx); fitsSystemWindows = true
            addView(head)
        }
        if (scroll) col.addView(ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        else col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        dlg.setContentView(col)
        dlg.window?.setLayout(-1, -1)
        return dlg to body
    }

    private fun glassBg(r: Int = 18) = GradientDrawable().apply { cornerRadius = px(r).toFloat(); setColor(Ui.surface(ctx)); setStroke(px(1), Ui.stroke(ctx)) }

    private fun row(text: String, size: Float = 18f, onClick: () -> Unit) = TextView(ctx).apply {
        this.text = text; textSize = size; setTextColor(Ui.primaryText(ctx))
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(px(16), px(16), px(16), px(16)); background = glassBg()
        setOnClickListener { onClick() }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) } }

    private fun heading(text: String) = TextView(ctx).apply {
        this.text = text; textSize = 15f; paint.isFakeBoldText = true; setTextColor(Ui.gold(ctx)); setPadding(px(6), px(12), px(6), px(8))
    }

    private fun note(text: String) = TextView(ctx).apply {
        this.text = text; textSize = 12f; setTextColor(Ui.secondaryText(ctx)); setPadding(px(8), px(12), px(8), px(8))
    }

    private fun toArabicDigits(n: Int): String = n.toString().map { '\u0660' + (it - '0') }.joinToString("")

    /** The small pill buttons the Quran screens use: the surah index, the text sizes, and the wird controls. */
    private fun hdrBtn(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label; textSize = 15f; paint.isFakeBoldText = true; gravity = Gravity.CENTER; setTextColor(Ui.primaryText(ctx))
        background = glassBg(18); setOnClickListener { onClick() }
    }

    private fun toast(text: String) = android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun failed(body: LinearLayout) {
        body.removeAllViews()
        body.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.page_failed); textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Ui.secondaryText(ctx)); setPadding(px(16), px(32), px(16), px(32))
        })
    }

    // ------------------------------------------------------------- Shaarawy: hadith talks (official channel playlists)
    private class Pl(val id: String, val title: String)
    private val hadithLists = listOf(
        Pl("PLjdstnTfkW8g_FlAYX_eH5JYPvqMlZpLa", "من وصايا الرسول - الشيخ الشعراوي"),
        Pl("PLjdstnTfkW8gL4HSHaPuDPOgRZw8dm0O2", "محاضرات عن المصطفى ﷺ"),
        Pl("PLjdstnTfkW8g9WqHG7geFCHGrAbzdxpOV", "حديث الشعراوي"),
        Pl("PLjdstnTfkW8g3zIX3FLwcNSUIA5DjXfwC", "آيات ذكر فيها الرسول عليه السلام"),
        Pl("PLjdstnTfkW8j30UdAvwzvo0MEYXfE5qyZ", "أفضل أدعية الشيخ الشعراوي"),
    )
    private val moreLists = listOf(
        Pl("PLjdstnTfkW8jtsPFJu0iQmsZjO8YTG2Ly", "لقاء الإيمان"),
        Pl("PLjdstnTfkW8jD3gMR4gjOfXwtGngsXWpI", "فتاوى الشعراوي"),
        Pl("PLjdstnTfkW8iHyrUv7WdR0ebymRsI-kLX", "رسائل الشعراوي"),
        Pl("PLjdstnTfkW8hOaXbg9hMK5JRENO7fDyXc", "برنامج خواطر إيمانية"),
        Pl("PLjdstnTfkW8hcMaHbF7jP7bZ_p6_qUq4p", "من أسرار القرآن"),
        Pl("PLjdstnTfkW8jw8hLALULg2Tq8bD16C8Q6", "الكبائر من وحي القرآن"),
        Pl("PLjdstnTfkW8iK3O7jBJwDS8J6tafr36yX", "برنامج من الألف للياء"),
        Pl("PLjdstnTfkW8hM0r4Syl9aftE91FSNY21Q", "فريضة الحج وخطب يوم عرفة"),
        Pl("PLjdstnTfkW8gAHdDZ8NjiPVOwZUQjGmSY", "أحكام الحج والعمرة"),
        Pl("PLjdstnTfkW8g4CPGXIGnH9JN4gfMKGNWm", "مقتطفات للشيخ الشعراوي"),
        Pl("PLjdstnTfkW8h4SQGIp5DMOl7-Yg1TUV82", "مختارات"),
        Pl("PLjdstnTfkW8jIayOCBTEGzgnLgd2hJ9KW", "خواطر الشيخ الشعراوي"),
        Pl("PLjdstnTfkW8hJMrQjWKr6778sh9wb11oU", "تفسير القرآن الكريم"),
    )

    private fun showHadithList(mode: String) {
        val (dlg, body) = screen(ctx.getString(R.string.deeny_shaarawy))
        body.addView(note(ctx.getString(R.string.deeny_hadith_note)))
        fun lists(l: List<Pl>) = l.forEach { p ->
            body.addView(row(p.title) { openPlaylist("https://www.youtube.com/playlist?list=${p.id}", p.title, mode) })
        }
        body.addView(heading(ctx.getString(R.string.deeny_sec_hadith)))
        lists(hadithLists)
        body.addView(heading(ctx.getString(R.string.deeny_sec_more)))
        lists(moreLists)
        body.addView(row(ctx.getString(R.string.deeny_all_channel_lists)) {
            openChannel(SHAARAWY_CHANNEL_ID, ctx.getString(R.string.deeny_shaarawy), mode)
        })
        dlg.show()
    }

    // ------------------------------------------------------------- Kids
    private fun showKidsChannels(mode: String) {
        val (dlg, body) = screen(ctx.getString(R.string.deeny_kids))
        body.addView(note(ctx.getString(R.string.deeny_kids_note)))
        listOf("UCtlcIZVBdFPSAtCoNZsTusg" to "تعلم مع زكريا - Learn with Zakaria",
            "UCr3XqrfFHRy25Dcrm7RVD0w" to "عمر وهنا - Omar & Hana Arabic",
            "UCHnhz7XCP6Zx6l22npF-yWA" to "بيبي باص - BabyBus Arabic").forEach { (id, name) ->
            body.addView(row(name) { openChannel(id, name, mode) })
        }
        dlg.show()
    }

    // ------------------------------------------------------------- Azkar as a tasbih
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
                cats.forEach { c -> body.addView(row(c.title) { showSubha(c) }) }
                body.addView(note(ctx.getString(R.string.azkar_credit)))
            }
        }.start()
    }

    /** A circle split into [segments] arcs; the first [filled] are gold. */
    private class RingView(ctx: Context) : View(ctx) {
        var segments = 1; var filled = 0
        var gold = 0xFFD9BC90.toInt()
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Ui.stroke(ctx); strokeCap = Paint.Cap.BUTT }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
        private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Ui.surface(ctx) }
        private val rect = RectF()
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val stroke = w * 0.075f
            track.strokeWidth = stroke; fill.strokeWidth = stroke; fill.color = gold
            rect.set(stroke, stroke, w - stroke, height - stroke)
            c.drawCircle(w / 2, height / 2f, w / 2 - stroke * 1.6f, disc)
            val gap = if (segments in 2..40) 6f else 0f
            val sweep = 360f / segments
            for (i in 0 until segments) {
                val start = -90f + i * sweep + gap / 2
                c.drawArc(rect, start, (sweep - gap).coerceAtLeast(0.8f), false, if (i < filled) fill else track)
            }
        }
    }

    private fun showSubha(cat: Cat) {
        val items = cat.items
        var idx = 0; var done = 0
        // One fixed glass panel per dhikr: the text sits in a card that grows with it and never scrolls on its own.
        // The page around it scrolls instead, so a long dhikr and the counter both stay reachable.
        val (dlg, body) = screen(cat.title, scroll = true)
        body.gravity = Gravity.CENTER_HORIZONTAL
        val counter = TextView(ctx).apply { textSize = 14f; setTextColor(Ui.secondaryText(ctx)); gravity = Gravity.CENTER }
        val textView = TextView(ctx).apply {
            textSize = 22f; setLineSpacing(0f, 1.4f); setTextColor(Ui.primaryText(ctx)); gravity = Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_RTL; setPadding(px(18), px(16), px(18), px(16))
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = glassBg(24)
            addView(textView, LinearLayout.LayoutParams(-1, -2))
        }
        val ring = RingView(ctx).apply { gold = Ui.gold(ctx) }
        val ringText = TextView(ctx).apply {
            textSize = 40f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx)); gravity = Gravity.CENTER
        }
        val ringBox = FrameLayout(ctx).apply {
            addView(ring, FrameLayout.LayoutParams(-1, -1))
            addView(ringText, FrameLayout.LayoutParams(-1, -1))
        }
        fun nav(label: String, onClick: () -> Unit) = TextView(ctx).apply {
            text = label; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Ui.primaryText(ctx))
            background = glassBg(22); setPadding(px(22), px(10), px(22), px(10)); setOnClickListener { onClick() }
        }
        fun show() {
            val z = items[idx]
            counter.text = ctx.getString(R.string.azkar_pos, toArabicDigits(idx + 1), toArabicDigits(items.size))
            textView.text = z.text
            ring.segments = z.count; ring.filled = done; ring.invalidate()
            ringText.text = toArabicDigits(z.count - done)
        }
        fun finishAll() {
            body.removeAllViews()
            body.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.azkar_done); textSize = 22f; paint.isFakeBoldText = true
                setTextColor(Ui.gold(ctx)); gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(28); bottomMargin = px(28) })
            body.addView(nav(ctx.getString(R.string.azkar_again)) { idx = 0; done = 0; dlg.dismiss(); showSubha(cat) },
                LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(24) })
        }
        fun goTo(i: Int) {
            if (i >= items.size) { finishAll(); return }
            idx = i.coerceAtLeast(0); done = 0; show()
        }
        // One count, from a tap anywhere on the page: the buttons keep their own clicks, and a child that handles the
        // touch never passes it up, so Back, Next and the close button cannot add a count.
        fun count() {
            val z = items[idx]
            if (done >= z.count) return
            done++; ring.filled = done; ring.invalidate(); ringText.text = toArabicDigits(z.count - done)
            body.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (done >= z.count) ui.postDelayed({ if (dlg.isShowing && idx < items.size && done >= items[idx].count) goTo(idx + 1) }, 350)
        }
        val tap = View.OnClickListener { count() }
        body.setOnClickListener(tap)
        (body.parent as? View)?.setOnClickListener(tap)
        ringBox.setOnClickListener(tap)
        val navRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        navRow.addView(nav(ctx.getString(R.string.azkar_prev)) { if (idx > 0) goTo(idx - 1) })
        navRow.addView(View(ctx), LinearLayout.LayoutParams(px(16), 1))
        navRow.addView(nav(ctx.getString(R.string.azkar_next)) { goTo(idx + 1) })
        body.addView(counter, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        body.addView(card, LinearLayout.LayoutParams(-1, -2))
        body.addView(ringBox, LinearLayout.LayoutParams(px(220), px(220)).apply { topMargin = px(16); gravity = Gravity.CENTER_HORIZONTAL })
        body.addView(navRow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(14); bottomMargin = px(10); gravity = Gravity.CENTER_HORIZONTAL })
        show()
        dlg.show()
    }

    // ------------------------------------------------------------- Quran as pages
    private class Surah(val n: Int, val name: String, val ayat: Int)

    private class QData(val surahs: List<Surah>, val sura: IntArray, val aya: IntArray, val text: Array<String>,
                        val pageStart: IntArray, val surahStartIdx: IntArray, val basmala: String) {
        fun pageOfSurah(n: Int): Int {
            val idx = surahStartIdx[n]
            var p = 1
            while (p < 604 && pageStart[p + 1] <= idx) p++
            return p
        }
    }

    private var qdata: QData? = null

    private fun loadQuran(): QData {
        qdata?.let { return it }
        val surahs = ctx.assets.open("surahs.txt").bufferedReader(Charsets.UTF_8).useLines { ls ->
            ls.filter { it.isNotBlank() }.map { l -> val p = l.split("|"); Surah(p[0].toInt(), p[1], p[2].toInt()) }.toList()
        }
        val su = ArrayList<Int>(6236); val ay = ArrayList<Int>(6236); val tx = ArrayList<String>(6236)
        ctx.assets.open("quran_uthmani.txt").bufferedReader(Charsets.UTF_8).useLines { ls ->
            for (l in ls) {
                if (l.isEmpty() || l[0] == '#') continue
                val p = l.split("|", limit = 3)
                su += p[0].toInt(); ay += p[1].toInt(); tx += p[2]
            }
        }
        val sa = su.toIntArray(); val aa = ay.toIntArray()
        val key = HashMap<Int, Int>(7000)
        for (i in sa.indices) key[sa[i] * 1000 + aa[i]] = i
        val pageStart = IntArray(606)
        ctx.assets.open("quran_pages.txt").bufferedReader().useLines { ls ->
            for (l in ls) if (l.isNotBlank()) {
                val p = l.split("|"); val pg = p[0].toInt()
                pageStart[pg] = key[p[1].toInt() * 1000 + p[2].toInt()] ?: sa.size
            }
        }
        val ssi = IntArray(116) { sa.size }
        for (i in sa.indices) if (aa[i] == 1) ssi[sa[i]] = i
        val d = QData(surahs, sa, aa, tx.toTypedArray(), pageStart, ssi, tx[0])
        qdata = d
        return d
    }

    private fun pdfFile(): File {
        val f = File(ctx.filesDir, "mushaf.pdf")
        // Optional: a mushaf.pdf placed in app/src/main/assets is copied once on first use.
        if (!f.exists()) try { ctx.assets.open("mushaf.pdf").use { i -> f.outputStream().use { o -> i.copyTo(o) } } } catch (_: Throwable) { f.delete() }
        return f
    }

    private fun pdfUsable(): Boolean = prefs.getBoolean("quran_use_pdf", false) && pdfFile().exists() && prefs.getInt("quran_pdf_pages", 0) == PDF_PAGES

    /** Tapping the mushaf PDF entry: download the file inside the app, or pick one that is already on the phone. */
    private fun askPdfSource() {
        GlassDialog.build(ctx, ctx.getString(R.string.quran_pdf_import), ctx.getString(R.string.quran_pdf_dl_body),
            ctx.getString(R.string.quran_pdf_dl_yes), { downloadMushaf() },
            ctx.getString(R.string.quran_pdf_dl_pick), { pickPdf() },
            positiveIcon = R.drawable.ic_download, negativeIcon = R.drawable.ic_folder).dialog.show()
    }

    @Volatile private var mushafCancel = false

    /** Downloads the 640-page mushaf PDF (about 143 MB) into the app with a progress window, checks that it opens and has 640 pages, then uses it. */
    private fun downloadMushaf() {
        mushafCancel = false
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(false)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(22), px(22), px(22), px(18))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.sheetTop(ctx), Ui.sheetBottom(ctx))).apply {
                cornerRadius = px(28).toFloat(); setStroke(px(1), Ui.strokeStrong(ctx))
            }
        }
        card.addView(TextView(ctx).apply { text = ctx.getString(R.string.quran_pdf_dl_title); textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx)) })
        val bar = android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; isIndeterminate = true }
        card.addView(bar, LinearLayout.LayoutParams(-1, px(24)).apply { topMargin = px(14) })
        val status = TextView(ctx).apply { textSize = 14f; setTextColor(Ui.secondaryText(ctx)); text = ctx.getString(R.string.quran_pdf_dl_start) }
        card.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        card.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.quran_pdf_dl_cancel); textSize = 16f; gravity = Gravity.CENTER; setTextColor(Ui.gold(ctx))
            setPadding(px(12), px(14), px(12), px(6)); setOnClickListener { mushafCancel = true }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        dlg.setContentView(card)
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.show()
        Thread {
            val part = File(ctx.filesDir, "mushaf.pdf.part")
            var err: String? = null
            var ok = false
            try {
                val c = java.net.URL(MUSHAF_URL).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 20000; c.readTimeout = 30000; c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) WAGHA")
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP " + c.responseCode)
                val total = c.contentLengthLong
                var done = 0L; var lastUi = 0L
                c.inputStream.use { i -> part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (mushafCancel) throw java.io.IOException("cancelled")
                        val n = i.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        val t = System.currentTimeMillis()
                        if (t - lastUi > 300) { lastUi = t; val d = done
                            ui.post {
                                if (total > 0) { bar.isIndeterminate = false; bar.progress = (d * 1000 / total).toInt() }
                                status.text = ctx.getString(R.string.quran_pdf_dl_progress, d / 1048576, if (total > 0) total / 1048576 else 0L)
                            }
                        }
                    }
                } }
                // A page from the host instead of the file (quota or sign-in page) is not a PDF.
                val head = ByteArray(5); part.inputStream().use { it.read(head) }
                if (String(head, Charsets.ISO_8859_1) != "%PDF-") throw java.io.IOException("not a PDF")
                val dest = File(ctx.filesDir, "mushaf.pdf")
                dest.delete(); if (!part.renameTo(dest)) throw java.io.IOException("rename")
                val pfd = ParcelFileDescriptor.open(dest, ParcelFileDescriptor.MODE_READ_ONLY)
                val r = PdfRenderer(pfd); val n = r.pageCount; r.close(); pfd.close()
                prefs.edit().putBoolean("quran_use_pdf", n == PDF_PAGES).putInt("quran_pdf_pages", n).apply()
                if (n != PDF_PAGES) { dest.delete(); throw java.io.IOException("pages $n") }
                ok = true
            } catch (e: Throwable) { err = e.message ?: e.javaClass.simpleName; part.delete() }
            ui.post {
                dlg.dismiss()
                val msg = if (ok) ctx.getString(R.string.quran_pdf_ok)
                    else if (mushafCancel) ctx.getString(R.string.quran_pdf_dl_cancelled)
                    else ctx.getString(R.string.quran_pdf_dl_failed, err ?: "")
                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** Called by the activity after the user picked a PDF: copied into the app, used instead of the text pages. */
    fun onPdfPicked(uri: android.net.Uri) {
        Thread {
            val ok = try {
                ctx.contentResolver.openInputStream(uri)!!.use { i -> pdfFile().outputStream().use { o -> i.copyTo(o) } }
                val pfd = ParcelFileDescriptor.open(pdfFile(), ParcelFileDescriptor.MODE_READ_ONLY)
                val r = PdfRenderer(pfd); val n = r.pageCount; r.close(); pfd.close()
                prefs.edit().putBoolean("quran_use_pdf", n == PDF_PAGES).putInt("quran_pdf_pages", n).apply()
                n == PDF_PAGES
            } catch (e: Throwable) { CrashLog.write(ctx, Thread.currentThread(), e); pdfFile().delete(); false }
            ui.post {
                android.widget.Toast.makeText(ctx, ctx.getString(if (ok) R.string.quran_pdf_ok else R.string.quran_pdf_bad),
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** Tapping Quran continues where he stopped: the reader opens on the page he was last on. The surah list is one
     *  tap away inside the reader, on the فهرس button, so picking a surah is not lost by opening on the last page. */
    private fun openQuran() {
        val p = prefs.getInt("quran_page", 0)
        if (p < 1 || p > 604) { showSurahList(); return }
        Thread {
            val d = try { loadQuran() } catch (e: Throwable) { CrashLog.write(ctx, Thread.currentThread(), e); null }
            ui.post { if (d == null) showSurahList() else showReader(d, p) }
        }.start()
    }

    // ------------------------------------------------------------- saved wirds (أوراد)
    // He reads in wirds: he stands on a page, saves it under a name he chose, keeps several of them, and picks one
    // when he opens the Quran. The last page he read is still remembered separately, so the reader opens there when
    // he picks no wird.
    private fun wirds() = QuranWirds.parse(prefs.getString(QuranWirds.KEY, null))

    private fun setWirds(list: List<QuranWirds.Wird>) {
        prefs.edit().putString(QuranWirds.KEY, QuranWirds.encode(list)).apply()
    }

    private fun wirdsLabel() = ctx.getString(R.string.quran_wirds_count, toArabicDigits(wirds().size))

    /** The surah a page falls in, for the line under a wird's name. */
    private fun surahAtPage(d: QData?, page: Int): String {
        if (d == null) return ""
        return try {
            val i = d.pageStart[page.coerceIn(1, QuranWirds.PAGES)].coerceAtMost(d.sura.size - 1)
            d.surahs[d.sura[i] - 1].name
        } catch (_: Throwable) { "" }
    }

    /** Saves the page he is standing on under a name he types. A name he already used moves to this page, so saving
     *  the same wird again updates it instead of leaving two rows reading the same. */
    private fun askSaveWird(page: Int, after: () -> Unit) {
        val here = QuranWirds.atPage(wirds(), page)
        val field = android.widget.EditText(ctx).apply {
            setSingleLine(); setSelectAllOnFocus(true); textSize = 16f
            setText(here?.name ?: "")
            hint = ctx.getString(R.string.quran_wird_name_hint)
            setTextColor(Ui.primaryText(ctx)); setHintTextColor(Ui.secondaryText(ctx))
            background = glassBg(14); setPadding(px(14), px(12), px(14), px(12))
        }
        val msg = if (here != null) ctx.getString(R.string.quran_wird_here, here.name)
            else ctx.getString(R.string.quran_wird_save_msg, toArabicDigits(page))
        GlassDialog.build(ctx, ctx.getString(R.string.quran_wird_save_title), msg,
            ctx.getString(android.R.string.ok), {
                val name = QuranWirds.cleanName(field.text.toString())
                if (name.isEmpty()) {
                    // The sheet closes on OK, so an empty name opens it again rather than losing the tap.
                    toast(ctx.getString(R.string.quran_wird_need_name))
                    askSaveWird(page, after)
                } else {
                    setWirds(QuranWirds.put(wirds(), name, page))
                    toast(ctx.getString(R.string.quran_wird_saved, name))
                    after()
                }
            }, ctx.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check).also {
            it.body.addView(field, LinearLayout.LayoutParams(-1, -2))
        }.dialog.show()
    }

    /** The saved wirds: tap one to open its page, or rename and delete it from its own row. */
    private fun showWirds(d: QData?, onPick: (Int) -> Unit) {
        val (dlg, body) = screen(ctx.getString(R.string.quran_wirds))
        fun fill() {
            body.removeAllViews()
            val list = wirds()
            if (list.isEmpty()) body.addView(note(ctx.getString(R.string.quran_wird_none)))
            list.forEachIndexed { i, w ->
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(16), px(12), px(16), px(10)); background = glassBg()
                    setOnClickListener { dlg.dismiss(); onPick(w.page) }
                }
                card.addView(TextView(ctx).apply {
                    text = w.name; textSize = 19f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx))
                })
                card.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.quran_wird_line, toArabicDigits(w.page), surahAtPage(d, w.page))
                    textSize = 13f; setTextColor(Ui.secondaryText(ctx))
                })
                val actions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8), 0, 0) }
                actions.addView(hdrBtn(ctx.getString(R.string.quran_wird_rename)) { askRenameWird(i) { fill() } },
                    LinearLayout.LayoutParams(0, px(34), 1f).apply { marginEnd = px(8) })
                actions.addView(hdrBtn(ctx.getString(R.string.quran_wird_delete)) { askDeleteWird(i) { fill() } },
                    LinearLayout.LayoutParams(0, px(34), 1f))
                card.addView(actions, LinearLayout.LayoutParams(-1, -2))
                body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
            }
            body.addView(note(ctx.getString(R.string.quran_wird_hint)))
        }
        fill()
        dlg.show()
    }

    private fun askRenameWird(index: Int, after: () -> Unit) {
        val list = wirds()
        val w = list.getOrNull(index) ?: return
        val field = android.widget.EditText(ctx).apply {
            setSingleLine(); setSelectAllOnFocus(true); textSize = 16f
            setText(w.name)
            setTextColor(Ui.primaryText(ctx)); setHintTextColor(Ui.secondaryText(ctx))
            background = glassBg(14); setPadding(px(14), px(12), px(14), px(12))
        }
        GlassDialog.build(ctx, ctx.getString(R.string.quran_wird_rename), null,
            ctx.getString(android.R.string.ok), {
                val name = QuranWirds.cleanName(field.text.toString())
                when {
                    name.isEmpty() -> {
                        toast(ctx.getString(R.string.quran_wird_need_name))
                        askRenameWird(index, after)
                    }
                    QuranWirds.nameTaken(list, name, index) -> toast(ctx.getString(R.string.quran_wird_name_taken))
                    else -> {
                        setWirds(QuranWirds.rename(list, index, name))
                        toast(ctx.getString(R.string.quran_wird_renamed))
                        after()
                    }
                }
            }, ctx.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check).also {
            it.body.addView(field, LinearLayout.LayoutParams(-1, -2))
        }.dialog.show()
    }

    private fun askDeleteWird(index: Int, after: () -> Unit) {
        val list = wirds()
        val w = list.getOrNull(index) ?: return
        GlassDialog.build(ctx, ctx.getString(R.string.quran_wird_delete),
            ctx.getString(R.string.quran_wird_delete_ask, w.name),
            ctx.getString(R.string.quran_wird_delete), {
                setWirds(QuranWirds.remove(list, index))
                toast(ctx.getString(R.string.quran_wird_deleted))
                after()
            }, ctx.getString(android.R.string.cancel), null, badge = R.drawable.ic_close).dialog.show()
    }

    private fun showSurahList() {
        val (dlg, body) = screen(ctx.getString(R.string.deeny_quran))
        dlg.show()
        Thread {
            val d = try { loadQuran() } catch (e: Throwable) { CrashLog.write(ctx, Thread.currentThread(), e); null }
            ui.post {
                if (d == null) { failed(body); return@post }
                val cont = prefs.getInt("quran_page", 1).coerceIn(1, 604)
                body.addView(row(ctx.getString(R.string.quran_continue, toArabicDigits(cont))) { showReader(d, cont) })
                if (wirds().isNotEmpty()) body.addView(row(wirdsLabel(), 17f) { dlg.dismiss(); showWirds(d) { page -> showReader(d, page) } })
                body.addView(row(ctx.getString(R.string.quran_listen), 17f) { showReciters() })
                body.addView(row(ctx.getString(R.string.quran_pdf_import), 15f) { askPdfSource() })
                if (pdfFile().exists() && prefs.getInt("quran_pdf_pages", 0) == 0) try {
                    val q = ParcelFileDescriptor.open(pdfFile(), ParcelFileDescriptor.MODE_READ_ONLY); val rr = PdfRenderer(q)
                    prefs.edit().putInt("quran_pdf_pages", rr.pageCount).putBoolean("quran_use_pdf", rr.pageCount == PDF_PAGES).apply(); rr.close(); q.close()
                } catch (_: Throwable) {}
                if (pdfFile().exists() && prefs.getInt("quran_pdf_pages", 0) == PDF_PAGES) body.addView(row(ctx.getString(if (prefs.getBoolean("quran_use_pdf", false)) R.string.quran_use_text else R.string.quran_use_pdf), 15f) {
                    prefs.edit().putBoolean("quran_use_pdf", !prefs.getBoolean("quran_use_pdf", false)).apply(); dlg.dismiss(); showSurahList()
                })
                d.surahs.forEach { s ->
                    val r = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(px(16), px(14), px(16), px(14)); background = glassBg()
                        setOnClickListener { showReader(d, d.pageOfSurah(s.n)) }
                    }
                    r.addView(TextView(ctx).apply {
                        text = toArabicDigits(s.n); textSize = 15f; setTextColor(Ui.gold(ctx)); paint.isFakeBoldText = true; gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(px(44), -2))
                    r.addView(TextView(ctx).apply { text = s.name; textSize = 20f; setTextColor(Ui.primaryText(ctx)) }, LinearLayout.LayoutParams(0, -2, 1f))
                    r.addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.quran_ayat_page, toArabicDigits(s.ayat), toArabicDigits(d.pageOfSurah(s.n))); textSize = 13f
                        setTextColor(Ui.secondaryText(ctx))
                    })
                    body.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
                }
                body.addView(note(ctx.getString(R.string.quran_credit)))
            }
        }.start()
    }

    private fun pageSpan(d: QData, page: Int): CharSequence {
        val from = d.pageStart[page]; val to = d.pageStart[page + 1].coerceAtMost(d.text.size)
        val sb = SpannableStringBuilder()
        val gold = Ui.gold(ctx)
        for (i in from until to) {
            val s = d.sura[i]; var v = d.text[i]
            if (d.aya[i] == 1) {
                val st = sb.length
                sb.append("\u06DE ").append(ctx.getString(R.string.quran_surah_word, d.surahs[s - 1].name)).append("\n")
                sb.setSpan(ForegroundColorSpan(gold), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(1.12f), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(android.graphics.Typeface.BOLD), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (s != 1 && s != 9 && v.startsWith(d.basmala + " ")) {
                    val b = sb.length
                    sb.append(d.basmala).append("\n")
                    sb.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), b, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    v = v.substring(d.basmala.length + 1)
                }
            }
            sb.append(v).append(" \uFD3F").append(toArabicDigits(d.aya[i])).append("\uFD3E ")
        }
        return sb
    }

    private fun showReader(d: QData, startPage: Int) {
        val usePdf = pdfUsable()
        var renderer: PdfRenderer? = null; var pfd: ParcelFileDescriptor? = null
        if (usePdf) try {
            pfd = ParcelFileDescriptor.open(pdfFile(), ParcelFileDescriptor.MODE_READ_ONLY); renderer = PdfRenderer(pfd)
        } catch (e: Throwable) { CrashLog.write(ctx, Thread.currentThread(), e); renderer = null }
        val pdf = renderer
        var maxSp = prefs.getInt("quran_max", 26)
        val pager = ViewPager2(ctx).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL; offscreenPageLimit = 1 }
        val cache = object : android.util.LruCache<Int, Bitmap>(5) {}
        val pdfExec = java.util.concurrent.Executors.newSingleThreadExecutor()

        class VH(val frame: FrameLayout, val text: TextView, val img: ImageView, val num: TextView) : RecyclerView.ViewHolder(frame)
        val adapter = object : RecyclerView.Adapter<VH>() {
            override fun getItemCount() = 604
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
                val frame = FrameLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(-1, -1)
                    setPadding(px(10), px(6), px(10), px(10))
                }
                val card = FrameLayout(ctx).apply {
                    background = GradientDrawable().apply { cornerRadius = px(22).toFloat(); setColor(Ui.surfaceHigh(ctx)); setStroke(px(1), Ui.gold(ctx)) }
                }
                val t = TextView(ctx).apply {
                    setTextColor(Ui.primaryText(ctx)); textDirection = View.TEXT_DIRECTION_RTL; layoutDirection = View.LAYOUT_DIRECTION_RTL
                    gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f)
                    setPadding(px(16), px(14), px(16), px(34))
                    justificationMode = Layout.JUSTIFICATION_MODE_INTER_WORD
                }
                val im = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE; setBackgroundColor(android.graphics.Color.WHITE) }
                val n = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.gold(ctx)); gravity = Gravity.CENTER }
                card.addView(t, FrameLayout.LayoutParams(-1, -1)); card.addView(im, FrameLayout.LayoutParams(-1, -1))
                card.addView(n, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = px(8) })
                frame.addView(card, FrameLayout.LayoutParams(-1, -1))
                return VH(frame, t, im, n)
            }
            override fun onBindViewHolder(h: VH, position: Int) {
                val page = position + 1
                h.num.text = toArabicDigits(page)
                if (pdf != null) {
                    h.text.visibility = View.GONE; h.img.visibility = View.VISIBLE
                    h.img.tag = page; h.img.setImageBitmap(cache.get(page))
                    if (cache.get(page) == null) {
                        val w = (ctx.resources.displayMetrics.widthPixels * 1.4f).toInt().coerceAtLeast(600)
                        pdfExec.execute {
                            val bmp = try {
                                synchronized(pdf) {
                                    val pi = (page - 1 + PDF_FRONT).coerceIn(0, pdf.pageCount - 1)
                                    val pg = pdf.openPage(pi)
                                    val hgt = (w.toFloat() * pg.height / pg.width).toInt()
                                    val b = Bitmap.createBitmap(w, hgt, Bitmap.Config.ARGB_8888); b.eraseColor(android.graphics.Color.WHITE)
                                    pg.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); pg.close()
                                    b
                                }
                            } catch (e: Throwable) { null }
                            if (bmp != null) ui.post { cache.put(page, bmp); if (h.img.tag == page) h.img.setImageBitmap(bmp) }
                        }
                    }
                } else {
                    h.img.visibility = View.GONE; h.text.visibility = View.VISIBLE
                    h.text.setAutoSizeTextTypeUniformWithConfiguration(12, maxSp, 1, TypedValue.COMPLEX_UNIT_SP)
                    h.text.text = pageSpan(d, page)
                }
            }
        }
        pager.adapter = adapter
        pager.setPageTransformer { v, pos ->
            val a = abs(pos).coerceAtMost(1f)
            v.alpha = 1f - 0.45f * a; v.scaleX = 1f - 0.06f * a; v.scaleY = 1f - 0.06f * a
            v.cameraDistance = 12000f * dp; v.rotationY = -pos * 18f
        }
        fun title(page: Int): String {
            val i = d.pageStart[page].coerceAtMost(d.sura.size - 1)
            return ctx.getString(R.string.quran_surah_word, d.surahs[d.sura[i] - 1].name) + "  \u2022  " + ctx.getString(R.string.quran_page_word, toArabicDigits(page))
        }
        var self: android.app.Dialog? = null
        val (dlg, body) = screen(title(startPage), extra = { head ->
            head.addView(hdrBtn("فهرس") { self?.dismiss(); showSurahList() },
                LinearLayout.LayoutParams(px(58), px(36)).apply { marginEnd = px(8) })
            if (pdf == null) {
                head.addView(hdrBtn("A\u2212") { maxSp = (maxSp - 2).coerceIn(16, 44); prefs.edit().putInt("quran_max", maxSp).apply(); adapter.notifyDataSetChanged() },
                    LinearLayout.LayoutParams(px(46), px(36)).apply { marginEnd = px(8) })
                head.addView(hdrBtn("A+") { maxSp = (maxSp + 2).coerceIn(16, 44); prefs.edit().putInt("quran_max", maxSp).apply(); adapter.notifyDataSetChanged() },
                    LinearLayout.LayoutParams(px(46), px(36)))
            }
        }, scroll = false)
        self = dlg
        body.setPadding(0, 0, 0, 0)
        body.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))
        // The wird controls sit under the page instead of in the header, so a swipe never lands on them and the header
        // keeps its room for the surah index and the two text sizes.
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(px(10), px(8), px(10), px(10))
        }
        val wirdsBtn = hdrBtn(wirdsLabel()) {
            showWirds(d) { page -> pager.setCurrentItem((page - 1).coerceIn(0, 603), true) }
        }
        bar.addView(wirdsBtn, LinearLayout.LayoutParams(0, px(40), 1f).apply { marginEnd = px(8) })
        bar.addView(hdrBtn(ctx.getString(R.string.quran_save_page)) {
            askSaveWird(pager.currentItem + 1) { wirdsBtn.text = wirdsLabel() }
        }, LinearLayout.LayoutParams(0, px(40), 1f))
        body.addView(bar, LinearLayout.LayoutParams(-1, -2))
        pager.setCurrentItem((startPage - 1).coerceIn(0, 603), false)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                prefs.edit().putInt("quran_page", position + 1).apply()
                (dlg.window?.decorView?.findViewWithTag<TextView>("title"))?.text = title(position + 1)
            }
        })
        dlg.setOnDismissListener {
            try { pdfExec.shutdown(); renderer?.close(); pfd?.close() } catch (_: Throwable) {}
        }
        dlg.show()
    }

    // ------------------------------------------------------------- Quran recitation (mp3quran.net API)
    private class Moshaf(val name: String, val server: String, val total: Int, val surahs: List<Int>)
    private class Reciter(val id: Int, val name: String, val moshafs: List<Moshaf>)

    private fun loadReciters(): List<Reciter> {
        val cache = File(ctx.filesDir, "reciters.json")
        var txt: String? = try {
            val c = java.net.URL("https://www.mp3quran.net/api/v3/reciters?language=ar").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000; c.setRequestProperty("User-Agent", "VidGrab/1.0")
            c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.also { cache.writeText(it) }
        } catch (e: Throwable) { null }
        if (txt == null && cache.exists()) txt = cache.readText()
        val arr = org.json.JSONObject(txt ?: throw IllegalStateException("offline")).getJSONArray("reciters")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val ms = o.getJSONArray("moshaf")
            Reciter(o.getInt("id"), o.getString("name"), (0 until ms.length()).map { j ->
                val m = ms.getJSONObject(j)
                Moshaf(m.optString("name"), m.getString("server"), m.optInt("surah_total"),
                    m.optString("surah_list").split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..114 })
            }.filter { it.surahs.isNotEmpty() })
        }.filter { it.moshafs.isNotEmpty() }
    }

    private fun surahNames(): List<String> =
        ctx.assets.open("surahs.txt").bufferedReader(Charsets.UTF_8).useLines { ls -> ls.filter { it.isNotBlank() }.map { it.split("|")[1] }.toList() }

    private fun showReciters() {
        val (dlg, body) = screen(ctx.getString(R.string.quran_listen))
        val search = android.widget.EditText(ctx).apply {
            hint = ctx.getString(R.string.quran_search_reciter); textSize = 16f
            setTextColor(Ui.primaryText(ctx)); setHintTextColor(Ui.secondaryText(ctx)); background = glassBg(22)
            setPadding(px(16), px(12), px(16), px(12)); setSingleLine(true)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        body.addView(search, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)
        body.addView(note(ctx.getString(R.string.quran_audio_note)))
        list.addView(note(ctx.getString(R.string.quran_loading)))
        dlg.show()
        Thread {
            val rec = try { loadReciters() } catch (e: Throwable) { null }
            ui.post {
                list.removeAllViews()
                if (rec == null) { list.addView(note(ctx.getString(R.string.quran_reciters_failed))); return@post }
                fun fill(q: String) {
                    list.removeAllViews()
                    rec.forEach { r ->
                        if (q.isNotBlank() && !r.name.contains(q.trim())) return@forEach
                        r.moshafs.forEach { m ->
                            list.addView(row(r.name + "\n" + m.name + " (" + toArabicDigits(m.total) + ")", 16f) { showReciterSurahs(r, m) })
                        }
                    }
                }
                fill("")
                search.addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(e: android.text.Editable?) { fill(e?.toString() ?: "") }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            }
        }.start()
    }

    private fun showReciterSurahs(r: Reciter, m: Moshaf) {
        val names = surahNames()
        fun url(n: Int) = m.server.trimEnd('/') + "/" + "%03d".format(n) + ".mp3"
        fun fname(n: Int) = ("Quran - " + r.name + " - " + "%03d".format(n) + " " + names[n - 1] + ".mp3").replace(Regex("[\\\\/:*?\"<>|]"), " ")
        val bar = android.widget.SeekBar(ctx)
        val nowText = TextView(ctx).apply { textSize = 14f; setTextColor(Ui.primaryText(ctx)); gravity = Gravity.CENTER; maxLines = 1 }
        fun exo() = PlaybackBridge.player
        val toggle = TextView(ctx).apply {
            text = "\u23EF"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Ui.primaryText(ctx)); background = glassBg(22)
            setPadding(px(18), px(6), px(18), px(6))
            setOnClickListener { exo()?.let { if (it.isPlaying) it.pause() else it.play() } }
        }
        val tick = object : Runnable {
            override fun run() {
                val p = exo()
                if (p != null && PlaybackBridge.kind == "AUDIO" && PlaybackBridge.queueUris.firstOrNull() == url(m.surahs[0])) try {
                    val d = p.duration; if (d > 0) bar.max = d.toInt(); bar.progress = p.currentPosition.toInt()
                    val i = PlaybackBridge.queueIdx
                    if (i >= 0 && i < m.surahs.size) nowText.text = ctx.getString(R.string.quran_surah_word, names[m.surahs[i] - 1]) + " \u2022 " + r.name
                } catch (_: Throwable) {}
                bar.postDelayed(this, 500)
            }
        }
        bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: android.widget.SeekBar?, v: Int, fromUser: Boolean) { if (fromUser) try { exo()?.seekTo(v.toLong()) } catch (_: Throwable) {} }
            override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
        })
        // Plays through the app's shared player and its foreground service, so it keeps going with the screen off or the app on the home screen.
        fun play(n: Int) {
            val urls = m.surahs.map { url(it) }
            val labels = m.surahs.map { names[it - 1] + " - " + r.name }
            val idx = m.surahs.indexOf(n).coerceAtLeast(0)
            var p = PlaybackBridge.player
            if (p == null) {
                p = androidx.media3.exoplayer.ExoPlayer.Builder(ctx)
                    .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                        .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                    .setHandleAudioBecomingNoisy(true)
                    .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
                    .build()
                PlaybackBridge.player = p
            }
            PlaybackBridge.kind = "AUDIO"
            PlaybackBridge.naturalUris = null; PlaybackBridge.naturalNames = null
            PlaybackBridge.queueUris = urls; PlaybackBridge.queueNames = labels; PlaybackBridge.queueIdx = idx
            PlaybackBridge.title = labels[idx]; PlaybackBridge.uri = urls[idx]
            nowText.text = ctx.getString(R.string.quran_surah_word, names[n - 1]) + " \u2022 " + r.name
            p.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.parse(urls[idx])))
            p.prepare(); p.playWhenReady = true
            try { androidx.core.content.ContextCompat.startForegroundService(ctx, android.content.Intent(ctx, PlaybackService::class.java)) }
            catch (e: Throwable) { android.widget.Toast.makeText(ctx, ctx.getString(R.string.quran_play_failed), android.widget.Toast.LENGTH_LONG).show() }
        }
        val (dlg, body) = screen(r.name, scroll = false)
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(note(m.name + " (" + toArabicDigits(m.total) + ")"))
        body.addView(ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        list.addView(row(ctx.getString(R.string.quran_dl_all, toArabicDigits(m.surahs.size)), 16f) {
            GlassDialog.build(ctx, ctx.getString(R.string.quran_dl_all_title), ctx.getString(R.string.quran_dl_all_body, m.surahs.size),
                ctx.getString(R.string.deeny_ask_download), { downloadMp3(m.surahs.map { url(it) }, m.surahs.map { fname(it) }) },
                ctx.getString(R.string.playlist_cancel), null, positiveIcon = R.drawable.ic_download).dialog.show()
        })
        m.surahs.forEach { n ->
            val line = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16), px(12), px(12), px(12)); background = glassBg()
                setOnClickListener { play(n) }
            }
            line.addView(TextView(ctx).apply { text = toArabicDigits(n); textSize = 15f; setTextColor(Ui.gold(ctx)); gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(px(40), -2))
            line.addView(TextView(ctx).apply { text = names[n - 1]; textSize = 19f; setTextColor(Ui.primaryText(ctx)) }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.quran_dl_one); textSize = 13f; setTextColor(android.graphics.Color.BLACK); gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = px(16).toFloat(); setColor(Ui.gold(ctx)) }
                setPadding(px(14), px(6), px(14), px(6))
                setOnClickListener { downloadMp3(listOf(url(n)), listOf(fname(n))) }
            })
            list.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        }
        val player = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; background = glassBg(22); setPadding(px(14), px(10), px(14), px(10)) }
        player.addView(nowText, LinearLayout.LayoutParams(-1, -2))
        player.addView(bar, LinearLayout.LayoutParams(-1, -2))
        player.addView(toggle, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        body.addView(player, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        bar.postDelayed(tick, 500)
        dlg.setOnDismissListener { bar.removeCallbacks(tick) }
        dlg.show()
    }

    companion object {
        /** The King Fahd Complex Madinah mushaf PDF (Hafs): 640 pages = 3 cover pages + 604 mushaf pages + 33 pages of indexes. */
        const val PDF_PAGES = 640
        const val PDF_FRONT = 3
        /** Where the in-app download gets the mushaf PDF (the 640-page King Fahd Complex file, about 143 MB). The link is the file
         *  Ahmed shared on his Google Drive; see the report about who may host it. */
        const val MUSHAF_URL = "https://drive.usercontent.google.com/download?id=1NKyAT3GakZAZUaiuD9xQZSMK5AX6l48v&export=download&confirm=t"
        const val SHAARAWY_MODE = "deeny_shaarawy_mode"
        const val KIDS_MODE = "deeny_kids_mode"
        const val SHAARAWY_CHANNEL_ID = "UCijSEIUA72pyzSNOf_lx5ng"
    }
}
