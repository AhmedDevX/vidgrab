package com.vidgrab.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel

/** Offline translation packs (ML Kit language models). They CANNOT be shipped inside the APK:
 *  they are downloaded once per language (about 30 MB each) and then translation works offline.
 *  On the first launch after an install or update the user is asked which languages to download;
 *  the same picker is always available from Settings > Subtitles. */
object TransPacks {
    /** The languages offered in the picker (ML Kit codes). Arabic and English are pre-ticked. */
    val LANGS = CaptionMaker.LANGS
    private val PRE = listOf("ar", "en")

    private fun prefs(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
    private fun asked(c: Context) = prefs(c).getBoolean("packs_asked", false)

    /** Blocking (call off the main thread): the ML Kit language codes already on the phone. */
    fun downloaded(): Set<String> = try {
        Tasks.await(RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java))
            .mapNotNull { it.language }.toSet()
    } catch (_: Exception) { emptySet() }

    fun downloadedAsync(onDone: (Set<String>) -> Unit) {
        Thread { val d = downloaded(); Handler(Looper.getMainLooper()).post { onDone(d) } }.start()
    }

    /** Downloads the given language packs on a background thread. onDone runs on the main thread. */
    fun download(langs: Collection<String>, onDone: (Boolean) -> Unit) {
        Thread {
            var ok = true
            val mgr = RemoteModelManager.getInstance()
            val have = downloaded()
            for (l in langs) {
                if (l in have) continue
                if (TranslateLanguage.fromLanguageTag(l) == null) { ok = false; continue }
                try {
                    Tasks.await(mgr.download(TranslateRemoteModel.Builder(l).build(), DownloadConditions.Builder().build()))
                } catch (_: Exception) { ok = false }
            }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }.start()
    }

    /** First launch after an install or update: ask once which packs to download. Skippable. */
    fun maybeAsk(act: AppCompatActivity) {
        if (asked(act)) return
        downloadedAsync { have ->
            if (act.isFinishing || act.isDestroyed || asked(act)) return@downloadedAsync
            if (have.containsAll(PRE)) { prefs(act).edit().putBoolean("packs_asked", true).apply(); return@downloadedAsync }
            // Wait so it does not collide with the "what's new" popup on the same launch.
            Handler(Looper.getMainLooper()).postDelayed({
                if (!act.isFinishing && !act.isDestroyed && !asked(act)) showPicker(act, have, firstRun = true)
            }, 2500)
        }
    }

    /** Glass multi-select: tick languages, tap Download (or Not now). Already-downloaded ones are dimmed. */
    fun showPicker(act: AppCompatActivity, already: Set<String> = emptySet(), firstRun: Boolean = false) {
        val dp = act.resources.displayMetrics.density
        val sel = (PRE - already).toMutableSet()
        val parts = GlassDialog.build(act, act.getString(R.string.packs_title),
            act.getString(R.string.packs_intro), null, null, null, null)
        fun markAsked() { if (firstRun) prefs(act).edit().putBoolean("packs_asked", true).apply() }
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val rows = mutableListOf<Pair<String, android.view.View>>()
        fun refresh() {
            for ((code, row) in rows) {
                QualityPicker.setRowStyle(act, row, code in sel || code in already)
                row.alpha = if (code in already) 0.55f else 1f
            }
        }
        for (code in LANGS) {
            val label = Subs.languageName(code) + if (code in already) "  " + act.getString(R.string.packs_have) else ""
            val r = QualityPicker.glassRow(act, R.drawable.ic_globe, label, null)
            r.setOnClickListener {
                if (code in already) return@setOnClickListener
                if (code in sel) sel.remove(code) else sel.add(code)
                refresh()
            }
            rows += code to r
            col.addView(r)
        }
        refresh()
        parts.body.addView(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })
        val btnRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(GlassDialog.button(act, act.getString(R.string.packs_not_now), false, R.drawable.ic_close) {
            markAsked(); parts.dialog.dismiss()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (10 * dp).toInt() })
        btnRow.addView(GlassDialog.button(act, act.getString(R.string.packs_download), true, R.drawable.ic_download) {
            markAsked(); parts.dialog.dismiss()
            if (sel.isEmpty()) return@button
            Toast.makeText(act, act.getString(R.string.packs_downloading), Toast.LENGTH_LONG).show()
            download(sel) { ok ->
                if (act.isFinishing || act.isDestroyed) return@download
                Toast.makeText(act, act.getString(if (ok) R.string.packs_done else R.string.packs_failed), Toast.LENGTH_LONG).show()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        parts.body.addView(btnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (16 * dp).toInt() })
        parts.dialog.show()
    }
}
