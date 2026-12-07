package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The full-screen "Playlist download" sheet of the reference app: skeleton rows while the list is read, a Select all
 *  row, one round tick per video with its number above the title, and one wide button at the bottom whose count follows
 *  what is ticked. Used by the playlist page, the channel's playlist rows and a pasted playlist link. */
object PlaylistSheet {
    fun show(ctx: Context, url: String, title: String, quality: Quality, onStart: (List<FeedItem>, Quality) -> Unit) {
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val gold = Ui.gold(ctx)
        val soft = Ui.secondaryText(ctx)

        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(body) }

        fun round(bg: Int, r: Int) = GradientDrawable().apply { cornerRadius = r.toFloat(); setColor(bg) }

        fun skeleton() {
            body.removeAllViews()
            repeat(6) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(14), px(8), px(14), px(8))
                }
                row.addView(View(ctx).apply { background = round(Ui.surface(ctx), px(20)) }, LinearLayout.LayoutParams(px(26), px(26)))
                row.addView(View(ctx).apply { background = round(Ui.surface(ctx), px(8)) },
                    LinearLayout.LayoutParams(px(96), px(54)).apply { marginStart = px(14) })
                val lines = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, 0, 0) }
                lines.addView(View(ctx).apply { background = round(Ui.surface(ctx), px(4)) }, LinearLayout.LayoutParams(-1, px(10)))
                lines.addView(View(ctx).apply { background = round(Ui.surface(ctx), px(4)) },
                    LinearLayout.LayoutParams((px(120)), px(10)).apply { topMargin = px(8) })
                row.addView(lines, LinearLayout.LayoutParams(0, -2, 1f))
                body.addView(row)
            }
        }

        // Round tick on the left of every row.
        fun tick(on: Boolean): FrameLayout = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (on) setColor(gold) else { setColor(0x00000000); setStroke(px(1).coerceAtLeast(1), Ui.strokePill(ctx)) }
            }
        }.also { box ->
            if (on) box.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check); setColorFilter(android.graphics.Color.BLACK)
                setPadding(px(5), px(5), px(5), px(5))
            }, FrameLayout.LayoutParams(-1, -1))
        }

        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(10), px(16), px(8))
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.primaryText(ctx))
            setPadding(px(10), px(10), px(10), px(10))
            contentDescription = ctx.getString(android.R.string.cancel)
            setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(px(46), px(46)))
        head.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.pl_dl_title); textSize = 17f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(ctx))
        }, LinearLayout.LayoutParams(0, -2, 1f))

        val go = TextView(ctx).apply {
            text = ctx.getString(R.string.pl_dl_button, 0); textSize = 15f; gravity = Gravity.CENTER
            paint.isFakeBoldText = true; setTextColor(android.graphics.Color.BLACK)
            background = round(gold, px(24))
            alpha = 0.4f; isClickable = false
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_download, 0, 0, 0)
            compoundDrawablePadding = px(8)
            setPadding(px(16), 0, px(16), 0)
        }
        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(8), px(16), px(12))
            addView(go, LinearLayout.LayoutParams(-1, px(48)))
        }

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background(ctx)
            fitsSystemWindows = true
            addView(head)
            addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bottom)
        }
        dlg.setContentView(col)
        dlg.setOnDismissListener { scope.cancel() }
        dlg.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dlg.show()
        skeleton()

        var items: List<FeedItem> = emptyList()
        val checked = ArrayList<Boolean>()
        var rows: List<LinearLayout> = emptyList()
        fun refreshButton() {
            val n = checked.count { it }
            go.text = ctx.getString(R.string.pl_dl_button, n)
            go.alpha = if (n > 0) 1f else 0.4f
            go.isClickable = n > 0
        }
        go.setOnClickListener {
            val chosen = items.filterIndexed { i, _ -> checked.getOrElse(i) { false } }
            if (chosen.isEmpty()) return@setOnClickListener
            dlg.dismiss()
            onStart(chosen, quality)
        }

        fun fill() {
            body.removeAllViews()
            val all = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(14), px(10), px(14), px(10)); isClickable = true
            }
            val allTick = tick(false)
            all.addView(allTick, LinearLayout.LayoutParams(px(26), px(26)))
            all.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.pl_dl_select_all); textSize = 14.5f
                setTextColor(Ui.primaryText(ctx)); setPadding(px(14), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(all)
            fun paintAll() {
                val on = checked.isNotEmpty() && checked.all { it }
                allTick.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (on) setColor(gold) else { setColor(0x00000000); setStroke(px(1).coerceAtLeast(1), Ui.strokePill(ctx)) }
                }
                allTick.removeAllViews()
                if (on) allTick.addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_check); setColorFilter(android.graphics.Color.BLACK)
                    setPadding(px(5), px(5), px(5), px(5))
                }, FrameLayout.LayoutParams(-1, -1))
            }
            all.setOnClickListener {
                val on = !(checked.isNotEmpty() && checked.all { it })
                for (i in checked.indices) checked[i] = on
                rows.forEachIndexed { i, v -> (v.getChildAt(0) as? FrameLayout)?.let { t ->
                    t.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (checked[i]) setColor(gold) else { setColor(0x00000000); setStroke(px(1).coerceAtLeast(1), Ui.strokePill(ctx)) }
                    }
                    t.removeAllViews()
                    if (checked[i]) t.addView(ImageView(ctx).apply {
                        setImageResource(R.drawable.ic_check); setColorFilter(android.graphics.Color.BLACK)
                        setPadding(px(5), px(5), px(5), px(5))
                    }, FrameLayout.LayoutParams(-1, -1))
                } }
                paintAll(); refreshButton()
            }

            val built = ArrayList<LinearLayout>()
            items.forEachIndexed { i, it ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(14), px(7), px(14), px(7)); isClickable = true
                }
                val box = tick(checked.getOrElse(i) { false })
                row.addView(box, LinearLayout.LayoutParams(px(26), px(26)))
                val tw = px(104)
                val thumbBox = FrameLayout(ctx).apply {
                    background = round(Ui.surfaceSoft(ctx), px(8))
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, px(8).toFloat()) }
                    }
                    clipToOutline = true
                }
                val pic = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                thumbBox.addView(pic, FrameLayout.LayoutParams(-1, -1))
                Img.load(pic, it.thumb, 260)
                if (it.durationSec > 0) thumbBox.addView(TextView(ctx).apply {
                    text = Search.formatDuration(it.durationSec); textSize = 10f; setTextColor(0xFFFFFFFF.toInt())
                    setBackground(round(0xCC000000.toInt(), px(4))); setPadding(px(4), px(1), px(4), px(2))
                }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(4), px(4)) })
                row.addView(thumbBox, LinearLayout.LayoutParams(tw, tw * 9 / 16).apply { marginStart = px(12) })
                val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), 0, 0, 0) }
                c.addView(TextView(ctx).apply {
                    text = "${i + 1}."; textSize = 11f; setTextColor(soft)
                })
                c.addView(TextView(ctx).apply {
                    text = it.title; textSize = 13.5f; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(ctx))
                })
                row.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
                row.setOnClickListener {
                    checked[i] = !checked.getOrElse(i) { false }
                    val on = checked[i]
                    box.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (on) setColor(gold) else { setColor(0x00000000); setStroke(px(1).coerceAtLeast(1), Ui.strokePill(ctx)) }
                    }
                    box.removeAllViews()
                    if (on) box.addView(ImageView(ctx).apply {
                        setImageResource(R.drawable.ic_check); setColorFilter(android.graphics.Color.BLACK)
                        setPadding(px(5), px(5), px(5), px(5))
                    }, FrameLayout.LayoutParams(-1, -1))
                    paintAll(); refreshButton()
                }
                built += row
                body.addView(row)
            }
            rows = built
            paintAll(); refreshButton()
        }

        scope.launch {
            val info = withContext(Dispatchers.IO) {
                try { PlaylistData.get(ctx, url) } catch (_: Exception) { null }
            }
            val list = info?.items ?: emptyList()
            items = list
            checked.clear(); list.forEach { checked.add(true) }
            if (list.isEmpty()) {
                body.removeAllViews()
                body.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.pl_dl_empty); textSize = 13.5f
                    setTextColor(soft); gravity = Gravity.CENTER
                    setPadding(px(20), px(40), px(20), px(20))
                })
            } else fill()
        }
    }
}
