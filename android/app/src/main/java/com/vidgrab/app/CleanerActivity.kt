package com.vidgrab.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Settings > Cleaner: biggest files, duplicate files and a phone boost (Sama Grab's own cache).
 *  Scans run on a background thread through MediaStore; deleting always asks first and goes through the system delete
 *  request on Android 11 and newer, so files that belong to other apps can be removed only after the system confirms. */
class CleanerActivity : AppCompatActivity() {
    private class Item(val uri: Uri, val name: String, val size: Long, val added: Long, val where: String)
    private class Group(val size: Long, val items: List<Item>)

    private enum class Mode { MENU, LARGE, DUPES, BOOST }

    private val pool = Executors.newSingleThreadExecutor()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var title: TextView
    private var mode = Mode.MENU
    private var scanGen = 0
    private val selected = LinkedHashSet<Uri>()
    private var shown: List<Item> = emptyList()
    private var groups: List<Group> = emptyList()
    private var pendingDelete: List<Item> = emptyList()

    private fun px(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun size(n: Long) = LibraryPage.humanSize(n)

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { go(mode) }
    private val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        // Do not trust the result code alone: check which files are really gone.
        val items = pendingDelete
        pool.execute {
            val done = items.filter { gone(it) }
            ui.post { if (done.isNotEmpty()) afterDelete(done) else Toast.makeText(this, R.string.clean_not_deleted, Toast.LENGTH_LONG).show() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { background = Ui.background(this@CleanerActivity) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(14), px(16), px(4))
        }
        head.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Ui.primaryText(this@CleanerActivity))
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }, LinearLayout.LayoutParams(px(48), px(48)))
        title = TextView(this).apply {
            textSize = 24f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(this@CleanerActivity))
        }
        head.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(head)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), px(6), px(14), px(14)) }
        col.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(8), px(14), px(14)); visibility = View.GONE
        }
        col.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (AppLock.locked()) { moveTaskToBack(true); return }
                if (mode != Mode.MENU) go(Mode.MENU) else finish()
            }
        })
        go(Mode.MENU)
    }

    override fun onStart() { super.onStart(); AppLock.onStart(this) }
    override fun onStop() { super.onStop(); AppLock.onStop(this) }
    override fun onDestroy() { super.onDestroy(); scanGen++; pool.shutdownNow(); hashPool.shutdownNow() }

    private fun text(res: Int, sizeSp: Float = 14f, secondary: Boolean = true) = TextView(this).apply {
        setText(res); textSize = sizeSp
        setTextColor(if (secondary) Ui.secondaryText(this@CleanerActivity) else Ui.primaryText(this@CleanerActivity))
    }

    private fun go(m: Mode) {
        mode = m; scanGen++; selected.clear(); bar.removeAllViews(); bar.visibility = View.GONE; content.removeAllViews()
        title.setText(when (m) { Mode.MENU -> R.string.clean_title; Mode.LARGE -> R.string.clean_large; Mode.DUPES -> R.string.clean_dupes; Mode.BOOST -> R.string.clean_boost })
        when (m) {
            Mode.MENU -> menu()
            Mode.LARGE, Mode.DUPES -> if (!hasMediaPermission()) askPermission() else scan(m)
            Mode.BOOST -> boost()
        }
    }

    private fun menu() {
        content.addView(text(R.string.clean_intro), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14) })
        fun big(icon: Int, label: Int, sub: Int, go: () -> Unit) {
            val r = QualityPicker.glassRow(this, icon, getString(label), getString(sub))
            r.setOnClickListener { go() }
            content.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        }
        big(R.drawable.ic_file, R.string.clean_large, R.string.clean_large_sub) { go(Mode.LARGE) }
        big(R.drawable.ic_clip, R.string.clean_dupes, R.string.clean_dupes_sub) { go(Mode.DUPES) }
        big(R.drawable.ic_bolt, R.string.clean_boost, R.string.clean_boost_sub) { go(Mode.BOOST) }
    }

    // ---- permission

    private fun mediaPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun hasMediaPermission() = mediaPerms().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun askPermission() {
        content.addView(text(R.string.clean_perm_msg, 15f), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14) })
        content.addView(GlassDialog.button(this, getString(R.string.clean_perm_btn), true, R.drawable.ic_shield) {
            if (mediaPerms().any { shouldShowRequestPermissionRationale(it) || checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
                permLauncher.launch(mediaPerms())
            }
        }, LinearLayout.LayoutParams(-2, -2))
    }

    // ---- scanning (background thread)

    /** The MediaStore collection that really owns the file. A delete request needs this typed address; the generic
     *  "files" address is not accepted for every kind of file. */
    private fun typedUri(mediaType: Int, id: Long): Uri = ContentUris.withAppendedId(when (mediaType) {
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> MediaStore.Files.getContentUri("external")
    }, id)

    private fun query(minSize: Long, order: String, limit: Int): List<Item> {
        val out = ArrayList<Item>()
        val files = MediaStore.Files.getContentUri("external")
        val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.Files.FileColumns.MEDIA_TYPE)
        try {
            contentResolver.query(files, proj, "${MediaStore.MediaColumns.SIZE}>=? AND ${MediaStore.MediaColumns.IS_PENDING}=0",
                arrayOf(minSize.toString()), order)?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val name = c.getString(1) ?: continue
                    out += Item(typedUri(c.getInt(5), c.getLong(0)), name, c.getLong(2), c.getLong(3), c.getString(4) ?: "")
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun scan(m: Mode) {
        val gen = scanGen
        content.removeAllViews()
        val spin = android.widget.ProgressBar(this).apply { isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.gold(this@CleanerActivity)) }
        val busy = text(if (m == Mode.LARGE) R.string.clean_scanning else R.string.clean_scanning_dupes, 15f)
        content.addView(spin, LinearLayout.LayoutParams(px(44), px(44)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(30); bottomMargin = px(12) })
        content.addView(busy.apply { gravity = Gravity.CENTER })
        pool.execute {
            if (m == Mode.LARGE) {
                val list = query(20L * 1024 * 1024, "${MediaStore.MediaColumns.SIZE} DESC", 150)
                ui.post { if (gen == scanGen) { shown = list; renderList() } }
            } else {
                val found = findDuplicates { done, total -> ui.post { if (gen == scanGen) busy.text = getString(R.string.clean_hashing, done, total) } }
                ui.post { if (gen == scanGen) { groups = found; renderGroups() } }
            }
        }
    }

    private val hashPool = Executors.newFixedThreadPool(4)

    private fun <T, R> parallel(list: List<T>, tick: () -> Unit, f: (T) -> R): List<R> {
        val futures = list.map { x -> hashPool.submit<R> { try { f(x) } finally { tick() } } }
        return futures.map { it.get() }
    }

    /** Same size first (cheap), then a hash of the start, middle and end, then a full hash only for the ones still equal.
     *  Hashing runs on four threads. [progress] gets (files checked, files to check). */
    private fun findDuplicates(progress: (Int, Int) -> Unit): List<Group> {
        val all = query(100L * 1024, "${MediaStore.MediaColumns.SIZE} DESC", 30000)
        val cand = all.groupBy { it.size }.filter { it.value.size > 1 }.values.flatten()
        val done = java.util.concurrent.atomic.AtomicInteger()
        val total = cand.size
        progress(0, total)
        val tick = { val n = done.incrementAndGet(); if (n % 5 == 0 || n == total) progress(n, total) }
        val ph = parallel(cand, tick) { partialHash(it) }
        val byPartial = cand.indices.filter { ph[it] != null }.groupBy { cand[it].size.toString() + ph[it] }.values.filter { it.size > 1 }
        val need = byPartial.flatten().map { cand[it] }
        val fh = HashMap<Uri, String?>()
        val fulls = parallel(need, { }) { fullHash(it) }
        need.forEachIndexed { i, it -> fh[it.uri] = fulls[i] }
        val result = ArrayList<Group>()
        for (g in byPartial) {
            val items = g.map { cand[it] }
            items.filter { fh[it.uri] != null }.groupBy { fh[it.uri] }.values.filter { it.size > 1 }
                .forEach { result += Group(it[0].size, it.sortedBy { x -> x.added }) }
        }
        return result.sortedByDescending { it.size * (it.items.size - 1) }.take(80)
    }

    private fun partialHash(it: Item): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-1")
            val ins = contentResolver.openInputStream(it.uri) ?: return null
            ins.use {  s ->
                val buf = ByteArray(64 * 1024)
                val n = s.read(buf); if (n > 0) md.update(buf, 0, n)
                if (it.size > 192 * 1024) {
                    // Middle and end of the file (a seek is cheap compared with reading it all).
                    val mid = it.size / 2
                    var skipped = n.toLong()
                    while (skipped < mid) { val k = s.skip(mid - skipped); if (k <= 0) break; skipped += k }
                    val m = s.read(buf); if (m > 0) { md.update(buf, 0, m); skipped += m }
                    val endAt = it.size - 64 * 1024
                    while (skipped < endAt) { val k = s.skip(endAt - skipped); if (k <= 0) break; skipped += k }
                    val e = s.read(buf); if (e > 0) md.update(buf, 0, e)
                }
            }
            md.digest().joinToString("") { b -> "%02x".format(b) }
        } catch (_: Exception) { null }
    }

    private fun fullHash(it: Item): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-1")
            val ins = contentResolver.openInputStream(it.uri) ?: return null
            ins.use { s ->
                val buf = ByteArray(128 * 1024)
                while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            md.digest().joinToString("") { b -> "%02x".format(b) }
        } catch (_: Exception) { null }
    }

    // ---- lists

    private fun row(it: Item, onToggle: () -> Unit): View {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), px(8), px(10), px(8)); background = glassBg()
        }
        val cb = CheckBox(this).apply {
            isChecked = it.uri in selected
            buttonTintList = android.content.res.ColorStateList.valueOf(Ui.gold(this@CleanerActivity))
            setOnCheckedChangeListener { _, on -> if (on) selected.add(it.uri) else selected.remove(it.uri); onToggle() }
        }
        line.addView(cb)
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(TextView(this).apply {
            text = it.name; textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setTextColor(Ui.primaryText(this@CleanerActivity)); textDirection = View.TEXT_DIRECTION_LTR; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        tx.addView(TextView(this).apply {
            text = size(it.size) + (if (it.where.isNotEmpty()) "  |  " + it.where else "")
            textSize = 12f; maxLines = 1; setTextColor(Ui.secondaryText(this@CleanerActivity)); textDirection = View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        line.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        line.setOnClickListener { cb.toggle() }
        return line
    }

    private fun glassBg() = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = 16 * resources.displayMetrics.density
        setColor(getColor(R.color.card_fill)); setStroke(1, getColor(R.color.card_stroke))
    }

    private fun renderList() {
        content.removeAllViews()
        if (shown.isEmpty()) { content.addView(text(R.string.clean_none, 15f)); return }
        content.addView(text(R.string.clean_large_note), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        shown.forEach { content.addView(row(it) { refreshBar() }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6) }) }
        refreshBar()
    }

    private fun renderGroups() {
        content.removeAllViews()
        if (groups.isEmpty()) { content.addView(text(R.string.clean_none, 15f)); return }
        val waste = groups.sumOf { it.size * (it.items.size - 1) }
        content.addView(TextView(this).apply {
            text = getString(R.string.clean_dupes_found, groups.size, size(waste)); textSize = 14f
            setTextColor(Ui.secondaryText(this@CleanerActivity))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        groups.forEachIndexed { gi, g ->
            content.addView(TextView(this).apply {
                text = getString(R.string.clean_group, gi + 1, g.items.size, size(g.size)); textSize = 13f; paint.isFakeBoldText = true
                setTextColor(Ui.gold(this@CleanerActivity)); setPadding(px(4), px(10), 0, px(4))
            })
            g.items.forEach { content.addView(row(it) { refreshBar() }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6) }) }
        }
        refreshBar()
    }

    /** Auto select: in every group of identical files the oldest copy stays and all the others are ticked. Never the whole group. */
    private fun autoSelect() {
        selected.clear()
        groups.forEach { g -> g.items.drop(1).forEach { selected.add(it.uri) } }
        renderGroups()
    }

    private fun allItems(): List<Item> = if (mode == Mode.DUPES) groups.flatMap { it.items } else shown

    private fun refreshBar() {
        bar.removeAllViews()
        bar.visibility = View.VISIBLE
        val chosen = allItems().filter { it.uri in selected }
        if (mode == Mode.DUPES && groups.isNotEmpty()) {
            bar.addView(GlassDialog.button(this, getString(R.string.clean_auto), false, R.drawable.ic_check) { autoSelect() },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(8) })
        }
        val label = if (chosen.isEmpty()) getString(R.string.clean_delete) else getString(R.string.clean_delete_n, chosen.size, size(chosen.sumOf { it.size }))
        val del = GlassDialog.button(this, label, true, R.drawable.ic_trash) { confirmDelete(chosen) }
        del.alpha = if (chosen.isEmpty()) 0.45f else 1f
        bar.addView(del, LinearLayout.LayoutParams(0, -2, 1f))
    }

    // ---- delete

    private fun confirmDelete(items: List<Item>) {
        if (items.isEmpty()) return
        // The choice is the user's. If every copy of some file is ticked, the dialog says so clearly.
        val allCopies = if (mode == Mode.DUPES) groups.count { g -> g.items.all { it.uri in selected } } else 0
        var msg = getString(R.string.clean_confirm_msg, items.size, size(items.sumOf { it.size }))
        if (allCopies > 0) msg += "\n\n" + getString(R.string.clean_warn_all, allCopies)
        GlassDialog.build(this, getString(R.string.clean_confirm_title), msg,
            getString(R.string.clean_delete), { doDelete(items) }, getString(android.R.string.cancel), null,
            positiveIcon = R.drawable.ic_trash).dialog.show()
    }

    private fun doDelete(items: List<Item>) {
        pendingDelete = items
        // Files this app owns can be deleted directly; the rest go through the system's delete request (Android 11+).
        val direct = items.filter { try { contentResolver.delete(it.uri, null, null) > 0 } catch (_: Exception) { false } }
        val left = items.filter { it !in direct }
        if (left.isEmpty()) { afterDelete(direct); return }
        if (direct.isNotEmpty()) afterDelete(direct)
        pendingDelete = left
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val req = MediaStore.createDeleteRequest(contentResolver, left.map { it.uri })
                deleteLauncher.launch(IntentSenderRequest.Builder(req.intentSender).build())
            } catch (_: Exception) { if (direct.isEmpty()) Toast.makeText(this, R.string.clean_not_deleted, Toast.LENGTH_LONG).show() }
        } else if (direct.isEmpty()) Toast.makeText(this, R.string.clean_not_deleted, Toast.LENGTH_LONG).show()
    }

    /** True when the file is no longer in MediaStore: the real test of whether a delete worked. */
    private fun gone(it: Item): Boolean = try {
        contentResolver.query(it.uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { c -> c.count == 0 } ?: true
    } catch (_: Exception) { true }

    private fun afterDelete(done: List<Item>) {
        val gone = done.map { it.uri }.toSet()
        val freed = done.sumOf { it.size }
        Toast.makeText(this, getString(R.string.clean_freed, size(freed)), Toast.LENGTH_LONG).show()
        selected.removeAll(gone)
        shown = shown.filter { it.uri !in gone }
        groups = groups.map { g -> Group(g.size, g.items.filter { it.uri !in gone }) }.filter { it.items.size > 1 }
        if (mode == Mode.DUPES) renderGroups() else renderList()
    }

    // ---- phone boost: only what an app may clear for itself

    private fun cacheDirs(): List<File> = listOfNotNull(cacheDir, externalCacheDir)

    private fun dirSize(f: File): Long = if (f.isFile) f.length() else (f.listFiles()?.sumOf { dirSize(it) } ?: 0L)

    private fun boost() {
        content.addView(text(R.string.clean_boost_msg, 15f), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })
        val info = TextView(this).apply { textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(this@CleanerActivity)); text = getString(R.string.clean_measuring) }
        content.addView(info, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })
        val gen = scanGen
        pool.execute {
            val n = cacheDirs().sumOf { dirSize(it) }
            ui.post { if (gen == scanGen) info.text = getString(R.string.clean_cache_size, size(n)) }
        }
        content.addView(GlassDialog.button(this, getString(R.string.clean_boost_btn), true, R.drawable.ic_bolt) {
            pool.execute {
                val before = cacheDirs().sumOf { dirSize(it) }
                cacheDirs().forEach { d -> d.listFiles()?.forEach { f -> try { f.deleteRecursively() } catch (_: Exception) {} } }
                val after = cacheDirs().sumOf { dirSize(it) }
                ui.post {
                    if (gen == scanGen) info.text = getString(R.string.clean_boost_done, size(maxOf(0L, before - after)))
                }
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = px(14) })
        content.addView(text(R.string.clean_boost_limit), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
        content.addView(GlassDialog.button(this, getString(R.string.clean_open_storage), false, R.drawable.ic_gear) {
            try { startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) } catch (_: Exception) {
                try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
            }
        }, LinearLayout.LayoutParams(-2, -2))
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (AppLock.onAuthResult(requestCode, resultCode)) return
        super.onActivityResult(requestCode, resultCode, data)
    }
}
