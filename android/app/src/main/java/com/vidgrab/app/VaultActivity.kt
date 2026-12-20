package com.vidgrab.app

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import java.io.File

/** The protected vault: its own screen (hidden from the recent-apps preview), opened from Settings after the app lock. */
class VaultActivity : AppCompatActivity() {
    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    private fun px(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = FrameLayout(this).apply { background = Ui.background(this@VaultActivity) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(14), px(16), px(4))
        }
        head.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Ui.primaryText(this@VaultActivity))
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(px(48), px(48)))
        head.addView(TextView(this).apply {
            text = getString(R.string.vault_title); textSize = 24f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@VaultActivity))
        })
        col.addView(head)
        col.addView(TextView(this).apply {
            text = getString(R.string.vault_hint); textSize = 13.5f
            setTextColor(Ui.secondaryText(this@VaultActivity))
            setPadding(px(22), px(2), px(22), px(10))
        })
        empty = TextView(this).apply {
            text = getString(R.string.vault_empty); textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Ui.secondaryText(this@VaultActivity))
            setPadding(px(24), px(40), px(24), 0)
        }
        col.addView(empty)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onStart() {
        super.onStart()
        AppLock.onStart(this)
        refresh()
    }

    override fun onStop() {
        super.onStop()
        AppLock.onStop(this)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (AppLock.locked()) { moveTaskToBack(true); return }
        super.onBackPressed()
    }

    private fun refresh() {
        val files = Vault.list(this)
        list.removeAllViews()
        empty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        files.forEach { list.addView(row(it)) }
    }

    private fun row(f: File): View {
        val kind = FileKind.of(f.name, null)
        val card = MaterialCardView(this).apply {
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(5), px(16), px(5)) }
            setOnClickListener { menu(f, kind) }
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(12), px(12), px(12))
        }
        val (tile, icon) = when (kind) {
            FileKind.VIDEO -> R.drawable.tile_teal to R.drawable.ic_play
            FileKind.AUDIO -> R.drawable.tile_orange to R.drawable.ic_note
            FileKind.IMAGE -> R.drawable.tile_green to R.drawable.ic_image
            FileKind.OTHER -> R.drawable.tile_purple to R.drawable.ic_file
        }
        val t = FrameLayout(this).apply { setBackgroundResource(tile) }
        t.addView(ImageView(this).apply { setImageResource(icon); setColorFilter(Ui.ink(this@VaultActivity)) },
            FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        line.addView(t, LinearLayout.LayoutParams(px(48), px(48)))
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(TextView(this).apply {
            text = f.name; maxLines = 1; textSize = 15.5f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@VaultActivity))
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            textDirection = View.TEXT_DIRECTION_LTR
        })
        tx.addView(TextView(this).apply {
            text = LibraryPage.humanSize(f.length()); textSize = 12.5f
            setTextColor(Ui.secondaryText(this@VaultActivity))
        })
        line.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12) })
        card.addView(line)
        return card
    }

    private fun menu(f: File, kind: FileKind) {
        val entries = mutableListOf<GlassMenu.Entry>()
        if (kind != FileKind.OTHER) entries += GlassMenu.Entry(R.drawable.ic_play, getString(R.string.menu_open)) { open(f, kind) }
        entries += GlassMenu.Entry(R.drawable.ic_replay, getString(R.string.vault_restore)) { restore(f) }
        entries += GlassMenu.Entry(R.drawable.ic_close, getString(R.string.lib_delete_forever), true) { confirmDelete(f) }
        GlassMenu.show(this, f.name, entries)
    }

    private fun open(f: File, kind: FileKind) {
        startActivity(Intent(this, PlayerActivity::class.java)
            .setData(android.net.Uri.fromFile(f))
            .putExtra(PlayerActivity.EXTRA_KIND, kind.name)
            .putExtra(PlayerActivity.EXTRA_NAME, f.name)
            .putExtra(PlayerActivity.EXTRA_MIME, Vault.mimeOf(f.name)))
    }

    private fun restore(f: File) {
        Thread {
            val ok = Vault.restore(this, f)
            ui.post {
                Toast.makeText(this, if (ok) R.string.vault_restored else R.string.vault_restore_fail, Toast.LENGTH_LONG).show()
                refresh()
            }
        }.start()
    }

    private fun confirmDelete(f: File) {
        GlassDialog.build(this, getString(R.string.lib_delete_title), f.name,
            getString(R.string.lib_delete_forever), { f.delete(); refresh() },
            getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check).dialog.show()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (AppLock.onAuthResult(requestCode, resultCode)) return
        super.onActivityResult(requestCode, resultCode, data)
    }
}
