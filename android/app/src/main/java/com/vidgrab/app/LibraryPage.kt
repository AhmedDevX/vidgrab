package com.vidgrab.app

import android.content.ContentUris
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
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
    /** True for a file in the folder the user picked (system folder picker) instead of Downloads/VidGrab. */
    val saf: Boolean = false,
    /** True for a song or video that was already on the phone (not downloaded by the app):
     *  removing it from the list never deletes it from the phone. */
    val external: Boolean = false,
    /** Length in ms and picture height in px as the media index already knows them (0 = unknown, read from the file instead). */
    val durMs: Long = 0L, val vh: Int = 0,
    /** The file's path on the phone, when the media index knows it: used to tell the scanner a file is gone. */
    val path: String? = null,
) { val kind: FileKind get() = FileKind.of(name, mime) }

/** Downloads page: files VidGrab saved to Download/VidGrab, filtered by type.
 *  With [hub] = true it is the Player tab instead: the same files organised as Audio, Video, Shorts, Favorites,
 *  Artists, Albums, Playlists and Topics. */
class LibraryPage(private val context: Context, private val hub: Boolean = false) {

    val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val empty = TextView(context)
    private val chips = mutableListOf<Pair<Button, FileKind?>>()
    private var filter: FileKind? = null
    private var items: List<LibItem> = emptyList()
    private var query: String = ""
    private var trashItems: List<LibItem> = emptyList()
    private var shownNow: List<LibItem> = emptyList()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** True from the moment a read of the folder starts until its list reaches the screen. Only the very first read
     *  shows anything for it (placeholder rows); a later read keeps the list already on screen. */
    private var loading = true

    /** The redraw the search box schedules for itself, so a burst of keys redraws once, not once per key. */
    private val searchRender = Runnable { render() }

    // Downloads tab: the Running/Completed split. Running lists each active download with its own
    // percent, bar and speed line; Completed is the file list. The hub (Player tab) keeps the plain list.
    private class RunRow(val box: View, val pct: TextView, val detail: TextView, val bar: GlowProgress, val stateIcon: ImageView, val thumb: ImageView, val stateLabel: TextView? = null) {
        var lastThumb: String? = null
        var lastPaused: Boolean? = null
        var lastPct: String = ""
        var lastDetail: String = " "
        var lastTarget: Float = -1f
    }
    private val runRows = HashMap<Int, RunRow>()
    private val runningRows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val runningBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    /** The page's list scroller. MainActivity puts the scroll lean on it. */
    var listScroller: View? = null

    /** The list is unified now: the running rows are part of it, so nothing is ever "showing running" alone. */
    private fun showingRunning() = false

    /** Applies the Running/Completed choice: shows the per-item download rows or the file list. */
    /** One list, no mode switch: the pills are gone and the running rows sit above the files in the same scroller.
     *  Everything that used to depend on the Running/Completed switch now reads "is anything running". */
    private fun applySeg() {
        if (hub) return
        val dp = context.resources.displayMetrics.density
        // Nothing downloading: no running block at all, just the finished files. There is no pill row to leave behind.
        val active = ProgressBus.items.value.isNotEmpty()
        runningBox.visibility = if (active) View.VISIBLE else View.GONE
        listScroller?.visibility = View.VISIBLE
        updateRunningRows(ProgressBus.items.value)
        if (root.isShown) render()
    }

    /** One card per active download: title, live percent, its own bar and a speed/detail line. */
    private fun updateRunningRows(items: List<ProgressBus.Item>) {
        val dp = context.resources.displayMetrics.density
        val ids = items.map { it.id }
        val gone = runRows.keys.filter { it !in ids }
        for (id in gone) { runRows[id]?.let { runningRows.removeView(it.box) }; runRows.remove(id) }
        for (item in items) {
            val row = runRows[item.id] ?: runRow(item, dp).also {
                runRows[item.id] = it
                runningRows.addView(it.box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
            }
            // Truthful states: a phase word while preparing/merging/finishing, a real percent only when the
            // total size is known, and "size unknown" with an indeterminate bar when it is not - never a fake 0%.
            val pctTxt: String; val pctSize: Float; val indet: Boolean; val target: Float
            when {
                item.queued -> {
                    pctSize = 11.5f
                    // A waiting row says where it stands in the queue, not just "queued".
                    pctTxt = if (item.qPos > 0 && item.qSize > 0) context.getString(R.string.dl_queued_pos, item.qPos, item.qSize)
                             else context.getString(R.string.dl_queued)
                    indet = false; target = 0f
                }
                item.paused -> {
                    pctSize = 12.5f; pctTxt = context.getString(R.string.dl_paused); indet = false; target = item.percent
                }
                item.phase != 1 -> {
                    pctSize = 11.5f
                    pctTxt = context.getString(when (item.phase) {
                        0 -> R.string.phase_preparing
                        2 -> R.string.phase_merging
                        3 -> R.string.phase_subtitles
                        else -> R.string.phase_finishing
                    })
                    indet = true; target = 0f
                }
                item.percent > 0f -> { pctSize = 13.5f; pctTxt = "${item.percent.toInt()}%"; indet = false; target = item.percent }
                else -> { pctSize = 11.5f; pctTxt = context.getString(R.string.dl_size_unknown); indet = true; target = 0f }
            }
            // The percent stays visible when the speed is missing; the detail line says so instead of vanishing.
            // The live figure comes from the service's smoothed meter, not from yt-dlp's raw line, so the speed and
            // the time left do not jump between ticks; the raw detail is only the fallback while there is no figure.
            var det = when {
                item.queued -> context.getString(R.string.dl_queued_hint)
                item.paused -> context.getString(R.string.dl_tap_resume)
                item.bps > 0.0 -> {
                    val sp = SpeedMeter.speedText(context, item.bps)
                    val eta = if (item.etaSec >= 0) SpeedMeter.clock(item.etaSec) else ""
                    if (eta.isNotEmpty()) context.getString(R.string.dl_card_speed_left, sp, eta) else sp
                }
                else -> item.detail
            }
            if (item.phase == 1 && item.percent > 0f && det.isBlank()) det = context.getString(R.string.dl_speed_unknown)
            // Timing aid (measured on the phone itself, once the first bytes arrive): how long the start took.
            if (item.startMs >= 0 && !item.paused && !item.queued && item.phase == 1) {
                det = (if (det.isBlank()) "" else det + "  \u00b7  ") + context.getString(R.string.dl_start_after, String.format(java.util.Locale.US, "%.1f", item.startMs / 1000.0))
            }
            if (item.thumb != row.lastThumb) { row.lastThumb = item.thumb; Img.load(row.thumb, item.thumb, 200) }
            // Write only what changed: the once-a-second poll must not restart animations or relayout rows.
            if (pctTxt != row.lastPct) { row.lastPct = pctTxt; row.pct.textSize = pctSize; row.pct.text = pctTxt }
            if (item.paused != row.lastPaused) {
                row.lastPaused = item.paused
                row.stateIcon.setImageResource(if (item.paused) R.drawable.ic_play else R.drawable.ic_pause)
                row.stateLabel?.text = context.getString(if (item.paused) R.string.dl_btn_resume else R.string.dl_btn_pause)
                row.box.alpha = if (item.paused) 0.8f else 1f
            }
            row.bar.setIndeterminate(indet)
            if (!indet && target != row.lastTarget) { row.lastTarget = target; row.bar.setTarget(target) }
            if (det != row.lastDetail) {
                row.lastDetail = det
                row.detail.text = det
                row.detail.visibility = if (det.isBlank()) View.GONE else View.VISIBLE
            }
        }
    }

    /** A download that ended badly, as a row in the same list: what it was, why it ended, and a Retry that starts
     *  the same link again from scratch. Long-press removes the row and nothing else. */
    private fun problemRow(r: EndedJobs.Row, dp: Float): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
            }
            isClickable = true; isFocusable = true
            setOnLongClickListener { EndedJobs.remove(r.id); render(); true }
        }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        top.addView(TextView(context).apply {
            text = r.name; textSize = 14f; paint.isFakeBoldText = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setTextColor(Ui.primaryText(context))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(TextView(context).apply {
            text = context.getString(R.string.dl_retry); textSize = 13f; paint.isFakeBoldText = true
            setTextColor(Ui.gold(context))
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt())
            isClickable = true
            setOnClickListener { EndedJobs.retry(context, r); render() }
        })
        box.addView(top, LinearLayout.LayoutParams(-1, -2))
        box.addView(TextView(context).apply {
            text = r.reason?.takeIf { it.isNotBlank() }
                ?: context.getString(if (r.cancelled) R.string.dl_ended_cancelled else R.string.dl_card_failed)
            textSize = 12.5f; maxLines = 2
            setTextColor(0xFFFFB4A8.toInt())
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (3 * dp).toInt() })
        return box
    }

    private fun runRow(item: ProgressBus.Item, dp: Float): RunRow {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
            }
        }
        val label = TextView(context).apply {
            text = item.label; textSize = 14f; paint.isFakeBoldText = true
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setTextColor(Ui.primaryText(context))
        }
        val pct = TextView(context).apply { textSize = 13.5f; paint.isFakeBoldText = true; setTextColor(Ui.goldDeep(context)) }
        val detail = TextView(context).apply {
            textSize = 12.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Ui.secondaryText(context))
        }
        val bar = GlowProgress(context)
        val toggle = { context.startService(Intent(context, DownloadService::class.java)
            .setAction(DownloadService.ACTION_TOGGLE_PAUSE).putExtra(DownloadService.EXTRA_JOB_ID, item.id)); Unit }
        val stateIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_pause); setColorFilter(Ui.goldDeep(context))
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            contentDescription = context.getString(R.string.dl_pause_resume)
        }
        val stateLabel = TextView(context).apply {
            text = context.getString(R.string.dl_btn_pause); textSize = 12f; paint.isFakeBoldText = true
            setTextColor(Ui.goldDeep(context)); setPadding(0, 0, (6 * dp).toInt(), 0)
            setOnClickListener { toggle() }
        }
        val cancelOne = ImageView(context).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.primaryText(context))
            setPadding((8 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt())
            contentDescription = context.getString(R.string.dl_cancel_one)
            setOnClickListener {
                // Cancel deletes the partial download, so it asks first. Pause (next to it) keeps everything.
                GlassDialog.build(context, context.getString(R.string.dl_cancel_one), context.getString(R.string.dl_cancel_ask),
                    context.getString(R.string.dl_cancel_yes), {
                        context.startService(Intent(context, DownloadService::class.java)
                            .setAction(DownloadService.ACTION_CANCEL_ONE).putExtra(DownloadService.EXTRA_JOB_ID, item.id))
                    }, context.getString(R.string.dl_keep_going), null, positiveIcon = R.drawable.ic_close).dialog.show()
            }
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stateLabel)
            addView(stateIcon, LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt()).apply { marginEnd = (6 * dp).toInt() })
            addView(pct)
            addView(cancelOne, LinearLayout.LayoutParams((36 * dp).toInt(), (30 * dp).toInt()))
        }
        box.setOnClickListener { toggle() }
        val thumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(context.getColor(R.color.card_stroke))
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 12 * dp) }
            }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(top)
        col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
        col.addView(detail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
        box.addView(thumb, LinearLayout.LayoutParams((64 * dp).toInt(), (64 * dp).toInt()).apply { marginEnd = (12 * dp).toInt() })
        box.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return RunRow(box, pct, detail, bar, stateIcon, thumb, stateLabel)
    }

    /** Refreshes the Running rows once a second and moves to Completed by itself when the queue drains. */
    private val runningPoll = object : Runnable {
        override fun run() {
            // No work while the Downloads page is not on screen; the poll resumes when it is.
            if (!hub && root.isShown) {
                val items = ProgressBus.items.value
                // One list: the running rows are refreshed in place, and the file list is reloaded once when the
                // queue drains, because the files that just finished have to appear above the rest.
                updateRunningRows(items)
                runningBox.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE
                if (items.isEmpty() && wasRunning) { wasRunning = false; refresh() }
                if (items.isNotEmpty()) wasRunning = true
            }
            // The service publishes about four times a second while something runs; a one second poll put up to a
            // second of lag between the service and the screen, which is what made the numbers look late.
            val live = !hub && root.isShown && ProgressBus.items.value.isNotEmpty()
            ui.postDelayed(this, if (live) 250L else 1000L)
        }
    }
    /** True while the last poll saw something running, so the file list is reloaded exactly once when it drains. */
    private var wasRunning = false
    /** True while a pull-to-refresh is running, so a second pull does not stack another scan on top. */
    private var pullBusy = false
    /** The line at the top of the Downloads list that says a pull is rescanning, and the bar inside it. */
    private var pullIndicator: View? = null
    private var pullBar: GlowProgress? = null
    private var showTrash = false
    // Multi-select: long-press a row to start, tap rows to add or remove.
    private var selecting = false
    private val selected = linkedSetOf<String>()
    private lateinit var selAddPl: Button
    private lateinit var selRemovePl: Button
    private lateinit var selHide: Button

    /** Files hidden from this tab's list without touching the file: a stable key of name + size, never the raw URI,
     *  which changes when the folder moves or the file is re-indexed. Stored in the app's own settings, and cleaned
     *  of entries whose file is gone every time the list is drawn. Read where it is declared: an init block at the
     *  top of the class runs before this property exists and throws on a real phone (v1.6.9 shipped exactly that). */
    private val hiddenKeys: MutableSet<String> = HashSet<String>().apply {
        addAll(hiddenPrefs().getStringSet("lib_hidden", emptySet()) ?: emptySet())
    }
    private fun hiddenPrefs() = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
    private fun keyOf(it: LibItem) = it.name + "|" + it.size
    private fun saveHidden() {
        hiddenPrefs().edit().putStringSet("lib_hidden", HashSet(hiddenKeys)).apply()
    }

    /** Hides the selected files from this list only: nothing is deleted, and the bar that appears can undo it. */
    private fun hideSelected() {
        val gone = items.filter { it.uri.toString() in selected }
        if (gone.isEmpty()) return
        for (it in gone) hiddenKeys.add(keyOf(it))
        saveHidden()
        selected.clear(); selecting = false; render()
        showUndoBar(gone)
    }

    /** A small bar at the top of the list for a few seconds: what was hidden, and the way back. */
    private fun showUndoBar(gone: List<LibItem>) {
        val dp = context.resources.displayMetrics.density
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp; setColor(Ui.surfaceHigh(context))
                setStroke(dp.toInt().coerceAtLeast(1), Ui.strokeStrong(context))
            }
        }
        bar.addView(TextView(context).apply {
            text = context.getString(R.string.lib_hidden_bar, gone.size); textSize = 13f
            setTextColor(Ui.primaryText(context))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(TextView(context).apply {
            text = context.getString(R.string.lib_undo); textSize = 13f; paint.isFakeBoldText = true
            setTextColor(Ui.gold(context)); isClickable = true
            setPadding((12 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener {
                for (it in gone) hiddenKeys.remove(keyOf(it))
                saveHidden(); render()
            }
        })
        list.addView(bar, 0, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * dp).toInt() })
        ui.postDelayed({ if (bar.parent === list) list.removeView(bar) }, 6000)
    }
    private lateinit var selFav: Button
    private lateinit var selMore: LinearLayout
    /** Visual updater of every row currently on screen, by file address: lets a tap change one row without rebuilding the list. */
    private val rowRefs = HashMap<String, (Boolean) -> Unit>()
    private lateinit var selBar: LinearLayout
    private val selCount = TextView(context)
    private lateinit var selRestoreOrTrash: Button
    private lateinit var selDeleteForever: Button
    private var sort = Sort.NEWEST
    private var sortRev = false
    private var favOnly = false
    private var inPlaylists = false
    private var openPlaylist: String? = null
    private var metaLoading = false
    private val collapsed = mutableSetOf<String>()
    private var shortsOnly = false
    private var shortsLoading = false
    private lateinit var shortBtn: Button
    private lateinit var favBtn: Button
    private lateinit var plBtn: Button
    private lateinit var topicBtn: Button

    private enum class HubView { AUDIO, VIDEO, PICTURES, SHORTS, FAVS, ARTISTS, ALBUMS, TOPICS, PLAYLISTS }
    private var hubView = HubView.AUDIO
    private var openKey: String? = null
    private var videoShuffle: List<LibItem>? = null

    private fun hubSortOf(video: Boolean): HubSort {
        val sp = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        val n = sp.getString(if (video) "hub_sort_video" else "hub_sort_audio", null)
        val m = HubSort.values().firstOrNull { it.name == n } ?: (if (video) HubSort.RANDOM else HubSort.NEWEST)
        return if (!video && m == HubSort.RANDOM) HubSort.NEWEST else m
    }

    private fun hubSortLabel(m: HubSort) = context.getString(when (m) {
        HubSort.NEWEST -> R.string.sort_newest; HubSort.OLDEST -> R.string.sort_oldest
        HubSort.NAME -> R.string.sort_name; HubSort.NAME_REV -> R.string.sort_name_rev
        HubSort.SIZE -> R.string.sort_size; HubSort.SIZE_REV -> R.string.sort_size_rev
        HubSort.DUR -> R.string.sort_dur; HubSort.DUR_REV -> R.string.sort_dur_rev; HubSort.CUSTOM -> R.string.sort_custom
        HubSort.PLAYS -> R.string.sort_plays; HubSort.PLAYS_REV -> R.string.sort_plays_rev
        HubSort.TYPE -> R.string.sort_ext; HubSort.TYPE_REV -> R.string.sort_ext_rev
        HubSort.RANDOM -> R.string.sort_random })

    private fun myOrderKey(video: Boolean) = if (video) "my_order_video" else "my_order_audio"

    private fun loadMyOrder(video: Boolean): List<String> =
        (context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getString(myOrderKey(video), "") ?: "")
            .split('\n').filter { it.isNotEmpty() }

    /** The files of a Songs / Videos page in the order its sort button says. */
    private fun hubOrdered(files: List<LibItem>, video: Boolean): List<LibItem> {
        val m = hubSortOf(video)
        if (m == HubSort.PLAYS || m == HubSort.PLAYS_REV) {
            val c = PlayCounts.all(context)
            val byCount = compareBy<LibItem> { c[it.uri.toString()] ?: 0 }
            return files.sortedWith((if (m == HubSort.PLAYS) byCount.reversed() else byCount).thenByDescending { it.addedSec })
        }
        return if (m == HubSort.CUSTOM) customSorted(files, loadMyOrder(video)) else hubSorted(files, m)
    }

    /** Sort button > My order: a glass list with a drag handle on every song or video. The order is saved as you drop. */
    private fun arrangeDialog(video: Boolean) {
        val dp = context.resources.displayMetrics.density
        val files = items.filter { it.kind == (if (video) FileKind.VIDEO else FileKind.AUDIO) }
        val cur = customSorted(files, loadMyOrder(video)).toMutableList()
        val sp = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        fun save() { sp.edit().putString(myOrderKey(video), cur.joinToString("\n") { it.uri.toString() }).apply() }
        val rv = androidx.recyclerview.widget.RecyclerView(context).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context); overScrollMode = View.OVER_SCROLL_NEVER
        }
        lateinit var touch: androidx.recyclerview.widget.ItemTouchHelper
        class VH(v: View, val t: TextView, val handle: ImageView) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)
        val ad = object : androidx.recyclerview.widget.RecyclerView.Adapter<VH>() {
            override fun getItemCount() = cur.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
                val t = TextView(context).apply {
                    textSize = 14.5f; maxLines = 2; setTextColor(Color.WHITE)
                    ellipsize = android.text.TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_LTR
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }
                val handle = ImageView(context).apply {
                    setImageResource(R.drawable.ic_order); setColorFilter(Ui.gold(context))
                    setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
                    contentDescription = context.getString(R.string.arrange_handle)
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                row.addView(handle, LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()))
                row.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (4 * dp).toInt() })
                return VH(row, t, handle)
            }
            override fun onBindViewHolder(h: VH, pos: Int) {
                h.t.text = cur[pos].name
                h.handle.setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(h)
                    false
                }
            }
        }
        touch = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = false
            override fun onMove(r: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, t: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                val a = vh.bindingAdapterPosition; val b = t.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                cur.add(b, cur.removeAt(a)); ad.notifyItemMoved(a, b)
                return true
            }
            override fun onSwiped(vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, direction: Int) {}
            override fun clearView(r: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder) {
                super.clearView(r, vh); save()
            }
        })
        rv.adapter = ad
        touch.attachToRecyclerView(rv)
        val parts = GlassDialog.build(context, context.getString(R.string.sort_custom), context.getString(R.string.arrange_hint),
            context.getString(android.R.string.ok), null, null, null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(rv, LinearLayout.LayoutParams(-1, (340 * dp).toInt()))
        parts.dialog.setOnDismissListener { save(); render() }
        parts.dialog.show()
    }

    /** Glass sort button for the top of the Songs and Videos pages. */
    private var hubSortBtn: ImageView? = null

    /** One sort icon beside the "Player" title. Its menu lists Date, Size, Length, Type (and Name, Mixed, My order);
     *  choosing the option that is already active flips its direction. Songs and Videos keep their own choice. */
    private fun showHubSortMenu(video: Boolean) {
        val cur = hubSortOf(video)
        val groups = mutableListOf(
            listOf(HubSort.NEWEST, HubSort.OLDEST), listOf(HubSort.SIZE, HubSort.SIZE_REV),
            listOf(HubSort.DUR, HubSort.DUR_REV), listOf(HubSort.PLAYS, HubSort.PLAYS_REV), listOf(HubSort.TYPE, HubSort.TYPE_REV),
            listOf(HubSort.NAME, HubSort.NAME_REV), listOf(HubSort.CUSTOM))
        if (video) groups.add(listOf(HubSort.RANDOM))
        fun arrowOf(m: HubSort): String? = when (m) {
            HubSort.NEWEST, HubSort.SIZE, HubSort.DUR, HubSort.PLAYS, HubSort.TYPE_REV, HubSort.NAME_REV -> "\u2193"
            HubSort.OLDEST, HubSort.SIZE_REV, HubSort.DUR_REV, HubSort.PLAYS_REV, HubSort.TYPE, HubSort.NAME -> "\u2191"
            else -> null
        }
        GlassMenu.showSheet(context, context.getString(if (video) R.string.sort_title_videos else R.string.sort_title_songs), groups.map { g ->
            val active = cur in g
            val shown = if (active) cur else g[0]
            GlassMenu.SheetRow(hubSortLabel(shown), active, arrowOf(shown)) {
                val next = if (active && g.size > 1) g[(g.indexOf(cur) + 1) % g.size] else g[0]
                context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
                    .putString(if (video) "hub_sort_video" else "hub_sort_audio", next.name).apply()
                if (next == HubSort.RANDOM) { videoShuffle = null; videoShuffleSrc = null }
                render()
                if (next == HubSort.CUSTOM && !active) arrangeDialog(video)
            }
        })
    }
    private var videoShuffleSrc: List<LibItem>? = null
    private val hubChips = mutableListOf<Triple<Button, HubView, Int>>()   // accent 0 = round filter chip
    private var miniBar: LinearLayout? = null
    private var miniPlay: ImageView? = null
    private var miniShuffle: ImageView? = null
    private var miniTitle: TextView? = null
    private var miniArtist: TextView? = null
    private var miniArt: ImageView? = null
    private var miniRing: Ring? = null
    /** Cover and thumbnail loading for list rows: a small shared pool, so a library of thousands never starts thousands of threads. */
    private val artPool = java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "art")
    }

    /** Runs [job] once [v] is on screen. A row is built before it is added to the list, so checking "attached" at build time
     *  (as the loaders did) found it detached and skipped the picture almost every time. */
    private var renderGen = 0
    private fun loadArt(v: View, job: () -> Unit) {
        val g = renderGen
        // A job queued for a row that a later redraw already threw away is skipped, so scrolling and redraws never pile up work.
        whenAttached(v) { artPool.execute { if (g == renderGen) job() } }
    }

    private fun whenAttached(v: View, job: () -> Unit) {
        if (v.isAttachedToWindow) { job(); return }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) { v.removeOnAttachStateChangeListener(this); job() }
            override fun onViewDetachedFromWindow(x: View) {}
        })
    }
    private val miniRunnable = object : Runnable { override fun run() { updateMiniPlayer(); ui.postDelayed(this, 1000) } }
    private lateinit var typeBar: View
    private lateinit var sortBtn: Button
    private lateinit var trashBtn: Button
    private lateinit var emptyTrashBtn: Button

    /** Set by MainActivity: system pickers for the three imports that live in the Player tab. */
    var onImportVideo: (() -> Unit)? = null
    var onImportAudio: (() -> Unit)? = null
    var onImportPlaylist: (() -> Unit)? = null
    /** Export: the files the user chose are handed to MainActivity, which asks for a folder and copies them. */
    var onExportItems: ((List<LibItem>) -> Unit)? = null
    /** The Stop button on the progress card of a long import or export. */
    var onCancelOp: (() -> Unit)? = null
    private var exportMode = false
    private lateinit var selShare: Button
    private lateinit var selExport: Button
    private var opCard: LinearLayout? = null
    private var opTitle: TextView? = null
    private var opDetail: TextView? = null
    private var opBar: android.widget.ProgressBar? = null

    enum class Sort { NEWEST, NAME, SIZE, TYPE, OLDEST, ARTIST, ALBUM, TOPIC }

    /** Order of the Songs and Videos pages (the sort button next to Shuffle all / the video count). RANDOM is Videos only. */
    enum class HubSort { NEWEST, OLDEST, NAME, NAME_REV, SIZE, SIZE_REV, DUR, DUR_REV, TYPE, TYPE_REV, PLAYS, PLAYS_REV, CUSTOM, RANDOM }

    companion object {
        /** Filter helper, kept pure for tests. */
        fun filter(all: List<LibItem>, kind: FileKind?): List<LibItem> =
            if (kind == null) all else all.filter { it.kind == kind }

        private const val LIVE_PATH = "Download/VidGrab/"
        private const val TRASH_PATH = "Download/.VidGrabTrash/"

        /** Pure sorting helper. TYPE groups videos, then audio, then images, then other, each A to Z. */
        /** Songs first by default, videos first on the second press. */
        private fun typeRank(k: FileKind, rev: Boolean): Int = when (k) {
            FileKind.AUDIO -> if (rev) 1 else 0
            FileKind.VIDEO -> if (rev) 0 else 1
            FileKind.IMAGE -> 2
            FileKind.OTHER -> 3
        }

        fun extOf(it: LibItem): String = it.name.substringAfterLast('.', "").lowercase()

        /** Pure helper for the Songs / Videos sort button. Files whose length is not known yet always go last. */
        fun hubSorted(all: List<LibItem>, m: HubSort): List<LibItem> = when (m) {
            HubSort.NEWEST -> all.sortedByDescending { it.addedSec }
            HubSort.OLDEST -> all.sortedBy { it.addedSec }
            HubSort.NAME -> all.sortedBy { it.name.lowercase() }
            HubSort.NAME_REV -> all.sortedByDescending { it.name.lowercase() }
            HubSort.SIZE -> all.sortedByDescending { it.size }
            HubSort.SIZE_REV -> all.sortedBy { it.size }
            HubSort.DUR -> all.sortedWith(compareByDescending<LibItem> { it.durMs > 0 }.thenByDescending { it.durMs })
            HubSort.DUR_REV -> all.sortedWith(compareByDescending<LibItem> { it.durMs > 0 }.thenBy { it.durMs })
            HubSort.TYPE -> all.sortedWith(compareBy<LibItem> { extOf(it) }.thenBy { it.name.lowercase() })
            HubSort.TYPE_REV -> all.sortedWith(compareByDescending<LibItem> { extOf(it) }.thenBy { it.name.lowercase() })
            HubSort.PLAYS -> all
            HubSort.PLAYS_REV -> all
            HubSort.RANDOM -> all
            HubSort.CUSTOM -> all
        }

        /** "My order": files in the order the user arranged. Files not arranged yet (new downloads) come first, newest first. */
        fun customSorted(all: List<LibItem>, order: List<String>): List<LibItem> {
            val pos = HashMap<String, Int>(order.size * 2)
            order.forEachIndexed { i, u -> pos[u] = i }
            val (known, fresh) = all.partition { pos.containsKey(it.uri.toString()) }
            return fresh.sortedByDescending { it.addedSec } + known.sortedBy { pos[it.uri.toString()] ?: 0 }
        }

        fun sorted(all: List<LibItem>, sort: Sort, rev: Boolean = false): List<LibItem> = when (sort) {
            Sort.NEWEST -> if (rev) all.sortedBy { it.addedSec } else all.sortedByDescending { it.addedSec }
            Sort.OLDEST -> all.sortedBy { it.addedSec }
            Sort.NAME -> if (rev) all.sortedByDescending { it.name.lowercase() } else all.sortedBy { it.name.lowercase() }
            Sort.SIZE -> if (rev) all.sortedBy { it.size } else all.sortedByDescending { it.size }
            Sort.TYPE -> all.sortedWith(compareBy<LibItem> { typeRank(it.kind, rev) }.thenBy { it.name.lowercase() })
            Sort.ARTIST, Sort.ALBUM, Sort.TOPIC -> all.sortedBy { it.name.lowercase() }
        }

        /** Deletes a file for good, whichever way it is stored. False when Android refused. */
        fun removeForever(context: Context, item: LibItem): Boolean = try {
            if (item.saf) android.provider.DocumentsContract.deleteDocument(context.contentResolver, item.uri)
            else {
                val gone = context.contentResolver.delete(item.uri, null, null) > 0
                // Tell the media index (and so every gallery) the file is gone, or its entry can stay behind.
                if (gone) item.path?.let { p ->
                    try { android.media.MediaScannerConnection.scanFile(context, arrayOf(p), null, null) } catch (_: Exception) {}
                }
                gone
            }
        } catch (_: Exception) { false }

        fun humanSize(n: Long): String = when {
            n >= 1_000_000_000L -> "%.1f GB".format(n / 1e9)
            n >= 1_000_000L -> "%.1f MB".format(n / 1e6)
            n >= 1_000L -> "%d KB".format(n / 1000)
            else -> "$n B"
        }

        /** [withDevice] adds the songs and videos the phone's own media index knows about. Only the Player tab
         *  asks for those: the Downloads page lists what WAGHA downloaded itself, nothing else. */
        fun query(context: Context, trash: Boolean = false, withDevice: Boolean = false): List<LibItem> {
            val out = mutableListOf<LibItem>()
            val proj = arrayOf(
                MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE, MediaStore.Downloads.MIME_TYPE,
                MediaStore.Downloads.DATE_ADDED, MediaStore.MediaColumns.DURATION,
                MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.RELATIVE_PATH)
            // Exact folder (and subfolders), not a prefix: "Download/VidGrab%" also
            // matched a sibling folder like Download/VidGrab2.
            val folder = if (trash) TRASH_PATH else LIVE_PATH
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj,
                "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?) " +
                    "AND ${MediaStore.Downloads.IS_PENDING}=0",
                arrayOf(folder, "$folder%"),
                "${MediaStore.Downloads.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val nm = c.getString(1) ?: "file"
                    // Subtitle files saved next to a video are not listed on their own.
                    if (!trash && (nm.endsWith(".srt", true) || nm.endsWith(".vtt", true))) continue
                    out += LibItem(
                        ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)),
                        c.getString(1) ?: "file", c.getLong(2), c.getString(3), c.getLong(4),
                        durMs = if (c.isNull(5)) 0L else c.getLong(5),
                        vh = if (c.isNull(6) || c.isNull(7)) 0 else minOf(c.getInt(6), c.getInt(7)),
                        path = c.getString(8)?.let { rel -> android.os.Environment.getExternalStorageDirectory().absolutePath + "/" + rel + nm })
                }
            }
            if (!trash) {
                // The same physical file can be listed twice (Downloads + picked folder, or
                // Downloads + the phone media index) under different addresses, so name+size
                // is the only shared key. It is matched one-to-one (a count, not a set): a
                // second, genuinely different file with the same name and size still shows.
                fun unseen(candidates: List<LibItem>): List<LibItem> {
                    val counts = HashMap<String, Int>()
                    out.forEach { counts.merge(it.name + "|" + it.size, 1, Int::plus) }
                    return candidates.filter { item ->
                        val k = item.name + "|" + item.size
                        val left = counts[k] ?: 0
                        if (left > 0) { counts[k] = left - 1; false } else true
                    }
                }
                // Files in the folder picked in Settings > Downloads (when it is not the default one).
                DlPrefs.treeUri(context)?.let { t ->
                    out += unseen(SaveTarget.listTree(context, Uri.parse(t)))
                }
                // Optional: the songs and videos already on the phone, so nothing has to be imported by hand.
                // Player tab only - a video filmed with the camera must never appear on the Downloads page.
                if (withDevice && DeviceMedia.enabled(context) && DeviceMedia.granted(context)) {
                    val hidden = DeviceMedia.hidden(context)
                    out += unseen(deviceMedia(context).filter { it.uri.toString() !in hidden })
                }
            }
            return out
        }

        /** Songs and videos the phone's media index knows about, newest first, capped so a huge library stays usable. */
        private const val DEVICE_LIMIT = 3000

        private fun deviceMedia(context: Context): List<LibItem> {
            val out = mutableListOf<LibItem>()
            fun read(uri: Uri, selection: String?) {
                val proj = arrayOf(
                    MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT)
                try {
                    context.contentResolver.query(
                        uri, proj, selection, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                    )?.use { c ->
                        while (c.moveToNext() && out.size < DEVICE_LIMIT) {
                            val nm = c.getString(1) ?: continue
                            out += LibItem(
                                ContentUris.withAppendedId(uri, c.getLong(0)), nm, c.getLong(2),
                                c.getString(3), c.getLong(4), saf = false, external = true,
                                durMs = if (c.isNull(5)) 0L else c.getLong(5),
                                vh = if (c.isNull(6) || c.isNull(7)) 0 else minOf(c.getInt(6), c.getInt(7)))
                        }
                    }
                } catch (_: Exception) {
                    // No permission or a broken media index: the app's own files still list normally.
                }
            }
            // IS_MUSIC keeps ringtones, alarms and notification sounds out of the Songs page, but a voice
            // recording is usually not marked as music, so anything outside the system sound folders counts too.
            read(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                "(${MediaStore.Audio.Media.IS_MUSIC}!=0 OR (" +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE 'Ringtones%' AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE 'Notifications%' AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE 'Alarms%' AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE 'Android/media/%'))",
            )
            read(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, null)
            return out
        }
    }

    fun build() {
        val dp = context.resources.displayMetrics.density
        val titleTv = TextView(context).apply {
            text = context.getString(if (hub) R.string.tab_player else R.string.my_files)
            textSize = if (hub) 32f else 24f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(context))
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (4 * dp).toInt())
        }
        val searchEdit = EditText(context).apply {
            hint = context.getString(R.string.search_files)
            setSingleLine(); textSize = 15f
            setTextColor(Ui.primaryText(context)); setHintTextColor(Ui.secondaryText(context))
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
            }
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) {
                    query = e?.toString().orEmpty().trim()
                    // One redraw shortly after the last key: a redraw rebuilds the visible rows and recounts the chips,
                    // and on a long list that is more work than a keystroke is worth.
                    ui.removeCallbacks(searchRender)
                    ui.postDelayed(searchRender, 180)
                }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }
        val searchLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), 0) }
        if (hub) {
            val sortBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_filter); setColorFilter(Ui.gold(context))
                val pd = (10 * dp).toInt(); setPadding(pd, pd, pd, pd)
                contentDescription = context.getString(R.string.lib_sort); visibility = View.GONE
                isClickable = true; isFocusable = true
                setOnClickListener { showHubSortMenu(hubView == HubView.VIDEO) }
                Press.apply(this)
            }
            hubSortBtn = sortBtn
            val titleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            titleRow.addView(titleTv, LinearLayout.LayoutParams(-2, -2))
            titleRow.addView(sortBtn, LinearLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt()).apply { topMargin = (10 * dp).toInt(); marginStart = (4 * dp).toInt() })
            root.addView(titleRow); root.addView(searchEdit, searchLp)
            // The Library's own "Search files" box collapses behind an icon as well: his words were about this box,
            // not the YouTube one. One tap opens it with the cursor in it, and typing filters exactly as before.
            com.vidgrab.app.motion.SearchExpand.attachInline(root, searchEdit)
        } else {
            // Downloads page, like the reference: a plain title with two small icons (sort / filter and trash); the search box stays
            // where it was. Type filter and sorting live behind the sort icon.
            fun px(n: Int) = (n * dp).toInt()
            fun iconBtn(res: Int, desc: Int, on: () -> Unit) = ImageView(context).apply {
                setImageResource(res); setColorFilter(Ui.primaryText(context)); setPadding(px(10), px(10), px(10), px(10))
                contentDescription = context.getString(desc); setOnClickListener { on() }
            }
            hdrFilter = iconBtn(R.drawable.ic_filter, R.string.lib_sort) { showFilterMenu() }
            hdrTrash = iconBtn(R.drawable.ic_trash, R.string.lib_trash) { showTrash = !showTrash; render() }
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))
            for (b in listOf(hdrFilter, hdrTrash)) head.addView(b, LinearLayout.LayoutParams(px(46), px(46)))
            head.setPadding(0, px(8), px(8), 0)
            root.addView(head)
            root.addView(searchEdit, searchLp)
            com.vidgrab.app.motion.SearchExpand.attachInline(root, searchEdit)
        }
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
        }
        val defs = listOf(
            R.string.lib_all to null, R.string.lib_video to FileKind.VIDEO,
            R.string.lib_audio to FileKind.AUDIO, R.string.lib_images to FileKind.IMAGE,
            R.string.lib_other to FileKind.OTHER)
        if (!hub) defs.forEach { (res, kind) ->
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
        fun extraChip(onClick: () -> Unit) = Button(context).apply {
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            textSize = 13.5f; paint.isFakeBoldText = true
            setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
            stateListAnimator = null
            setOnClickListener { onClick() }
        }
        shortBtn = extraChip { shortsOnly = !shortsOnly; inPlaylists = false; openPlaylist = null; render() }
        favBtn = extraChip { favOnly = !favOnly; inPlaylists = false; openPlaylist = null; render() }
        plBtn = extraChip { inPlaylists = !inPlaylists; openPlaylist = null; if (inPlaylists) favOnly = false; render() }
        topicBtn = extraChip { sort = if (sort == Sort.TOPIC) Sort.NEWEST else Sort.TOPIC; inPlaylists = false; openPlaylist = null; render() }
        if (hub) {
            // Player tab: one row of six categories, each in one place only (Ahmed's Lark-style layout).
            // Round chips are plain lists, the tinted square ones open collections. Folders is the topic
            // classification he asked for: the app sorts the videos and songs into topic folders itself.
            val defsHub = listOf(
                Triple(HubView.VIDEO, R.string.hub_page_videos, 0), Triple(HubView.AUDIO, R.string.hub_songs, 0),
                Triple(HubView.PICTURES, R.string.hub_pictures, 0xFFD9A441.toInt()),
                Triple(HubView.FAVS, R.string.lib_favorites, 0xFFE0708A.toInt()),
                Triple(HubView.PLAYLISTS, R.string.lib_playlists, 0xFF58B8AC.toInt()),
                Triple(HubView.TOPICS, R.string.hub_folders, 0xFFA48BE0.toInt()),
                Triple(HubView.ARTISTS, R.string.hub_artists, 0xFFE58C6A.toInt()),
                Triple(HubView.ALBUMS, R.string.hub_albums, 0xFF6AA8E5.toInt()))
            for ((v, res, accent) in defsHub) {
                val b = extraChip { hubView = v; openKey = null; openPlaylist = null; render() }
                b.text = context.getString(res)
                hubChips += Triple(b, v, accent)
                bar.addView(b, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * dp).toInt() })
                if (v == HubView.VIDEO) bar.addView(View(context).apply {
                    setBackgroundColor(context.getColor(R.color.card_stroke))
                }, LinearLayout.LayoutParams((1.5f * dp).toInt().coerceAtLeast(1), (26 * dp).toInt()).apply {
                    gravity = Gravity.CENTER_VERTICAL; marginEnd = (8 * dp).toInt()
                })
            }
        }
        typeBar = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(bar)
        }
        if (!hub) {
            // Downloads tab: one list. The running rows sit above the files in the same scroller, so the old
            // Running/Completed pills are not built at all (hiding them left the row's state behind).
            runningBox.apply {
                setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (4 * dp).toInt())
                addView(GlassDialog.button(context, context.getString(R.string.dl_pause_all), false, R.drawable.ic_pause) {
                    // One tap pauses everything that runs; when all are already paused it resumes them.
                    val act = ProgressBus.items.value.filter { !it.queued }
                    val pauseThem = act.any { !it.paused }
                    for (it2 in act) if (it2.paused == pauseThem) continue else context.startService(Intent(context, DownloadService::class.java)
                        .setAction(DownloadService.ACTION_TOGGLE_PAUSE).putExtra(DownloadService.EXTRA_JOB_ID, it2.id))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (4 * dp).toInt() })
                addView(runningRows)
                addView(GlassDialog.button(context, context.getString(R.string.dl_cancel_all), false, R.drawable.ic_close) {
                    context.startService(Intent(context, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * dp).toInt() })
            }
            root.addView(runningBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (hub) root.addView(typeBar)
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
        sortBtn = toolBtn {
            val labels = listOf(R.string.sort_newest, R.string.sort_name, R.string.sort_size, R.string.sort_type, R.string.sort_oldest)
            GlassMenu.show(context, context.getString(R.string.lib_sort), labels.mapIndexed { i, r ->
                GlassMenu.Entry(R.drawable.ic_order, context.getString(r), false, Sort.values()[i] == sort) { sort = Sort.values()[i]; render() }
            })
        }
        trashBtn = toolBtn { showTrash = !showTrash; render() }
        emptyTrashBtn = toolBtn { confirmEmptyTrash() }
        emptyTrashBtn.text = context.getString(R.string.lib_empty_trash)
        // Sort, trash and type chips are not shown on the Downloads page any more; only "Empty trash" appears, inside the trash view.
        if (!hub) root.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((16 * dp).toInt(), 0, (12 * dp).toInt(), (4 * dp).toInt())
            addView(emptyTrashBtn)
        })
        // Selection bar: a solid dark panel with gold action buttons, clearly different from the glass top bar.
        selBar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            // The panel is a surface, not an accent: Ui.ink is the colour that reads ON a gold button, and in the sky
            // theme it is near-white, which is what turned this panel into a white card with white labels on it.
            background = GradientDrawable().apply {
                cornerRadius = 22 * dp; setColor(Ui.deepBg(context)); setStroke((1.5f * dp).toInt().coerceAtLeast(1), Ui.goldTop(context))
            }
            elevation = 10 * dp
            visibility = View.GONE
        }
        selCount.apply { textSize = 17f; paint.isFakeBoldText = true; setTextColor(Ui.strongText(context)) }
        fun selBtn(text: Int, danger: Boolean = false, onClick: () -> Unit): Button = Button(context).apply {
            this.text = context.getString(text); isAllCaps = false; maxLines = 1
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = (44 * dp).toInt()
            textSize = 13f; paint.isFakeBoldText = true; isSingleLine = true
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            setPadding((4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt())
            stateListAnimator = null
            // No shadow. With one, the row below drew its shadow over the row above and clipped its bottom edge,
            // which is what he photographed as one button "riding up" over the others.
            elevation = 0f
            translationZ = 0f
            // The label colour is chosen against the button's own fill, never against the panel behind it, and it is
            // measured rather than assumed: in a theme whose accent is light, the ink colour all but disappears on it.
            val fill = Ui.goldTop(context)
            setTextColor(if (danger) Ui.strongText(context) else readableOn(fill))
            background = GradientDrawable().apply {
                cornerRadius = 16 * dp
                if (danger) setColor(0xFFC4564A.toInt())
                else { colors = intArrayOf(Ui.goldTop(context), Ui.goldDeep(context)); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
            }
            setOnClickListener { onClick() }
        }
        val btnAll = selBtn(R.string.sel_all) {
            val all = shownNow.map { it.uri.toString() }
            if (selected.containsAll(all)) selected.clear() else selected.addAll(all)
            rowRefs.forEach { (k, f) -> f(k in selected) }
            updateSelCount()
        }
        selRestoreOrTrash = selBtn(R.string.lib_delete, danger = false) { moveSelected() }
        selDeleteForever = selBtn(R.string.lib_delete_forever, danger = true) { deleteSelectedForever() }
        selShare = selBtn(R.string.menu_share) { shareSelected() }
        selExport = selBtn(R.string.export_do) { exportSelectedNow() }.apply { visibility = View.GONE }
        selAddPl = selBtn(R.string.pl_add_to) { addSelectedToPlaylist() }
        val selQueue = selBtn(R.string.queue_add) { addSelectedToQueue() }
        selFav = selBtn(R.string.fav_add) { addSelectedToFavorites() }
        val btnCancel = selBtn(android.R.string.cancel) { selecting = false; exportMode = false; selected.clear(); render() }.apply {
            setTextColor(Ui.strongText(context))
            background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(0x00000000); setStroke((1.5f * dp).toInt().coerceAtLeast(1), Ui.goldTop(context)) }
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            minimumHeight = (38 * dp).toInt()
        }
        val selTop = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        selTop.addView(selCount, LinearLayout.LayoutParams(0, -2, 1f))
        selTop.addView(btnCancel, LinearLayout.LayoutParams(-2, -2))
        selBar.addView(selTop, LinearLayout.LayoutParams(-1, -2))
        // Two actions to a line. Five buttons across a phone left every label fighting for the same pixels and the
        // last one running past the card, which is the clipped "Add to favorite" in his screenshot. A pair per line
        // gives each label twice the width, and the same code lays out whichever actions are visible in this state.
        fun actionRow(buttons: List<Button>) = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            // A fixed height plus a little air: the buttons cannot grow into the row above, and the rows cannot touch
            // even if a theme's text metrics make one taller than the rest.
            setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
            for ((i, b) in buttons.withIndex()) {
                addView(b, LinearLayout.LayoutParams(0, (48 * dp).toInt(), 1f).apply {
                    if (i < buttons.size - 1) marginEnd = (8 * dp).toInt()
                })
            }
        }
        val selActions = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(actionRow(listOf(btnAll, selShare)))
            // selExport is GONE except in export mode, and a GONE child takes no space in the row.
            addView(actionRow(listOf(selRestoreOrTrash, selDeleteForever, selExport)))
        }
        selBar.addView(selActions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
        selMore = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(actionRow(listOf(selQueue, selAddPl)))
            addView(actionRow(listOf(selFav)))
        }
        selBar.addView(selMore, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
        selHide = selBtn(R.string.lib_hide) { hideSelected() }.apply { visibility = View.GONE }
        selBar.addView(selHide, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
        selRemovePl = selBtn(R.string.pl_remove) { removeSelectedFromPlaylist() }.apply { visibility = View.GONE }
        selBar.addView(selRemovePl, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt(); marginEnd = (6 * dp).toInt() })
        root.addView(selBar, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        })
        empty.apply {
            text = context.getString(R.string.lib_empty)
            gravity = Gravity.CENTER
            setPadding((24 * dp).toInt(), (40 * dp).toInt(), (24 * dp).toInt(), 0)
            visibility = View.GONE
        }
        root.addView(empty)
        if (hub) buildProgressCard(dp)
        // Player tab: a horizontal finger swipe on the page moves to the neighbouring page.
        val scroller: ScrollView = if (hub) SwipeScroll(context, dp, { d -> goPage(d) }, { d -> hubHasNeighbor(d) }) { if (pendIdx < pendFiles.size) addMoreRows() }
            else SwipeScroll(context, dp, { }, { false }) { if (pendIdx < pendFiles.size) addMoreRows() }
        listScroller = scroller
        // Pull to refresh: a real MediaStore rescan and a fresh query, not a redraw of the list already held. A file
        // downloaded by another app does not appear until the media database is asked again, which is exactly the case
        // he reported.
        (scroller as? SwipeScroll)?.onPull = { pullToRefresh() }
        // One scroll for both: the running rows sit above the files, so there is no mode to switch between.
        // A ScrollView takes exactly one direct child, so both go into one column and the column goes into the scroll.
        root.removeView(runningBox)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        // The pull has its own line at the very top of the list, so the gesture answers where the finger was. It is the
        // same bar the download rows use, sweeping while the rescan runs, and it takes no room when nothing is pulled.
        val pullRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, (10 * dp).toInt(), 0, (8 * dp).toInt())
        }
        val pullBarView = GlowProgress(context).apply { setIndeterminate(true) }
        pullBar = pullBarView
        pullRow.addView(pullBarView, LinearLayout.LayoutParams((120 * dp).toInt(), (10 * dp).toInt()))
        pullRow.addView(TextView(context).apply {
            text = context.getString(R.string.lib_refreshing); textSize = 12.5f
            setTextColor(Ui.secondaryText(context)); setPadding((10 * dp).toInt(), 0, 0, 0)
        })
        pullIndicator = pullRow
        column.addView(pullRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(runningBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroller.addView(column, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (!hub) ui.postDelayed(runningPoll, 1000)
        render()
    }

    /** For tests and previews. */
    fun setItems(list: List<LibItem>) { items = list; loading = false; render() }

    private var refreshGen = 0

    /** Reads the file list off the main thread (the MediaStore query was blocking the UI), then redraws once.
     *  A page that is not on screen only stores the new list; it is drawn when its tab opens (which calls refresh again). */
    /** One pull: ask the media database to rescan, then query again, and say so while it runs and if it fails. */
    private fun pullToRefresh() {
        if (pullBusy) return
        pullBusy = true
        val label = context.getString(R.string.lib_refreshing)
        // The line at the top of the list is the answer to the gesture; the toast stays only for the empty list, where
        // there is no list to put it on top of.
        pullIndicator?.visibility = View.VISIBLE
        pullBar?.setIndeterminate(true)
        if (empty.visibility == View.VISIBLE) { empty.text = label; }
        Thread {
            var failed = false
            try {
                android.media.MediaScannerConnection.scanFile(
                    context.applicationContext, arrayOf(android.os.Environment.getExternalStorageDirectory().absolutePath), null, null)
                Thread.sleep(400)
            } catch (_: Throwable) { failed = true }
            ui.post {
                pullBusy = false
                pullIndicator?.visibility = View.GONE
                if (empty.visibility == View.VISIBLE) empty.text = context.getString(R.string.lib_empty)
                try { refresh() } catch (_: Throwable) { failed = true }
                if (failed) {
                    // Never leave the old list looking like a fresh one.
                    Toast.makeText(context.applicationContext, context.getString(R.string.lib_refresh_failed), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(context.applicationContext, context.getString(R.string.lib_refreshed), Toast.LENGTH_SHORT).show()
                }
            }
        }.apply { isDaemon = true; name = "pull-refresh"; start() }
    }

    fun refresh() {
        if (!hub && root.isShown) applySeg()
        val gen = ++refreshGen
        loading = true
        Thread {
            val its = try { query(context, withDevice = hub) } catch (_: Exception) { emptyList() }
            val tr = if (hub) emptyList() else try { query(context, trash = true) } catch (_: Exception) { emptyList() }
            // Housekeeping moved out of the redraw: the note store, and the listing of the folder picked in Settings
            // for leftover .part copies. Both are disk work and both used to run on the main thread on every redraw,
            // so they run here once, on this thread, before the list is handed to the screen.
            try { FileNotes.prune(context, (its + tr).map { it.name }.toSet()) } catch (_: Throwable) {}
            if (!hub) try { CopyFile.cleanPartials(context) } catch (_: Throwable) {}
            ui.post {
                if (gen != refreshGen) return@post
                items = its; trashItems = tr; loading = false
                if (root.isShown) render()
            }
        }.start()
    }

    private fun kindLabel(k: FileKind) = context.getString(when (k) {
        FileKind.VIDEO -> R.string.lib_video
        FileKind.AUDIO -> R.string.lib_audio
        FileKind.IMAGE -> R.string.lib_images
        FileKind.OTHER -> R.string.lib_other
    })

    private fun styleChip(b: Button, on: Boolean, dp: Float) {
        b.alpha = 1f
        b.background = GradientDrawable().apply {
            cornerRadius = 20 * dp
            if (on) { colors = intArrayOf(Ui.goldTop(context), Ui.goldDeep(context)); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
            else { setColor(context.getColor(R.color.card_fill)); setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke)) }
        }
        b.setTextColor(if (on) Ui.ink(context) else Ui.primaryText(context))
    }

    /** Player tab page chips: one plain pill style, the open page filled. Videos carries a small play icon. */
    private fun styleHubChip(b: Button, on: Boolean, dp: Float, video: Boolean) {
        b.alpha = 1f
        b.textSize = 15f
        b.background = GradientDrawable().apply {
            cornerRadius = 26 * dp
            if (on) { colors = intArrayOf(Ui.goldTop(context), Ui.goldDeep(context)); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
            else setColor(context.getColor(R.color.card_fill))
        }
        b.setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
        val fg = if (on) Ui.ink(context) else Ui.primaryText(context)
        b.setTextColor(fg)
        if (video) {
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_play, 0, 0, 0)
            b.compoundDrawablePadding = (8 * dp).toInt()
            b.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(fg)
        }
    }

    /** Swipe to the neighbouring Player page: [dir] 1 = swiped left (next chip), -1 = swiped right (previous). */
    private fun goPage(dir: Int) {
        if (!hub || selecting) return
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val step = if (rtl) -dir else dir
        val i = hubChips.indexOfFirst { it.second == hubView }
        if (i < 0) return
        val n = (i + step).coerceIn(0, hubChips.size - 1)
        if (n == i) return
        if (swiping) return
        swiping = true
        val d = context.resources.displayMetrics.density
        // Slide the old page out first, then draw the new one and slide it in; the heavy drawing happens
        // while the list is invisible, so the motion itself stays light.
        list.animate().cancel()
        list.animate().translationX(-dir * 56 * d).alpha(0f).setDuration(90).withEndAction {
            hubView = hubChips[n].second
            openKey = null; openPlaylist = null
            listScroller?.scrollTo(0, 0)
            render()
            list.translationX = dir * 56 * d
            list.animate().translationX(0f).alpha(1f).setDuration(150)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction { swiping = false }.start()
        }.start()
    }
    private var swiping = false

    /** Whether a horizontal hub swipe in [dir] can still move to another section; false at the edges,
     *  where the drag belongs to the outer main-tab pager instead. */
    fun hubHasNeighbor(dir: Int): Boolean {
        if (!hub || selecting) return false
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val step = if (rtl) -dir else dir
        val i = hubChips.indexOfFirst { it.second == hubView }
        return i >= 0 && (i + step) in 0 until hubChips.size
    }

    fun hubCanSwipe(dir: Int): Boolean {
        if (!hub || selecting || swiping) return false
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val step = if (rtl) -dir else dir
        val i = hubChips.indexOfFirst { it.second == hubView }
        if (i < 0) return false
        return (i + step) in 0 until hubChips.size
    }

    /** Large glass button for the Player tab pages. [wide] = icon beside the text across the page; otherwise a
     *  taller card meant to sit next to a second one (weight 1 each). */
    private fun glassButton(dp: Float, icon: Int, title: Int, subtitle: Int, wide: Boolean, onClick: (() -> Unit)?): View {
        fun px(n: Int) = (n * dp).toInt()
        // Import and Export are short rectangles: icon and title on one line, same width as before.
        val compact = true
        val row = LinearLayout(context).apply {
            orientation = if (wide || compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (wide || compact) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            isClickable = true; isFocusable = true
            if (compact) setPadding(px(12), px(8), px(12), px(8)) else setPadding(px(16), px(16), px(if (wide) 20 else 16), px(16))
            background = GradientDrawable().apply {
                cornerRadius = (if (compact) 14 else 28) * dp
                colors = intArrayOf(Ui.stroke(context), Ui.faint(context)); orientation = GradientDrawable.Orientation.LEFT_RIGHT
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), Ui.alpha(Ui.goldLight(context), 0x88))
            }
            elevation = 4 * dp
            setOnClickListener { onClick?.invoke() }
        }
        val circle = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                colors = intArrayOf(Ui.goldLight(context), Ui.goldDeep(context)); orientation = GradientDrawable.Orientation.LEFT_RIGHT
            }
        }
        circle.addView(ImageView(context).apply {
            setImageResource(icon); setColorFilter(Ui.ink(context))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(px(if (compact) 18 else 28), px(if (compact) 18 else 28), Gravity.CENTER))
        row.addView(circle, LinearLayout.LayoutParams(px(if (compact) 32 else 56), px(if (compact) 32 else 56)))
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (wide) Gravity.START else Gravity.CENTER_HORIZONTAL
        }
        col.addView(TextView(context).apply {
            text = context.getString(title); textSize = if (compact) 14f else 18f; paint.isFakeBoldText = true
            if (compact) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            setTextColor(Ui.primaryText(context)); gravity = if (wide || compact) Gravity.START else Gravity.CENTER
        })
        if (!compact) col.addView(TextView(context).apply {
            text = context.getString(subtitle); textSize = 12.5f
            setTextColor(Ui.secondaryText(context)); gravity = if (wide) Gravity.START else Gravity.CENTER
        })
        if (compact) row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(10) })
        else if (wide) row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(16) })
        else row.addView(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        return row
    }

    /** Import and Export side by side, at the top of the Videos and Songs pages. */
    private fun importExportRow(dp: Float, kindVideo: Boolean): View {
        fun px(n: Int) = (n * dp).toInt()
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val imp = glassButton(dp, R.drawable.ic_inbox,
            if (kindVideo) R.string.import_videos else R.string.import_songs,
            if (kindVideo) R.string.import_videos_sub else R.string.import_songs_sub, false) {
            if (kindVideo) onImportVideo?.invoke() else onImportAudio?.invoke()
        }
        val exp = glassButton(dp, R.drawable.ic_send,
            if (kindVideo) R.string.export_videos else R.string.export_songs,
            if (kindVideo) R.string.export_videos_sub else R.string.export_songs_sub, false) {
            beginExport(if (kindVideo) FileKind.VIDEO else FileKind.AUDIO)
        }
        row.addView(imp, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(5) })
        row.addView(exp, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(5) })
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(10), px(16), px(6)) }
        return row
    }

    /** Export button: switch the page into selection mode. Tap files or Select all, then Export. */
    private fun beginExport(kind: FileKind) {
        if (items.none { it.kind == kind }) { Toast.makeText(context, R.string.export_none, Toast.LENGTH_SHORT).show(); return }
        selecting = true; exportMode = true; selected.clear()
        render()
        Toast.makeText(context, R.string.export_pick_hint, Toast.LENGTH_LONG).show()
    }

    private fun exportSelectedNow() {
        val byUri = items.associateBy { it.uri.toString() }
        val chosen = selected.mapNotNull { byUri[it] }
        if (chosen.isEmpty()) { Toast.makeText(context, R.string.export_pick_hint, Toast.LENGTH_SHORT).show(); return }
        selecting = false; exportMode = false; selected.clear()
        render()
        onExportItems?.invoke(chosen)
    }

    /** Progress card of a long import or export, with a large Stop button. */
    private fun buildProgressCard(dp: Float) {
        fun px(n: Int) = (n * dp).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(14), px(18), px(14))
            background = GradientDrawable().apply {
                cornerRadius = 26 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), Ui.alpha(Ui.goldLight(context), 0x88))
            }
            visibility = View.GONE
        }
        val t = TextView(context).apply { textSize = 16f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(context)) }
        val d = TextView(context).apply {
            textSize = 12.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setTextColor(Ui.secondaryText(context))
        }
        val bar = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.goldTop(context))
        }
        card.addView(t); card.addView(d, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2) })
        card.addView(bar, LinearLayout.LayoutParams(-1, px(10)).apply { topMargin = px(10) })
        card.addView(GlassDialog.button(context, context.getString(R.string.op_stop), false, R.drawable.ic_close) { onCancelOp?.invoke() },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(12); gravity = Gravity.CENTER_HORIZONTAL })
        root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(6), px(16), px(2)) })
        opCard = card; opTitle = t; opDetail = d; opBar = bar
    }

    /** Shown while an import or export runs: [fraction] 0..1. Call on the main thread. */
    fun showProgress(title: String, detail: String, fraction: Float) {
        opCard?.visibility = View.VISIBLE
        opTitle?.text = title; opDetail?.text = detail
        opBar?.progress = (fraction.coerceIn(0f, 1f) * 1000).toInt()
    }

    fun hideProgress() { opCard?.visibility = View.GONE }

    /** One card of the Player tab (playlist, folder, artist or album): artwork, name, count and two previews. */
    private fun mediaCard(dp: Float, sub: Int, title: String, count: Int, files: List<LibItem>, fallbackTile: Int,
                          onLong: (() -> Unit)?, onClick: () -> Unit): View {
        fun px(n: Int) = (n * dp).toInt()
        val card = MaterialCardView(context).apply {
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(6), px(16), px(6)) }
            setOnClickListener { onClick() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(12), px(14), px(12))
        }
        val tile = FrameLayout(context).apply { setBackgroundResource(fallbackTile); clipToOutline = true }
        tile.addView(ImageView(context).apply { setImageResource(R.drawable.ic_note); setColorFilter(Ui.ink(context)) },
            FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER))
        val first = files.firstOrNull()
        if (first != null) loadArt(tile) {
            val bmp = try {
                when (first.kind) {
                    FileKind.AUDIO -> Covers.loadCover(context, first.uri, first.name, 240)
                    FileKind.VIDEO, FileKind.IMAGE -> context.contentResolver.loadThumbnail(first.uri, android.util.Size(240, 240), null)
                    else -> null
                }
            } catch (_: Exception) { null }
            if (bmp != null) ui.post {
                tile.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bmp) },
                    FrameLayout.LayoutParams(-1, -1))
            }
        }
        row.addView(tile, LinearLayout.LayoutParams(px(104), px(104)))
        val tx = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(context).apply {
            text = title; textSize = 18f; paint.isFakeBoldText = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.primaryText(context))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(context).apply { text = count.toString(); textSize = 13f; setTextColor(sub) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
        tx.addView(head)
        files.take(2).forEach { s ->
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            line.addView(ImageView(context).apply { setImageResource(R.drawable.ic_note); setColorFilter(sub); alpha = 0.8f },
                LinearLayout.LayoutParams(px(16), px(16)))
            line.addView(TextView(context).apply {
                text = s.name; textSize = 13f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(sub)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
            tx.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(14) })
        card.addView(row)
        return card
    }

    /** Trash, Favorites, Playlists and Topics: a squarer, colour-tinted glass shape so they read apart from the round filter chips. */
    private fun styleSpecial(b: Button, on: Boolean, dp: Float, accent: Int) {
        b.alpha = 1f
        b.background = GradientDrawable().apply {
            cornerRadius = 10 * dp
            if (on) { setColor(accent) } else { setColor((accent and 0x00FFFFFF) or 0x26000000) }
            setStroke((1.5f * dp).toInt().coerceAtLeast(1), accent)
        }
        b.setTextColor(if (on) Ui.ink(context) else accent)
    }

    private fun render() {
        rowRefs.clear(); pendFiles = emptyList(); pendIdx = 0; pendGrid = false; pendFlat = false
        renderGen++
        val dp = context.resources.displayMetrics.density
        val primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0)
        val sub = MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
        if (hub) { renderHub(dp, sub, primary); return }
        // Nothing on screen yet and the folder has not answered: the page shows the shape of a list, not the "no files"
        // line that used to sit there until the query came back.
        val firstLoad = loading && items.isEmpty()
        // One walk over the files feeds every count on this page and both "still exists" sets. Each of these used to
        // be its own full pass (five of them), and they ran again on every redraw - including every keystroke in the
        // search box.
        val favSet = Favs.all(context)
        var cVideo = 0; var cAudio = 0; var cImage = 0; var cOther = 0; var cShort = 0; var cFav = 0
        val existing = HashSet<String>((items.size + trashItems.size) * 2 + 8)
        val alive = HashSet<String>((items.size + trashItems.size) * 2 + 8)
        for (item in items) {
            when (item.kind) {
                FileKind.VIDEO -> { cVideo++; if (VideoMeta.peek(context, item)) cShort++ }
                FileKind.AUDIO -> cAudio++
                FileKind.IMAGE -> cImage++
                else -> cOther++
            }
            val u = item.uri.toString()
            existing.add(u)
            if (u in favSet) cFav++
            alive.add(keyOf(item))
        }
        for (item in trashItems) {
            existing.add(item.uri.toString()); alive.add(keyOf(item))
        }
        chips.forEach { (b, k) ->
            val base = context.getString(when (k) {
                null -> R.string.lib_all; FileKind.VIDEO -> R.string.lib_video
                FileKind.AUDIO -> R.string.lib_audio; FileKind.IMAGE -> R.string.lib_images
                FileKind.OTHER -> R.string.lib_other })
            val n = when (k) {
                null -> items.size; FileKind.VIDEO -> cVideo
                FileKind.AUDIO -> cAudio; FileKind.IMAGE -> cImage; else -> cOther
            }
            b.text = if (firstLoad) base else "$base $n"
            styleChip(b, k == filter && !inPlaylists, dp)
        }
        shortBtn.text = context.getString(R.string.lib_shorts) + " " + cShort
        styleChip(shortBtn, shortsOnly && !inPlaylists, dp)
        favBtn.text = "\u2605 " + context.getString(R.string.lib_favorites) + " " + cFav
        styleSpecial(favBtn, favOnly && !inPlaylists, dp, 0xFFE0A84A.toInt())
        plBtn.text = context.getString(R.string.lib_playlists) + " " + Playlists.count(context)
        styleSpecial(plBtn, inPlaylists, dp, 0xFF58B8AC.toInt())
        topicBtn.text = "# " + context.getString(R.string.topics_title)
        styleSpecial(topicBtn, sort == Sort.TOPIC && !inPlaylists, dp, 0xFFA48BE0.toInt())
        typeBar.visibility = if (showTrash || showingRunning()) View.GONE else View.VISIBLE
        hdrTrash.setColorFilter(if (showTrash) 0xFFD9695C.toInt() else Ui.primaryText(context))
        hdrFilter.setColorFilter(if (filter != null || sort != Sort.NEWEST || sortRev) Ui.gold(context) else Ui.primaryText(context))
        emptyTrashBtn.visibility = if (showTrash && trashItems.isNotEmpty()) View.VISIBLE else View.GONE
        sortBtn.text = context.getString(R.string.lib_sort) + ": " + context.getString(when (sort) {
            Sort.NEWEST -> R.string.sort_newest; Sort.OLDEST -> R.string.sort_oldest
            Sort.NAME -> R.string.sort_name; Sort.SIZE -> R.string.sort_size; Sort.TYPE -> R.string.sort_type
            Sort.ARTIST -> R.string.sort_artist; Sort.ALBUM -> R.string.sort_album; Sort.TOPIC -> R.string.sort_topic })
        trashBtn.text = if (showTrash) context.getString(R.string.lib_back)
            else context.getString(R.string.lib_trash) + " " + trashItems.size
        styleSpecial(trashBtn, showTrash, dp, 0xFFD9695C.toInt())
        // Forget selected files that no longer exist (deleted or moved). The set comes from the single pass above.
        selected.retainAll(existing)
        selBar.visibility = if (selecting) View.VISIBLE else View.GONE
        updateSelCount()
        selRestoreOrTrash.text = context.getString(if (showTrash) R.string.lib_restore else R.string.lib_delete)
        selDeleteForever.visibility = if (showTrash) View.VISIBLE else View.GONE
        selMore.visibility = if (showTrash) View.GONE else View.VISIBLE
        selRemovePl.visibility = View.GONE
        // "Remove from list" belongs to this tab alone: it hides a file from the list and never deletes it.
        selHide.visibility = if (!showTrash && !inPlaylists && !hub) View.VISIBLE else View.GONE
        if (inPlaylists && !showTrash) { renderPlaylists(dp, sub, primary); return }
        val favs = if (favOnly) favSet else emptySet()
        if (shortsOnly && !showTrash && !shortsLoading) {
            val vids = items.filter { it.kind == FileKind.VIDEO && !VideoMeta.cached(it) }
            if (vids.isNotEmpty()) {
                shortsLoading = true
                Thread { vids.forEach { VideoMeta.get(context, it) }; ui.post { shortsLoading = false; render() } }.start()
            }
        }
        // One pass instead of four: the type filter, favourites, shorts, the search word and the hidden keys are all
        // decided in a single walk over the files.
        val source = (if (showTrash) trashItems else items).filter { item ->
            (showTrash || filter == null || item.kind == filter) &&
                (showTrash || !favOnly || item.uri.toString() in favs) &&
                (showTrash || !shortsOnly || (item.kind == FileKind.VIDEO && VideoMeta.peek(context, item)))
        }
        // Keys whose file is gone are dropped here, so a hidden entry can never outlive its file.
        if (hiddenKeys.isNotEmpty()) {
            if (hiddenKeys.retainAll(alive)) saveHidden()
        }
        // FileNotes.prune and CopyFile.cleanPartials used to run here, on the main thread, on every redraw: one walks
        // the note store, the other lists the folder picked in Settings through the system document provider. They are
        // disk housekeeping, so they run once per read now, on the reading thread (see refresh()).
        val word = query
        val shown = sorted(source.filter { item ->
            (word.isEmpty() || item.name.contains(word, ignoreCase = true)) && keyOf(item) !in hiddenKeys
        }, sort, sortRev)
        shownNow = shown
        list.removeAllViews()
        // Downloads that failed or were cancelled stay at the top of this same list, with their reason and a Retry.
        if (!showTrash && query.isEmpty()) for (r in EndedJobs.problems()) list.addView(problemRow(r, dp),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * dp).toInt() })
        empty.text = context.getString(if (showTrash) R.string.lib_trash_empty else if (favOnly) R.string.lib_fav_empty else if (shortsOnly) R.string.lib_shorts_empty else R.string.lib_empty)
        empty.visibility = if (!firstLoad && shown.isEmpty() && ProgressBus.items.value.isEmpty()) View.VISIBLE else View.GONE
        // First read still running: placeholder rows instead of an empty page. Everything below would draw nothing.
        if (firstLoad && !showTrash) { addSkeletonRows(dp); return }
        if (sort == Sort.TOPIC && !showTrash) { renderTopics(shown, dp, sub, primary); return }
        if ((sort == Sort.ARTIST || sort == Sort.ALBUM) && !showTrash) { renderGrouped(shown, dp, sub, primary); return }
        // Rows are added a screenful at a time and more as the list is scrolled, so hundreds of files do not all build at once.
        addRowsChunked(shown, dp, sub)
    }

    private lateinit var hdrFilter: ImageView
    private lateinit var hdrTrash: ImageView

    /** The filter icon's dialog: small type buttons (three per row, no counts), then large sort buttons that flip direction when pressed again. */
    private fun showFilterMenu() {
        val dp = context.resources.displayMetrics.density
        val parts = GlassDialog.build(context, context.getString(R.string.lib_sort), null, null, null,
            context.getString(android.R.string.ok), null, negativeIcon = R.drawable.ic_check)
        val body = parts.body
        val kinds = listOf(R.string.lib_all to null, R.string.lib_video to FileKind.VIDEO, R.string.lib_audio to FileKind.AUDIO,
            R.string.lib_images to FileKind.IMAGE, R.string.lib_other to FileKind.OTHER)
        val kindBtns = ArrayList<Pair<Button, FileKind?>>()
        val sortBtns = ArrayList<Triple<Button, Sort, Pair<Int, Int>>>()
        fun pill(text: String, tall: Boolean) = Button(context).apply {
            isAllCaps = false; minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            this.text = text; textSize = if (tall) 15f else 13f; paint.isFakeBoldText = true; stateListAnimator = null
            setPadding((8 * dp).toInt(), ((if (tall) 12 else 7) * dp).toInt(), (8 * dp).toInt(), ((if (tall) 12 else 7) * dp).toInt())
        }
        fun paint() {
            for ((bt, k) in kindBtns) styleChip(bt, filter == k, dp)
            for ((bt, so, labels) in sortBtns) {
                styleChip(bt, sort == so, dp)
                bt.text = context.getString(if (sort == so && sortRev) labels.second else labels.first)
            }
        }
        kinds.chunked(3).forEach { rowKinds ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, kv) in rowKinds.withIndex()) {
                val bt = pill(context.getString(kv.first), false).apply {
                    setOnClickListener { filter = kv.second; showTrash = false; paint(); render() }
                }
                kindBtns += bt to kv.second
                row.addView(bt, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = (6 * dp).toInt() })
            }
            // keep the last row's buttons the same width as the first row's
            for (j in rowKinds.size until 3) row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = (6 * dp).toInt() })
            body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * dp).toInt() })
        }
        body.addView(View(context), LinearLayout.LayoutParams(-1, (8 * dp).toInt()))
        val orders = listOf(
            Triple(Sort.NEWEST, R.string.sort_newest, R.string.sort_oldest),
            Triple(Sort.NAME, R.string.sort_name, R.string.sort_name_rev),
            Triple(Sort.SIZE, R.string.sort_size, R.string.sort_size_rev),
            Triple(Sort.TYPE, R.string.sort_type_audio, R.string.sort_type_video))
        for ((so, r1, r2) in orders) {
            val bt = pill("", true).apply {
                setOnClickListener {
                    if (sort == so) sortRev = !sortRev else { sort = so; sortRev = false }
                    paint(); render()
                }
            }
            sortBtns += Triple(bt, so, r1 to r2)
            body.addView(bt, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * dp).toInt() })
        }
        // The way back for Remove from list and Clear the list. Without this a hidden file could never be found again:
        // the undo bar lasts six seconds and nothing else lists what was hidden. The count and the names show here.
        if (hiddenKeys.isNotEmpty()) {
            val names = items.filter { keyOf(it) in hiddenKeys }.map { it.name }.ifEmpty { hiddenKeys.map { it.substringBefore("|") } }
            body.addView(View(context), LinearLayout.LayoutParams(-1, (10 * dp).toInt()))
            body.addView(TextView(context).apply {
                text = context.getString(R.string.lib_show_hidden, names.size)
                textSize = 14f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(context))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * dp).toInt() })
            if (names.isNotEmpty()) body.addView(TextView(context).apply {
                text = names.take(6).joinToString("\n") +
                    (if (names.size > 6) "\n" + context.getString(R.string.lib_show_hidden_more, names.size - 6) else "")
                textSize = 12f; setTextColor(Ui.subText(context))
                setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
            }, LinearLayout.LayoutParams(-1, -2))
            body.addView(pill(context.getString(R.string.lib_show_hidden_back), true).apply {
                setOnClickListener {
                    hiddenKeys.clear(); saveHidden()
                    parts.dialog.dismiss(); render()
                    Toast.makeText(context.applicationContext, context.getString(R.string.lib_hidden_restored), Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * dp).toInt() })
        }
        // Clear the list in one action. It clears the rows this tab keeps for downloads that ended (failed and
        // cancelled ones, and any note rows), and it says plainly that the files themselves are not touched.
        if (EndedJobs.all().isNotEmpty() || (!showTrash && shownNow.isNotEmpty())) {
            body.addView(View(context), LinearLayout.LayoutParams(-1, (4 * dp).toInt()))
            body.addView(pill(context.getString(R.string.dl_clear_list), true).apply {
                setOnClickListener {
                    // Clearing the list now clears the finished downloads too, not only the failed and cancelled rows:
                    // the files themselves stay on the phone, and the bar that appears puts them back.
                    val gone = if (showTrash) emptyList() else shownNow.toList()
                    for (it in gone) hiddenKeys.add(keyOf(it))
                    if (gone.isNotEmpty()) saveHidden()
                    EndedJobs.clear()
                    parts.dialog.dismiss()
                    render()
                    if (gone.isNotEmpty()) showUndoBar(gone)
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
            body.addView(TextView(context).apply {
                text = context.getString(R.string.dl_clear_list_note); textSize = 12f
                setTextColor(Ui.subText(context)); gravity = android.view.Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })
        }
        paint()
        parts.dialog.show()
    }

    private fun sectionHeader(title: String, count: Int, key: String, dp: Float, primary: Int): View =
        TextView(context).apply {
            val shut = key in collapsed
            text = (if (shut) "\u25B8  " else "\u25BE  ") + title + "  \u00b7  " + count
            textSize = 14.5f; paint.isFakeBoldText = true
            setTextColor(primary)
            setPadding((22 * dp).toInt(), (14 * dp).toInt(), (22 * dp).toInt(), (4 * dp).toInt())
            isClickable = true
            setOnClickListener { if (!collapsed.add(key)) collapsed.remove(key); render() }
        }

    /** Songs grouped under their artist (or album). Tags are read in the background; until then the file name decides. */
    private fun renderGrouped(shown: List<LibItem>, dp: Float, sub: Int, primary: Int) {
        val byArtist = sort == Sort.ARTIST
        val audio = shown.filter { it.kind == FileKind.AUDIO }
        val rest = shown.filter { it.kind != FileKind.AUDIO }
        if (!metaLoading && audio.any { !AudioMeta.cached(it) }) {
            metaLoading = true
            Thread {
                audio.forEach { AudioMeta.get(context, it) }
                ui.post { metaLoading = false; render() }
            }.start()
        }
        val unknown = context.getString(if (byArtist) R.string.grp_unknown_artist else R.string.grp_unknown_album)
        val groups = linkedMapOf<String, MutableList<LibItem>>()
        val titles = HashMap<String, String>()
        for (item in audio) {
            val t = AudioMeta.peek(item)
            val raw = (if (byArtist) t.artist else t.album)?.trim().orEmpty()
            val key = raw.lowercase()
            groups.getOrPut(key) { mutableListOf() }.add(item)
            if (raw.isNotEmpty() && key !in titles) titles[key] = raw
        }
        val order = groups.keys.sortedWith(compareBy<String> { it.isEmpty() }.thenBy { it })
        for (key in order) {
            val items = groups.getValue(key)
            val gk = (if (byArtist) "a:" else "b:") + key
            list.addView(sectionHeader(if (key.isEmpty()) unknown else titles.getValue(key), items.size, gk, dp, primary))
            if (gk !in collapsed) items.forEach { list.addView(rowFor(it, dp, sub)) }
        }
        if (rest.isNotEmpty()) {
            list.addView(sectionHeader(context.getString(R.string.grp_not_music), rest.size, "r:", dp, primary))
            if ("r:" !in collapsed) rest.forEach { list.addView(rowFor(it, dp, sub)) }
        }
    }

    /** Files grouped by topic on their own: every matched topic gets a section that opens to show its files; the rest go to "Other". */
    private fun renderTopics(shown: List<LibItem>, dp: Float, sub: Int, primary: Int) {
        val rules = OrganizeStore.rules(context)
        val topicOf = shown.associateWith { OrganizeStore.topicOf(context, it, rules) }
        val counts = topicOf.values.filterNotNull().groupingBy { it }.eachCount()
        val groups = linkedMapOf<String, MutableList<LibItem>>()
        val other = mutableListOf<LibItem>()
        for (item in shown) {
            val t = topicOf[item]
            val manual = OrganizeStore.manualTopic(context, item.name) != null
            if (t != null && (manual || (counts[t] ?: 0) >= 1)) groups.getOrPut(t) { mutableListOf() }.add(item) else other.add(item)
        }
        for (t in groups.keys.sortedByDescending { groups.getValue(it).size }) {
            val gk = "t:$t"
            list.addView(sectionHeader(t, groups.getValue(t).size, gk, dp, primary))
            if (gk !in collapsed) groups.getValue(t).forEach { list.addView(rowFor(it, dp, sub)) }
        }
        if (other.isNotEmpty()) {
            list.addView(sectionHeader(context.getString(R.string.grp_other), other.size, "t:", dp, primary))
            if ("t:" !in collapsed) other.forEach { list.addView(rowFor(it, dp, sub)) }
        }
    }

    private fun setTopic(item: LibItem) {
        val field = EditText(context).apply {
            hint = context.getString(R.string.topic_hint); setSingleLine()
            setText(OrganizeStore.manualTopic(context, item.name) ?: "")
            setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(context))
        }
        val parts = GlassDialog.build(context, context.getString(R.string.topic_set), context.getString(R.string.topic_set_msg),
            context.getString(android.R.string.ok), { OrganizeStore.setManualTopic(context, item.name, field.text.toString()); render() },
            context.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(field, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    // ---- playlists

    private fun newPlaylistDialog(then: ((String) -> Unit)? = null) {
        val field = EditText(context).apply {
            hint = context.getString(R.string.pl_name_hint); setSingleLine()
            setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(context))
        }
        val parts = GlassDialog.build(context, context.getString(R.string.pl_new), null,
            context.getString(android.R.string.ok), {
                val n = field.text.toString().trim()
                if (n.isEmpty() || !Playlists.create(context, n)) {
                    Toast.makeText(context, R.string.pl_name_taken, Toast.LENGTH_SHORT).show()
                } else { then?.invoke(n); render() }
            }, context.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(field, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    /** Selection bar: add every selected file to one playlist (existing or a new one). */
    /** Selection bar: put the selected songs in the queue right after the one playing now, or start playing them when nothing is playing. */
    private fun addSelectedToQueue() {
        val songs = shownNow.filter { it.kind == FileKind.AUDIO && it.uri.toString() in selected }
            .ifEmpty { selectedItems().filter { it.kind == FileKind.AUDIO } }
        queueSongs(songs)
        selecting = false; exportMode = false; selected.clear(); render()
    }

    private fun queueSongs(songs: List<LibItem>) {
        if (songs.isEmpty()) { Toast.makeText(context, R.string.export_pick_hint, Toast.LENGTH_SHORT).show(); return }
        val u = songs.map { it.uri.toString() }; val n = songs.map { it.name }
        if (PlaybackBridge.player != null && PlaybackBridge.kind == FileKind.AUDIO.name && PlaybackBridge.queueUris.isNotEmpty()) {
            // A song the queue already holds is put in again as a second copy, right after the one playing now, so it
            // plays next instead of staying wherever the shuffle left it. The toast says so instead of "already there".
            val r = PlaybackBridge.addToQueue(u, n)
            val msg = when {
                r.added <= 0 -> context.getString(R.string.queue_already)
                r.copies > 0 -> context.getString(R.string.queue_added_copy, r.added)
                else -> context.getString(R.string.queue_added, r.added)
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            return
        }
        // Nothing is playing: start these songs as the queue.
        context.startActivity(Intent(context, PlayerActivity::class.java)
            .setData(songs[0].uri)
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_URIS, ArrayList(u))
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_NAMES, ArrayList(n))
            .putExtra(PlayerActivity.EXTRA_QUEUE_INDEX, 0)
            .putExtra(PlayerActivity.EXTRA_KIND, FileKind.AUDIO.name)
            .putExtra(PlayerActivity.EXTRA_NAME, songs[0].name)
            .putExtra(PlayerActivity.EXTRA_MIME, songs[0].mime))
        Toast.makeText(context, context.getString(R.string.queue_started, songs.size), Toast.LENGTH_SHORT).show()
    }

    private fun addSelectedToPlaylist() {
        val files = selectedItems().filter { !showTrash }
        if (files.isEmpty()) { Toast.makeText(context, R.string.export_pick_hint, Toast.LENGTH_SHORT).show(); return }
        val uris = files.map { it.uri }
        fun done(name: String) {
            val n = Playlists.addMany(context, name, uris)
            Toast.makeText(context, if (n > 0) context.getString(R.string.pl_added, name) + " (" + n + ")"
                else context.getString(R.string.pl_already), Toast.LENGTH_SHORT).show()
            selecting = false; exportMode = false; selected.clear(); render()
        }
        val entries = Playlists.load(context).map { pl ->
            GlassMenu.Entry(R.drawable.ic_note, pl.name) { done(pl.name) }
        } + GlassMenu.Entry(R.drawable.ic_check, context.getString(R.string.pl_new)) {
            newPlaylistDialog { n -> done(n) }
        }
        GlassMenu.show(context, context.getString(R.string.pl_add_to), entries)
    }

    /** Selection bar, inside a playlist: take every selected song out of this playlist (the files stay on the phone). */
    private fun removeSelectedFromPlaylist() {
        val name = openPlaylist ?: return
        val files = selectedItems()
        if (files.isEmpty()) { Toast.makeText(context, R.string.export_pick_hint, Toast.LENGTH_SHORT).show(); return }
        val gone = files.map { it.uri.toString() }.toHashSet()
        val cur = Playlists.load(context).firstOrNull { it.name == name } ?: return
        Playlists.setOrder(context, name, cur.items.filter { it !in gone })
        Toast.makeText(context, context.getString(R.string.pl_removed_n, files.size), Toast.LENGTH_SHORT).show()
        selecting = false; exportMode = false; selected.clear(); render()
    }

    /** Selection bar: every selected file to Favourites. */
    private fun addSelectedToFavorites() {
        val files = selectedItems()
        if (files.isEmpty()) { Toast.makeText(context, R.string.export_pick_hint, Toast.LENGTH_SHORT).show(); return }
        Favs.addMany(context, files.map { it.uri })
        Toast.makeText(context, context.getString(R.string.fav_add) + " (" + files.size + ")", Toast.LENGTH_SHORT).show()
        selecting = false; exportMode = false; selected.clear(); render()
    }

    /** Selection bar: put every selected file into one topic (classification folder). */
    private fun setSelectedTopic() {
        val files = selectedItems()
        if (files.isEmpty()) { Toast.makeText(context, R.string.export_pick_hint, Toast.LENGTH_SHORT).show(); return }
        val field = EditText(context).apply {
            hint = context.getString(R.string.topic_hint); setSingleLine()
            setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(context))
        }
        val parts = GlassDialog.build(context, context.getString(R.string.topic_set), context.getString(R.string.topic_set_msg),
            context.getString(android.R.string.ok), {
                files.forEach { OrganizeStore.setManualTopic(context, it.name, field.text.toString()) }
                selecting = false; exportMode = false; selected.clear(); render()
            },
            context.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(field, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    private fun addToPlaylist(item: LibItem) {
        val all = Playlists.load(context)
        val entries = all.map { pl ->
            GlassMenu.Entry(R.drawable.ic_note, pl.name + (if (item.uri.toString() in pl.items) "  \u2713" else "")) {
                if (Playlists.add(context, pl.name, item.uri)) Toast.makeText(context, context.getString(R.string.pl_added, pl.name), Toast.LENGTH_SHORT).show()
                else Toast.makeText(context, R.string.pl_already, Toast.LENGTH_SHORT).show()
                render()
            }
        } + GlassMenu.Entry(R.drawable.ic_check, context.getString(R.string.pl_new)) {
            newPlaylistDialog { n -> Playlists.add(context, n, item.uri); Toast.makeText(context, context.getString(R.string.pl_added, n), Toast.LENGTH_SHORT).show() }
        }
        GlassMenu.show(context, context.getString(R.string.pl_add_to), entries)
    }

    // ---- Player tab (hub)

    /** Back press inside the Player tab: close an opened artist, album, topic or playlist first. */
    fun onBack(): Boolean {
        if (!hub) return false
        if (openKey != null || (hubView == HubView.PLAYLISTS && openPlaylist != null)) {
            openKey = null; openPlaylist = null; render(); return true
        }
        return false
    }

    /** One group of the hub (an artist, an album or a topic): [key] is lower-case, empty = the "unknown" group. */
    private class Group(val key: String, val title: String, val files: List<LibItem>)

    private fun renderHub(dp: Float, sub: Int, primary: Int) {
        fun px(n: Int) = (n * dp).toInt()
        val q = query
        val base = items.filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
        val favs = Favs.all(context)
        val audio = base.filter { it.kind == FileKind.AUDIO }
        val video = base.filter { it.kind == FileKind.VIDEO }
        // Chips: round for plain lists (Videos, Songs), tinted squares for collections.
        for ((b, v, _) in hubChips) styleHubChip(b, v == hubView, dp, v == HubView.VIDEO)
        hubSortBtn?.visibility = if (hubView == HubView.AUDIO || hubView == HubView.VIDEO) View.VISIBLE else View.GONE
        hubChips.firstOrNull { it.second == hubView }?.first?.let { cur ->
            (typeBar as? HorizontalScrollView)?.post {
                (typeBar as HorizontalScrollView).smoothScrollTo((cur.left - 24 * dp).toInt().coerceAtLeast(0), 0)
            }
        }
        val existing = (items + trashItems).map { it.uri.toString() }.toSet()
        selected.retainAll(existing)
        selBar.visibility = if (selecting) View.VISIBLE else View.GONE
        updateSelCount()
        selRestoreOrTrash.text = context.getString(R.string.lib_delete)
        selDeleteForever.visibility = View.GONE
        val ex = exportMode && selecting
        selShare.visibility = if (ex) View.GONE else View.VISIBLE
        selRestoreOrTrash.visibility = if (ex) View.GONE else View.VISIBLE
        selExport.visibility = if (ex) View.VISIBLE else View.GONE
        selMore.visibility = if (ex) View.GONE else View.VISIBLE
        selRemovePl.visibility = View.GONE
        typeBar.visibility = View.VISIBLE
        emptyTrashBtn.visibility = View.GONE
        showTrash = false

        if (hubView == HubView.PLAYLISTS) { renderPlaylists(dp, sub, primary); return }
        if (hubView == HubView.PICTURES) { renderPictures(dp); return }
        list.removeAllViews()
        empty.visibility = View.GONE

        fun rows(files: List<LibItem>, emptyMsg: Int, grid: Boolean = false, flat: Boolean = false) {
            shownNow = files
            if (files.isEmpty()) { empty.text = context.getString(emptyMsg); empty.visibility = View.VISIBLE }
            else if (grid) list.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(18), px(6), px(16), px(10))
                addView(TextView(context).apply {
                    text = context.getString(R.string.vid_count_n, files.size); textSize = 14f; setTextColor(sub)
                }, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addRowsChunked(files, dp, sub, grid, flat)
        }
        fun groupsScreen(groups: List<Group>, tile: Int, icon: Int) {
            val open = openKey?.let { k -> groups.firstOrNull { it.key == k } }
            if (open != null) {
                list.addView(TextView(context).apply {
                    text = "\u2039  " + open.title; textSize = 20f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(context))
                    setPadding(px(22), px(12), px(22), px(6))
                    isClickable = true
                    setOnClickListener { openKey = null; render() }
                })
                rows(open.files, R.string.lib_empty)
                return
            }
            openKey = null
            shownNow = emptyList()
            if (groups.isEmpty()) { empty.text = context.getString(R.string.lib_empty); empty.visibility = View.VISIBLE }
            groups.forEach { g ->
                list.addView(mediaCard(dp, sub, g.title, g.files.size, g.files, tile, null) { openKey = g.key; render() })
            }
        }
        fun ordered(g: List<Group>) = g.sortedWith(compareBy<Group> { it.key.isEmpty() }.thenByDescending { it.files.size }.thenBy { it.title.lowercase() })

        when (hubView) {
            HubView.AUDIO -> {
                val songsNow = hubOrdered(audio, false)
                if (songsNow.isNotEmpty()) list.addView(shuffleAllRow(dp, songsNow))
                rows(songsNow, R.string.lib_empty, false, true)
            }
            HubView.VIDEO -> {
                val vm = hubSortOf(true)
                if (vm == HubSort.RANDOM) {
                    if (videoShuffleSrc != video) { videoShuffle = video.shuffled(); videoShuffleSrc = video }
                    rows(videoShuffle ?: video, R.string.lib_empty, true)
                } else rows(hubOrdered(video, true), R.string.lib_empty, true)
            }
            HubView.PICTURES -> {}
            HubView.FAVS -> rows(sorted(base.filter { it.kind == FileKind.AUDIO && it.uri.toString() in favs }, Sort.NEWEST), R.string.lib_fav_empty)
            HubView.SHORTS -> {
                if (!shortsLoading) {
                    val vids = items.filter { it.kind == FileKind.VIDEO && !VideoMeta.cached(it) }
                    if (vids.isNotEmpty()) {
                        shortsLoading = true
                        Thread { vids.forEach { VideoMeta.get(context, it) }; ui.post { shortsLoading = false; render() } }.start()
                    }
                }
                rows(sorted(video.filter { VideoMeta.peek(context, it) }, Sort.NEWEST), R.string.lib_shorts_empty)
            }
            HubView.ARTISTS, HubView.ALBUMS -> {
                val byArtist = hubView == HubView.ARTISTS
                if (!metaLoading && audio.any { !AudioMeta.cached(it) }) {
                    metaLoading = true
                    Thread { audio.forEach { AudioMeta.get(context, it) }; ui.post { metaLoading = false; render() } }.start()
                }
                val map = linkedMapOf<String, MutableList<LibItem>>()
                val titles = HashMap<String, String>()
                for (item in audio) {
                    val t = AudioMeta.peek(item)
                    val raw = (if (byArtist) t.artist else t.album)?.trim().orEmpty()
                    val key = raw.lowercase()
                    map.getOrPut(key) { mutableListOf() }.add(item)
                    if (raw.isNotEmpty() && key !in titles) titles[key] = raw
                }
                val unknown = context.getString(if (byArtist) R.string.grp_unknown_artist else R.string.grp_unknown_album)
                groupsScreen(ordered(map.map { (k, v) -> Group(k, if (k.isEmpty()) unknown else titles.getValue(k), sorted(v, Sort.NAME)) }),
                    if (byArtist) R.drawable.tile_orange else R.drawable.tile_blue, if (byArtist) R.drawable.ic_heart else R.drawable.ic_note)
            }
            HubView.TOPICS -> {
                val rules = OrganizeStore.rules(context)
                val map = linkedMapOf<String, MutableList<LibItem>>()
                val titles = HashMap<String, String>()
                for (item in base.filter { it.kind == FileKind.VIDEO || it.kind == FileKind.AUDIO }) {
                    val t = OrganizeStore.topicOf(context, item, rules)
                    val key = t?.trim()?.lowercase().orEmpty()
                    map.getOrPut(key) { mutableListOf() }.add(item)
                    if (t != null && key !in titles) titles[key] = t.trim()
                }
                val other = context.getString(R.string.grp_other)
                groupsScreen(ordered(map.map { (k, v) -> Group(k, if (k.isEmpty()) other else titles.getValue(k), sorted(v, Sort.NEWEST)) }),
                    R.drawable.tile_purple, R.drawable.ic_compass)
            }
            HubView.PLAYLISTS -> {}
        }
    }

    /** Asked by the Pictures section when the picture permission is missing; the activity shows the system prompt and refreshes. */
    var requestImagePermission: (() -> Unit)? = null

    private fun renderPictures(dp: Float) {
        list.removeAllViews()
        empty.visibility = View.GONE
        shownNow = emptyList()
        selRemovePl.visibility = View.GONE
        list.addView(Pictures.panel(context, dp) { requestImagePermission?.invoke() })
    }

    /** A playlist's songs, the most recently added first. A song the build saved a moment for is ranked by it; one
     *  from an older build keeps its stored position (a number far smaller than any real moment), so an old playlist
     *  keeps the order it already had. This is what the playlist's cover is taken from, whatever the list is sorted by. */
    private fun recentFirst(pl: Playlists.Pl, files: List<LibItem>): List<LibItem> {
        val pos = HashMap<String, Long>()
        files.forEachIndexed { i, f -> pos[f.uri.toString()] = i.toLong() }
        return files.sortedByDescending { pl.added[it.uri.toString()] ?: pos[it.uri.toString()] ?: 0L }
    }

    private fun renderPlaylists(dp: Float, sub: Int, primary: Int) {
        list.removeAllViews()
        empty.visibility = View.GONE
        val openName = openPlaylist
        val all = Playlists.load(context)
        val cur = openName?.let { n -> all.firstOrNull { it.name == n } }
        if (openName != null && cur == null) openPlaylist = null
        selRemovePl.visibility = if (selecting && cur != null && !exportMode) View.VISIBLE else View.GONE
        if (cur == null) {
            shownNow = emptyList()
            // Big "new playlist" card first, like the reference players, in our glass look.
            val addCard = MaterialCardView(context).apply {
                isClickable = true; isFocusable = true
                layoutParams = LinearLayout.LayoutParams(-1, (128 * dp).toInt()).apply { setMargins((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (5 * dp).toInt()) }
                setOnClickListener { newPlaylistDialog() }
            }
            val addCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            }
            addCol.addView(TextView(context).apply {
                text = "+"; textSize = 44f; gravity = Gravity.CENTER; includeFontPadding = false
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setTextColor(Ui.secondaryText(context))
            }, LinearLayout.LayoutParams(-1, -2))
            addCol.addView(TextView(context).apply {
                text = context.getString(R.string.pl_new); textSize = 14.5f; paint.isFakeBoldText = true
                gravity = Gravity.CENTER; includeFontPadding = false
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setTextColor(Ui.secondaryText(context))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })
            addCard.addView(addCol, FrameLayout.LayoutParams(-1, -1))
            list.addView(addCard)
            list.addView(glassButton(dp, R.drawable.ic_inbox, R.string.import_playlist, R.string.import_playlist_sub, true) { onImportPlaylist?.invoke() }.apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt()) }
            })
            if (all.isEmpty()) {
                list.addView(TextView(context).apply {
                    text = context.getString(R.string.pl_empty); gravity = Gravity.CENTER; setTextColor(sub)
                    setPadding((24 * dp).toInt(), (30 * dp).toInt(), (24 * dp).toInt(), 0)
                })
            }
            val byUriAll = items.associateBy { it.uri.toString() }
            all.forEach { pl ->
                // Newest first, so the card wears the cover of the song he added last, not of the oldest one.
                val songsOf = recentFirst(pl, pl.items.mapNotNull { byUriAll[it] })
                list.addView(mediaCard(dp, sub, pl.name, songsOf.size, songsOf, R.drawable.tile_pink,
                    { confirmDeletePlaylist(pl.name) }) { openPlaylist = pl.name; render() })
            }
            return
        }
        // One playlist: name and cover, Play / Shuffle / Sort / three-dot menu, then its files.
        val byUri = items.associateBy { it.uri.toString() }
        val sp = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        val sortKey = "plsort_" + cur.name
        // "My order" is gone from this sheet: it showed the stored order, which was insertion order, so a song he had
        // just added sat at the bottom. Date added replaces it, newest first, and a playlist still holding the old
        // "custom" value falls through to the same default.
        val storedSort = sp.getString(sortKey, "new") ?: "new"
        // A playlist still holding "custom", or anything else this build does not know, reads as the default, so the
        // menu ticks the option the list is actually showing and the first tap on it does what the label says.
        val sortMode = if (storedSort in setOf("new", "old", "az", "size")) storedSort else "new"
        val inOrder = cur.items.mapNotNull { byUri[it] }
        // When it was put in THIS playlist, not when the file appeared on the phone. A song added before this build
        // has no stored moment: its place in the stored list stands in for one, and since that number is far smaller
        // than any real timestamp, old songs keep the order he already sees and newly added ones sort above them.
        val rank = HashMap<String, Long>()
        inOrder.forEachIndexed { i, s -> rank[s.uri.toString()] = cur.added[s.uri.toString()] ?: i.toLong() }
        fun rankOf(s: LibItem) = rank[s.uri.toString()] ?: 0L
        val songs = when (sortMode) {
            "az" -> inOrder.sortedBy { it.name.lowercase() }
            "size" -> inOrder.sortedByDescending { it.size }
            "old" -> inOrder.sortedBy { rankOf(it) }
            else -> inOrder.sortedByDescending { rankOf(it) }
        }
        shownNow = songs
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        }
        head.addView(TextView(context).apply {
            text = "\u2039"; textSize = 34f; setTextColor(Ui.primaryText(context)); gravity = Gravity.CENTER
            isClickable = true; contentDescription = context.getString(android.R.string.cancel)
            setOnClickListener { openPlaylist = null; render() }
        }, LinearLayout.LayoutParams((34 * dp).toInt(), (60 * dp).toInt()))
        val coverBox = FrameLayout(context).apply { setBackgroundResource(R.drawable.tile_pink); clipToOutline = true }
        coverBox.addView(ImageView(context).apply { setImageResource(R.drawable.ic_note); setColorFilter(0xE6FFFFFF.toInt()) },
            FrameLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt(), Gravity.CENTER))
        val coverImg = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        coverBox.addView(coverImg, FrameLayout.LayoutParams(-1, -1))
        head.addView(coverBox, LinearLayout.LayoutParams((104 * dp).toInt(), (104 * dp).toInt()).apply { marginStart = (6 * dp).toInt() })
        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(context).apply {
            text = cur.name; textSize = 22f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(context)); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        titleCol.addView(TextView(context).apply {
            text = context.getString(R.string.pl_count_n, songs.size); textSize = 13f; setTextColor(sub)
        })
        head.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (14 * dp).toInt() })
        val sortIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_order); setColorFilter(Color.WHITE)
            setPadding((11 * dp).toInt(), (11 * dp).toInt(), (11 * dp).toInt(), (11 * dp).toInt())
            contentDescription = context.getString(R.string.pl_sort)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.surface(context)); setStroke((1.2f * dp).toInt().coerceAtLeast(1), Ui.strokeStrong(context)) }
            setOnClickListener {
                fun pick(k: String) { sp.edit().putString(sortKey, k).apply(); render() }
                GlassMenu.show(context, context.getString(R.string.pl_sort), listOf(
                    GlassMenu.Entry(R.drawable.ic_order, context.getString(R.string.pl_sort_az), false, sortMode == "az") { pick("az") },
                    GlassMenu.Entry(R.drawable.ic_order, context.getString(R.string.pl_sort_size), false, sortMode == "size") { pick("size") },
                    // Date added, in place of "my order": newest first by default, and picking it again flips the
                    // direction, so the song he added last is the one he sees first.
                    GlassMenu.Entry(R.drawable.ic_order,
                        context.getString(if (sortMode == "old") R.string.pl_sort_date_old else R.string.pl_sort_date_new),
                        false, sortMode == "new" || sortMode == "old") { pick(if (sortMode == "new") "old" else "new") },
                ))
            }
            Press.apply(this, true)
        }
        head.addView(sortIcon, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply { marginStart = (8 * dp).toInt() })
        list.addView(head)
        // The cover is the last song he added, whatever this list is sorted by; the songs before it stand in only when
        // that one has no picture yet.
        val coverSrc = recentFirst(cur, inOrder).take(5)
        if (coverSrc.isNotEmpty()) Thread {
            var art: android.graphics.Bitmap? = null
            for (s0 in coverSrc) { art = try { Covers.loadCover(context, s0.uri, s0.name, 400) } catch (_: Exception) { null }; if (art != null) break }
            if (art != null) coverImg.post { coverImg.setImageBitmap(art) }
        }.start()
        fun plBtn(text: String?, icon: Int, primary: Boolean, desc: String, onClick: () -> Unit): View {
            val fg = if (primary) Ui.ink(context) else Color.WHITE
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                isClickable = true; isFocusable = true; contentDescription = desc
                setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
                background = GradientDrawable().apply {
                    cornerRadius = 22 * dp
                    if (primary) { colors = intArrayOf(Ui.goldLight(context), Ui.goldDeep(context)); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
                    else { setColor(Ui.surface(context)); setStroke((1.2f * dp).toInt().coerceAtLeast(1), Ui.strokeStrong(context)) }
                }
                addView(ImageView(context).apply { setImageResource(icon); setColorFilter(fg) },
                    LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()))
                if (text != null) addView(TextView(context).apply {
                    this.text = text; textSize = 13.5f; paint.isFakeBoldText = true; maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(fg)
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (7 * dp).toInt() })
                setOnClickListener { onClick() }
                Press.apply(this)
            }
        }
        fun setPlayMode(shuffle: Boolean) {
            sp.edit().putBoolean("loop_video", false).putBoolean("autoplay_next", true)
                .putBoolean("play_shuffle", shuffle).putBoolean("loop_all", false).apply()
        }
        val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val h = (44 * dp).toInt()
        val gap = (8 * dp).toInt()
        if (songs.isNotEmpty()) {
            bar.addView(plBtn(context.getString(R.string.pl_play_short), R.drawable.ic_play, true, context.getString(R.string.pl_play_short)) {
                setPlayMode(false); open(songs[0])
            }, LinearLayout.LayoutParams(0, h, 1f).apply { marginEnd = gap })
            bar.addView(plBtn(context.getString(R.string.mode_shuffle), R.drawable.ic_shuffle, false, context.getString(R.string.mode_shuffle)) {
                setPlayMode(true); open(songs.random(), true)
            }, LinearLayout.LayoutParams(0, h, 1f).apply { marginEnd = gap })
        }
        bar.addView(plBtn(null, R.drawable.ic_more, false, context.getString(R.string.song_options)) {
            GlassMenu.show(context, cur.name, listOf(
                GlassMenu.Entry(R.drawable.ic_note, context.getString(R.string.pl_add_song)) { addSongsDialog(cur.name, cur.items) },
                GlassMenu.Entry(R.drawable.ic_gear, context.getString(R.string.pl_manage)) { manageSongsDialog(cur.name, cur.items, byUri) },
                GlassMenu.Entry(R.drawable.ic_share, context.getString(R.string.pl_share)) { exportPlaylist(cur.name, songs) },
                GlassMenu.Entry(R.drawable.ic_close, context.getString(R.string.pl_delete), true) { confirmDeletePlaylist(cur.name) },
            ))
        }, LinearLayout.LayoutParams(h, h))
        list.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins((16 * dp).toInt(), 0, (16 * dp).toInt(), (6 * dp).toInt()) })
        if (songs.isEmpty()) list.addView(TextView(context).apply {
            text = context.getString(R.string.pl_empty_one); gravity = Gravity.CENTER; setTextColor(sub)
            setPadding((24 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt(), 0)
        })
        addRowsChunked(songs, dp, sub)
    }

    /** A small rounded cover tile for a song in a list or dialog: the real cover when the file has one, else the note on gold. */
    private fun miniCoverView(sizeDp: Int): ImageView {
        val dp = context.resources.displayMetrics.density
        val r = 10 * dp
        return ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Ui.goldTop(context), Ui.goldDeeper(context))).apply { cornerRadius = r }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
            }
            layoutParams = LinearLayout.LayoutParams((sizeDp * dp).toInt(), (sizeDp * dp).toInt())
        }
    }

    private fun bindMiniCover(img: ImageView, item: LibItem?) {
        val dp = context.resources.displayMetrics.density
        val key = item?.uri?.toString() ?: ""
        img.tag = key
        val pad = (sizeOf(img) * 0.28f).toInt()
        img.setPadding(pad, pad, pad, pad)
        img.setColorFilter(0xCCFFFFFF.toInt())
        img.setImageResource(if (item?.kind == FileKind.VIDEO) R.drawable.ic_play else R.drawable.ic_note)
        if (item == null || item.kind != FileKind.AUDIO) return
        whenAttached(img) {
            artPool.execute {
                val bmp = try { Covers.loadCover(context, item.uri, item.name, 120) } catch (_: Exception) { null }
                if (bmp != null) ui.post {
                    if (img.tag == key) { img.setPadding(0, 0, 0, 0); img.clearColorFilter(); img.setImageBitmap(bmp) }
                }
            }
        }
    }
    private fun sizeOf(v: View): Int = v.layoutParams?.width?.takeIf { it > 0 } ?: (48 * context.resources.displayMetrics.density).toInt()

    /** Title (file name without the extension) and, under it, the artist when the name has one. */
    private fun songTitle(item: LibItem) = item.name.substringBeforeLast('.', item.name)

    /** A list row that can be ticked: cover, title, artist and a gold tick when chosen (used by ListView multiple choice). */
    private inner class CheckRow : LinearLayout(context), android.widget.Checkable {
        private var on = false
        val cover = miniCoverView(48)
        val title = TextView(context).apply {
            textSize = 14.5f; maxLines = 2; setTextColor(Color.WHITE); ellipsize = android.text.TextUtils.TruncateAt.END
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        val sub = TextView(context).apply {
            textSize = 12f; maxLines = 1; setTextColor(Ui.subText(context)); ellipsize = android.text.TextUtils.TruncateAt.END
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        val tick = ImageView(context).apply { setImageResource(R.drawable.ic_check); setColorFilter(Ui.gold(context)); visibility = View.INVISIBLE }
        init {
            val dp = context.resources.displayMetrics.density
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
            addView(cover, LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()))
            val col = LinearLayout(context).apply { orientation = VERTICAL }
            col.addView(title); col.addView(sub)
            addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (12 * dp).toInt(); marginEnd = (8 * dp).toInt() })
            addView(tick, LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt()))
        }
        override fun setChecked(c: Boolean) {
            on = c; tick.visibility = if (c) View.VISIBLE else View.INVISIBLE
            setBackgroundColor(if (c) Ui.surfaceSoft(context) else 0)
        }
        override fun isChecked() = on
        override fun toggle() { setChecked(!on) }
    }

    /** Three-dot menu > Add songs: pick audio songs (not videos) that are not in the playlist yet, each shown with its cover and title. */
    private fun addSongsDialog(name: String, have: List<String>) {
        val haveSet = have.toHashSet()
        val cands = items.filter { it.kind == FileKind.AUDIO && it.uri.toString() !in haveSet }
            .sortedBy { it.name.lowercase() }
        if (cands.isEmpty()) { Toast.makeText(context, R.string.pl_nothing_to_add, Toast.LENGTH_SHORT).show(); return }
        val dp = context.resources.displayMetrics.density
        val lv = android.widget.ListView(context).apply {
            choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE; divider = null
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = cands.size
                override fun getItem(position: Int) = cands[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = (convertView as? CheckRow) ?: CheckRow()
                    val it0 = cands[position]
                    row.title.text = songTitle(it0)
                    val artist = AudioMeta.artistFromName(it0.name)
                    row.sub.text = artist ?: humanSize(it0.size)
                    bindMiniCover(row.cover, it0)
                    return row
                }
            }
        }
        val parts = GlassDialog.build(context, context.getString(R.string.pl_add_song), null,
            context.getString(android.R.string.ok), {
                val picked = (0 until cands.size).filter { lv.isItemChecked(it) }.map { cands[it].uri }
                val n = Playlists.addMany(context, name, picked)
                if (n > 0) Toast.makeText(context, context.getString(R.string.pl_added, name) + " (" + n + ")", Toast.LENGTH_SHORT).show()
                render()
            }, context.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(lv, LinearLayout.LayoutParams(-1, (380 * dp).toInt()))
        parts.dialog.show()
    }

    /** Three-dot menu > Manage songs: drag the handle to reorder, tap the cross to remove a song. */
    private fun manageSongsDialog(name: String, start: List<String>, byUri: Map<String, LibItem>) {
        val dp = context.resources.displayMetrics.density
        val cur = start.toMutableList()
        var changed = false
        val rv = androidx.recyclerview.widget.RecyclerView(context).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context); overScrollMode = View.OVER_SCROLL_NEVER
        }
        lateinit var touch: androidx.recyclerview.widget.ItemTouchHelper
        class VH(v: View, val t: TextView, val handle: ImageView, val del: ImageView, val cover: ImageView, val sub: TextView) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)
        val ad = object : androidx.recyclerview.widget.RecyclerView.Adapter<VH>() {
            override fun getItemCount() = cur.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
                val t = TextView(context).apply {
                    textSize = 14.5f; maxLines = 1; setTextColor(Color.WHITE)
                    ellipsize = android.text.TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_LTR
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }
                val handle = ImageView(context).apply {
                    setImageResource(R.drawable.ic_order); setColorFilter(Ui.subText(context)); setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
                }
                val del = ImageView(context).apply {
                    setImageResource(R.drawable.ic_close); setColorFilter(0xFFE58A7F.toInt()); setPadding((11 * dp).toInt(), (11 * dp).toInt(), (11 * dp).toInt(), (11 * dp).toInt())
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                val cover = miniCoverView(46)
                val sub = TextView(context).apply {
                    textSize = 12f; maxLines = 1; setTextColor(Ui.subText(context)); ellipsize = android.text.TextUtils.TruncateAt.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                t.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                col.addView(t); col.addView(sub)
                row.addView(handle, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
                row.addView(cover, LinearLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt()))
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (10 * dp).toInt() })
                row.addView(del, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
                return VH(row, t, handle, del, cover, sub)
            }
            override fun onBindViewHolder(h: VH, pos: Int) {
                val u = cur[pos]
                val li = byUri[u]
                h.t.text = if (li != null) songTitle(li) else (Uri.parse(u).lastPathSegment ?: u)
                h.sub.text = li?.let { AudioMeta.artistFromName(it.name) ?: humanSize(it.size) } ?: ""
                bindMiniCover(h.cover, li)
                h.handle.setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(h)
                    false
                }
                h.del.setOnClickListener {
                    val i = h.bindingAdapterPosition
                    if (i != androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                        cur.removeAt(i); changed = true; notifyItemRemoved(i)
                        Playlists.setOrder(context, name, cur.toList())
                    }
                }
            }
        }
        touch = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = false
            override fun onMove(r: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, t: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                val a = vh.bindingAdapterPosition; val b = t.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                cur.add(b, cur.removeAt(a)); changed = true; ad.notifyItemMoved(a, b)
                return true
            }
            override fun onSwiped(vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, direction: Int) {}
            override fun clearView(r: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder) {
                super.clearView(r, vh); Playlists.setOrder(context, name, cur.toList())
            }
        })
        rv.adapter = ad
        touch.attachToRecyclerView(rv)
        val parts = GlassDialog.build(context, context.getString(R.string.pl_manage), context.getString(R.string.pl_manage_hint),
            context.getString(android.R.string.ok), null, null, null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(rv, LinearLayout.LayoutParams(-1, (340 * dp).toInt()))
        parts.dialog.setOnDismissListener {
            Playlists.setOrder(context, name, cur.toList())
            if (changed) context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit().putString("plsort_" + name, "custom").apply()
            render()
        }
        parts.dialog.show()
    }

    private var pendGrid = false
    private var pendFlat = false
    private var pendFiles: List<LibItem> = emptyList()
    private var pendIdx = 0
    private var pendDp = 1f
    private var pendSub = 0

    /** The shape of a list while the first read of the folder is still running, so the page is not one blank line that
     *  says "no files" and then fills in. Plain theme-coloured blocks: no text, nothing to mis-measure in any theme. */
    private fun addSkeletonRows(dp: Float) {
        val fill = context.getColor(R.color.card_fill)
        fun block(w: Int, h: Int, end: Int = 0, top: Int = 0): View = View(context).apply {
            background = GradientDrawable().apply { cornerRadius = 9 * dp; setColor(fill) }
            layoutParams = LinearLayout.LayoutParams(w, h).apply { marginEnd = end; topMargin = top }
        }
        val perRow = (96 * dp).toInt().coerceAtLeast(1)
        val rows = (context.resources.displayMetrics.heightPixels / perRow).coerceIn(3, 6)
        for (i in 0 until rows) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
                addView(block((64 * dp).toInt(), (64 * dp).toInt(), (14 * dp).toInt()))
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                col.addView(block((170 * dp).toInt(), (12 * dp).toInt()))
                col.addView(block((110 * dp).toInt(), (10 * dp).toInt(), 0, (8 * dp).toInt()))
                addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun addRowsChunked(files: List<LibItem>, dp: Float, sub: Int, grid: Boolean = false, flat: Boolean = false) {
        pendFiles = files; pendIdx = 0; pendDp = dp; pendSub = sub; pendGrid = grid; pendFlat = flat
        addMoreRows(if (grid) 12 else 16)
    }

    private fun addMoreRows(n: Int = 40) {
        val end = minOf(pendFiles.size, pendIdx + n)
        if (pendGrid) {
            // Two thumbnails per line, like the reference player's Videos page.
            while (pendIdx < end) {
                val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                val m = (16 * pendDp).toInt(); val g = (12 * pendDp).toInt()
                val cw = (context.resources.displayMetrics.widthPixels - 2 * m - g) / 2
                line.addView(gridCell(pendFiles[pendIdx], pendDp, pendSub, cw), LinearLayout.LayoutParams(cw, -2).apply { marginStart = m })
                if (pendIdx + 1 < pendFiles.size) line.addView(gridCell(pendFiles[pendIdx + 1], pendDp, pendSub, cw), LinearLayout.LayoutParams(cw, -2).apply { marginStart = g })
                list.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * pendDp).toInt() })
                pendIdx += 2
            }
            return
        }
        while (pendIdx < end) { list.addView(rowFor(pendFiles[pendIdx], pendDp, pendSub)); pendIdx++ }
    }

    // ---- mini-player (Player tab): controls the track that kept playing after the full player closed

    private fun buildMiniPlayer(dp: Float) {
        fun px(n: Int) = (n * dp).toInt()
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(10), px(12), px(10))
            background = GradientDrawable().apply {
                cornerRadius = 30 * dp; colors = intArrayOf(Ui.goldLight(context), 0xFFC9A57A.toInt()); orientation = GradientDrawable.Orientation.LEFT_RIGHT
            }
            visibility = View.GONE
        }
        val artBox = FrameLayout(context).apply { setBackgroundResource(R.drawable.tile_orange); clipToOutline = true }
        artBox.addView(ImageView(context).apply { setImageResource(R.drawable.ic_note); setColorFilter(Ui.ink(context)) },
            FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER))
        val art = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        artBox.addView(art, FrameLayout.LayoutParams(-1, -1))
        bar.addView(artBox, LinearLayout.LayoutParams(px(56), px(56)))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val t = TextView(context).apply {
            textSize = 16f; paint.isFakeBoldText = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Ui.ink(context))
        }
        val a = TextView(context).apply {
            textSize = 12f; maxLines = 1; visibility = View.GONE
            ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(0xAA2A1F14.toInt())
        }
        col.addView(t); col.addView(a)
        bar.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(10) })
        fun ctrl(res: Int, onClick: () -> Unit) = ImageView(context).apply {
            setImageResource(res); setColorFilter(Ui.ink(context))
            setPadding(px(8), px(8), px(8), px(8))
            setOnClickListener { onClick() }
        }
        val shuffle = ctrl(R.drawable.ic_shuffle) { toggleMiniShuffle() }
        val play = ctrl(R.drawable.ic_pause) {
            PlaybackBridge.player?.let { if (it.isPlaying) it.pause() else it.play() }
            updateMiniPlayer()
        }
        // Circular progress ring around play/pause. A long press on the bar stops playback (the notification also has Stop).
        val ring = Ring(context, dp).apply { color = Ui.ink(context) }
        val playBox = FrameLayout(context)
        playBox.addView(ring, FrameLayout.LayoutParams(-1, -1))
        playBox.addView(play, FrameLayout.LayoutParams(-1, -1))
        bar.addView(shuffle)
        bar.addView(playBox, LinearLayout.LayoutParams(px(48), px(48)).apply { marginStart = px(4) })
        bar.setOnClickListener { openFromMiniPlayer() }
        bar.setOnLongClickListener { stopMiniPlayer(); true }
        miniRing = ring
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(2), px(16), px(8)) })
        miniBar = bar; miniPlay = play; miniShuffle = shuffle; miniTitle = t; miniArtist = a; miniArt = art
        ui.postDelayed(miniRunnable, 1000)
    }

    private var miniWasPlaying: Boolean? = null
    private fun updateMiniPlayer() {
        val bar = miniBar ?: return
        val p = PlaybackBridge.player ?: run { bar.visibility = View.GONE; return }
        bar.visibility = View.VISIBLE
        val title = PlaybackBridge.title
        if (miniTitle?.text?.toString() != title) {
            miniTitle?.text = title
            val item = items.firstOrNull { it.name == title && it.kind == FileKind.AUDIO }
            val artist = item?.let { AudioMeta.peek(it).artist }?.trim().orEmpty()
            miniArtist?.text = artist
            miniArtist?.visibility = if (artist.isEmpty()) View.GONE else View.VISIBLE
            miniArt?.setImageBitmap(null); miniArt?.visibility = View.GONE
            if (item != null) Thread {
                val bmp = Covers.loadCover(context, item.uri, item.name, 120)
                if (bmp != null) ui.post {
                    if (PlaybackBridge.title == title) { miniArt?.setImageBitmap(bmp); miniArt?.visibility = View.VISIBLE }
                }
            }.start()
        }
        val dur = try { p.duration } catch (_: Exception) { 0L }
        miniRing?.fraction = if (dur > 0) (p.currentPosition.toFloat() / dur).coerceIn(0f, 1f) else 0f
        val playing = p.isPlaying
        if (playing != miniWasPlaying) { miniWasPlaying = playing; miniPlay?.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play) }
        val shOn = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getBoolean("play_shuffle", false)
        val sa = if (shOn) 1f else 0.45f
        if (miniShuffle?.alpha != sa) miniShuffle?.alpha = sa
    }

    private fun toggleMiniShuffle() {
        val prefs = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        val on = !prefs.getBoolean("play_shuffle", false)
        prefs.edit().putBoolean("play_shuffle", on)
            .putBoolean("autoplay_next", true)
            .putBoolean("loop_video", false).apply()
        Toast.makeText(context, if (on) R.string.mode_shuffle else R.string.mode_order, Toast.LENGTH_SHORT).show()
        updateMiniPlayer()
    }

    private fun stopMiniPlayer() {
        PlaybackBridge.player?.let { try { it.pause(); it.release() } catch (_: Exception) { } }
        PlaybackBridge.player = null
        context.stopService(Intent(context, PlaybackService::class.java))
        updateMiniPlayer()
    }

    /** Reopen the full player on the mini-player's track, at the same position and with the same queue. */
    private fun openFromMiniPlayer() {
        val p = PlaybackBridge.player ?: return
        val uriS = PlaybackBridge.uri
        if (uriS.isEmpty()) return
        val pos = try { p.currentPosition } catch (_: Exception) { 0L }
        val name = PlaybackBridge.title
        val kindS = PlaybackBridge.kind
        val qUris = ArrayList(PlaybackBridge.queueUris)
        val qNames = ArrayList(PlaybackBridge.queueNames)
        val qIdx = PlaybackBridge.queueIdx
        // The player keeps playing; PlayerActivity reuses it for the same track, so the song never breaks.
        context.startActivity(Intent(context, PlayerActivity::class.java)
            .setData(Uri.parse(uriS))
            .putExtra(PlayerActivity.EXTRA_KIND, kindS)
            .putExtra(PlayerActivity.EXTRA_NAME, name)
            .putExtra(PlayerActivity.EXTRA_SEEK_MS, pos)
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_URIS, qUris)
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_NAMES, qNames)
            .putExtra(PlayerActivity.EXTRA_QUEUE_INDEX, qIdx))
    }

    // ---- playlist sharing

    /** Bundle a playlist (name + the actual audio files) into one .vgpl zip in the share cache and open the share sheet. */
    private fun exportPlaylist(name: String, songs: List<LibItem>) {
        if (songs.isEmpty()) { Toast.makeText(context, R.string.pl_export_empty, Toast.LENGTH_SHORT).show(); return }
        Toast.makeText(context, R.string.pl_export_working, Toast.LENGTH_SHORT).show()
        Thread {
            var ok = false
            try {
                val dir = java.io.File(context.cacheDir, "shared").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "").trim().ifEmpty { "playlist" }
                val out = java.io.File(dir, FileNames.limit(clean) + ".vgpl")
                val files = org.json.JSONArray()
                java.util.zip.ZipOutputStream(out.outputStream().buffered()).use { zip ->
                    for ((i, s) in songs.withIndex()) {
                        val ins = context.contentResolver.openInputStream(s.uri) ?: continue
                        val entry = "%02d %s".format(i + 1, s.name.replace(Regex("[\\\\/]"), "_"))
                        zip.putNextEntry(java.util.zip.ZipEntry(entry))
                        ins.use { it.copyTo(zip) }
                        zip.closeEntry()
                        files.put(entry)
                    }
                    zip.putNextEntry(java.util.zip.ZipEntry("playlist.json"))
                    zip.write(org.json.JSONObject().put("app", "vidgrab").put("name", name).put("files", files).toString().toByteArray())
                    zip.closeEntry()
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".updates", out)
                (context as? android.app.Activity)?.runOnUiThread {
                    try {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/zip")
                            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(android.content.Intent.createChooser(send, out.name).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        ok = true
                    } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
            if (!ok) (context as? android.app.Activity)?.runOnUiThread { Toast.makeText(context, R.string.pl_export_fail, Toast.LENGTH_LONG).show() }
        }.start()
    }

    private fun confirmDeletePlaylist(name: String) {
        glassConfirm(context.getString(R.string.pl_delete_title), name, context.getString(R.string.lib_delete_forever)) {
            Playlists.delete(context, name); openPlaylist = null; render()
        }
    }

    // ---- lyrics

    /** Paste or edit the words of a song. Saved as the sidecar text the player already reads. */
    private fun editLyrics(item: LibItem) {
        val dp = context.resources.displayMetrics.density
        val field = EditText(context).apply {
            setText(Covers.lyricsText(context, item.uri, item.name) ?: "")
            hint = context.getString(R.string.lyrics_hint)
            minLines = 8; maxLines = 14
            gravity = Gravity.TOP or Gravity.START
            textSize = 15f
            setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(context))
            background = GradientDrawable().apply {
                cornerRadius = 16 * dp; setColor(context.getColor(R.color.card_fill))
                setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
            }
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
        }
        val parts = GlassDialog.build(context, context.getString(R.string.lyrics_edit), context.getString(R.string.lyrics_msg),
            context.getString(android.R.string.ok), {
                val t = field.text.toString().trim()
                try {
                    if (t.isEmpty()) {
                        Covers.deleteLyrics(context, item.name)
                        Toast.makeText(context, R.string.lyrics_deleted, Toast.LENGTH_SHORT).show()
                    } else {
                        Covers.saveLyrics(context, item.name, t)
                        Toast.makeText(context, R.string.lyrics_saved, Toast.LENGTH_SHORT).show()
                    }
                } catch (_: Exception) { }
            },
            context.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        val scroll = android.widget.ScrollView(context)
        scroll.addView(field, FrameLayout.LayoutParams(-1, -2))
        parts.body.addView(scroll, LinearLayout.LayoutParams(-1, (320 * dp).toInt()))
        parts.dialog.show()
    }

    // ---- rename, vault

    private fun rename(item: LibItem) {
        val dot = item.name.lastIndexOf('.')
        val ext = if (dot > 0 && item.name.length - dot <= 8) item.name.substring(dot) else ""
        val field = EditText(context).apply {
            setText(item.name.removeSuffix(ext)); setSingleLine(); setSelectAllOnFocus(true)
            setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(context))
        }
        val parts = GlassDialog.build(context, context.getString(R.string.rename_title), null,
            context.getString(android.R.string.ok), { doRename(item, field.text.toString(), ext) },
            context.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(field, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    private fun doRename(item: LibItem, typed: String, ext: String) {
        val clean = typed.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "").trim()
        if (clean.isEmpty()) { Toast.makeText(context, R.string.rename_empty, Toast.LENGTH_SHORT).show(); return }
        val newName = FileNames.limit(clean + ext)
        if (newName == item.name) return
        Thread {
            var last: Exception? = null
            fun attempt(): Uri? = try {
                if (item.saf) android.provider.DocumentsContract.renameDocument(context.contentResolver, item.uri, newName)
                else {
                    val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
                    if (context.contentResolver.update(item.uri, v, null, null) > 0) item.uri else null
                }
            } catch (e: Exception) { last = e; null }

            var newUri = attempt()
            // A file made by another app (a recorder, a camera) is not ours to rename on Android 11+. The system asks the
            // user to allow the change; while that dialog is open this keeps retrying, and the rename goes through when
            // the answer is yes. Without this the update threw and the app only said "could not rename".
            if (newUri == null && !item.saf && android.os.Build.VERSION.SDK_INT >= 29) {
                val rse = last as? android.app.RecoverableSecurityException
                if (rse != null) {
                    ui.post {
                        try {
                            (context as? android.app.Activity)?.startIntentSenderForResult(
                                rse.userAction.actionIntent.intentSender, 4711, null, 0, 0, 0)
                        } catch (_: Exception) { }
                    }
                    var i = 0
                    while (i < 24 && newUri == null) { try { Thread.sleep(1200) } catch (_: InterruptedException) {} ; last = null; newUri = attempt(); i++ }
                }
            }
            val why = last?.let { (it.message ?: it.javaClass.simpleName).take(90) }
            val done = newUri
            if (done != null) {
                // The name the file actually got: MediaStore/SAF may de-duplicate it
                // ("song (1).mp3"), and everything keyed by name must follow that
                // name, not the typed one.
                val actual = actualName(done) ?: newName
                if (done != item.uri) {
                    Favs.move(context, item.uri, done)
                    movePlaylistEntries(item.uri, done)
                }
                if (actual != item.name) {
                    Covers.moveKeyed(context, item.name, actual)
                    OrganizeStore.rename(context, item.name, actual)
                }
            }
            ui.post {
                Toast.makeText(context,
                    if (done != null) context.getString(R.string.rename_done)
                    else context.getString(R.string.rename_fail) + (if (why.isNullOrBlank()) "" else " (" + why + ")"),
                    Toast.LENGTH_LONG).show()
                refresh()
            }
        }.start()
    }

    /** Display name of [uri] right now, or null when the provider will not say. */
    private fun actualName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0)?.ifBlank { null } else null
        }
    } catch (_: Exception) { null }

    /** Playlists store file addresses; a SAF rename changes the address, so every
     *  playlist entry must follow it (favorites already did, playlists did not). */
    private fun movePlaylistEntries(from: Uri, to: Uri) {
        try {
            Playlists.load(context).forEach { pl ->
                if (from.toString() in pl.items) {
                    val moved = pl.items.map { if (it == from.toString()) to.toString() else it }.distinct()
                    Playlists.setOrder(context, pl.name, moved)
                }
            }
        } catch (_: Exception) {}
    }

    private val thumbCache = object : android.util.LruCache<String, android.graphics.Bitmap>(80) {}
    /** How many "no picture" notes have gone into the app's log this session. */
    private var artMisses = 0

    /** A row's picture, with the two things the plain call did not do.
     *
     *  A file written moments ago is not indexed yet, so the platform thumbnailer answers nothing for it and the row
     *  kept an empty square for good. So: ask once, ask again after a beat (which covers the indexing delay), then
     *  read a frame out of the file itself for a video the thumbnailer will never draw. A song gets the same second
     *  ask after the cover cache is cleared, because the cover jpg is written after the copy. When all of it fails the
     *  log names the item, so the next log says what happened instead of showing a hole.
     */
    /** Black or white, whichever reads better on [fill]. The panel's own buttons carry a light gradient in some
     *  themes, and the ink colour is not always the readable one on it. */
    private fun readableOn(fill: Int): Int {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        fun lum(c: Int) = 0.2126 * ch(android.graphics.Color.red(c)) + 0.7152 * ch(android.graphics.Color.green(c)) +
            0.0722 * ch(android.graphics.Color.blue(c))
        val l = lum(fill)
        val white = (1.05) / (l + 0.05)
        val black = (l + 0.05) / 0.05
        return if (black >= white) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
    }

    private fun rowArt(uri: android.net.Uri, name: String, audio: Boolean, w: Int, h: Int,
                       path: String? = null, size: Long = 0L, mime: String? = null): android.graphics.Bitmap? {
        // Why each attempt failed is carried along and written into the log with the name: "no picture" on its own
        // cannot be acted on, and the next log has to say whether it was a refusal, a missing thumbnail or a bad file.
        val why = StringBuilder()
        fun once(): android.graphics.Bitmap? = try {
            if (audio) Covers.loadCover(context, uri, name, w)
            else context.contentResolver.loadThumbnail(uri, android.util.Size(w, h), null)
        } catch (e: Throwable) {
            why.append(" thumbnailer:").append(e.javaClass.simpleName).append(':').append(e.message)
            null
        }
        var bmp = once()
        if (bmp == null) {
            try { Thread.sleep(1500) } catch (_: InterruptedException) {}
            if (audio) Covers.forget(name)
            bmp = once()
        }
        if (bmp == null && !audio) bmp = frameFrom(uri, path, why)
        if (bmp == null && !audio) bmp = ffmpegFrame(path, name, size, why)
        if (bmp == null) {
            val codec = if (audio) null else codecOf(uri, path)
            val f = if (path.isNullOrBlank()) null else java.io.File(path)
            val line = "no picture for " + name + " (" + uri + ")" +
                " mime=" + (mime ?: "?") +
                " size=" + size +
                " path=" + (path ?: "none") +
                (if (f != null) " canRead=" + f.canRead() + " realLen=" + f.length() else "") +
                (if (codec != null) " codec=" + codec else "") +
                (if (why.isEmpty()) "" else " -" + why)
            android.util.Log.w("WAGHA", line)
            // The same line goes into the app's own log, because that is the log he sends. Three notes per session is
            // enough to name the files without burying the rest of the log under one line per row.
            if (artMisses < 3) {
                artMisses++
                try { CrashLog.note(context, line) } catch (_: Throwable) {}
            }
        }
        return bmp
    }

    /** One frame out of the file itself, the last way to draw a row whose thumbnail the platform refuses.
     *
     *  Three ways in, because on Android 13 and newer the app's downloads are listed through the MediaStore
     *  "downloads" collection (content://media/external/downloads/<id>), and that collection is not one of the
     *  media types READ_MEDIA_VIDEO covers. The thumbnailer can refuse it and setDataSource(Context, Uri) can refuse
     *  it as well, while the same bytes open perfectly through a plain file descriptor. So: the real path when the
     *  app can reach it, then the uri through its descriptor, then the plain call as the last resort. */
    private fun frameFrom(uri: android.net.Uri, path: String? = null, why: StringBuilder? = null): android.graphics.Bitmap? {
        val log = why ?: StringBuilder()
        // Every route says what it did, including the ones that simply returned nothing: a null frame with no exception
        // is what made the last three logs silent about the attempts that ran.
        fun frame(label: String, set: (android.media.MediaMetadataRetriever) -> Unit): android.graphics.Bitmap? {
            val r = android.media.MediaMetadataRetriever()
            return try {
                set(r)
                val b = r.getFrameAtTime(1_000_000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (b == null) log.append(" ").append(label).append(":no-frame")
                b
            } catch (e: Throwable) {
                log.append(" ").append(label).append(':').append(e.javaClass.simpleName).append(':').append(e.message)
                null
            } finally {
                try { r.release() } catch (_: Throwable) {}
            }
        }
        if (!path.isNullOrBlank()) {
            val byPath = frame("path") { it.setDataSource(path) }
            if (byPath != null) return byPath
        } else {
            log.append(" path:absent")
        }
        try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            if (pfd == null) {
                log.append(" fd:null")
            } else {
                pfd.use { p ->
                    log.append(" fdLen=").append(p.statSize)
                    val byFd = frame("fd") { it.setDataSource(p.fileDescriptor) }
                    if (byFd != null) return byFd
                }
            }
        } catch (e: Throwable) {
            log.append(" fd:").append(e.javaClass.simpleName).append(':').append(e.message)
        }
        return frame("uri") { it.setDataSource(context, uri) }
    }
    /** The codec the file actually carries, read from the container without decoding anything. The log names it, so a
     *  row with no picture says whether the phone has no decoder for that stream instead of leaving it to guesswork. */
    private fun codecOf(uri: android.net.Uri, path: String?): String? {
        val ex = android.media.MediaExtractor()
        return try {
            if (!path.isNullOrBlank()) {
                ex.setDataSource(path)
            } else {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
                pfd.use { ex.setDataSource(it.fileDescriptor) }
            }
            (0 until ex.trackCount).firstNotNullOfOrNull { i ->
                val mime = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith("video/")) mime else null
            }
        } catch (_: Throwable) {
            null
        } finally {
            try { ex.release() } catch (_: Throwable) {}
        }
    }

    /** The ffmpeg the app already ships, found where the engine unpacked it. Null until the engine has been started. */
    private fun ffmpegBinary(): java.io.File? {
        val root = java.io.File(context.noBackupFilesDir, "youtubedl-android")
        if (!root.exists()) return null
        return try {
            root.walkTopDown().firstOrNull { it.isFile && it.canExecute() && it.name.startsWith("ffmpeg") }
        } catch (_: Throwable) {
            null
        }
    }

    /** A frame rendered by the app's own ffmpeg.
     *
     *  Some downloads carry a stream no decoder on the phone will turn into a still (the app asks yt-dlp for the best
     *  video stream, which on YouTube is often VP9 or AV1): ImageDecoder refuses it and MediaMetadataRetriever returns
     *  nothing, while the bundled ffmpeg decodes both in software. It runs at most one at a time, never while a
     *  download is running (the engine is shared), and every frame it makes is cached, so scrolling cannot re-run it. */
    private fun ffmpegFrame(path: String?, name: String, size: Long, why: StringBuilder? = null): android.graphics.Bitmap? {
        val log = why ?: StringBuilder()
        if (path.isNullOrBlank()) { log.append(" ffmpeg:no-path"); return null }
        val src = java.io.File(path)
        if (!src.isFile) { log.append(" ffmpeg:not-a-file"); return null }
        if (!src.canRead()) { log.append(" ffmpeg:unreadable"); return null }
        val dir = java.io.File(context.cacheDir, "rowart").apply { mkdirs() }
        val key = Integer.toHexString((name + "|" + size).hashCode()) + "-" + Integer.toHexString(path.hashCode())
        val out = java.io.File(dir, key + ".jpg")
        if (out.length() > 0) {
            android.graphics.BitmapFactory.decodeFile(out.absolutePath)?.let { return it }
        }
        // The engine belongs to the downloads first: nothing here may start while a job is running.
        if (ProgressBus.items.value.any { !it.queued && !it.paused }) { log.append(" ffmpeg:busy-download"); return null }
        Engine.ensureInit(context)
        val bin = ffmpegBinary()
        if (bin == null) { log.append(" ffmpeg:no-binary"); return null }
        synchronized(frameLock) {
            if (out.length() > 0) return android.graphics.BitmapFactory.decodeFile(out.absolutePath)
            val p = try {
                ProcessBuilder(
                    bin.absolutePath, "-y", "-ss", "1", "-i", path,
                    "-frames:v", "1", "-vf", "scale=480:-2", out.absolutePath
                ).redirectErrorStream(true).start()
            } catch (_: Throwable) {
                return null
            }
            return try {
                val said = p.inputStream.bufferedReader().readText()
                if (!p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly()
                    log.append(" ffmpeg:timeout")
                    null
                } else if (out.length() > 0) {
                    android.graphics.BitmapFactory.decodeFile(out.absolutePath)
                } else {
                    // Its own words, shortened: this is the line that names the real problem when there is one.
                    log.append(" ffmpeg:exit=").append(p.exitValue()).append(':').append(said.take(160))
                    null
                }
            } finally {
                try { p.destroy() } catch (_: Throwable) {}
            }
        }
    }

    private val frameLock = Any()

    private val metaCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** What the file itself says its length is, per file. The media index is a hint; this is the file. */
    private val durCache = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** "720P | 31:21" for a video: read from the file off the main thread, remembered for the session. */
    private fun videoInfo(item: LibItem): String {
        val k = item.uri.toString() + "|" + item.size
        metaCache[k]?.let { return it }
        val r = android.media.MediaMetadataRetriever()
        var out = ""
        try {
            r.setDataSource(context, item.uri)
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val durMs = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durMs > 0) durCache[k] = durMs
            val dur = durMs / 1000
            val q = minOf(w, h)
            val t = if (dur >= 3600) "%d:%02d:%02d".format(dur / 3600, dur / 60 % 60, dur % 60) else "%d:%02d".format(dur / 60, dur % 60)
            out = (if (q > 0) q.toString() + "P | " else "") + t
        } catch (_: Exception) {
        } finally { try { r.release() } catch (_: Exception) {} }
        metaCache[k] = out
        return out
    }

    /** One video in the grid: thumbnail first, then the title and "quality | length". Thumbnails load only for the cells drawn. */
    private fun gridCell(item: LibItem, dp: Float, sub: Int, cw: Int): View {
        fun px(n: Int) = (n * dp).toInt()
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val thumb = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(0x33808080) }
            clipToOutline = true
            isClickable = true; isFocusable = true
            setOnClickListener {
                if (selecting) toggleSelected(item) else open(item)
            }
            setOnLongClickListener {
                if (selecting) toggleSelected(item) else { selecting = true; selected.clear(); selected.add(item.uri.toString()); render() }
                true
            }
        }
        val img = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        thumb.addView(img, FrameLayout.LayoutParams(-1, -1))
        val key = item.uri.toString() + "|" + item.size
        val cached = thumbCache.get(key)
        if (cached != null) img.setImageBitmap(cached) else artPool.execute {
            val bmp = rowArt(item.uri, item.name, false, 360, 202, item.path, item.size, item.mime)
            if (bmp != null) { thumbCache.put(key, bmp); ui.post { img.setImageBitmap(bmp) } }
        }
        val tick = ImageView(context).apply {
            setImageResource(R.drawable.ic_check); setColorFilter(Ui.ink(context)); setPadding(px(4), px(4), px(4), px(4))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.gold(context)) }
            visibility = View.GONE
        }
        thumb.addView(tick, FrameLayout.LayoutParams(px(26), px(26), Gravity.TOP or Gravity.START).apply { setMargins(px(8), px(8), 0, 0) })
        if (!selecting) thumb.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(Color.WHITE); setPadding(px(6), px(6), px(6), px(6))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            contentDescription = context.getString(R.string.song_options)
            setOnClickListener { v -> itemMenu(item, v) }
        }, FrameLayout.LayoutParams(px(30), px(30), Gravity.TOP or Gravity.END).apply { setMargins(0, px(6), px(6), 0) })
        if (!selecting) thumb.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_play); setColorFilter(Color.WHITE); setPadding(px(7), px(7), px(7), px(7))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000); setStroke(px(1), Ui.strokePill(context)) }
            contentDescription = context.getString(R.string.vid_preview)
            setOnClickListener { previewVideo(item) }
        }, FrameLayout.LayoutParams(px(34), px(34), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(6), px(6)) })
        col.addView(thumb, LinearLayout.LayoutParams(cw, (cw * 9 / 16f).toInt()))
        col.addView(TextView(context).apply {
            text = item.name; maxLines = 1; textSize = 14.5f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(context)); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
        // Quality and length sit on the picture as two small chips (bottom-left), like the reference.
        val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun fillChips(t: String) {
            chipRow.removeAllViews()
            for (part in t.split(" | ").filter { it.isNotBlank() }) chipRow.addView(TextView(context).apply {
                text = part; textSize = 11f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
                setPadding(px(7), px(2), px(7), px(2))
                background = GradientDrawable().apply { cornerRadius = 8 * dp; setColor(0x99000000.toInt()) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(4) })
        }
        thumb.addView(chipRow, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(px(6), 0, 0, px(6)) })
        metaCache[key]?.let { fillChips(it) } ?: artPool.execute { val t = videoInfo(item); ui.post { fillChips(t) } }
        val paint: (Boolean) -> Unit = { on ->
            tick.visibility = if (on) View.VISIBLE else View.GONE
            thumb.alpha = if (on) 0.6f else 1f
        }
        paint(item.uri.toString() in selected)
        rowRefs[item.uri.toString()] = paint
        return col
    }

    /** Quick look at a video: a muted clip from about a fifth in, looping, inside a glass card. "Open" goes to the full player. */
    private fun previewVideo(item: LibItem) {
        val vv = android.widget.VideoView(context)
        val parts = GlassDialog.build(context, item.name, null,
            context.getString(R.string.menu_open), { open(item) },
            context.getString(R.string.prev_close), null,
            positiveIcon = R.drawable.ic_play)
        val box = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        box.addView(vv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val h = (context.resources.displayMetrics.widthPixels * 0.9f * 0.78f * 9f / 16f).toInt()
        parts.body.addView(box, LinearLayout.LayoutParams(-1, h))
        vv.setOnPreparedListener { mp ->
            try { mp.setVolume(0f, 0f); mp.isLooping = true } catch (_: Exception) {}
            val d = try { vv.duration } catch (_: Exception) { 0 }
            if (d > 10_000) vv.seekTo(d / 5)
            vv.start()
        }
        vv.setOnErrorListener { _, _, _ -> Toast.makeText(context, R.string.lib_cannot_open, Toast.LENGTH_SHORT).show(); parts.dialog.dismiss(); true }
        parts.dialog.setOnDismissListener { try { vv.stopPlayback() } catch (_: Exception) {} }
        parts.dialog.show()
        vv.setVideoURI(item.uri)
    }

    /** The menu of one file (list row three-dot button or the grid's corner button). */
    /** "Copy to folder": writes a copy into the folder picked in Settings, says where it went, and never moves the
     *  original. The copy only takes its real name once every byte has landed and the size matches. */
    private fun copyToFolder(item: LibItem) {
        if (!CopyFile.hasFolder(context)) {
            Toast.makeText(context, R.string.lib_copy_no_folder, Toast.LENGTH_LONG).show()
            return
        }
        CopyFile.copy(context, item) { _, msg -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
    }

    private fun itemMenu(item: LibItem, anchor: View? = null) {
                val entries = if (showTrash) listOf(
                    GlassMenu.Entry(R.drawable.ic_replay, context.getString(R.string.lib_restore)) { moveTo(item, LIVE_PATH, R.string.lib_restored) },
                    GlassMenu.Entry(R.drawable.ic_close, context.getString(R.string.lib_delete_forever), true) { confirmDeleteForever(item) },
                ) else listOf(
                    GlassMenu.Entry(R.drawable.ic_play, context.getString(R.string.menu_open)) { open(item) },
                ) + (if (item.kind == FileKind.AUDIO) listOf(
                    GlassMenu.Entry(R.drawable.ic_queue_order, context.getString(R.string.queue_add)) { queueSongs(listOf(item)) },
                ) else emptyList()) + listOf(
                    GlassMenu.Entry(R.drawable.ic_heart, context.getString(if (Favs.has(context, item.uri)) R.string.fav_remove else R.string.fav_add)) {
                        Favs.toggle(context, item.uri); render()
                    },
                    GlassMenu.Entry(R.drawable.ic_note, context.getString(R.string.pl_add_to)) { addToPlaylist(item) },
                    GlassMenu.Entry(R.drawable.ic_file, context.getString(R.string.rename_title)) { rename(item) },
                    // Remove from this list without touching the file: the same action the selection bar has, where he
                    // looked for it in the row's own menu first.
                    GlassMenu.Entry(R.drawable.ic_close, context.getString(R.string.lib_hide)) {
                        hiddenKeys.add(keyOf(item)); saveHidden(); selected.remove(item.uri.toString()); render()
                    },
                    GlassMenu.Entry(R.drawable.ic_share, context.getString(R.string.menu_share)) { share(item) },
                    // A copy somewhere else; the file itself stays where it is.
                    GlassMenu.Entry(R.drawable.ic_file, context.getString(R.string.lib_copy_to)) { copyToFolder(item) },
                ) + (if (item.kind == FileKind.AUDIO) listOf(
                    GlassMenu.Entry(R.drawable.ic_bell, context.getString(R.string.ringtone_set)) { setRingtone(item) },
                ) else emptyList()) + (if (item.kind == FileKind.VIDEO && !OrganizeStore.sourceUrl(context, item.name).isNullOrBlank()) listOf(
                    GlassMenu.Entry(R.drawable.ic_file, context.getString(R.string.sub_fetch_menu)) { fetchSubtitles(item) },
                ) else emptyList()) + listOf(
                ) + (if (openPlaylist != null && inPlaylists) listOf(
                    GlassMenu.Entry(R.drawable.ic_replay, context.getString(R.string.pl_remove)) {
                        Playlists.remove(context, openPlaylist!!, item.uri); render()
                    },
                ) else emptyList()) + listOf(
                    GlassMenu.Entry(R.drawable.ic_close, context.getString(R.string.lib_delete), true) { confirmDelete(item) },
                )
                // The menu now opens out of the row that was pressed instead of the middle of the screen.
                val anchorView = anchor
                if (anchorView != null) {
                    com.vidgrab.app.motion.OriginMenu.showFrom(anchorView, entries.map { e ->
                        com.vidgrab.app.motion.OriginMenu.Entry(e.icon, e.label, e.danger) { e.action() }
                    })
                } else GlassMenu.show(context, item.name, entries)
    }

    /** Subtitles for a video that is already saved: one small run writes the .srt files next to it (Arabic and
     *  English when the site has them) and the video itself is not downloaded or changed again. */
    private fun fetchSubtitles(item: LibItem) {
        val url = OrganizeStore.sourceUrl(context, item.name)
        if (url.isNullOrBlank()) {
            Toast.makeText(context, R.string.sub_fetch_no_link, Toast.LENGTH_LONG).show()
            return
        }
        val i = android.content.Intent(context, DownloadService::class.java).apply {
            putExtra(DownloadService.EXTRA_URL, url)
            putExtra(DownloadService.EXTRA_SUBS_FOR, item.name)
        }
        try {
            androidx.core.content.ContextCompat.startForegroundService(context, i)
            Toast.makeText(context, R.string.sub_fetch_started, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(context, R.string.sub_fetch_fail, Toast.LENGTH_LONG).show()
        }
    }

    /** "Shuffle all" at the top of the Songs page: starts every song in random order. */
    private fun shuffleAllRow(dp: Float, songs: List<LibItem>): View {
        fun px(n: Int) = (n * dp).toInt()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(28), px(10), px(16), px(10)); isClickable = true; isFocusable = true
            setOnClickListener {
                context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit().putBoolean("loop_video", false)
                    .putBoolean("autoplay_next", true).putBoolean("play_shuffle", true).putBoolean("loop_all", false).apply()
                open(songs.random(), true)
            }
            Press.apply(this)
        }
        row.addView(ImageView(context).apply { setImageResource(R.drawable.ic_shuffle); setColorFilter(Ui.gold(context)) }, LinearLayout.LayoutParams(px(26), px(26)))
        row.addView(TextView(context).apply {
            text = context.getString(R.string.shuffle_all); textSize = 16f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(context))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(18) })
        return row
    }

    /** "13:29" or "1:02:03" from milliseconds. */
    private fun clockText(ms: Long): String {
        val t = ms / 1000
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%02d:%02d".format(t / 60, t % 60)
    }

    /** Writes the file's own length back into the media index when the index disagrees, so the wrong row is repaired
     *  rather than shown again on the next open. */
    private fun fixIndexDuration(item: LibItem) {
        val ms = durCache[item.uri.toString() + "|" + item.size] ?: return
        if (ms <= 0 || item.durMs <= 0) return
        if (kotlin.math.abs(ms - item.durMs) <= item.durMs / 50) return
        try {
            context.contentResolver.update(item.uri,
                ContentValues().apply { put(MediaStore.MediaColumns.DURATION, ms) }, null, null)
        } catch (_: Exception) {}
    }

    /** "720P | 13:29" for a video or "05:22" for a song: from the media index when it knows, else read from the file off the main thread. */
    private fun infoText(item: LibItem): String {
        val video = item.kind == FileKind.VIDEO
        // The index is a hint, the file is the answer. His 1.6.52 download is 1:27:15 in its own container and was
        // indexed as 5:00:35, and the row showed the index. Once the file has been read, its length wins when the two
        // disagree by more than two percent.
        val fileMs = if (video) durCache[item.uri.toString() + "|" + item.size] ?: -1L else -1L
        val ms = if (fileMs > 0 && (item.durMs <= 0 || kotlin.math.abs(fileMs - item.durMs) > item.durMs / 50)) fileMs else item.durMs
        if (ms > 0) return (if (video && item.vh > 0) "${item.vh}P | " else "") + clockText(ms)
        if (video) return videoInfo(item)
        val k = "a|" + item.uri.toString() + "|" + item.size
        metaCache[k]?.let { return it }
        val r = android.media.MediaMetadataRetriever()
        var out = ""
        try {
            r.setDataSource(context, item.uri)
            val d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (d > 0) out = clockText(d)
        } catch (_: Exception) {
        } finally { try { r.release() } catch (_: Exception) {} }
        metaCache[k] = out
        return out
    }

    /** Downloads page row, laid out like the reference list: no card. A video shows its picture; a song shows a vinyl disc
     *  with its cover picture inside. Then the name (two lines), quality / length / size, and the three-dot menu. */
    private fun refRow(item: LibItem, dp: Float, sub: Int): View {
        fun px(n: Int) = (n * dp).toInt()
        val video = item.kind == FileKind.VIDEO
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(8), px(6), px(8))
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setOnClickListener {
                if (selecting) toggleSelected(item)
                else if (showTrash) Toast.makeText(context, R.string.lib_trash_hint, Toast.LENGTH_SHORT).show() else open(item)
            }
            setOnLongClickListener {
                if (selecting) toggleSelected(item) else { selecting = true; selected.clear(); selected.add(item.uri.toString()); render() }
                true
            }
        }
        val tile = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = 8 * dp; setColor(if (video) 0x33808080 else Ui.sheetBg(context)) }
            clipToOutline = true
        }
        if (video) {
            tile.addView(ImageView(context).apply { setImageResource(R.drawable.ic_play); setColorFilter(0x88FFFFFF.toInt()) },
                FrameLayout.LayoutParams(px(26), px(26), Gravity.CENTER))
            // The same three attempts every other row gets: the thumbnailer, then again after the indexing beat, then a
            // frame out of the file itself. This branch kept the single plain call, which is why the one row he looks at
            // - a video on the Downloads page - stayed an empty square while the grid and the songs were fixed.
            loadArt(tile) {
                val bmp = rowArt(item.uri, item.name, false, 240, 240, item.path, item.size, item.mime)
                if (bmp != null) ui.post {
                    tile.removeAllViews()
                    tile.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bmp) },
                        FrameLayout.LayoutParams(-1, -1))
                }
            }
        } else {
            val disc = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(Ui.videoBg(context)); setStroke(px(2), Ui.ringStroke(context))
                }
            }
            // Fine groove rings so the black part reads as a record.
            for (inset in intArrayOf(7, 12)) disc.addView(View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x00000000); setStroke(1, Ui.surfaceSoft(context)) }
            }, FrameLayout.LayoutParams(px(74 - 2 * inset), px(74 - 2 * inset), Gravity.CENTER))
            val inner = FrameLayout(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.chipBg(context)) }
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height) }
                }
                addView(ImageView(context).apply { setImageResource(R.drawable.ic_note); setColorFilter(0xCCFFFFFF.toInt()) },
                    FrameLayout.LayoutParams(px(18), px(18), Gravity.CENTER))
            }
            disc.addView(inner, FrameLayout.LayoutParams(px(44), px(44), Gravity.CENTER))
            tile.addView(disc, FrameLayout.LayoutParams(px(74), px(74), Gravity.CENTER))
            loadArt(tile) {
                val bmp = rowArt(item.uri, item.name, true, 200, 200, item.path, item.size, item.mime)
                if (bmp != null) ui.post {
                    inner.removeAllViews()
                    inner.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bmp) },
                        FrameLayout.LayoutParams(-1, -1))
                }
            }
        }
        row.addView(tile, LinearLayout.LayoutParams(px(82), px(82)))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = item.name.substringBeforeLast('.', item.name); maxLines = 2; textSize = 15f
            setTextColor(Ui.primaryText(context))
            // Middle: the end of a name is what tells two files apart ("... - 1080p.mp4"), so the middle gives way.
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        val meta = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        meta.addView(ImageView(context).apply {
            setImageResource(if (video) R.drawable.ic_play else R.drawable.ic_note); setColorFilter(sub)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(14), px(14)).apply { marginEnd = px(6) })
        // The note the download earned sits inline after the size, because the size is what it qualifies
        // ("12.4 MB · saved without sound").
        val earned = if (item.saf) "" else FileNotes.get(context, item.name)
        val size = humanSize(item.size) + (if (earned.isEmpty()) "" else "  \u00B7  " + earned)
        val metaTv = TextView(context).apply { textSize = 12.5f; setTextColor(sub); maxLines = 1; text = size }
        meta.addView(metaTv)
        val key = (if (item.durMs > 0 || video) "" else "a|") + item.uri.toString() + "|" + item.size
        val known = if (item.durMs > 0) infoText(item) else metaCache[key]
        if (known != null) metaTv.text = if (known.isEmpty()) size else "$known  |  $size"
        // A video is checked against its own file once per session even when the index has a length, and a row the
        // index got wrong is corrected in place instead of being shown again.
        if (known == null || video) whenAttached(metaTv) {
            artPool.execute {
                val t = infoText(item)
                fixIndexDuration(item)
                ui.post { metaTv.text = if (t.isEmpty()) size else "$t  |  $size" }
            }
        }
        col.addView(meta, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(6) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(14) })
        val more = ImageView(context).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(sub)
            contentDescription = context.getString(R.string.lib_delete)
            setPadding(px(8), px(8), px(8), px(8))
            setOnClickListener { v -> itemMenu(item, v) }
        }
        if (selecting) {
            more.setOnClickListener { toggleSelected(item) }
            more.setPadding(px(9), px(9), px(9), px(9))
            more.setColorFilter(Ui.ink(context))
            val paint: (Boolean) -> Unit = { on ->
                more.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (on) setColor(Ui.gold(context)) else { setColor(0x00000000); setStroke(px(1), sub) }
                }
                if (on) more.setImageResource(R.drawable.ic_check) else more.setImageDrawable(null)
                row.setBackgroundColor(if (on) Ui.alpha(Ui.gold(context), 0x33) else 0x00000000)
            }
            paint(item.uri.toString() in selected)
            rowRefs[item.uri.toString()] = paint
        }
        row.addView(more, LinearLayout.LayoutParams(px(40), px(40)))
        return row
    }

    private fun rowFor(item: LibItem, dp: Float, sub: Int): View {
        fun px(n: Int) = (n * dp).toInt()
        if (!hub && (item.kind == FileKind.VIDEO || item.kind == FileKind.AUDIO)) return refRow(item, dp, sub)
        val flat = pendFlat && item.kind == FileKind.AUDIO
        val playingNow = flat && (PlaybackBridge.queueUris.getOrNull(PlaybackBridge.queueIdx) == item.uri.toString())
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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(px(16), px(5), px(16), px(5)) }
        }
        if (flat) { card.strokeWidth = 0; card.setCardBackgroundColor(Color.TRANSPARENT); card.cardElevation = 0f; card.maxCardElevation = 0f }
        val baseBg = card.cardBackgroundColor
        val baseStroke = card.strokeColor
        val baseStrokeW = card.strokeWidth
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(12), px(8), px(12))
        }
        val (tileRes, iconRes, badgeColor) = when (item.kind) {
            FileKind.VIDEO -> Triple(R.drawable.tile_teal, R.drawable.ic_play, Ui.accentMid(context))
            FileKind.AUDIO -> Triple(R.drawable.tile_orange, R.drawable.ic_note, 0xFFC99A5B.toInt())
            FileKind.IMAGE -> Triple(R.drawable.tile_green, R.drawable.ic_image, 0xFF8FA68A.toInt())
            FileKind.OTHER -> Triple(R.drawable.tile_purple, R.drawable.ic_file, 0xFF9A8AA8.toInt())
        }
        val tile = FrameLayout(context).apply { background = if (tileRes == R.drawable.tile_orange) Ui.tile(context) else context.getDrawable(tileRes) }
        tile.addView(ImageView(context).apply {
            setImageResource(iconRes); setColorFilter(Ui.ink(context))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        if (item.kind == FileKind.AUDIO) {
            // A song is recognised by its picture: a vinyl disc with the cover in the middle, like the reference list.
            tile.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Ui.tileBg(context)); setStroke(px(1), Ui.strokeMid(context))
            }
            tile.clipToOutline = true
            val inner = FrameLayout(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.chipBg(context)) }
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height) }
                }
                addView(ImageView(context).apply { setImageResource(R.drawable.ic_note); setColorFilter(0xCCFFFFFF.toInt()) },
                    FrameLayout.LayoutParams(px(16), px(16), Gravity.CENTER))
            }
            tile.addView(inner, FrameLayout.LayoutParams(px(38), px(38), Gravity.CENTER))
            loadArt(tile) {
                val bmp = rowArt(item.uri, item.name, true, 160, 160, item.path, item.size, item.mime)
                if (bmp != null) ui.post {
                    inner.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bmp) },
                        FrameLayout.LayoutParams(-1, -1))
                }
            }
        }
        if (item.kind == FileKind.VIDEO || item.kind == FileKind.IMAGE) {
            // Real preview picture from the system (video frame or image), loaded off the main thread.
            tile.clipToOutline = true
            loadArt(tile) {
                val bmp = try { context.contentResolver.loadThumbnail(item.uri, android.util.Size(180, 180), null) } catch (_: Exception) { null }
                if (bmp != null) ui.post {
                    tile.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bmp) },
                        FrameLayout.LayoutParams(-1, -1))
                }
            }
        }
        row.addView(tile, LinearLayout.LayoutParams(px(if (flat) 56 else 52), px(if (flat) 56 else 52)))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = item.name; maxLines = 1; textSize = 15.5f; paint.isFakeBoldText = true
            setTextColor(if (playingNow) Ui.gold(context) else Ui.primaryText(context))
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            textDirection = View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        val date = DateFormat.getMediumDateFormat(context).format(java.util.Date(item.addedSec * 1000))
        val meta = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (!flat) meta.addView(Ui.badge(context, kindLabel(item.kind), badgeColor))
        if (Favs.has(context, item.uri)) meta.addView(TextView(context).apply {
            text = "\u2605"; textSize = 14f; setTextColor(0xFFD9A441.toInt()); setPaddingRelative(px(8), 0, 0, 0)
        })
        meta.addView(TextView(context).apply {
            text = if (flat) (AudioMeta.peek(item).artist ?: humanSize(item.size)) else "${humanSize(item.size)}  \u00b7  $date"; textSize = 12.5f; setTextColor(sub)
            setPaddingRelative(if (flat) 0 else px(8), 0, 0, 0)
        })
        col.addView(meta, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(5) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { marginStart = px(12) })
        val more = ImageView(context).apply {
            setImageResource(R.drawable.ic_more); setColorFilter(sub)
            contentDescription = context.getString(R.string.lib_delete)
            setPadding(px(8), px(8), px(8), px(8))
            setOnClickListener { v -> itemMenu(item, v) }
        }
        if (selecting) {
            // Selection mode: a round check mark instead of the menu button.
            more.setOnClickListener { toggleSelected(item) }
            more.setPadding(px(9), px(9), px(9), px(9))
            more.setColorFilter(Ui.ink(context))
            // Selected: gold circle with a dark check mark and a gold card. Not selected: an empty ring.
            val paint: (Boolean) -> Unit = { on ->
                more.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (on) setColor(Ui.gold(context)) else { setColor(0x00000000); setStroke(px(1), sub) }
                }
                if (on) more.setImageResource(R.drawable.ic_check) else more.setImageDrawable(null)
                if (on) { card.strokeColor = Ui.gold(context); card.strokeWidth = px(2); card.setCardBackgroundColor(Ui.alpha(Ui.gold(context), 0x33)) }
                else { card.strokeColor = baseStroke; card.strokeWidth = baseStrokeW; card.setCardBackgroundColor(baseBg) }
            }
            paint(item.uri.toString() in selected)
            rowRefs[item.uri.toString()] = paint
        }
        row.addView(more, LinearLayout.LayoutParams(px(40), px(40)))
        card.addView(row)
        return card
    }

    /** Sets an audio file as the phone ringtone. Needs the "modify system settings" permission (asked once). */
    private fun setRingtone(item: LibItem) = Ringtone.set(context, item.uri, item.name, item.mime)

    /** Glass confirm dialog: a confirm button and a cancel button in the app's look. */
    private fun glassConfirm(title: String, message: String?, confirm: String, onConfirm: () -> Unit) {
        GlassDialog.build(context, title, message, confirm, onConfirm,
            context.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check,
            holdToConfirm = true).dialog.show()
    }

    private fun share(it: LibItem) {
        try {
            val mime = it.mime?.takeIf { m -> m.contains('/') } ?: "application/octet-stream"
            val send = Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, it.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // The grant travels with ClipData; without it the target app can open nothing.
                .apply { clipData = android.content.ClipData.newRawUri(it.name, it.uri) }
            context.startActivity(Intent.createChooser(send, it.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.lib_cannot_open, Toast.LENGTH_LONG).show()
        }
    }

    private fun open(it: LibItem, shuffleStart: Boolean = false) {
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
        // Songs: a fresh queue with the chosen song first and the other songs of this list (the open playlist, when inside one) in random order.
        // A song tapped in the list plays the list as shown (the chosen sort); only "Shuffle all" starts a random order.
        val queue = if (it.kind == FileKind.AUDIO && (hub || (inPlaylists && openPlaylist != null)))
            (if (shuffleStart) listOf(it) + shownNow.filter { v -> v.kind == FileKind.AUDIO && v.uri != it.uri }.shuffled()
                else shownNow.filter { v -> v.kind == FileKind.AUDIO })
        else if (it.kind == FileKind.VIDEO) shownNow.filter { v -> v.kind == it.kind } else emptyList()
        // Shuffle stays on only when the user asked for it just now; a plain tap plays the list in order.
        if (!shuffleStart && queue.isNotEmpty()) context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("play_shuffle", false).apply()
        context.startActivity(Intent(context, PlayerActivity::class.java)
            .setData(it.uri)
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_URIS, ArrayList(queue.map { v -> v.uri.toString() }))
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_NAMES, ArrayList(queue.map { v -> v.name }))
            .putExtra(PlayerActivity.EXTRA_QUEUE_INDEX, queue.indexOfFirst { v -> v.uri == it.uri })
            .putExtra(PlayerActivity.EXTRA_KIND, it.kind.name)
            .putExtra(PlayerActivity.EXTRA_NAME, it.name)
            .putExtra(PlayerActivity.EXTRA_MIME, it.mime))
        (context as? android.app.Activity)?.overridePendingTransition(R.anim.player_in, R.anim.stay)
    }

    /** MainActivity supplies this: Android's own delete dialog is the only way to remove a file this app did not
     *  create (another app's media, or a file from before a reinstall). */
    var requestDeviceDelete: ((List<Uri>) -> Unit)? = null

    fun refreshNow() { refresh() }

    /** Moves the file between Download/VidGrab and a hidden trash folder by rewriting its MediaStore path.
     *  Works for files this install created; files from an older install may refuse (shown as a message). */
    private fun moveTo(it: LibItem, path: String, doneMsg: Int) {
        try {
            val v = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, path) }
            if (context.contentResolver.update(it.uri, v, null, null) > 0) {
                Toast.makeText(context, doneMsg, Toast.LENGTH_SHORT).show()
                // The file moved: tell the media index, so the gallery drops the old place and knows the new one.
                it.path?.let { p -> try { android.media.MediaScannerConnection.scanFile(context, arrayOf(p), null, null) } catch (_: Exception) {} }
                if (path == TRASH_PATH) ensureTrashMarker()
            } else {
                Toast.makeText(context, R.string.lib_trash_failed, Toast.LENGTH_LONG).show()
            }
        } catch (_: Exception) {
            Toast.makeText(context, R.string.lib_trash_failed, Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    /** One empty .nomedia file in the trash folder, so a later scan does not index what is waiting there.
     *  Best effort: some phones refuse to index or create it, and that is not an error. */
    private fun ensureTrashMarker() {
        val p = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        if (p.getBoolean("trash_nomedia", false)) return
        try {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, ".nomedia")
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, TRASH_PATH)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val u = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            if (u != null) {
                context.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                p.edit().putBoolean("trash_nomedia", true).apply()
            }
        } catch (_: Exception) {}
    }

    /** A file WAGHA did not download: Android's delete dialog removes it from the phone for good. */
    private fun deleteOnDevice(list: List<LibItem>) {
        val ask = requestDeviceDelete
        if (ask == null || list.isEmpty()) {
            Toast.makeText(context, R.string.del_device_failed, Toast.LENGTH_LONG).show()
            return
        }
        finishSelection()
        ask(list.map { it.uri })
    }

    private fun toggleSelected(item: LibItem) {
        val k = item.uri.toString()
        if (!selected.add(k)) selected.remove(k)
        val upd = rowRefs[k]
        if (upd != null) { upd(k in selected); updateSelCount() }
        else render()
    }

    private fun selectedItems(): List<LibItem> =
        (items + trashItems).filter { it.uri.toString() in selected }

    private fun finishSelection() { selecting = false; selected.clear(); refresh() }

    /** The count, and the name of the one selected item so the panel says what it is acting on instead of floating
     *  over the list with nothing tying it to a row. */
    private fun updateSelCount() {
        val one = if (selected.size == 1) shownNow.firstOrNull { it.uri.toString() == selected.first() } else null
        val count = context.getString(R.string.sel_count, selected.size)
        selCount.text = if (one != null) count + " \u00b7 " + one.name else count
    }

    /** Delete (to trash) or restore every selected file, after one confirmation. */
    private fun moveSelected() {
        val list = selectedItems()
        if (list.isEmpty()) return
        val toPath = if (showTrash) LIVE_PATH else TRASH_PATH
        // Files WAGHA did not download (or files in a picked folder) have no trash of their own: they are deleted.
        val permanent = list.filter { it.external || it.saf }
        val trashable = list.filter { !it.external && !it.saf }
        val go = {
            var ok = 0
            for (it in trashable) {
                try {
                    val v = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, toPath) }
                    if (context.contentResolver.update(it.uri, v, null, null) > 0) {
                        ok++
                        it.path?.let { p -> try { android.media.MediaScannerConnection.scanFile(context, arrayOf(p), null, null) } catch (_: Exception) {} }
                    }
                } catch (_: Exception) {}
            }
            for (it in permanent) {
                if (it.external) continue   // deleted through Android's own dialog below
                try { if (removeForever(context, it)) ok++ } catch (_: Exception) {}
            }
            Toast.makeText(context, context.getString(if (showTrash) R.string.sel_restored else R.string.sel_moved, ok), Toast.LENGTH_SHORT).show()
            finishSelection()
            if (!showTrash) permanent.filter { it.external }.takeIf { it.isNotEmpty() }?.let { deleteOnDevice(it) }
        }
        if (showTrash) { go(); return }
        if (permanent.isNotEmpty()) {
            glassConfirm(context.getString(R.string.sel_forever_title, list.size), context.getString(R.string.lib_empty_trash_confirm),
                context.getString(R.string.lib_delete_forever)) { go() }
            return
        }
        glassConfirm(context.getString(R.string.sel_trash_title, list.size), null,
            context.getString(R.string.lib_move_to_trash)) { go() }
    }

    private fun deleteSelectedForever() {
        val list = selectedItems()
        if (list.isEmpty()) return
        glassConfirm(context.getString(R.string.sel_forever_title, list.size), context.getString(R.string.lib_empty_trash_confirm),
            context.getString(R.string.lib_delete_forever)) {
            val ext = list.filter { it.external }
            list.filter { !it.external }.forEach { removeForever(context, it) }
            finishSelection()
            if (ext.isNotEmpty()) deleteOnDevice(ext)
        }
    }

    private fun shareSelected() {
        val list = selectedItems()
        if (list.isEmpty()) return
        try {
            val mimes = list.mapNotNull { it.mime }.distinct()
            val type = if (mimes.size == 1) mimes[0] else "*/*"
            val clip = android.content.ClipData.newRawUri(list[0].name, list[0].uri)
            for (i in 1 until list.size) clip.addItem(android.content.ClipData.Item(list[i].uri))
            val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(list.map { it.uri }))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = clip }
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.lib_cannot_open, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(it: LibItem) {
        // A song or video that was already on the phone: deleting it needs Android's own dialog, and the message
        // says so plainly before anything happens.
        if (it.external) {
            glassConfirm(context.getString(R.string.del_device_title), context.getString(R.string.del_device_body, it.name),
                context.getString(R.string.lib_delete_forever)) { deleteOnDevice(listOf(it)) }
            return
        }
        if (it.saf) { confirmDeleteForever(it); return }   // files in a picked folder have no trash
        glassConfirm(context.getString(R.string.lib_trash_title), it.name,
            context.getString(R.string.lib_move_to_trash)) { moveTo(it, TRASH_PATH, R.string.lib_moved) }
    }

    private fun confirmDeleteForever(it: LibItem) {
        glassConfirm(context.getString(R.string.lib_delete_title), it.name,
            context.getString(R.string.lib_delete_forever)) {
            removeForever(context, it)
            refresh()
        }
    }

    private fun confirmEmptyTrash() {
        glassConfirm(context.getString(R.string.lib_empty_trash), context.getString(R.string.lib_empty_trash_confirm),
            context.getString(R.string.lib_delete_forever)) {
            trashItems.forEach { removeForever(context, it) }
            refresh()
        }
    }}


/** The Player tab's list: reports a clearly horizontal finger swipe (1 = left, next page; -1 = right, previous page).
 *  It only watches the touches, so taps, long presses and vertical scrolling work as before. */
private class SwipeScroll(context: Context, private val dp: Float, private val onSwipe: (Int) -> Unit,
                          private val canSwipe: (Int) -> Boolean, private val onNearEnd: () -> Unit) : ScrollView(context) {
    /** Set when a downward drag at the very top should be read as a pull-to-refresh, not a scroll. */
    private var pullArmed = false
    /** What a pull asks for: a real rescan and re-query, set by the page that owns this scroller. */
    var onPull: (() -> Unit)? = null
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        val c = getChildAt(0) ?: return
        if (c.bottom - (height + t) < 1400) onNearEnd()
    }

    private var x0 = 0f
    private var y0 = 0f
    private var t0 = 0L
    private var tracking = false
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    /** A clearly horizontal drag is taken from the rows: the row under the finger gets a cancel, so a swipe never counts as a tap. */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && tracking) {
            val mdx = ev.x - x0; val mdy = ev.y - y0
            if (Math.abs(mdx) > touchSlop && Math.abs(mdx) > Math.abs(mdy)) return true
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        var dir = 0
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = ev.x; y0 = ev.y; t0 = ev.eventTime; tracking = true }
            // One ACTION_MOVE branch. There used to be two: the second one, the one that armed the pull, could never
            // run, because a when() takes the first matching branch and the first ACTION_MOVE above already claimed
            // it. That is why pull-to-refresh never fired on this page - it was not a regression, the gesture was
            // never armed at all. Both jobs now happen here.
            MotionEvent.ACTION_MOVE -> if (tracking) {
                val mdx = ev.x - x0
                val mdy = ev.y - y0
                // Claim the drag early, but only while the hub can still move in this direction; at the
                // last section the drag falls through to the outer main-tab pager, which takes it from there.
                if (Math.abs(mdx) > 4 * dp && Math.abs(mdx) > Math.abs(mdy)) {
                    val d = if (mdx < 0) 1 else -1
                    if (canSwipe(d)) parent?.requestDisallowInterceptTouchEvent(true)
                }
                // A downward drag at the very top is the pull. Armed only there, so an ordinary scroll never asks for
                // a rescan.
                if (!pullArmed && scrollY <= 0 && mdy > 56 * dp && Math.abs(mdx) < 40 * dp) pullArmed = true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> { tracking = false; pullArmed = false }
            MotionEvent.ACTION_UP -> if (tracking) {
                tracking = false
                if (pullArmed) { pullArmed = false; post { onPull?.invoke() } }
                val dx = ev.x - x0
                val dy = ev.y - y0
                if (Math.abs(dx) > 72 * dp && Math.abs(dx) > 2 * Math.abs(dy) && ev.eventTime - t0 < 800) dir = if (dx < 0) 1 else -1
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        if (dir != 0) post { onSwipe(dir) }
        return handled
    }
}

/** Thin circular progress ring drawn around the mini-player's play button. */
private class Ring(context: Context, private val dp: Float) : View(context) {
    var fraction: Float = 0f
        set(v) { field = v; invalidate() }
    var color: Int = 0xFFFFFFFF.toInt()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val box = RectF()

    override fun onDraw(c: Canvas) {
        val w = 2.5f * dp
        track.strokeWidth = w; arc.strokeWidth = w
        track.color = (color and 0x00FFFFFF) or 0x44000000
        arc.color = color
        val half = w / 2f + 1f
        box.set(half, half, width - half, height - half)
        c.drawOval(box, track)
        if (fraction > 0f) c.drawArc(box, -90f, 360f * fraction, false, arc)
    }
}
