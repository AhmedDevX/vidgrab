package com.vidgrab.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/** WhatsApp statuses: shows the status pictures and videos WhatsApp keeps on the phone and saves the ones you pick.
 *  Android does not let an app read another app's files on its own, so the user picks WhatsApp's ".Statuses" folder once
 *  with the system folder picker (SamaGrab then keeps read access to just that folder). */
class StatusActivity : AppCompatActivity() {
    private val pool = Executors.newFixedThreadPool(3)
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var saveAll: View
    private var items: List<LibItem> = emptyList()

    private fun px(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun prefs() = getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val id = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: Exception) { "" }
        if (!id.contains("status", ignoreCase = true)) {
            Toast.makeText(this, R.string.wa_wrong_folder, Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        prefs().edit().putString("wa_tree", uri.toString()).apply()
        load()
    }

    private fun initialFolder(business: Boolean): Uri = DocumentsContract.buildDocumentUri(
        "com.android.externalstorage.documents",
        "primary:Android/media/" + (if (business) "com.whatsapp.w4b/WhatsApp Business" else "com.whatsapp/WhatsApp") + "/Media/.Statuses")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { background = Ui.background(this@StatusActivity) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(14), px(16), px(4))
        }
        head.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Ui.primaryText(this@StatusActivity))
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(px(48), px(48)))
        head.addView(TextView(this).apply {
            text = getString(R.string.wa_title); textSize = 24f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@StatusActivity))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(GlassDialog.button(this, getString(R.string.wa_change), true, R.drawable.ic_folder) { chooseFolder() })
        col.addView(head)
        saveAll = GlassDialog.button(this, getString(R.string.wa_save_all), true, R.drawable.ic_download) { saveItems(items) }
        saveAll.visibility = View.GONE
        col.addView(saveAll, LinearLayout.LayoutParams(-2, -2).apply { setMargins(px(18), px(4), px(18), px(4)) })
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onStart() { super.onStart(); AppLock.onStart(this); load() }
    override fun onStop() { super.onStop(); AppLock.onStop(this) }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (AppLock.locked()) { moveTaskToBack(true); return }
        super.onBackPressed()
    }
    override fun onDestroy() { super.onDestroy(); pool.shutdownNow() }

    private fun chooseFolder() {
        GlassMenu.show(this, getString(R.string.wa_pick_title), listOf(
            GlassMenu.Entry(R.drawable.ic_folder, "WhatsApp") { pick.launch(initialFolder(false)) },
            GlassMenu.Entry(R.drawable.ic_folder, "WhatsApp Business") { pick.launch(initialFolder(true)) },
        ))
    }

    private fun message(res: Int, withButton: Boolean) {
        content.removeAllViews(); saveAll.visibility = View.GONE
        content.addView(TextView(this).apply {
            this.text = getString(res); textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Ui.secondaryText(this@StatusActivity)); setPadding(px(28), px(40), px(28), px(16))
        })
        if (withButton) content.addView(GlassDialog.button(this, getString(R.string.wa_choose), true, R.drawable.ic_folder) { chooseFolder() },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun load() {
        val tree = prefs().getString("wa_tree", null)?.let { Uri.parse(it) }
        if (tree == null) { message(R.string.wa_intro, true); return }
        Thread {
            val list = SaveTarget.listTree(this, tree)
                .filter { it.kind == FileKind.VIDEO || it.kind == FileKind.IMAGE }
                .sortedByDescending { it.addedSec }
            ui.post {
                items = list
                if (list.isEmpty()) message(R.string.wa_empty, false) else render()
            }
        }.start()
    }

    private fun render() {
        content.removeAllViews()
        saveAll.visibility = View.VISIBLE
        val cell = (resources.displayMetrics.widthPixels - px(16) * 2 - px(6) * 2) / 3
        items.chunked(3).forEach { rowItems ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(16), px(3), px(16), px(3)) }
            rowItems.forEach { row.addView(cellFor(it, cell), LinearLayout.LayoutParams(cell, cell).apply { marginEnd = px(6) }) }
            content.addView(row)
        }
    }

    private fun cellFor(item: LibItem, size: Int): View {
        val f = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(14).toFloat(); setColor(0x33000000) }
            clipToOutline = true
            isClickable = true; isFocusable = true
            setOnClickListener { menu(item) }
        }
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        if (item.kind == FileKind.VIDEO) f.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_play); setColorFilter(0xFFFFFFFF.toInt())
        }, FrameLayout.LayoutParams(px(28), px(28), Gravity.CENTER))
        pool.execute {
            var bmp: Bitmap? = try { contentResolver.loadThumbnail(item.uri, android.util.Size(size, size), null) } catch (_: Exception) { null }
            if (bmp == null && item.kind == FileKind.IMAGE) {
                bmp = try {
                    val o = BitmapFactory.Options().apply { inSampleSize = 4 }
                    contentResolver.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                } catch (_: Exception) { null }
            }
            if (bmp != null) ui.post { iv.setImageBitmap(bmp) }
        }
        return f
    }

    private fun menu(item: LibItem) {
        GlassMenu.show(this, getString(R.string.wa_title), listOf(
            GlassMenu.Entry(R.drawable.ic_play, getString(R.string.menu_open)) {
                startActivity(Intent(this, PlayerActivity::class.java).setData(item.uri)
                    .putExtra(PlayerActivity.EXTRA_KIND, item.kind.name)
                    .putExtra(PlayerActivity.EXTRA_NAME, item.name)
                    .putExtra(PlayerActivity.EXTRA_MIME, item.mime))
            },
            GlassMenu.Entry(R.drawable.ic_download, getString(R.string.wa_save)) { saveItems(listOf(item)) },
        ))
    }

    /** Copies the statuses into the download folder as "Status_date_n.ext". */
    private fun saveItems(list: List<LibItem>) {
        Toast.makeText(this, R.string.wa_saving, Toast.LENGTH_SHORT).show()
        Thread {
            var ok = 0
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            list.forEachIndexed { i, it ->
                try {
                    val ext = it.name.substringAfterLast('.', "mp4")
                    val name = "Status_${stamp}_${i + 1}.$ext"
                    val out = SaveTarget.open(this, name, Vault.mimeOf(name))
                    try {
                        out.stream.use { o -> contentResolver.openInputStream(it.uri)!!.use { ins -> ins.copyTo(o) } }
                        out.commit()
                        ok++
                    } catch (e: Exception) { out.abort() }
                } catch (_: Exception) {}
            }
            ui.post { Toast.makeText(this, getString(R.string.wa_saved, ok), Toast.LENGTH_LONG).show() }
        }.start()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (AppLock.onAuthResult(requestCode, resultCode)) return
        super.onActivityResult(requestCode, resultCode, data)
    }
}
