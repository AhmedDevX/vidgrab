package com.vidgrab.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel

/** Offline translation packs (ML Kit language models). They CANNOT be shipped inside the APK:
 *  they are downloaded once per language (about 30 MB each) and then translation works offline.
 *  On the first launch after an install the user is asked which languages to download;
 *  the same picker is always available from Settings > Subtitles. */
object TransPacks {
    /** The languages offered in the picker (ML Kit codes). Arabic and English are the ones the app starts with. */
    val LANGS = CaptionMaker.LANGS
    private val PRE = listOf("ar", "en")

    private fun prefs(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
    private fun asked(c: Context) = prefs(c).getBoolean("packs_asked", false)
    // commit(), not apply(): this one flag has to be on disk before the screen closes, or a launch that ends
    // straight after Skip brings the screen back.
    private fun markAsked(c: Context) = prefs(c).edit().putBoolean("packs_asked", true).commit()

    /** Blocking (call off the main thread): the ML Kit language codes already on the phone. */
    fun downloaded(): Set<String> = try {
        Tasks.await(RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java))
            .mapNotNull { it.language }.toSet()
    } catch (_: Exception) { emptySet() }

    fun downloadedAsync(onDone: (Set<String>) -> Unit) {
        Thread { val d = downloaded(); Handler(Looper.getMainLooper()).post { onDone(d) } }.start()
    }

    /** Downloads the given language packs on a background thread. onDone runs on the main thread, always once:
     *  a pack that cannot be downloaded reports false instead of leaving the caller waiting for an answer that
     *  never comes (the row that started it would spin forever). */
    fun download(langs: Collection<String>, onDone: (Boolean) -> Unit) {
        Thread {
            var ok = true
            try {
                val mgr = RemoteModelManager.getInstance()
                val have = downloaded()
                for (l in langs) {
                    if (l in have) continue
                    if (TranslateLanguage.fromLanguageTag(l) == null) { ok = false; continue }
                    try {
                        Tasks.await(mgr.download(TranslateRemoteModel.Builder(l).build(), DownloadConditions.Builder().build()))
                    } catch (_: Exception) { ok = false }
                }
            } catch (_: Throwable) {
                // No Play Services, no model manager, no network stack: the caller still needs its answer.
                ok = false
            }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }.start()
    }

    /** First launch after an install: ask once which packs to download. Skippable, and asked once for good: the
     *  answer is written on every way out of the screen (button, back key, tap outside), so an update does not
     *  bring the screen back. */
    fun maybeAsk(act: AppCompatActivity) {
        if (asked(act)) return
        downloadedAsync { have ->
            if (act.isFinishing || act.isDestroyed || asked(act)) return@downloadedAsync
            if (have.containsAll(PRE)) { markAsked(act); return@downloadedAsync }
            // Wait so it does not collide with the "what's new" popup on the same launch.
            Handler(Looper.getMainLooper()).postDelayed({
                if (!act.isFinishing && !act.isDestroyed && !asked(act)) showPicker(act, have, firstRun = true)
            }, 2500)
        }
    }

    /** Glass list: one row per language, tap a row to download that language now. The list scrolls inside a capped
     *  height so the Skip button is always on screen: the card used to be one tall column of 16 rows, taller than a
     *  phone, and the buttons underneath it were cut off, which left Back as the only way out. */
    fun showPicker(act: AppCompatActivity, already: Set<String> = emptySet(), firstRun: Boolean = false) {
        val dp = act.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val parts = GlassDialog.build(act, act.getString(R.string.packs_title),
            act.getString(R.string.packs_intro), null, null, null, null)
        // Any way out counts as an answer. The flag used to be written only inside the two buttons, so leaving with
        // Back left it unset and the screen came back on every launch and after every update.
        parts.dialog.setOnDismissListener { markAsked(act) }

        val have = already.toMutableSet()
        val busy = mutableSetOf<String>()
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        for (code in LANGS) {
            var status: TextView? = null
            val row = QualityPicker.glassRow(act, R.drawable.ic_globe, Subs.languageName(code), " ",
                subView = { status = it })
            val spinner = ProgressBar(act, null, android.R.attr.progressBarStyleSmall).apply {
                visibility = View.GONE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(spinner, LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(8) })
            if (code in have) {
                status?.text = act.getString(R.string.packs_have)
                row.alpha = 0.55f
                QualityPicker.setRowStyle(act, row, true)
            }
            row.setOnClickListener {
                if (code in have || code in busy) return@setOnClickListener
                busy += code
                spinner.visibility = View.VISIBLE
                status?.text = act.getString(R.string.packs_row_waiting)
                QualityPicker.setRowStyle(act, row, true)
                download(listOf(code)) { ok ->
                    busy -= code
                    if (act.isFinishing || act.isDestroyed) return@download
                    spinner.visibility = View.GONE
                    if (ok) {
                        have += code
                        status?.text = act.getString(R.string.packs_have)
                        row.alpha = 0.55f
                        QualityPicker.setRowStyle(act, row, true)
                    } else {
                        status?.text = act.getString(R.string.packs_row_failed)
                        QualityPicker.setRowStyle(act, row, false)
                        Toast.makeText(act, act.getString(R.string.packs_failed), Toast.LENGTH_LONG).show()
                    }
                }
            }
            col.addView(row)
        }
        val scroll = object : ScrollView(act) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(
                    (resources.displayMetrics.heightPixels * 0.45f).toInt(), View.MeasureSpec.AT_MOST))
            }
        }
        scroll.addView(col, LinearLayout.LayoutParams(-1, -2))
        parts.body.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        parts.body.addView(GlassDialog.button(act, act.getString(R.string.packs_skip), true, R.drawable.ic_check) {
            parts.dialog.dismiss()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        parts.dialog.show()
    }
}
