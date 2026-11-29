package com.vidgrab.app

import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import com.google.android.material.card.MaterialCardView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.color.MaterialColors

data class LibItem(
    val uri: Uri, val name: String, val size: Long, val mime: String?, val addedSec: Long,
) { val kind: FileKind get() = FileKind.of(name, mime) }

/** Downloads page: files VidGrab saved to Download/VidGrab, filtered by type. */
class LibraryPage(private val context: Context) {

    val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val empty = TextView(context)
    private val chips = mutableListOf<Pair<Button, FileKind?>>()
    private var filter: FileKind? = null
    private var items: List<LibItem> = emptyList()
    private var query: String = ""
    private var trashItems: List<LibItem> = emptyList()
    private var shownNow: List<LibItem> = emptyList()
    private val activeCard = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private val activeText = TextView(context)
    private val activeBar = GlowProgress(context)
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** Live progress of the download that is running now (the app downloads one at a time; batches show [3/20]). */
    fun showActive(s: ProgressBus.State) {
        activeCard.visibility = if (s.running) View.VISIBLE else View.GONE
        activeBar.setTarget(s.percent)
        activeBar.setIndeterminate(s.running && s.phase in listOf(0, 2, 3, 4))
        activeText.text = ProgressText.friendly(context, s)
    }
    private var showTrash = false
    // Multi-select: long-press a row to start, tap rows to add or remove.
    private var selecting = false
    private val selected = linkedSetOf<String>()
    private lateinit var selBar: LinearLayout
    private val selCount = TextView(context)
    private lateinit var selRestoreOrTrash: Button
    private lateinit var selDeleteForever: Button
    private var sort = Sort.NEWEST
    private lateinit var typeBar: View
    private lateinit var sortBtn: Button
    private lateinit var trashBtn: Button
    private lateinit var emptyTrashBtn: Button

    enum class Sort { NEWEST, NAME, SIZE, TYPE }

    companion object {
        /** Filter helper, kept pure for tests. */
        fun filter(all: List<LibItem>, kind: FileKind?): List<LibItem> =
            if (kind == null) all else all.filter { it.kind == kind }

        private const val LIVE_PATH = "Download/VidGrab/"
        private const val TRASH_PATH = "Download/.VidGrabTrash/"

        /** Pure sorting helper. TYPE groups videos, then audio, then images, then other, each A to Z. */
        fun sorted(all: List<LibItem>, sort: Sort): List<LibItem> = when (sort) {
            Sort.NEWEST -> all.sortedByDescending { it.addedSec }
            Sort.NAME -> all.sortedBy { it.name.lowercase() }
            Sort.SIZE -> all.sortedByDescending { it.size }
            Sort.TYPE -> all.sortedWith(compareBy<LibItem> { it.kind.ordinal }.thenBy { it.name.lowercase() })
        }

        fun humanSize(n: Long): String = when {
            n >= 1_000_000_000L -> "%.1f GB".format(n / 1e9)
            n >= 1_000_000L -> "%.1f MB".format(n / 1e6)
            n >= 1_000L -> "%d KB".format(n / 1000)
            else -> "$n B"
        }

        fun query(context: Context, trash: Boolean = false): List<LibItem> {
            val out = mutableListOf<LibItem>()
            val proj = arrayOf(
                MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE, MediaStore.Downloads.MIME_TYPE,
                MediaStore.Downloads.DATE_ADDED)
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj,
                "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.IS_PENDING}=0",
                arrayOf(if (trash) "Download/.VidGrabTrash%" else "Download/VidGrab%"),
                "${MediaStore.Downloads.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val nm = c.getString(1) ?: "file"
                    // Subtitle files saved next to a video are not listed on their own.
                    if (!trash && (nm.endsWith(".srt", true) || nm.endsWith(".vtt", true))) continue
                    out += LibItem(
                        ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)),
                        c.getString(1) ?: "file", c.getLong(2), c.getString(3), c.getLong(4))
                }
            }
            return out
        }
    }

    fun build() {
        val dp = context.resources.displayMetrics.density
        root.addView(TextView(context).apply {
            text = context.getString(R.string.my_files)
            textSize = 32f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(context))
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (4 * dp).toInt())
        })
        root.addView(EditText(context).apply {
            hint = context.getString(R.string.search_files)
            setSingleLine(); textSize = 15f
            setTextColor(Ui.primaryText(context)); setHintTextColor(Ui.secondaryText(context))
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
            }
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { query = e?.toString().orEmpty().trim(); render() }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), 0) })
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
        }
        val defs = listOf(
            R.string.lib_all to null, R.string.lib_video to FileKind.VIDEO,
            R.string.lib_audio to FileKind.AUDIO, R.string.lib_images to FileKind.IMAGE,
            R.string.lib_other to FileKind.OTHER)
        defs.forEach { (res, kind) ->
            val b = Button(context).apply {
                text = context.getString(res)
                isAllCaps = false
                minWidth = 0; minimumWidth = 0
                minHeight = 0; minimumHeight = 0
                textSize = 13.5f; paint.isFakeBoldText = true
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                stateListAnimator = null
                setOnClickListener { filter = kind; render() }
            }
            chips += b to kind
            bar.addView(b, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = (6 * dp).toInt() })
        }
        typeBar = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(bar)
        }
        root.addView(typeBar)
        fun toolBtn(onClick: (View) -> Unit) = Button(context).apply {
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            textSize = 13.5f; paint.isFakeBoldText = true
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
            stateListAnimator = null
            setTextColor(Ui.primaryText(context))
            background = GradientDrawable().apply {
                cornerRadius = 20 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
            }
            setOnClickListener(onClick)
        }
        sortBtn = toolBtn { v ->
            PopupMenu(context, v).apply {
                menu.add(0, 0, 0, R.string.sort_newest)
                menu.add(0, 1, 1, R.string.sort_name)
                menu.add(0, 2, 2, R.string.sort_size)
                menu.add(0, 3, 3, R.string.sort_type)
                setOnMenuItemClickListener { m -> sort = Sort.values()[m.itemId]; render(); true }
            }.show()
        }
        trashBtn = toolBtn { showTrash = !showTrash; render() }
        emptyTrashBtn = toolBtn { confirmEmptyTrash() }
        emptyTrashBtn.text = context.getString(R.string.lib_empty_trash)
        root.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), (4 * dp).toInt())
            addView(sortBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * dp).toInt() })
            addView(trashBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * dp).toInt() })
            addView(emptyTrashBtn)
        })
        selBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), (6 * dp).toInt())
            visibility = View.GONE
        }
        selCount.apply { textSize = 14f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(context)) }
        selBar.addView(selCount, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (6 * dp).toInt() })
        fun selBtn(text: Int, onClick: () -> Unit): Button = toolBtn { onClick() }.apply {
            this.text = context.getString(text); visibility = View.VISIBLE
        }
        val btnAll = selBtn(R.string.sel_all) {
            val all = shownNow.map { it.uri.toString() }
            if (selected.containsAll(all)) selected.clear() else selected.addAll(all)
            render()
        }
        selRestoreOrTrash = selBtn(R.string.lib_delete) { moveSelected() }
        selDeleteForever = selBtn(R.string.lib_delete_forever) { deleteSelectedForever() }
        val btnShare = selBtn(R.string.menu_share) { shareSelected() }
        val btnCancel = selBtn(android.R.string.cancel) { selecting = false; selected.clear(); render() }
        for (b in listOf(btnAll, btnShare, selRestoreOrTrash, selDeleteForever, btnCancel))
            selBar.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (4 * dp).toInt() })
        root.addView(selBar)
        activeCard.apply {
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
            }
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            addView(TextView(context).apply {
                text = context.getString(R.string.lib_active); textSize = 14f; paint.isFakeBoldText = true
                setTextColor(Ui.primaryText(context))
            })
            activeText.apply { textSize = 12.5f; maxLines = 2; setTextColor(Ui.secondaryText(context)) }
            addView(activeText)
            addView(activeBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
            addView(GlassDialog.button(context, context.getString(android.R.string.cancel), false, R.drawable.ic_close) {
                context.startService(Intent(context, DownloadService::class.java)
                    .setAction(DownloadService.ACTION_CANCEL))
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (10 * dp).toInt() })
        }
        root.addView(activeCard, LinearLayout.LayoutParams(-1, -2)
            .apply { setMargins((16 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (2 * dp).toInt()) })
        empty.apply {
            text = context.getString(R.string.lib_empty)
            gravity = Gravity.CENTER
            setPadding((24 * dp).toInt(), (40 * dp).toInt(), (24 * dp).toInt(), 0)
            visibility = View.GONE
        }
        root.addView(empty)
        root.addView(ScrollView(context).apply {
            addView(list)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        render()
    }

    /** For tests and previews. */
    fun setItems(list: List<LibItem>) { items = list; render() }

    fun refresh() {
        items = try { query(context) } catch (_: Exception) { emptyList() }
        trashItems = try { query(context, trash = true) } catch (_: Exception) { emptyList() }
        render()
    }

    private fun kindLabel(k: FileKind) = context.getString(when (k) {
        FileKind.VIDEO -> R.string.lib_video
        FileKind.AUDIO -> R.string.lib_audio
        FileKind.IMAGE -> R.string.lib_images
        FileKind.OTHER -> R.string.lib_other
    })

    private fun render() {
        val dp = context.resources.displayMetrics.density
        val primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0)
        val sub = MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
        chips.forEach { (b, k) ->
            val n = filter(items, k).size
            val base = context.getString(when (k) {
                null -> R.string.lib_all; FileKind.VIDEO -> R.string.lib_video
                FileKind.AUDIO -> R.string.lib_audio; FileKind.IMAGE -> R.string.lib_images
                FileKind.OTHER -> R.string.lib_other })
            b.text = "$base $n"
            val on = k == filter
            b.alpha = 1f
            b.background = GradientDrawable().apply {
                cornerRadius = 20 * dp
                if (on) { colors = intArrayOf(0xFFD8BC92.toInt(), 0xFFB98F6A.toInt()); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
                else { setColor(context.getColor(R.color.card_fill)); setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke)) }
            }
            b.setTextColor(if (on) 0xFF2A1F14.toInt() else Ui.primaryText(context))
        }
        typeBar.visibility = if (showTrash) View.GONE else View.VISIBLE
        emptyTrashBtn.visibility = if (showTrash && trashItems.isNotEmpty()) View.VISIBLE else View.GONE
        sortBtn.text = context.getString(R.string.lib_sort) + ": " + context.getString(when (sort) {
            Sort.NEWEST -> R.string.sort_newest; Sort.NAME -> R.string.sort_name
            Sort.SIZE -> R.string.sort_size; Sort.TYPE -> R.string.sort_type })
        trashBtn.text = if (showTrash) context.getString(R.string.lib_back)
            else context.getString(R.string.lib_trash) + " " + trashItems.size
        // Forget selected files that no longer exist (deleted or moved).
        val existing = (items + trashItems).map { it.uri.toString() }.toSet()
        selected.retainAll(existing)
        selBar.visibility = if (selecting) View.VISIBLE else View.GONE
        selCount.text = context.getString(R.string.sel_count, selected.size)
        selRestoreOrTrash.text = context.getString(if (showTrash) R.string.lib_restore else R.string.lib_delete)
        selDeleteForever.visibility = if (showTrash) View.VISIBLE else View.GONE
        val source = if (showTrash) trashItems else filter(items, filter)
        val shown = sorted(source.filter {
            query.isEmpty() || it.name.contains(query, ignoreCase = true) }, sort)
        shownNow = shown
        list.removeAllViews()
        empty.text = context.getString(if (showTrash) R.string.lib_trash_empty else R.string.lib_empty)
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        var lastKind: FileKind? = null
        shown.forEach { item ->
            if (sort == Sort.TYPE && item.kind != lastKind) {
                lastKind = item.kind
                list.addView(TextView(context).apply {
                    text = kindLabel(item.kind); textSize = 14f; paint.isFakeBoldText = true
                    setTextColor(primary)
                    setPadding((22 * dp).toInt(), (12 * dp).toInt(), (22 * dp).toInt(), (2 * dp).toInt())
                })
            }
            list.addView(rowFor(item, dp, sub))
        }
    }

    private fun rowFor(item: LibItem, dp: Float, sub: Int): View {
        fun px(n: Int) = (n * dp).toInt()
        val card = MaterialCardView(context).apply {
            isClickable = true; isFocusable = true
            setOnClickListener {
                if (selecting) toggleSelected(item)
                else if (showTrash) Toast.makeText(context, R.string.lib_trash_hint, Toast.LENGTH_SHORT).show() else open(item)
            }
            setOnLongClickListener {
                if (selecting) toggleSelected(item) else { selecting = true; selected.clear(); selected.add(item.uri.toString()); render() }
                true
            }
            if (selecting && item.uri.toString() in selected) {
                strokeColor = 0xFFD9BC90.toInt(); strokeWidth = px(2)
                setCardBackgroundColor(0x33D9BC90)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(px(16), px(5), px(16), px(5)) }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(12), px(8), px(12))
        }
        val (tileRes, iconRes, badgeColor) = when (item.kind) {
            FileKind.VIDEO -> Triple(R.drawable.tile_teal, R.drawable.ic_play, 0xFFC9A97A.toInt())
            FileKind.AUDIO -> Triple(R.drawable.tile_orange, R.drawable.ic_note, 0xFFC99A5B.toInt())
            FileKind.IMAGE -> Triple(R.drawable.tile_green, R.drawable.ic_image, 0xFF8FA68A.toInt())
            FileKind.OTHER -> Triple(R.drawable.tile_purple, R.drawable.ic_file, 0xFF9A8AA8.toInt())
        }
        val tile = FrameLayout(context).apply { setBackgroundResource(tileRes) }
        tile.addView(ImageView(context).apply {
            setImageResource(iconRes); setColorFilter(0xFF2A1F14.toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        if (item.kind == FileKind.AUDIO) {
            // Cover art (saved thumbnail or embedded picture), loaded off the main thread.
            tile.clipToOutline = true
            Thread {
                val bmp = Covers.loadCover(context, item.uri, item.name, 160)
                if (bmp != null) ui.post {
                    tile.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bmp) },
                        FrameLayout.LayoutParams(-1, -1))
                }
            }.start()
        }
        if (item.kind == FileKind.VIDEO || item.kind == FileKind.IMAGE) {
            // Real preview picture from the system (video frame or image), loaded off the main thread.
            tile.clipToOutline = true
            Thread {
                val bmp = try { context.contentResolver.loadThumbnail(item.uri, android.util.Size(180, 180), null) } catch (_: Exception) { null }
                if (bmp != null) ui.post {
                    tile.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bmp) },
                        FrameLayout.LayoutParams(-1, -1))
                }
            }.start()
        }
        row.addView(tile, LinearLayout.LayoutParams(px(52), px(52)))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = item.name; maxLines = 1; textSize = 15.5f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(context))
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            textDirection = View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        val date = DateFormat.getMediumDateFormat(context).format(java.util.Date(item.addedSec * 1000))
        val meta = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        meta.addView(Ui.badge(context, kindLabel(item.kind), badgeColor))
        meta.addView(TextView(context).apply {
            text = "${humanSize(item.size)}  \u00b7  $date"; textSize = 12.5f; setTextColor(sub)
            setPaddingRelative(px(8), 0, 0, 0)
        })
        col.addView(meta, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(5) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { marginStart = px(12) })
        val more = ImageView(context).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(sub)
            contentDescription = context.getString(R.string.lib_delete)
            setPadding(px(8), px(8), px(8), px(8))
            setOnClickListener { v ->
                val entries = if (showTrash) listOf(
                    GlassMenu.Entry(R.drawable.ic_replay, context.getString(R.string.lib_restore)) { moveTo(item, LIVE_PATH, R.string.lib_restored) },
                    GlassMenu.Entry(R.drawable.ic_close, context.getString(R.string.lib_delete_forever), true) { confirmDeleteForever(item) },
                ) else listOf(
                    GlassMenu.Entry(R.drawable.ic_play, context.getString(R.string.menu_open)) { open(item) },
                    GlassMenu.Entry(R.drawable.ic_share, context.getString(R.string.menu_share)) { share(item) },
                    GlassMenu.Entry(R.drawable.ic_close, context.getString(R.string.lib_delete), true) { confirmDelete(item) },
                )
                GlassMenu.show(context, item.name, entries)
            }
        }
        if (selecting) {
            // Selection mode: a round check mark instead of the menu button.
            val on = item.uri.toString() in selected
            more.setOnClickListener { toggleSelected(item) }
            more.setPadding(px(9), px(9), px(9), px(9))
            more.setColorFilter(0xFF2A1F14.toInt())
            more.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (on) setColor(0xFFD9BC90.toInt()) else { setColor(0x00000000); setStroke(px(1), sub) }
            }
            // Selected: gold circle with a dark check mark. Not selected: an empty ring.
            if (on) more.setImageResource(R.drawable.ic_check) else more.setImageDrawable(null)
        }
        row.addView(more, LinearLayout.LayoutParams(px(40), px(40)))
        card.addView(row)
        return card
    }

    private fun share(it: LibItem) {
        try {
            val send = Intent(Intent.ACTION_SEND).setType(it.mime ?: "*/*")
                .putExtra(Intent.EXTRA_STREAM, it.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, it.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.lib_cannot_open, Toast.LENGTH_LONG).show()
        }
    }

    private fun open(it: LibItem) {
        if (it.kind == FileKind.OTHER) {
            // No in-app viewer for arbitrary files: hand off, only on the user's tap.
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(it.uri, it.mime ?: "*/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: Exception) {
                Toast.makeText(context, R.string.lib_cannot_open, Toast.LENGTH_LONG).show()
            }
            return
        }
        // Queue for "auto-play next": the videos in the order currently shown.
        val queue = if (it.kind == FileKind.VIDEO) shownNow.filter { v -> v.kind == FileKind.VIDEO } else emptyList()
        context.startActivity(Intent(context, PlayerActivity::class.java)
            .setData(it.uri)
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_URIS, ArrayList(queue.map { v -> v.uri.toString() }))
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_NAMES, ArrayList(queue.map { v -> v.name }))
            .putExtra(PlayerActivity.EXTRA_QUEUE_INDEX, queue.indexOfFirst { v -> v.uri == it.uri })
            .putExtra(PlayerActivity.EXTRA_KIND, it.kind.name)
            .putExtra(PlayerActivity.EXTRA_NAME, it.name)
            .putExtra(PlayerActivity.EXTRA_MIME, it.mime))
    }

    /** Moves the file between Download/VidGrab and a hidden trash folder by rewriting its MediaStore path.
     *  Works for files this install created; files from an older install may refuse (shown as a message). */
    private fun moveTo(it: LibItem, path: String, doneMsg: Int) {
        try {
            val v = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, path) }
            if (context.contentResolver.update(it.uri, v, null, null) > 0) {
                Toast.makeText(context, doneMsg, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, R.string.lib_trash_failed, Toast.LENGTH_LONG).show()
            }
        } catch (_: Exception) {
            Toast.makeText(context, R.string.lib_trash_failed, Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    private fun toggleSelected(item: LibItem) {
        val k = item.uri.toString()
        if (!selected.add(k)) selected.remove(k)
        render()
    }

    private fun selectedItems(): List<LibItem> =
        (items + trashItems).filter { it.uri.toString() in selected }

    private fun finishSelection() { selecting = false; selected.clear(); refresh() }

    /** Delete (to trash) or restore every selected file, after one confirmation. */
    private fun moveSelected() {
        val list = selectedItems()
        if (list.isEmpty()) return
        val toPath = if (showTrash) LIVE_PATH else TRASH_PATH
        val go = {
            var ok = 0
            for (it in list) {
                try {
                    val v = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, toPath) }
                    if (context.contentResolver.update(it.uri, v, null, null) > 0) ok++
                } catch (_: Exception) {}
            }
            Toast.makeText(context, context.getString(if (showTrash) R.string.sel_restored else R.string.sel_moved, ok), Toast.LENGTH_SHORT).show()
            finishSelection()
        }
        if (showTrash) { go(); return }
        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.sel_trash_title, list.size))
            .setPositiveButton(R.string.lib_move_to_trash) { _, _ -> go() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteSelectedForever() {
        val list = selectedItems()
        if (list.isEmpty()) return
        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.sel_forever_title, list.size))
            .setMessage(R.string.lib_empty_trash_confirm)
            .setPositiveButton(R.string.lib_delete_forever) { _, _ ->
                list.forEach { try { context.contentResolver.delete(it.uri, null, null) } catch (_: Exception) {} }
                finishSelection()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun shareSelected() {
        val list = selectedItems()
        if (list.isEmpty()) return
        try {
            val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(list.map { it.uri }))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.lib_cannot_open, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(it: LibItem) {
        AlertDialog.Builder(context)
            .setTitle(R.string.lib_trash_title)
            .setMessage(it.name)
            .setPositiveButton(R.string.lib_move_to_trash) { _, _ -> moveTo(it, TRASH_PATH, R.string.lib_moved) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteForever(it: LibItem) {
        AlertDialog.Builder(context)
            .setTitle(R.string.lib_delete_title)
            .setMessage(it.name)
            .setPositiveButton(R.string.lib_delete_forever) { _, _ ->
                try { context.contentResolver.delete(it.uri, null, null) } catch (_: Exception) {}
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmEmptyTrash() {
        AlertDialog.Builder(context)
            .setTitle(R.string.lib_empty_trash)
            .setMessage(R.string.lib_empty_trash_confirm)
            .setPositiveButton(R.string.lib_delete_forever) { _, _ ->
                trashItems.forEach { try { context.contentResolver.delete(it.uri, null, null) } catch (_: Exception) {} }
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
