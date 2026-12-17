package com.vidgrab.app

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** The small card that appears over the screen the moment a download starts, and shows it moving.
 *
 *  It is added to the activity's own content view, above the bottom bar: a floating card, never a full screen. The
 *  card is built and shown at the tap, before the service has even started its first request, and it says "starting"
 *  where the numbers go until the first tick arrives. That is the point: nothing about its appearance waits for the
 *  network, the engine or the first progress line. Once the ticks come in it shows the percentage, the smoothed speed
 *  and the time left (see [SpeedMeter]), and when the newest download ends it holds a short "finished" line, then
 *  leaves on its own.
 *
 *  One card only: showing it again replaces the previous one instead of stacking a second.
 */
object DownloadCard {
    /** Stable id so a card already on screen can be found and replaced. */
    private const val CARD_ID = 0x0D0C0001

    private const val FADE_MS = 180L
    private const val DONE_HOLD_MS = 1600L

    /** Removes the card if one is showing. */
    fun hide(act: AppCompatActivity) {
        (act.findViewById<ViewGroup>(android.R.id.content)?.findViewById<View>(CARD_ID))?.let { v ->
            (v.parent as? ViewGroup)?.removeView(v)
        }
    }

    /** Shows the card over [act] and keeps it bound to the live download state until it finishes or is closed. */
    fun show(act: AppCompatActivity, onOpen: () -> Unit) {
        val root = act.findViewById<ViewGroup>(android.R.id.content) ?: return
        hide(act)
        val dp = act.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()

        val card = LinearLayout(act).apply {
            id = CARD_ID
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                cornerRadius = 22 * dp
                setColor(Ui.sheetFill(act))
                setStroke(px(1).coerceAtLeast(1), Ui.strokeStrong(act))
            }
        }
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(12), px(10), px(10))
        }
        val texts = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(act).apply {
            textSize = 14f
            paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(act))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        val line = TextView(act).apply {
            textSize = 12f
            setTextColor(Ui.subText(act))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(0, px(2), 0, 0)
        }
        texts.addView(title, LinearLayout.LayoutParams(-1, -2))
        texts.addView(line, LinearLayout.LayoutParams(-1, -2))
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12) })
        val pct = TextView(act).apply {
            textSize = 15f
            paint.isFakeBoldText = true
            setTextColor(Ui.gold(act))
        }
        row.addView(pct, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10) })
        val close = TextView(act).apply {
            text = "\u00D7"
            textSize = 18f
            setTextColor(Ui.subText(act))
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(px(8), 0, px(4), 0)
        }
        row.addView(close, LinearLayout.LayoutParams(-2, -2))
        card.addView(row, LinearLayout.LayoutParams(-1, -2))

        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.gold(act))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Ui.surfaceHigh(act))
            minimumHeight = px(3)
        }
        card.addView(bar, LinearLayout.LayoutParams(-1, px(3)))

        root.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            // Above the floating bottom bar, clear of the screen edge.
            setMargins(px(12), 0, px(12), px(84))
        })
        card.alpha = 0f
        card.translationY = px(24).toFloat()
        card.animate().alpha(1f).translationY(0f).setDuration(FADE_MS).start()

        fun leave() {
            card.animate().alpha(0f).translationY(px(16).toFloat()).setDuration(FADE_MS)
                .withEndAction { (card.parent as? ViewGroup)?.removeView(card) }.start()
        }
        close.setOnClickListener { leave() }
        card.setOnClickListener { onOpen(); leave() }

        // "starting" is written before any state arrives, so the card is never an empty box.
        title.text = act.getString(R.string.dl_card_starting)
        line.text = act.getString(R.string.dl_card_waiting)
        pct.text = "0%"

        var shownId = -1
        var doneAt = 0L
        var ended = false

        fun finish(ok: Boolean, reason: String?) {
            if (ended) return
            ended = true
            doneAt = System.currentTimeMillis()
            bar.progress = if (ok) 100 else bar.progress
            if (ok) {
                pct.text = "100%"
                line.text = act.getString(R.string.dl_card_done)
            } else {
                pct.text = ""
                title.text = act.getString(R.string.dl_card_failed_title)
                line.text = reason?.takeIf { it.isNotBlank() } ?: act.getString(R.string.dl_card_failed)
            }
            SpeedMeter.clear(shownId)
            card.postDelayed({ leave() }, DONE_HOLD_MS)
        }

        // The service says when a job really ends, so the card never has to guess it from a row that stopped moving.
        act.lifecycleScope.launch {
            ProgressBus.ended.collect { e ->
                if (!card.isAttachedToWindow) return@collect
                if (e.cancelled) { leave(); return@collect }
                if (shownId < 0 || e.id == shownId) {
                    if (e.name.isNotBlank() && !e.name.startsWith("#")) title.text = e.name
                    finish(e.ok, e.reason)
                }
            }
        }
        act.lifecycleScope.launch {
            ProgressBus.items.collect { items ->
                if (!card.isAttachedToWindow) return@collect
                val item = items.firstOrNull { !it.queued } ?: items.firstOrNull()
                if (item == null) {
                    // Nothing running and no terminal event ever arrived (the job died with the process): leave
                    // rather than sit on a stale number for ever.
                    if (shownId >= 0 && !ended && doneAt == 0L) {
                        doneAt = System.currentTimeMillis()
                        card.postDelayed({ if (!ended) leave() }, DONE_HOLD_MS)
                    }
                    return@collect
                }
                if (ended) return@collect
                if (item.id != shownId) {
                    shownId = item.id
                    doneAt = 0L
                    bar.progress = 0
                }
                val label = item.label.trim()
                title.text = if (label.startsWith("#")) act.getString(R.string.dl_card_starting) else label
                val p = item.percent.coerceIn(0f, 100f)
                pct.text = "${p.toInt()}%"
                bar.progress = p.toInt()
                val speed = SpeedMeter.speedText(act, item.bps)
                val eta = if (item.etaSec >= 0) SpeedMeter.clock(item.etaSec) else ""
                line.text = when {
                    speed.isNotEmpty() && eta.isNotEmpty() ->
                        act.getString(R.string.dl_card_speed_left, speed, eta)
                    speed.isNotEmpty() -> speed
                    item.detail.isNotBlank() -> item.detail
                    item.paused -> act.getString(R.string.dl_btn_pause)
                    else -> act.getString(R.string.dl_card_waiting)
                }
            }
        }
    }
}
