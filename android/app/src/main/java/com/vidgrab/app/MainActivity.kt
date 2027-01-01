package com.vidgrab.app

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    companion object {
        /** Launcher shortcuts send this action with the tab index in [OPEN_TAB_EXTRA]. */
        const val OPEN_TAB_ACTION = "com.vidgrab.app.OPEN_TAB"
        /** Open a YouTube page inside the app's own YouTube tab (used when a video cannot play in the player). */
        const val OPEN_YT_ACTION = "com.vidgrab.app.OPEN_YT"
        const val OPEN_TAB_EXTRA = "tab"
        const val OPEN_YT_EXTRA = "url"
        /**
         * Debug builds only: open the send half of a transfer over the internet with this file, skipping the system file
         * picker. It exists so the transfer can be tested end to end on an emulator, where a scripted tap inside the picker
         * does not reliably return a file. A release build ignores it.
         */
        const val NET_TEST_ACTION = "com.vidgrab.app.NET_TEST_SEND"
        const val NET_TEST_EXTRA = "file"
        /** Links the user shared or copied that already opened the quality sheet, so a dismissed sheet stays dismissed. */
        private val autoOpened = java.util.LinkedHashSet<String>()

        private const val GITHUB_URL = "https://github.com/AhmedDevX"
        private const val FACEBOOK_URL = "https://www.facebook.com/share/1Bf8gwKPaJ/"
        private const val WHATSAPP_URL = "https://wa.me/201280443768"
        private const val REPO_URL = "https://github.com/AhmedDevX/vidgrab"
        // ---- Support page details. PLACEHOLDERS: empty values hide the matching button.
        // These are public in this open-source app; keep them out of README and release notes.
        /** InstaPay payment link from InstaPay > Request money > share link (looks like https://ipn.eg/S/name/instapay/...). */
        private const val INSTAPAY_LINK = "https://ipn.eg/S/ahmed01280443768/instapay/0OMfMX"
        /** InstaPay address (IPA), copied to the clipboard on tap (looks like name@instapay). */
        private const val INSTAPAY_IPA = "ahmed01280443768@instapay"
        /** Wallet provider name shown on the button (for example "Vodafone Cash"). */
        private const val WALLET_PROVIDER = "Orange Cash"
        /** Wallet number, copied to the clipboard on tap. */
        private const val WALLET_NUMBER = "01280443768"
        /** Optional USSD code opened in the dialer (Orange Cash menu on Orange lines, from orange.eg). Empty = no dial option. */
        private const val WALLET_USSD = "#7115#"
        private const val INSTAPAY_PACKAGE = "com.egyptianbanks.instapay"
        /** My Orange Egypt / Orange Max it app. */
        private const val WALLET_APP_PACKAGE = "com.orange.mobinilandme"
        /** Rabt repo and releases (the repo is named "rapt"). If empty, the Rabt button opens the GitHub profile. */
        private const val RABT_URL = "https://github.com/AhmedDevX/rapt/releases/latest"
        /** How long the yt-dlp read defers to the fast player read before it takes the rows itself. Within this
         *  window the player read owns the rows and the sheet. */
        private const val FAST_READ_LIMIT_MS = 5000L
        /** How long the fast player read keeps trying after that window has closed. Its answer is used only if the
         *  yt-dlp read has not written the rows yet, so nothing is ever rewritten on screen; it is just never
         *  thrown away while it is still the sooner answer. */
        private const val FAST_READ_CEILING_MS = 15000L
        /** Ceiling for one yt-dlp read of a link on this screen: the socket wait and the retry counts, so a
         *  connection that stalls costs seconds instead of the extractor's own default (20 s per request, three
         *  extractor retries, then this screen reads the link a second time with the other player client). */
        private const val READ_SOCKET_TIMEOUT = "10"
        private const val READ_RETRIES = "2"
    }

    private val urlRegex = Regex("https?://\\S+")

    private lateinit var urlInput: EditText
    private lateinit var infoText: TextView
    private lateinit var qualityGroup: android.widget.LinearLayout
    private lateinit var progressBar: ProgressBar
    private var glowBar: GlowProgress? = null
    /** The download button while it is showing the progress of the job it started. */
    private var downloadProgress: com.vidgrab.app.motion.ButtonToProgress? = null
    private var progressCard: View? = null
    private var progressRunning = false
    private lateinit var statusText: TextView

    private lateinit var filesLabel: TextView
    private lateinit var devicesHint: TextView
    private lateinit var deviceList: ListView
    private lateinit var sendStatus: TextView
    private lateinit var receiveButton: Button
    private lateinit var receiveStatus: TextView
    private lateinit var fingerprintText: TextView
    private lateinit var receiveQr: ImageView
    private lateinit var sendModeGroup: com.google.android.material.button.MaterialButtonToggleGroup
    private lateinit var sendHint: TextView

    /** "nearby" (Bluetooth + Wi-Fi Direct) or "wifi" (same network). */
    private var sendMode = "nearby"
    private var nearbySender: NearbySender? = null
    private var nearbyPeers = listOf<NearbyPeer>()
    private var codeDialog: android.app.Dialog? = null
    private var pendingNearbyAction: (() -> Unit)? = null
    private var onNearbyDenied: (() -> Unit)? = null

    private val prefs by lazy { getSharedPreferences("vidgrab_settings", MODE_PRIVATE) }
    private val pinStore by lazy { PinStore(this) }
    private var nsd: Nsd? = null
    private var devices = listOf<DiscoveredDevice>()
    /** Receivers added by scanning their pairing QR code: no discovery needed, trusted only on an exact fingerprint match. */
    private val qrDevices = mutableListOf<DiscoveredDevice>()
    private fun wifiDevices(): List<DiscoveredDevice> = qrDevices + devices
    private val scanLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringExtra("payload")?.let { onScanned(it) }
    }
    private var pickedUris = listOf<Uri>()
    private var receiving = false
    private var offerDialog: android.app.Dialog? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var directUrl: String? = null
    private val qualityRows = mutableListOf<QualityRow>()
    private var selectedQuality = 0
    /** True only after the user tapped a quality in the picker for the current link; the Download button shows only then,
     *  so a closed picker can never leave the default (best video) quality to be downloaded by mistake. */
    private var qualityChosen = false
    private fun updateDownloadButton() {
        findViewById<View>(R.id.downloadButton)?.visibility = if (qualityChosen) View.VISIBLE else View.GONE
    }

    /** The file chosen for a transfer over the internet. */
    private val netSendPick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        // Coming back from the system picker is the one place where a broken file or a platform surprise would otherwise
        // close the app with no explanation. Say what happened and keep the app up.
        try {
            NetShareUi.send(this, uri)
        } catch (t: Throwable) {
            android.util.Log.e("WAGHA", "the send screen could not open", t)
            toast((t.message ?: t.javaClass.simpleName))
        }
    }

    private val backupSave = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val n = try { contentResolver.openOutputStream(uri)?.use { Backup.write(this, it) } ?: -1 } catch (_: Exception) { -1 }
            runOnUiThread { toast(if (n >= 0) getString(R.string.backup_saved, n) else getString(R.string.backup_failed)) }
        }.start()
    }
    private val backupOpen = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val n = try { contentResolver.openInputStream(uri)?.use { Backup.read(this, it) } ?: -1 } catch (_: Exception) { -1 }
            runOnUiThread { toast(if (n >= 0) getString(R.string.restore_done, n) else getString(R.string.restore_bad)) }
        }.start()
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** The optional "show every song and video on the phone" switch needs the media permission first. */
    private val imagesPermission =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { playerHub?.refresh() }
    private val mediaPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val ok = result.isNotEmpty() && result.values.all { it }
            if (!ok) {
                DeviceMedia.setEnabled(this, false)
                toast(getString(R.string.scan_media_denied))
            }
            library?.refresh()
        }

    private val nearbyPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val ok = result.isNotEmpty() && result.values.all { it }
            val action = pendingNearbyAction
            val denied = onNearbyDenied
            pendingNearbyAction = null
            onNearbyDenied = null
            if (ok) action?.invoke() else denied?.invoke()
        }

    /** Gallery photo as the app background: decoded with the right rotation, shrunk, saved privately. */
    private val pickBg = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val bmp = android.graphics.ImageDecoder.decodeBitmap(
                        android.graphics.ImageDecoder.createSource(contentResolver, uri)
                    ) { dec, info, _ ->
                        val m = maxOf(info.size.width, info.size.height)
                        if (m > 1600) {
                            val k = 1600f / m
                            dec.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
                        }
                        dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    Ui.photoFile(this@MainActivity).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                    true
                } catch (_: Throwable) { false }
            }
            if (ok) {
                prefs.edit().putString("theme", "photo").apply()
                recreate()
            } else Toast.makeText(this@MainActivity, R.string.bg_failed, Toast.LENGTH_LONG).show()
        }
    }

    /** The four looks shown in the picker. IconSand is the default alias (Dark). */
    private val iconAliases = listOf(
        "IconSand" to R.string.icon_dark, "IconLight" to R.string.icon_light,
        "IconGlass" to R.string.icon_glass, "IconColor" to R.string.icon_appcolor)
    /** Older icon aliases stay in the manifest (removing one that is enabled would leave the app without a launcher icon);
     *  they are hidden from the picker and any pick turns them off. */
    private val legacyAliases = listOf("IconOcean", "IconRose", "IconGreen", "IconDark", "IconGlassDark")

    private fun aliasEnabled(name: String): Boolean {
        val st = packageManager.getComponentEnabledSetting(android.content.ComponentName(this, "com.vidgrab.app.$name"))
        return st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (st == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && name == "IconSand")
    }

    private fun showIconPicker() {
        val cur = iconAliases.indexOfFirst { aliasEnabled(it.first) }
        val previews = listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_light, R.mipmap.ic_launcher_glass, R.mipmap.ic_launcher_color)
        GlassMenu.show(this, getString(R.string.icon_pick), iconAliases.mapIndexed { which, (_, res) ->
            GlassMenu.Entry(previews[which], getString(res), false, which == cur, true) {
                // Enable the chosen alias first, then disable the others, so the app always has a launcher icon.
                iconAliases.forEachIndexed { i, (n, _) ->
                    if (i == which) packageManager.setComponentEnabledSetting(
                        android.content.ComponentName(this, "com.vidgrab.app.$n"),
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                }
                (iconAliases.filterIndexed { i, _ -> i != which }.map { it.first } + legacyAliases).forEach { n ->
                    packageManager.setComponentEnabledSetting(
                        android.content.ComponentName(this, "com.vidgrab.app.$n"),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                }
                Toast.makeText(this, R.string.icon_note, Toast.LENGTH_LONG).show()
            }
        })
    }

    private var dlFolderRefresh: (() -> Unit)? = null
    private val pickDlFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> saveDlFolder(uri) }
    /** The picker opened on one storage (internal or SD card), from the storage list in Settings. */
    private val pickDlVolume = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        saveDlFolder(if (r.resultCode == RESULT_OK) r.data?.data else null)
    }
    private fun saveDlFolder(uri: Uri?) {
        if (uri == null) return
        val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            contentResolver.takePersistableUriPermission(uri, rw)
        } catch (_: Exception) {
            toast(getString(R.string.dlset_folder_fail)); return
        }
        DlPrefs.treeUri(this)?.let { old ->
            if (old != uri.toString()) try { contentResolver.releasePersistableUriPermission(Uri.parse(old), rw) } catch (_: Exception) {}
        }
        DlPrefs.setTreeUri(this, uri.toString())
        // The files this folder holds are visible from this moment, which is when a list restored before the pick can
        // find its files again.
        Thread { try { Backup.repair(this@MainActivity) } catch (_: Throwable) {} }.start()
        // His data has to survive a reinstall without him remembering to export it: a copy in the same folder as the
        // downloads every day, and on a fresh install the copy that is already there is offered before anything is
        // written over it. allowBackup stays false on purpose (the device identity key and the pairing pins), so this
        // file is the whole of the safety net.
        Thread {
            try {
                val found = if (Backup.isFresh(this@MainActivity)) Backup.autoRead(this@MainActivity) else -1
                if (found > 0) {
                    runOnUiThread {
                        try {
                            androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                                .setTitle(getString(R.string.backup_found_title))
                                .setMessage(getString(R.string.backup_found_body, found))
                                .setPositiveButton(getString(R.string.backup_found_yes)) { _, _ ->
                                    Thread {
                                        val n = Backup.autoRestore(this@MainActivity)
                                        runOnUiThread {
                                            toast(if (n >= 0) getString(R.string.restore_done, n) else getString(R.string.restore_bad))
                                        }
                                    }.start()
                                }
                                .setNegativeButton(getString(R.string.backup_found_no), null)
                                .show()
                        } catch (_: Throwable) {}
                    }
                } else {
                    Backup.autoWrite(this@MainActivity)
                }
            } catch (_: Throwable) {}
        }.start()
        dlFolderRefresh?.invoke()
        refreshLibraries()
    }

    private val pickFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) {
                pickedUris = uris
                filesLabel.text = uris.joinToString(", ") { displayName(it) }.take(400)
            }
        }

    // Three imports, all in the Player tab: videos (Videos page), songs (Songs page), shared playlist files (Playlists page).
    private val importVideo =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) importAudioFiles(uris)
        }
    private val importAudio =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) importAudioFiles(uris)
        }
    private val importPlaylist =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) importAudioFiles(uris)
        }

    // ---- long imports and exports: one at a time, streamed file by file, with a progress card and a Stop button.
    private val opCancel = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var opRunning = false
    private var exportPending: List<LibItem> = emptyList()
    private val exportTree =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            val chosen = exportPending
            exportPending = emptyList()
            if (tree != null && chosen.isNotEmpty()) exportFiles(tree, chosen)
        }

    private fun startExport(chosen: List<LibItem>) {
        if (opRunning) { Toast.makeText(this, R.string.op_busy, Toast.LENGTH_SHORT).show(); return }
        exportPending = chosen
        exportTree.launch(null)
    }

    /** Copy [input] to [out] in 256 KB steps, reporting bytes as they go. False when the user pressed Stop. */
    private fun copyWithProgress(input: java.io.InputStream, out: java.io.OutputStream, onBytes: (Long) -> Unit): Boolean {
        val buf = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            if (opCancel.get()) return false
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
            onBytes(total)
        }
        return true
    }

    /** Progress to the card, at most about four times a second so a long copy never floods the main thread. */
    private fun progressPoster(): (String, String, Float) -> Unit {
        var last = 0L
        return { title, detail, fraction ->
            val now = android.os.SystemClock.uptimeMillis()
            if (now - last >= 250 || fraction >= 1f) {
                last = now
                runOnUiThread { playerHub?.showProgress(title, detail, fraction) }
            }
        }
    }

    private fun beginOp(): Boolean {
        if (opRunning) { Toast.makeText(this, R.string.op_busy, Toast.LENGTH_SHORT).show(); return false }
        opRunning = true; opCancel.set(false)
        return true
    }

    private fun endOp(msg: String) {
        opRunning = false
        runOnUiThread {
            playerHub?.hideProgress()
            refreshLibraries()
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun exportFiles(tree: Uri, files: List<LibItem>) {
        if (!beginOp()) return
        val post = progressPoster()
        Thread {
            var ok = 0; var failed = 0
            val sizes = files.map { querySize(it.uri) }
            val known = sizes.all { it > 0 }
            val totalBytes = sizes.sumOf { it.coerceAtLeast(0) }
            var doneBytes = 0L
            val root = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
            for ((i, f) in files.withIndex()) {
                if (opCancel.get()) break
                val title = getString(R.string.op_exporting, i + 1, files.size)
                post(title, f.name, if (known && totalBytes > 0) doneBytes.toFloat() / totalBytes else i.toFloat() / files.size)
                var doc: Uri? = null
                try {
                    val mime = contentResolver.getType(f.uri) ?: if (f.kind == FileKind.VIDEO) "video/*" else "audio/*"
                    doc = android.provider.DocumentsContract.createDocument(contentResolver, root, mime, f.name)
                        ?: throw java.io.IOException("create")
                    val src = contentResolver.openInputStream(f.uri) ?: throw java.io.IOException("read")
                    val dst = contentResolver.openOutputStream(doc) ?: throw java.io.IOException("write")
                    val base = doneBytes
                    val finished = src.use { input -> dst.use { out ->
                        copyWithProgress(input, out) { b ->
                            post(title, f.name, if (known && totalBytes > 0) (base + b).toFloat() / totalBytes else (i + 0.5f) / files.size)
                        }
                    } }
                    if (finished) { ok++; doneBytes += sizes[i].coerceAtLeast(0) }
                    else try { android.provider.DocumentsContract.deleteDocument(contentResolver, doc) } catch (_: Exception) { }
                } catch (_: Exception) {
                    try { doc?.let { android.provider.DocumentsContract.deleteDocument(contentResolver, it) } } catch (_: Exception) { }
                    if (!opCancel.get()) failed++
                }
            }
            var msg = getString(R.string.export_result, ok)
            if (failed > 0) msg += " \u00b7 " + getString(R.string.import_failed, failed)
            if (opCancel.get()) msg += " \u00b7 " + getString(R.string.op_stopped)
            endOp(msg)
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyTheme()
        super.onCreate(savedInstanceState)
        if (CertCheck.repackaged(this)) {
            blockedCopy = true
            CrashLog.note(this, "certificate check: the installed APK is signed with a key this build does not expect")
            CertCheck.showAndClose(this); return   // unofficial repackaged copy
        }
        setContentView(R.layout.activity_main)
        // A reminder that was never armed (a phone restart without the boot broadcast, a force stop, an update) is put
        // back here; this does nothing when a future alarm is already set.
        try { DhikrReminder.ensureArmed(this) } catch (_: Throwable) { }
        // If the exact-alarm access is missing, the system dialog opens here rather than never: a background arm cannot
        // open one, so the app asks the next time it is in front of him.
        try { DhikrReminder.maybeAskExact(this) } catch (_: Throwable) { }
        // 1.5.74: a normal download is the video or the song only, with no subtitles. The old defaults had them on,
        // so they are switched off once here; Settings > Subtitles turns them back on, and any saved video can get
        // its subtitles later from the player or its file menu without downloading the video again.
        if (!prefs.getBoolean("subs_off_1574", false)) {
            prefs.edit().putBoolean("sub_auto", false).putBoolean("sub_save_always", false)
                .putBoolean("subs_off_1574", true).apply()
        }
        // Start the download engine in the background now, so the first download does not wait for it (it unpacks on first use).
        Thread { try { Engine.warm(applicationContext) } catch (_: Exception) {} }.apply { isDaemon = true; start() }
        restyleXmlButtons(findViewById(android.R.id.content))

        urlInput = findViewById(R.id.urlInput)
        infoText = findViewById(R.id.infoText)
        qualityGroup = findViewById(R.id.qualityGroup)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)
        // Glass card with the animated progress bar replaces the plain bar + text.
        (progressBar.parent as? LinearLayout)?.let { col ->
            val dp = resources.displayMetrics.density
            val at = col.indexOfChild(progressBar)
            col.removeView(progressBar); col.removeView(statusText)
            glowBar = GlowProgress(this)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = 20 * dp; setColor(getColor(R.color.card_fill))
                    setStroke(dp.toInt().coerceAtLeast(1), getColor(R.color.card_stroke))
                }
                setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
                addView(glowBar, LinearLayout.LayoutParams(-1, -2))
                addView(statusText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
            }
            card.visibility = View.GONE
            progressCard = card
            col.addView(card, at, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * dp).toInt() })
        }
        filesLabel = findViewById(R.id.filesLabel)
        devicesHint = findViewById(R.id.devicesHint)
        deviceList = findViewById(R.id.deviceList)
        deviceList.setOnItemClickListener { _, _, pos, _ ->
            // The last row of the Same Wi-Fi list opens the QR scanner instead of picking a device.
            if (sendMode == "wifi" && pos == wifiDevices().size) {
                deviceList.setItemChecked(pos, false)
                if (wifiDevices().isNotEmpty()) deviceList.setItemChecked(0, true)
                scanLauncher.launch(Intent(this, ScanActivity::class.java))
            }
        }
        sendStatus = findViewById(R.id.sendStatus)
        receiveButton = findViewById(R.id.receiveButton)
        receiveStatus = findViewById(R.id.receiveStatus)
        fingerprintText = findViewById(R.id.fingerprintText)
        receiveQr = findViewById(R.id.receiveQr)

        window.setBackgroundDrawable(Ui.background(this))
        QUALITIES.forEachIndexed { index, q ->
            val row = QualityRow(this, q) { selectQuality(index); qualityChosen = true; updateDownloadButton(); qualityDialog?.dismiss() }
            qualityGroup.addView(row.view)
            row.view.translationY = 36f
            row.view.animate().translationY(0f).setDuration(280).setStartDelay(index * 45L).start()
            qualityRows += row
        }
        selectQuality(0)
        // The list of qualities no longer sits on the page: it opens in a picker after a link is read (page stays short).
        qualityGroup.visibility = View.GONE
        findViewById<View>(R.id.sizeNote)?.visibility = View.GONE
        findViewById<com.google.android.material.button.MaterialButton>(R.id.downloadButton).apply {
            backgroundTintList = null
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.goldTop(this@MainActivity), Ui.goldDeep(this@MainActivity))).apply { cornerRadius = 28 * resources.displayMetrics.density }
            setTextColor(Ui.ink(this@MainActivity))
        }

        setupSearch()
        setupBrowser()
        findViewById<Button>(R.id.fetchButton).setOnClickListener { fetchInfo() }
        updateDownloadButton()
        findViewById<Button>(R.id.downloadButton).setOnClickListener { startDownload() }
        // The main button turns into the progress once it is tapped. (The magnetic pull was dropped: a
        // touchscreen has no pointer to lean toward, and on his phone it read as no effect at all.)
        (findViewById<View>(R.id.downloadButton) as? android.widget.TextView)?.let {
            downloadProgress = com.vidgrab.app.motion.ButtonToProgress(it, getString(R.string.download))
        }
        // The downloads page leans with the scroll.
        findViewById<View>(R.id.downloadScroll)?.let { com.vidgrab.app.motion.VelocityTilt.attach(it) }
        findViewById<Button>(R.id.updateEngineButton).setOnClickListener { updateEngine() }
        refreshEngineVersion()
        findViewById<Button>(R.id.pickFilesButton).setOnClickListener {
            pickFiles.launch(arrayOf("*/*"))
        }
        findViewById<Button>(R.id.sendAppButton).setOnClickListener { pickThisApp() }
        findViewById<Button>(R.id.refreshDevicesButton).setOnClickListener { refreshDevices() }
        findViewById<Button>(R.id.pairSendButton).setOnClickListener { pairAndSend() }
        findViewById<Button>(R.id.openShareButton).setOnClickListener {
            startActivity(Intent(this, ShareActivity::class.java))
        }
        receiveButton.setOnClickListener { toggleReceive() }
        setupSendMode()

        setupBottomNav()
        setupSettings()
        setupSettingsMenu()
        styleUrlBar()
        applyHomeMark()
        buildHomeHero()
        buildQualityRow()
        buildSubtitleRow()
        (findViewById<View>(R.id.pageSettings) as? PullScroll)?.onPull = {
            runOnUiThread {
                try {
                    findViewById<TextView>(R.id.versionPill).text =
                        "v" + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" })
                    toast(getString(R.string.lib_refreshed))
                } catch (_: Throwable) { }
            }
        }
        findViewById<TextView>(R.id.versionPill).apply {
            text = "v" + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" })
            // The pill's gradient is a drawable, so the sky theme gets its own copy of the same shape.
            if (Ui.sky(this@MainActivity)) {
                setBackgroundResource(R.drawable.btn_gradient_sky)
                setTextColor(Ui.ink(this@MainActivity))
            }
        }
        showOwnFingerprint()
        Updater.checkOnOpen(this)

        findViewById<Button>(R.id.helpButton).setOnClickListener { showHelp() }
        findViewById<Button>(R.id.whatsNewButton).setOnClickListener { WhatsNew.showAll(this) }
        findViewById<Button>(R.id.updateButton).let { ub -> ub.setOnClickListener { Updater.checkNow(this, ub) } }
        findViewById<Button>(R.id.githubButton).setOnClickListener { openInApp(GITHUB_URL, "com.github.android") }
        findViewById<Button>(R.id.facebookButton).setOnClickListener { openInApp(FACEBOOK_URL, "com.facebook.katana", "com.facebook.lite") }
        findViewById<Button>(R.id.whatsappButton).setOnClickListener { openInApp(WHATSAPP_URL, "com.whatsapp", "com.whatsapp.w4b") }
        findViewById<Button>(R.id.starButton).setOnClickListener { openLink(REPO_URL) }
        findViewById<Button>(R.id.instapayButton).apply {
            visibility = if (INSTAPAY_IPA.isEmpty() && INSTAPAY_LINK.isEmpty()) View.GONE else View.VISIBLE
            text = getString(R.string.support_instapay) + if (INSTAPAY_IPA.isEmpty()) "" else "\n" + INSTAPAY_IPA
            setOnClickListener { supportInstaPay() }
        }
        findViewById<Button>(R.id.walletButton).apply {
            visibility = if (WALLET_NUMBER.isEmpty()) View.GONE else View.VISIBLE
            text = getString(R.string.support_wallet) + "\n" +
                (if (WALLET_PROVIDER.isEmpty()) "" else "$WALLET_PROVIDER: ") + WALLET_NUMBER
            setOnClickListener { supportWallet() }
        }
        // Rabt row: opens the Rabt releases page; falls back to the GitHub profile if RABT_URL is empty.
        findViewById<View>(R.id.rabtButton).setOnClickListener {
            openLink(if (RABT_URL.isNotEmpty()) RABT_URL else GITHUB_URL)
        }
        if (!prefs.getBoolean("welcome_shown", false)) {
            prefs.edit().putBoolean("welcome_shown", true).apply()
            WhatsNew.markSeen(this)
            showWelcome()
            // First launch after an install: if this install can see no downloads, the files from a previous one may
            // still be in Download/VidGrab, and one line pointing at the folder saves a support question later.
            RestoreHint.maybeShow(this) { msg -> toast(msg) }
        } else {
            WhatsNew.showWhenReady(this)
        }
        // Once per install/update: ask which offline translation languages to download (skippable).
        TransPacks.maybeAsk(this)

        handleIntent(intent)
        lifecycleScope.launch {
            ProgressBus.state.collect { s -> s?.let { render(it) } }
        }
        lifecycleScope.launch {
            ReceiveBus.state.collect { s -> renderReceive(s) }
        }
        lifecycleScope.launch {
            ReceiveBus.pendingCode.collect { pair ->
                if (pair == null) {
                    codeDialog?.dismiss()
                    codeDialog = null
                } else if (codeDialog?.isShowing != true) {
                    whenUnlocked { if (!isFinishing && codeDialog?.isShowing != true) showIncomingCode(pair.first, pair.second) }
                }
            }
        }
        lifecycleScope.launch {
            ReceiveBus.pendingOffer.collect { text ->
                if (text != null) {
                    whenUnlocked { if (!isFinishing && offerDialog?.isShowing != true) showOfferDialog(text) }
                } else {
                    offerDialog?.dismiss()
                    offerDialog = null
                }
            }
        }
    }

    private var blockedCopy = false   // set when CertCheck closed an unofficial copy: the rest of the screen was never built

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (blockedCopy) return
        handleIntent(intent)
    }

    private var browser: BrowserPage? = null

    private var youtube: YouTubePage? = null

    private fun setupBrowser() {
        val b = try {
            BrowserPage(
                this,
                onDownloadPage = { url ->
                    urlInput.setText(url)
                    navBar.select(0)
                    fetchInfo()
                },
                onFileDownload = { req -> startFileDownload(req) },
            ).also { it.build() }
        } catch (e: Throwable) { CrashLog.write(this, Thread.currentThread(), e); null }
        browser = b
        findViewById<android.widget.FrameLayout>(R.id.pageBrowse).addView(b?.root ?: failedPage())
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onStart() {
        super.onStart()
        try { PrayerWidget.refreshLocation(this); PrayerWidget.refreshAll(this) } catch (_: Throwable) {}
        AppLock.onStart(this)
    }

    override fun onStop() {
        super.onStop()
        AppLock.onStop(this)
    }

    override fun onBackPressed() {
        if (blockedCopy) { finishAndRemoveTask(); return }
        if (AppLock.locked()) { moveTaskToBack(true); return }
        val onBrowse = findViewById<View>(R.id.pageBrowse).visibility == View.VISIBLE
        if (onBrowse) {
            if (browser?.onBack() == true) return
            selectPage(0); return      // leave Browse, back to the Download page
        }
        val onSendOrReceive = findViewById<View>(R.id.pageSend).visibility == View.VISIBLE ||
            findViewById<View>(R.id.pageReceive).visibility == View.VISIBLE
        if (onSendOrReceive) { selectPage(6); return }   // back to the Share hub
        val onYoutube = findViewById<View>(R.id.pageYoutube).visibility == View.VISIBLE
        if (onYoutube && youtube?.onBack() == true) return
        if (findViewById<View>(R.id.pagePlayer).visibility == View.VISIBLE && playerHub?.onBack() == true) return
        if (settingsSubs.isNotEmpty()) { closeSettingsSub(); return }
        super.onBackPressed()
    }

    private fun startFileDownload(req: BrowserPage.FileRequest) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        // The live card goes up in the same frame as the tap, not after the first progress tick: it says
        // "starting" until the service has numbers, so nothing about it waits for the network or the engine.
        if ((pagerHost?.current ?: 0) != 1) {
            try { DownloadCard.show(this) { openDownloadsTab() } } catch (_: Exception) {}
        }
        startService(
            Intent(this, DownloadService::class.java)
                .putExtra(DownloadService.EXTRA_URL, req.url)
                .putExtra(DownloadService.EXTRA_DIRECT, true)
                .putExtra(DownloadService.EXTRA_USER_AGENT, req.userAgent)
                .putExtra(DownloadService.EXTRA_COOKIE, req.cookie)
                .putExtra(DownloadService.EXTRA_REFERER, req.referer)
        )
        toast(getString(R.string.download_starting))
    }

    // ------------------------------------------------------------- search

    private fun setupSearch() {
        // The YouTube search box is back on the Download page: type, tap a result, or download it.
        findViewById<View>(R.id.searchCard)?.visibility = View.VISIBLE
        val input = findViewById<EditText>(R.id.searchInput)
        val go = { runSearch(input.text.toString()) }
        val box = findViewById<android.widget.LinearLayout>(R.id.searchSuggest)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var pending: Runnable? = null
        var seq = 0
        var skip = false
        fun hide() { seq++; pending?.let { handler.removeCallbacks(it) }; box.removeAllViews(); box.visibility = View.GONE }
        val search = { hide(); go() }
        findViewById<Button>(R.id.searchButton).setOnClickListener { search() }
        input.setOnEditorActionListener { _, _, _ -> search(); true }
        // The search starts as an icon and opens into the bar on a tap. The field and the button are the
        // same views the page already uses, so everything below still finds them by id and behaves as before.
        (findViewById<View>(R.id.searchCard) as? LinearLayout)?.let { card ->
            com.vidgrab.app.motion.SearchExpand.attach(card, input)
        }
        // Suggestions while typing: after a short pause (350 ms) and at least 2 characters, ask YouTube's suggest endpoint
        // (only the typed text goes out); tapping a suggestion fills the box and searches. Older answers are dropped.
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                if (skip) return
                pending?.let { handler.removeCallbacks(it) }
                val t = e?.toString()?.trim() ?: ""
                if (t.length < 2 || !input.hasFocus()) { hide(); return }
                val my = ++seq
                val r = Runnable {
                    lifecycleScope.launch {
                        val list = withContext(Dispatchers.IO) { Suggest.fetch(t) }
                        if (my != seq || !input.hasFocus()) return@launch
                        box.removeAllViews()
                        val dp = resources.displayMetrics.density
                        list.forEach { sug ->
                            val row = android.widget.LinearLayout(this@MainActivity).apply {
                                orientation = android.widget.LinearLayout.HORIZONTAL
                                gravity = android.view.Gravity.CENTER_VERTICAL
                                setPadding((12 * dp).toInt(), (3 * dp).toInt(), (12 * dp).toInt(), (3 * dp).toInt())
                                isClickable = true; isFocusable = true
                                setBackgroundResource(android.R.drawable.list_selector_background)
                            }
                            row.addView(ImageView(this@MainActivity).apply {
                                setImageResource(R.drawable.ic_search); setColorFilter(Ui.secondaryText(this@MainActivity))
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }, android.widget.LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply { marginEnd = (14 * dp).toInt() })
                            // The part already typed is in the gold colour, the rest of the suggestion is normal text.
                            val span = android.text.SpannableString(sug)
                            if (sug.startsWith(t, ignoreCase = true)) span.setSpan(
                                android.text.style.ForegroundColorSpan(Ui.gold(this@MainActivity)), 0, t.length,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            row.addView(TextView(this@MainActivity).apply {
                                text = span; textSize = 15.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                                setTextColor(Ui.primaryText(this@MainActivity))
                                setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
                                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            }, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                            row.setOnClickListener {
                                hide()
                                skip = true; input.setText(sug); input.setSelection(sug.length); skip = false
                                go()
                            }
                            box.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2))
                        }
                        box.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
                    }
                }
                pending = r
                handler.postDelayed(r, 350)
            }
        })
        input.setOnFocusChangeListener { _, has -> if (!has) hide() }
    }

    private fun runSearch(q: String) {
        if (q.isBlank()) return
        FeedSource.noteQuery(this, q)
        val status = findViewById<TextView>(R.id.searchStatus)
        val box = findViewById<android.widget.LinearLayout>(R.id.searchResults)
        status.text = getString(R.string.searching)
        box.removeAllViews()
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try { Result.success(Search.run(this@MainActivity, q)) }
                catch (e: Exception) { Result.failure(e) }
            }
            res.onFailure {
                status.text = getString(R.string.search_failed,
                    "[yt-dlp ${Engine.version(this@MainActivity)}] ${it.message}".take(300))
            }
            res.onSuccess { hits ->
                status.text = if (hits.isEmpty()) getString(R.string.search_none) else ""
                hits.forEachIndexed { i, h ->
                    val r = resultRow(h)
                    r.alpha = 0f
                    r.animate().alpha(1f).setDuration(220).setStartDelay(i * 30L).start()
                    box.addView(r)
                }
            }
        }
    }

    private fun resultRow(h: SearchHit): View {
        val dp = resources.displayMetrics.density
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            isClickable = true
            isFocusable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
        }
        row.addView(thumb, android.widget.LinearLayout.LayoutParams(
            (112 * dp).toInt(), (63 * dp).toInt()))
        val meta = listOf(h.channel, Search.formatDuration(h.durationSec))
            .filter { it.isNotEmpty() }.joinToString(" - ")
        val tv = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tv.addView(TextView(this).apply { text = h.title; maxLines = 2 })
        if (meta.isNotEmpty()) tv.addView(TextView(this).apply {
            text = if (h.channelId.isNotEmpty()) "$meta  \u203A" else meta
            maxLines = 1
            // The channel name opens that channel's page.
            if (h.channelId.isNotEmpty()) {
                setTextColor(Ui.gold(this@MainActivity))
                setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                setOnClickListener {
                    ChannelPage.show(this@MainActivity, h.channelId, h.channel, null,
                        { showDownloadPicker(it.url) }, { urlInput.setText(it.url); fetchInfo() })
                }
            }
        })
        tv.setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
        row.addView(tv, android.widget.LinearLayout.LayoutParams(
            0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.setOnClickListener {
            collapseResults(row)
            urlInput.setText(h.url)
            fetchInfo()
            findViewById<android.widget.ScrollView>(R.id.downloadScroll).smoothScrollTo(0, 0)
        }
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    java.net.URL(h.thumbUrl).openStream().use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }
                } catch (_: Exception) { null }
            }
            if (bmp != null) thumb.setImageBitmap(bmp)
        }
        return row
    }

    override fun onDestroy() {
        browser?.destroy()
        youtube?.destroy()
        offerDialog?.dismiss()
        offerDialog = null
        nsd?.close()
        nsd = null
        nearbySender?.close()
        nearbySender = null
        codeDialog?.dismiss()
        codeDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------- navigation

    private lateinit var navBar: NavBar
    private var library: LibraryPage? = null
    private var playerHub: LibraryPage? = null

    /** Android's own delete dialog: the only way to remove a file this app did not create (scoped storage). */
    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val ok = r.resultCode == android.app.Activity.RESULT_OK
        toast(getString(if (ok) R.string.del_device_done else R.string.del_device_cancel))
        library?.refreshNow(); playerHub?.refreshNow()
    }

    /** Deletes files the app did not download: API 30+ asks with MediaStore.createDeleteRequest, Android 10 with
     *  the per-file permission dialog. Nothing is deleted without the system's own confirmation. */
    private fun requestDeviceDelete(uris: List<Uri>) {
        if (uris.isEmpty()) return
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val pi = android.provider.MediaStore.createDeleteRequest(contentResolver, uris)
                deleteRequest.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
                return
            }
            var done = 0
            for (u in uris) {
                try {
                    if (contentResolver.delete(u, null, null) > 0) done++
                } catch (e: SecurityException) {
                    val sender = (e as? android.app.RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
                    if (sender != null) {
                        deleteRequest.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                        return
                    }
                }
            }
            toast(getString(if (done > 0) R.string.del_device_done else R.string.del_device_failed))
            library?.refreshNow(); playerHub?.refreshNow()
        } catch (_: Exception) {
            toast(getString(R.string.del_device_failed))
        }
    }

    /** Refreshes the Downloads list and the Player tab (they show the same files). */
    private fun refreshLibraries() { library?.refresh(); playerHub?.refresh() }

    private lateinit var allPages: List<View>
    private lateinit var tabPages: List<View>
    private var pagerHost: PagerHost? = null
    private var pagerSettling = false

    /** XML buttons use the fixed theme colour; restyle them to the picked button colour (sand when no custom colour). */
    private fun restyleXmlButtons(v: View) {
        // Every switch in the tree gets the squash on toggle. It only takes a click listener when the
        // switch has none, so no switch loses the handler that saves its value.
        if (v is android.widget.CompoundButton) com.vidgrab.app.motion.SwitchSquash.apply(v)
        if (v is Button) {
            v.setTextColor(Ui.gold(this))
            (v as? com.google.android.material.button.MaterialButton)?.strokeColor = android.content.res.ColorStateList.valueOf(Ui.gold(this))
        }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) restyleXmlButtons(v.getChildAt(i))
    }

    private var lastNavIdx = 0

    /** Tab and page switches slide sideways (direction follows the tab order) and fade in. */
    private fun showOnly(page: View, idx: Int = -1, animate: Boolean = true) {
        allPages.forEach { it.visibility = if (it === page) View.VISIBLE else View.GONE }
        pagerHost?.swipeEnabled = idx >= 0
        if (idx >= 0) lastNavIdx = idx
        if (!animate) {
            // The pager already moved the pages with the finger; just land them clean.
            page.alpha = 1f; page.translationX = 0f; page.translationY = 0f
            return
        }
        val dp = resources.displayMetrics.density
        val dx = if (idx >= 0) (idx - lastNavIdx).coerceIn(-1, 1) * 44 * dp else 0f
        page.alpha = 0f; page.translationX = dx; page.translationY = if (idx >= 0) 0f else 12 * dp
        page.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        page.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(320)
            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
            .withEndAction { page.setLayerType(View.LAYER_TYPE_NONE, null) }.start()
    }

    /** One entry point for the six main tabs, used by the bottom bar and by a finished page swipe. */
    /** Which place in the bottom bar stands for a page: the last one covers everything from Educational on. */
    private fun barIndex(page: Int) = if (page <= 3) page else 4

    /** Open a page and light up the bar place that owns it, without running that place's own action again. */
    private fun selectPage(page: Int) {
        navBar.highlight(barIndex(page))
        openTab(page)
    }

    /** The More place: the pages that no longer have their own spot in the bar, as glass rows. */
    private fun showMoreSheet() {
        navBar.highlight(4)
        GlassMenu.show(this, getString(R.string.tab_more), listOf(
            GlassMenu.Entry(R.drawable.ic_edu, getString(R.string.tab_edu)) { selectPage(4) },
            GlassMenu.Entry(R.drawable.ic_youtube, getString(R.string.dl_tab_youtube)) { selectPage(5) },
            GlassMenu.Entry(R.drawable.ic_share, getString(R.string.tab_share)) { selectPage(6) },
            GlassMenu.Entry(R.drawable.ic_gear, getString(R.string.tab_settings)) { selectPage(7) },
        ))
    }

    /** The Downloads tab, for the live card's tap. */
    internal fun openDownloadsTab() {
        openTab(1)
    }

    private fun openTab(idx: Int, fromPager: Boolean = false) {
        pagerHost?.current = idx
        miniBar?.root?.post { updateMiniBar() }
        when (idx) {
            0 -> showOnly(tabPages[0], 0, !fromPager)
            1 -> { showOnly(tabPages[1], 1, !fromPager); afterSlide(fromPager) { library?.refresh() } }
            2 -> { showOnly(tabPages[2], 2, !fromPager); afterSlide(fromPager) { playerHub?.refresh() } }
            3 -> showOnly(tabPages[3], 3, !fromPager)
            4 -> showOnly(tabPages[4], 4, !fromPager)
            5 -> { showOnly(tabPages[5], 5, !fromPager); afterSlide(fromPager) { openYoutubeTab() } }
            6 -> showOnly(tabPages[6], 6, !fromPager)
            else -> showOnly(tabPages[7], 7, !fromPager)
        }
    }

    /** The YouTube page, built on first use. A phone with a broken or disabled WebView still opens the app. */
    private fun youtubePage(): YouTubePage? {
        youtube?.let { return it }
        return try {
            val yt = YouTubePage(this) { url -> showDownloadPicker(url) }
            yt.build()
            findViewById<android.widget.FrameLayout>(R.id.pageYoutube).addView(yt.root)
            youtube = yt
            yt
        } catch (e: Throwable) {
            CrashLog.write(this, Thread.currentThread(), e)
            toast(getString(R.string.yt_unavailable))
            null
        }
    }

    /** A page that could not be built still leaves the rest of the app usable. */
    private fun failedPage(): View = TextView(this).apply {
        text = getString(R.string.page_failed)
        textSize = 15f
        gravity = android.view.Gravity.CENTER
        setTextColor(Ui.secondaryText(this@MainActivity))
        setPadding(32, 32, 32, 32)
    }

    /** First open: explain the sign-in, then load YouTube Home. */
    private fun openYoutubeTab() {
        val yt = youtubePage() ?: return
        if (prefs.getBoolean("yt_notice_shown", false)) {
            yt.ensureLoaded()
            return
        }
        GlassDialog.build(this, getString(R.string.yt_notice_title), getString(R.string.yt_notice_body),
            getString(R.string.yt_notice_ok), {
                prefs.edit().putBoolean("yt_notice_shown", true).apply()
                yt.ensureLoaded()
            }, getString(R.string.playlist_cancel), null, positiveIcon = R.drawable.ic_check).dialog.show()
    }

    /** Heavy tab work (list rebuilds, web page set-up) waits for the slide to finish so the motion stays smooth. */
    private fun afterSlide(fromPager: Boolean, block: () -> Unit) {
        if (fromPager) block() else window.decorView.postDelayed({ if (!isFinishing) block() }, 330)
    }

    /** Share hub: two big buttons, Send and Receive. */
    private fun buildSharePage(): View {
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(px(24), px(24), px(24), px(24))
            visibility = View.GONE
        }
        fun big(icon: Int, label: Int, onClick: () -> Unit) = com.google.android.material.button.MaterialButton(this).apply {
            text = getString(label); textSize = 18f
            setIconResource(icon); iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
            iconSize = px(28); iconPadding = px(12)
            cornerRadius = px(30)
            minimumHeight = px(84)
            setOnClickListener { onClick() }
        }
        col.addView(big(R.drawable.ic_send, R.string.tab_send) {
            showOnly(findViewById(R.id.pageSend)); ensureDiscovery()
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
        col.addView(big(R.drawable.ic_inbox, R.string.tab_receive) {
            showOnly(findViewById(R.id.pageReceive))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
        col.addView(big(R.drawable.ic_share, R.string.net_title) {
            NetShareUi.open(this) { netSendPick.launch(arrayOf("*/*")) }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
        col.addView(big(R.drawable.ic_share, R.string.share_app) { shareApp() }, LinearLayout.LayoutParams(-1, -2))
        (findViewById<View>(R.id.pageBrowse).parent as android.view.ViewGroup).addView(
            col, android.view.ViewGroup.LayoutParams(-1, -1))
        return col
    }

    private fun setupBottomNav() {
        val pageShare = buildSharePage()
        val pageDownload = findViewById<View>(R.id.pageDownload)
        val pageLibrary = findViewById<View>(R.id.pageLibrary)
        val pageSettings = findViewById<View>(R.id.pageSettings)
        val pagePlayer = findViewById<View>(R.id.pagePlayer)
        val pageYoutube = findViewById<View>(R.id.pageYoutube)
        val pageDeeny = findViewById<View>(R.id.pageDeeny)
        val pageEdu = findViewById<View>(R.id.pageEdu)
        allPages = listOf(pageDownload, pageLibrary, pagePlayer, pageDeeny, pageEdu, pageYoutube, findViewById(R.id.pageBrowse),
            findViewById(R.id.pageSend), findViewById(R.id.pageReceive), pageSettings, pageShare)
        // Bottom-bar order: Download (paste a link), Downloads, Player, Deeny, Educational, YouTube, Share, Settings.
        tabPages = listOf(pageDownload, pageLibrary, pagePlayer, pageDeeny, pageEdu, pageYoutube, pageShare, pageSettings)
        // The YouTube page is built the first time its tab opens (see youtubePage): creating a WebView while the
        // app starts would let a broken or disabled WebView close the app before anything is on screen.
        val lib = try { LibraryPage(this).also { it.build() } } catch (e: Throwable) {
            CrashLog.write(this, Thread.currentThread(), e); null
        }
        lib?.requestDeviceDelete = { uris -> requestDeviceDelete(uris) }
        library = lib
        findViewById<android.widget.FrameLayout>(R.id.pageLibrary).addView(lib?.root ?: failedPage())
        val hubPage: LibraryPage? = try { LibraryPage(this, hub = true).also {
            it.onImportVideo = { importVideo.launch(arrayOf("video/*")) }
            it.onImportAudio = { importAudio.launch(arrayOf("audio/*")) }
            it.onExportItems = { chosen -> startExport(chosen) }
            it.onCancelOp = { opCancel.set(true) }
            it.onImportPlaylist = { importPlaylist.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
            it.build()
        } } catch (e: Throwable) { CrashLog.write(this, Thread.currentThread(), e); null }
        playerHub = hubPage
        hubPage?.requestImagePermission = { imagesPermission.launch(Pictures.permission()) }
        hubPage?.requestDeviceDelete = { uris -> requestDeviceDelete(uris) }
        findViewById<android.widget.FrameLayout>(R.id.pagePlayer).addView(hubPage?.root ?: failedPage())
        val deeny: DeenyPage? = try {
            DeenyPage(this, prefs, { url, title, mode -> deenyPlaylist(url, title, mode) },
                { id, name, mode -> deenyChannel(id, name, mode) }, { importMushaf.launch(arrayOf("application/pdf")) },
                { urls, names -> downloadDirectMp3(urls, names) })
                .also { it.build() }
        } catch (e: Throwable) { CrashLog.write(this, Thread.currentThread(), e); null }
        deenyPage = deeny
        findViewById<android.widget.FrameLayout>(R.id.pageDeeny).addView(deeny?.root ?: failedPage())
        val edu: EduPage? = try {
            EduPage(this, prefs, { url, title, mode -> deenyPlaylist(url, title, mode) }).also { it.build() }
        } catch (e: Throwable) { CrashLog.write(this, Thread.currentThread(), e); null }
        findViewById<android.widget.FrameLayout>(R.id.pageEdu).addView(edu?.root ?: failedPage())
        // Five places in the bar, so every label fits: Download, Downloads, Player, Deeny, More. More opens the rest
        // (Educational, YouTube, Share, Settings) in a glass sheet, so nothing is more than one tap away.
        navBar = NavBar(this, listOf(
            NavBar.Item(R.id.nav_download, R.drawable.ic_download, R.string.tab_download),
            NavBar.Item(R.id.nav_library, R.drawable.ic_folder, R.string.tab_library),
            NavBar.Item(R.id.nav_player, R.drawable.ic_play, R.string.tab_player),
            NavBar.Item(R.id.nav_deeny, R.drawable.ic_deeny, R.string.tab_deeny),
            NavBar.Item(R.id.nav_more, R.drawable.ic_more, R.string.tab_more),
        )) { idx -> if (idx == 4) showMoreSheet() else openTab(idx, fromPager = pagerSettling) }
        findViewById<android.widget.FrameLayout>(R.id.navHost).addView(navBar.view)
        navBar.select(0)
        // Finger-following swipe between the six main pages; a finished swipe lands on the tab's
        // normal entry through the bottom bar so highlight and page logic stay in one place.
        pagerHost = findViewById<PagerHost>(R.id.mainHost).also { host ->
            host.pages = tabPages
            host.innerHandles = { idx, p -> (idx == 2 && playerHub?.hubHasNeighbor(p) == true) || (idx == 5 && youtube?.webCanScroll(p) == true) }
            host.onSettle = { target -> pagerSettling = true; navBar.highlight(barIndex(target)); openTab(target, fromPager = true); pagerSettling = false }
        }
        buildMiniBar()
    }

    // ------------------------------------------------------------- mini player
    // One bar above the bottom tab bar, on every page. It stays while a song keeps playing; tap reopens the player, long press stops.

    private var miniBar: MiniBar? = null
    private val artCache = HashMap<String, Bitmap?>()
    private val miniBarTick = object : Runnable { override fun run() { updateMiniBar(); miniBar?.root?.postDelayed(this, 1000) } }

    private fun buildMiniBar() {
        val mb = MiniBar(this, Skin.shape(this))
        mb.onTap = { reopenPlayerFromBar() }
        mb.onLongTap = {
            PlaybackBridge.player?.let { try { it.pause(); it.release() } catch (_: Exception) { } }
            PlaybackBridge.player = null
            stopService(Intent(this, PlaybackService::class.java))
            updateMiniBar()
        }
        mb.onPlay = {
            PlaybackBridge.player?.let { if (it.isPlaying) it.pause() else it.play() }
            updateMiniBar()
        }
        mb.onShuffle = {
            val on = !prefs.getBoolean("play_shuffle", false)
            prefs.edit().putBoolean("play_shuffle", on).putBoolean("autoplay_next", true).putBoolean("loop_video", false).apply()
            updateMiniBar()
        }
        mb.onSeekFraction = { f ->
            val pl = PlaybackBridge.player
            if (pl != null && pl.duration > 0) pl.seekTo((pl.duration * f).toLong())
        }
        miniBar = mb
        val host = findViewById<android.widget.FrameLayout>(R.id.navHost)
        val parent = host.parent as LinearLayout
        parent.addView(mb.root, parent.indexOfChild(host), mb.root.layoutParams ?: LinearLayout.LayoutParams(-1, -2))
        mb.root.postDelayed(miniBarTick, 1000)
    }

    /** Switching the shape in Settings rebuilds the bar in place; nothing else about playback changes. */
    private fun refreshMiniBarShape() {
        val cur = miniBar ?: return
        if (cur.shape == Skin.shape(this)) return
        (cur.root.parent as? android.view.ViewGroup)?.removeView(cur.root)
        buildMiniBar()
        updateMiniBar()
    }

    private fun updateMiniBar() {
        if (miniBar != null && miniBar?.shape != Skin.shape(this)) { refreshMiniBarShape(); return }
        val bar = miniBar ?: return
        val p = PlaybackBridge.player ?: run { bar.root.visibility = View.GONE; return }
        // The song bar shows only on the Downloads page (1) and the Player page (2); Home, YouTube, Share and Settings hide it.
        if (lastNavIdx != 1 && lastNavIdx != 2) { bar.root.visibility = View.GONE; return }
        bar.root.visibility = View.VISIBLE
        val title = PlaybackBridge.title
        val uriS = PlaybackBridge.uri
        var pal = Skin.themeFallback(this)
        val cached = if (title.isEmpty()) null else artCache[title]
        if (cached != null) {
            val c = Skin.dominant(cached)
            if (c != null) pal = Skin.fromCover(c, Skin.dark(this))
        } else if (uriS.isNotEmpty() && title.isNotEmpty() && !artCache.containsKey(title)) {
            artCache[title] = null
            Thread {
                val bmp = Covers.loadCover(this, Uri.parse(uriS), title, 160)
                runOnUiThread { artCache[title] = bmp; updateMiniBar() }
            }.start()
            if (bar.shape == 5) Skin.waveAsync(this, uriS, 48) { v -> MiniBar.waveCache[title] = v; updateMiniBar() }
        } else if (bar.shape == 5 && uriS.isNotEmpty() && title.isNotEmpty() && MiniBar.waveCache[title] == null) {
            Skin.waveAsync(this, uriS, 48) { v -> MiniBar.waveCache[title] = v; updateMiniBar() }
        }
        bar.bind(MiniBar.State(
            title = title,
            art = artCache[title],
            playing = p.isPlaying,
            posMs = runCatching { p.currentPosition }.getOrDefault(0L),
            durMs = runCatching { p.duration }.getOrDefault(0L),
            shuffle = prefs.getBoolean("play_shuffle", false),
            pal = pal))
    }

    /** Tap on the mini bar: reopen the full player where the song is, like the old in-page mini player did. */
    private fun reopenPlayerFromBar() {
        val p = PlaybackBridge.player ?: return
        val uriS = PlaybackBridge.uri
        if (uriS.isEmpty()) return
        val pos = try { p.currentPosition } catch (_: Exception) { 0L }
        val name = PlaybackBridge.title
        val kindS = PlaybackBridge.kind
        val qUris = ArrayList(PlaybackBridge.queueUris)
        val qNames = ArrayList(PlaybackBridge.queueNames)
        val qIdx = PlaybackBridge.queueIdx
        // The song keeps playing: PlayerActivity reuses this instance for the same track, so reopening
        // has no pause and no re-buffer.
        updateMiniBar()
        startActivity(Intent(this, PlayerActivity::class.java)
            .setData(Uri.parse(uriS))
            .putExtra(PlayerActivity.EXTRA_KIND, kindS)
            .putExtra(PlayerActivity.EXTRA_NAME, name)
            .putExtra(PlayerActivity.EXTRA_SEEK_MS, pos)
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_URIS, qUris)
            .putStringArrayListExtra(PlayerActivity.EXTRA_QUEUE_NAMES, qNames)
            .putExtra(PlayerActivity.EXTRA_QUEUE_INDEX, qIdx))
    }

    // ------------------------------------------------------------- settings

    private fun applyTheme() {
        when (prefs.getString("theme", "dark")) {
            "light" -> {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
                setTheme(R.style.Theme_VidGrab)
            }
            "glass" -> {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                setTheme(R.style.Theme_VidGrab_Glass)
            }
            "sky" -> {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                setTheme(R.style.Theme_VidGrab_Sky)
            }
            else -> {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                setTheme(R.style.Theme_VidGrab)
                // Custom colour: also try Material's tonal palette from the picked colour (Android 11+, best effort).
                val accent = Ui.customAccent(this)
                if (prefs.getString("theme", "dark") == "custom" && accent != null && Build.VERSION.SDK_INT >= 30) {
                    try {
                        com.google.android.material.color.DynamicColors.applyToActivityIfAvailable(
                            this,
                            com.google.android.material.color.DynamicColorsOptions.Builder().setContentBasedSource(accent).build()
                        )
                    } catch (_: Throwable) { }
                }
            }
        }
    }

    private fun showColorPicker() {
        val dp = resources.displayMetrics.density
        val wheel = ColorWheelView(this)
        Ui.customAccent(this)?.let { wheel.setColor(it) }
        val preview = View(this).apply { setBackgroundColor(wheel.color) }
        val seek = android.widget.SeekBar(this).apply {
            max = 100
            progress = (wheel.brightness * 100).toInt()
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    wheel.setBrightness(p / 100f)
                }
                override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
            })
        }
        wheel.onChange = { preview.setBackgroundColor(it) }
        // Quick picks: dark shades the hue wheel cannot reach on its own (black, charcoal, deep navy, deep maroon, deep green).
        val dots = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        intArrayOf(0xFF000000.toInt(), 0xFF2B2B30.toInt(), 0xFF14264A.toInt(), 0xFF4A1420.toInt(), 0xFF14352A.toInt()).forEach { dc ->
            dots.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dc); setStroke((1.2f * dp).toInt().coerceAtLeast(1), Ui.strokePill(this@MainActivity)) }
                setOnClickListener { wheel.setColor(dc); seek.progress = (wheel.brightness * 100).toInt(); preview.setBackgroundColor(wheel.color) }
            }, android.widget.LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply { marginEnd = (10 * dp).toInt(); topMargin = (12 * dp).toInt() })
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, 0)
            addView(wheel, android.widget.LinearLayout.LayoutParams(-1, -2))
            addView(TextView(context).apply { text = getString(R.string.accent_brightness); setTextColor(Ui.bodyText(this@MainActivity)) })
            addView(seek)
            addView(preview, android.widget.LinearLayout.LayoutParams(-1, (28 * dp).toInt()))
            addView(dots)
        }
        val parts = GlassDialog.build(this, getString(R.string.accent_title), null,
            getString(R.string.accent_apply), {
                prefs.edit().putInt("accent_color", wheel.color).putString("theme", "custom").apply()
                recreate()
            }, getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        parts.body.addView(box, android.widget.LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    // ---- Settings as a menu of grouped glass cards; each row opens its own sub-page ----
    private var settingsSubs: List<View> = emptyList()
    private var settingsMenu: View? = null
    private var settingsHeader: View? = null
    private var settingsTitleViews: List<View> = emptyList()

    private fun closeSettingsSub() {
        settingsSubs.forEach { it.visibility = View.GONE }
        settingsSubs = emptyList()
        settingsHeader?.visibility = View.GONE
        settingsMenu?.visibility = View.VISIBLE
        settingsTitleViews.forEach { it.visibility = View.VISIBLE }
        findViewById<View>(R.id.pageSettings).scrollTo(0, 0)
    }

    // ------------------------------------------------------------ subtitles

    private var subInfo: SubInfo? = null
    private var subSel: SubSel? = null
    private var subRow: View? = null
    private var subValue: TextView? = null

    private fun subLangPref() = prefs.getString("sub_lang", "ar") ?: "ar"

    /** Called after a link was read: sets the automatic choice from the Settings defaults. */
    private fun onSubInfo(info: SubInfo?) {
        subInfo = info
        // Subtitles are no longer part of a normal download: without the user asking for them, a download is the
        // video (or the song) only. The row under the quality list still sets them for this one download.
        subSel = info?.let {
            Subs.autoChoice(it, prefs.getBoolean("sub_auto", false), subLangPref(),
                prefs.getBoolean("sub_allow_auto", true), prefs.getBoolean("sub_save_always", false))
        }
        refreshSubRow()
    }

    private fun describeSub(sel: SubSel?): String {
        if (sel == null) return getString(R.string.subs_none)
        val name = Subs.languageName(sel.lang)
        val info = subInfo
        return when {
            sel.kind == SubKind.REAL -> name
            info != null && sel.lang in info.autoOrig -> "$name (${getString(R.string.subs_auto_tag)})"
            else -> "$name (${getString(R.string.subs_translated_tag)})"
        }
    }

    private fun refreshSubRow() {
        val row = subRow ?: return
        val q = QUALITIES[selectedQuality.coerceIn(0, QUALITIES.size - 1)]
        row.visibility = if (subInfo?.any == true && !q.audioOnly && playlistPicked == null) View.VISIBLE else View.GONE
        subValue?.text = describeSub(subSel) + "  \u00b7  " + getString(R.string.subs_tap_change)
    }

    /** A glass row under the quality list: tap to choose subtitles for this video. */
    private fun buildSubtitleRow() {
        val qg = findViewById<View>(R.id.qualityGroup) ?: return
        val parent = qg.parent as? LinearLayout ?: return
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val card = com.google.android.material.card.MaterialCardView(this).apply {
            radius = 22 * dp
            isClickable = true; isFocusable = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(8), 0, px(4)) }
            setOnClickListener { showSubtitlePicker() }
        }
        val line = LinearLayout(this).apply {
            isClickable = true; isFocusable = true
            setOnClickListener { showSubtitlePicker() }
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(18), px(14), px(18), px(14))
        }
        line.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_file); setColorFilter(Ui.gold(this@MainActivity))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(24), px(24)))
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(TextView(this).apply {
            text = getString(R.string.subs_title); textSize = 16f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@MainActivity))
        })
        val value = TextView(this).apply {
            textSize = 14f; setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, px(2), 0, 0)
        }
        tx.addView(value)
        line.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(14) })
        card.addView(line)
        parent.addView(card, parent.indexOfChild(qg) + 1)
        subRow = card; subValue = value
    }

    private fun showSubtitlePicker() {
        val info = subInfo ?: return
        SubtitleChooser.show(this, info) { subSel = it; refreshSubRow() }
    }

    // ------------------------------------------------- shared settings card bits

    private fun newOptionsCard(col: LinearLayout): Pair<View, LinearLayout> {
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val card = com.google.android.material.card.MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(6), 0, px(6)) }
            radius = 26 * dp
            visibility = View.GONE
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(18), px(10), px(18), px(14))
        }
        card.addView(inner); col.addView(card)
        return card to inner
    }

    private fun switchLine(inner: LinearLayout, key: String, def: Boolean, title: Int, hint: Int,
                           onChanged: ((Boolean) -> Unit)? = null) {
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, px(10), 0, px(10))
        }
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(TextView(this).apply {
            text = getString(title); textSize = 17f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@MainActivity))
        })
        tx.addView(TextView(this).apply {
            text = getString(hint); textSize = 13f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, px(2), 0, 0)
        })
        line.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12) })
        line.addView(androidx.appcompat.widget.SwitchCompat(this).apply {
            isChecked = prefs.getBoolean(key, def)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(key, on).apply()
                onChanged?.invoke(on)
            }
        })
        inner.addView(line)
    }

    /** An outlined button that shows the current value and opens a single-choice list. */
    private fun choiceButton(inner: LinearLayout, label: Int, current: () -> String,
                             choices: () -> List<Pair<String, () -> Unit>>) {
        val dp = resources.displayMetrics.density
        val b = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
        }
        fun refresh() { b.text = getString(label) + ": " + current() }
        refresh()
        b.setOnClickListener {
            val list = choices()
            GlassMenu.show(this, getString(label), list.map { c ->
                GlassMenu.Entry(R.drawable.ic_check, c.first, false, c.first == current()) { c.second(); refresh() }
            })
        }
        inner.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
    }

    /** Settings > Subtitles: the defaults used when a video is read. */
    private fun buildSubtitlesCard(col: LinearLayout): View {
        val (card, inner) = newOptionsCard(col)
        inner.addView(TextView(this).apply {
            text = getString(R.string.subs_settings_intro); textSize = 13f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, 0)
        })
        switchLine(inner, "sub_auto", false, R.string.subs_auto_pick, R.string.subs_auto_pick_hint)
        choiceButton(inner, R.string.subs_default_lang, { Subs.languageName(subLangPref()) }, {
            listOf("ar", "en", "fr", "de", "es", "it", "pt", "tr", "ru", "hi", "ur", "id", "zh", "ja", "ko").map { c ->
                Subs.languageName(c) to { prefs.edit().putString("sub_lang", c).apply() }
            }
        })
        switchLine(inner, "sub_allow_auto", true, R.string.subs_allow_auto, R.string.subs_allow_auto_hint)
        switchLine(inner, "sub_save_always", false, R.string.subs_save_always, R.string.subs_save_always_hint)
        switchLine(inner, SubFiles.KEY_SHOW_AUTO, false, R.string.subs_show_auto, R.string.subs_show_auto_hint)
        buildPacksRow(inner)
        choiceButton(inner, R.string.subs_save_as, {
            getString(when (prefs.getInt("sub_save", 2)) { 0 -> R.string.subs_save_embed; 1 -> R.string.subs_save_file; else -> R.string.subs_save_both })
        }, {
            listOf(
                getString(R.string.subs_save_embed) to { prefs.edit().putInt("sub_save", 0).apply() },
                getString(R.string.subs_save_file) to { prefs.edit().putInt("sub_save", 1).apply() },
                getString(R.string.subs_save_both) to { prefs.edit().putInt("sub_save", 2).apply() },
            )
        })
        return card
    }

    /** Settings > Subtitles: which offline translation packs are on the phone, and a button to manage them. */
    private fun buildPacksRow(inner: LinearLayout) {
        val dp = resources.displayMetrics.density
        val status = TextView(this).apply {
            textSize = 13f; setTextColor(Ui.secondaryText(this@MainActivity))
            setPadding(0, (8 * dp).toInt(), 0, 0)
            text = getString(R.string.packs_status_checking)
        }
        TransPacks.downloadedAsync { have ->
            if (isFinishing || isDestroyed) return@downloadedAsync
            status.text = if (have.isEmpty()) getString(R.string.packs_status_none)
            else getString(R.string.packs_status_have, have.sorted().joinToString(", ") { Subs.languageName(it) })
        }
        inner.addView(status)
        inner.addView(com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
            text = getString(R.string.packs_manage)
            setOnClickListener {
                TransPacks.downloadedAsync { have ->
                    if (!isFinishing && !isDestroyed) TransPacks.showPicker(this@MainActivity, have)
                }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
    }

    /** Settings > App lock: optional, phone fingerprint / screen lock or an own PIN. */
    private fun buildAppLockCard(col: LinearLayout): View {
        val dp = resources.displayMetrics.density
        val (card, inner) = newOptionsCard(col)
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
        }
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(TextView(this).apply {
            text = getString(R.string.lock_switch); textSize = 17f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@MainActivity))
        })
        val status = TextView(this).apply {
            textSize = 13f; setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (2 * dp).toInt(), 0, 0)
        }
        tx.addView(status)
        line.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (12 * dp).toInt() })
        val sw = androidx.appcompat.widget.SwitchCompat(this).apply { isSaveEnabled = false }
        line.addView(sw)
        inner.addView(line)
        val change = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.lock_change_pin); isAllCaps = false
        }
        inner.addView(change, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
        // How long the app may stay in the background before it asks again. Only meaningful while the lock is on.
        val after = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
        }
        inner.addView(after, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
        fun afterLabel(sec: Int) = getString(when (sec) {
            0 -> R.string.lock_after_now
            60 -> R.string.lock_after_1
            120 -> R.string.lock_after_2
            else -> R.string.lock_after_5
        })
        fun refreshAfter() {
            val sec = AppLock.graceSec(this)
            after.text = getString(R.string.lock_after_value, afterLabel(sec))
            after.visibility = if (AppLock.enabled(this)) View.VISIBLE else View.GONE
        }
        fun refresh() {
            val on = AppLock.enabled(this)
            sw.isChecked = on
            status.text = getString(when {
                !on -> R.string.lock_hint
                AppLock.method(this) == "pin" -> R.string.lock_method_pin
                else -> R.string.lock_method_phone
            })
            change.visibility = if (on && AppLock.method(this) == "pin") View.VISIBLE else View.GONE
            refreshAfter()
        }
        change.setOnClickListener { AppLock.askPin(this) { AppLock.setPinDialog(this) { toast(getString(R.string.lock_on_msg)) } } }
        after.setOnClickListener {
            val opts = listOf(0 to R.string.lock_after_now, 60 to R.string.lock_after_1,
                120 to R.string.lock_after_2, 300 to R.string.lock_after_5)
            GlassMenu.show(this, getString(R.string.lock_after), opts.map { (sec, label) ->
                GlassMenu.Entry(R.drawable.ic_lock, getString(label)) {
                    AppLock.setGrace(this, sec); refreshAfter()
                }
            })
        }
        // A click listener (not a checked-changed one): the switch is moved only after the user has proved who they are.
        sw.setOnClickListener {
            val wantOn = sw.isChecked
            sw.isChecked = !wantOn
            if (wantOn) {
                GlassMenu.show(this, getString(R.string.lock_choose), listOf(
                    GlassMenu.Entry(R.drawable.ic_shield, getString(R.string.lock_phone)) {
                        if (!AppLock.canPhoneAuth(this)) { toast(getString(R.string.lock_no_phone)) }
                        else AppLock.phoneAuth(this, getString(R.string.lock_confirm_title), flow = true) {
                            AppLock.enable(this, "phone"); AppLock.unlocked = true; refresh(); toast(getString(R.string.lock_on_msg))
                        }
                    },
                    GlassMenu.Entry(R.drawable.ic_lock, getString(R.string.lock_pin)) {
                        AppLock.setPinDialog(this) {
                            AppLock.enable(this, "pin"); AppLock.unlocked = true; refresh(); toast(getString(R.string.lock_on_msg))
                        }
                    },
                ))
            } else {
                AppLock.confirm(this) { AppLock.disable(this); refresh(); toast(getString(R.string.lock_off_msg)) }
            }
        }
        refresh()
        return card
    }

    /** Settings > Downloads: folder, how many at once, speed limit, mobile data. */
    private fun buildDownloadsCard(col: LinearLayout): View {
        val dp = resources.displayMetrics.density
        val (card, inner) = newOptionsCard(col)
        inner.addView(TextView(this).apply {
            text = getString(R.string.dlset_intro); textSize = 13f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (6 * dp).toInt(), 0, 0)
        })
        for ((label, act) in listOf<Pair<Int, () -> Unit>>(
            R.string.backup_btn to { backupSave.launch("WAGHA-backup.json") },
            R.string.restore_btn to { backupOpen.launch(arrayOf("application/json", "text/plain", "*/*")) })) {
            inner.addView(com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                isAllCaps = false; text = getString(label); setOnClickListener { act() }
            })
        }
        inner.addView(TextView(this).apply {
            text = getString(R.string.backup_hint); textSize = 12f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
        })
        val folderBtn = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { isAllCaps = false }
        val resetBtn = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false; text = getString(R.string.dlset_folder_default)
        }
        fun refreshFolder() {
            val t = DlPrefs.treeUri(this)
            val kept = t == null || contentResolver.persistedUriPermissions.any { it.uri.toString() == t && it.isWritePermission }
            folderBtn.text = getString(R.string.dlset_folder) + ": " + (t?.let { SaveTarget.folderLabel(Uri.parse(it)) } ?: getString(R.string.dlset_folder_default_name)) +
                if (kept) "" else getString(R.string.dlset_folder_gone_label)
            resetBtn.visibility = if (t != null) View.VISIBLE else View.GONE
        }
        dlFolderRefresh = { refreshFolder() }
        // One-time choice: list the storages the phone reports (internal, SD card, USB), then the system picker opens on the chosen one.
        folderBtn.setOnClickListener {
            val vols = try {
                (getSystemService(STORAGE_SERVICE) as android.os.storage.StorageManager).storageVolumes
                    .filter { it.state == android.os.Environment.MEDIA_MOUNTED }
            } catch (_: Exception) { emptyList() }
            if (vols.size <= 1) { pickDlFolder.launch(null); return@setOnClickListener }
            val entries = vols.map { v ->
                val name = (v.getDescription(this) ?: "") + if (v.isRemovable) " (" + getString(R.string.dlset_volume_removable) + ")" else ""
                GlassMenu.Entry(R.drawable.ic_download, name, false, false) {
                    try { pickDlVolume.launch(v.createOpenDocumentTreeIntent()) } catch (_: Exception) { pickDlFolder.launch(null) }
                }
            } + GlassMenu.Entry(R.drawable.ic_download, getString(R.string.dlset_volume_other), false, false) { pickDlFolder.launch(null) }
            GlassMenu.show(this, getString(R.string.dlset_volume_title), entries)
        }
        resetBtn.setOnClickListener { DlPrefs.setTreeUri(this, null); refreshFolder(); refreshLibraries() }
        refreshFolder()
        inner.addView(folderBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
        inner.addView(resetBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * dp).toInt() })
        inner.addView(TextView(this).apply {
            text = getString(R.string.dlset_folder_hint); textSize = 12.5f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
        })
        choiceButton(inner, R.string.dlset_max_wifi, { DlPrefs.maxWifi(this).toString() }, {
            (1..DlPrefs.MAX_ALLOWED).map { n -> n.toString() to { DlPrefs.setMaxWifi(this, n) } }
        })
        choiceButton(inner, R.string.dlset_max_mobile, { DlPrefs.maxMobile(this).toString() }, {
            (1..DlPrefs.MAX_ALLOWED).map { n -> n.toString() to { DlPrefs.setMaxMobile(this, n) } }
        })
        choiceButton(inner, R.string.dlset_limit, {
            val k = DlPrefs.limitKbps(this)
            if (k <= 0) getString(R.string.dlset_unlimited) else DlPrefs.limitLabel(k)
        }, {
            listOf(0, 256, 512, 1024, 2048, 5120, 10240).map { k ->
                (if (k == 0) getString(R.string.dlset_unlimited) else DlPrefs.limitLabel(k)) to { DlPrefs.setLimitKbps(this, k) }
            }
        })
        inner.addView(TextView(this).apply {
            text = getString(R.string.dlset_limit_hint); textSize = 12.5f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (4 * dp).toInt(), 0, (2 * dp).toInt())
        })
        switchLine(inner, "dl_allow_mobile", true, R.string.dlset_mobile, R.string.dlset_mobile_hint)
        switchLine(inner, "scan_media", false, R.string.scan_media_title, R.string.scan_media_hint) { on ->
            if (on && !DeviceMedia.granted(this)) mediaPermission.launch(DeviceMedia.permissions())
            else library?.refresh()
        }
        return card
    }

    /** Settings > Topics: the keywords that group downloads into topic folders. The user can edit all of them. */
    /**
     * The relay for a transfer over the internet: address, username and credential, read at runtime so the same build
     * works against any TURN server. It sits in Settings rather than in the transfer screen because it is set once and
     * then forgotten, and because a wrong value has to be fixable without starting a transfer.
     */
    private fun buildRelayCard(col: LinearLayout): View {
        val dp = resources.displayMetrics.density
        val (card, inner) = newOptionsCard(col)
        val summary = TextView(this).apply {
            text = Relay.describe(this@MainActivity); textSize = 12.5f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
        }
        val btn = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false; text = getString(R.string.relay_set)
            setOnClickListener {
                val box = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((18 * dp).toInt(), (8 * dp).toInt(), (18 * dp).toInt(), 0)
                }
                fun field(hint: Int, value: String, secret: Boolean = false) = EditText(this@MainActivity).apply {
                    this.hint = getString(hint); setText(value); textSize = 14f
                    inputType = if (secret) android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else android.text.InputType.TYPE_CLASS_TEXT
                    setTextColor(Ui.primaryText(this@MainActivity)); setHintTextColor(Ui.secondaryText(this@MainActivity))
                }
                val url = field(R.string.relay_url, Relay.turnUrl(this@MainActivity))
                val user = field(R.string.relay_user, Relay.turnUser(this@MainActivity))
                val cred = field(R.string.relay_cred, Relay.turnCredential(this@MainActivity), secret = true)
                box.addView(url, LinearLayout.LayoutParams(-1, -2))
                box.addView(user, LinearLayout.LayoutParams(-1, -2))
                box.addView(cred, LinearLayout.LayoutParams(-1, -2))
                val parts = GlassDialog.build(
                    this@MainActivity, getString(R.string.relay_title), getString(R.string.relay_hint),
                    getString(R.string.relay_save), {
                        val problem = Relay.problem(url.text.toString(), user.text.toString(), cred.text.toString())
                        if (problem.isNotEmpty()) {
                            toast(problem)
                        } else {
                            Relay.setTurn(this@MainActivity, url.text.toString(), user.text.toString(), cred.text.toString())
                            summary.text = Relay.describe(this@MainActivity)
                        }
                    },
                    getString(android.R.string.cancel), null
                )
                parts.body?.addView(box)
                parts.dialog.show()
            }
        }
        inner.addView(summary)
        inner.addView(btn, LinearLayout.LayoutParams(-2, -2))
        return card
    }

    private fun buildTopicsCard(col: LinearLayout): View {
        val dp = resources.displayMetrics.density
        val (card, inner) = newOptionsCard(col)
        inner.addView(TextView(this).apply {
            text = getString(R.string.topics_intro); textSize = 13f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
        })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(box)
        fun outlined(label: String) = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { isAllCaps = false; text = label }
        lateinit var refresh: () -> Unit
        fun edit(index: Int) {
            val rules = OrganizeStore.rules(this).toMutableList()
            val cur = rules.getOrNull(index)
            val nameF = EditText(this).apply {
                hint = getString(R.string.topic_name_hint); setSingleLine(); setText(cur?.name ?: "")
                setTextColor(android.graphics.Color.WHITE); setHintTextColor(Ui.hintText(this@MainActivity))
            }
            val kwF = EditText(this).apply {
                hint = getString(R.string.topic_keywords_hint); setText(cur?.keywords?.joinToString(", ") ?: "")
                setTextColor(android.graphics.Color.WHITE); setHintTextColor(Ui.hintText(this@MainActivity))
            }
            val parts = GlassDialog.build(this, getString(if (cur == null) R.string.topic_add else R.string.topic_edit), null,
                getString(android.R.string.ok), {
                    val n = nameF.text.toString().trim()
                    val k = kwF.text.toString().split(',', '\u060C', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                    if (n.isNotEmpty() && k.isNotEmpty()) {
                        if (cur == null) rules.add(TopicRule(n, k)) else rules[index] = TopicRule(n, k)
                        OrganizeStore.saveRules(this, rules); refresh(); refreshLibraries()
                    }
                }, getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
            parts.body.addView(nameF, LinearLayout.LayoutParams(-1, -2))
            parts.body.addView(kwF, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })
            if (cur != null) parts.body.addView(GlassDialog.button(this, getString(R.string.lib_delete_forever), false, R.drawable.ic_close) {
                rules.removeAt(index); OrganizeStore.saveRules(this, rules); refresh(); refreshLibraries(); parts.dialog.dismiss()
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (10 * dp).toInt() })
            parts.dialog.show()
        }
        refresh = {
            box.removeAllViews()
            OrganizeStore.rules(this).forEachIndexed { i, r ->
                box.addView(outlined(r.name + "  \u00b7  " + r.keywords.size).apply { setOnClickListener { edit(i) } },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * dp).toInt() })
            }
        }
        refresh()
        inner.addView(outlined(getString(R.string.topic_add)).apply { setOnClickListener { edit(-1) } },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
        inner.addView(outlined(getString(R.string.topics_reset)).apply {
            setOnClickListener { OrganizeStore.resetRules(this@MainActivity); refresh(); refreshLibraries() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * dp).toInt() })
        return card
    }

    /** Settings > Protected vault: opens after the app lock. Needs the app lock to be on (it sets a PIN here if it is off). */
    private fun buildVaultCard(col: LinearLayout): View {
        val dp = resources.displayMetrics.density
        val (card, inner) = newOptionsCard(col)
        inner.addView(TextView(this).apply {
            text = getString(R.string.vault_intro); textSize = 13f
            setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, (6 * dp).toInt(), 0, (8 * dp).toInt())
        })
        inner.addView(GlassDialog.button(this, getString(R.string.vault_open), true, R.drawable.ic_lock) {
            if (!AppLock.enabled(this)) {
                glassNeedLock()
            } else {
                AppLock.confirm(this) { startActivity(Intent(this, VaultActivity::class.java)) }
            }
        }, LinearLayout.LayoutParams(-2, -2))
        return card
    }

    /** The vault needs a lock: offer to set a PIN (this turns the app lock on). */
    private fun glassNeedLock() {
        GlassDialog.build(this, getString(R.string.vault_need_lock_title), getString(R.string.vault_need_lock_msg),
            getString(R.string.vault_set_pin), {
                AppLock.setPinDialog(this) {
                    AppLock.enable(this, "pin"); AppLock.unlocked = true
                    toast(getString(R.string.lock_on_msg))
                    startActivity(Intent(this, VaultActivity::class.java))
                }
            }, getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_lock).dialog.show()
    }

    /** Settings > Speed: the opt-in fast YouTube mode. */
    private fun buildSpeedCard(col: LinearLayout): View {
        val (card, inner) = newOptionsCard(col)
        switchLine(inner, "fast_yt", true, R.string.fast_title, R.string.fast_hint)
        switchLine(inner, "fast_dl", false, R.string.fastdl_title, R.string.fastdl_hint)
        // For trying the fast path on a real network: more connections or a bigger range, without a new build.
        choiceButton(inner, R.string.fastdl_conns, { DlPrefs.fastConns(this).toString() }, {
            listOf(2, 4, 6, 8, 12, 16).map { n -> n.toString() to { DlPrefs.setFastConns(this, n) } }
        })
        choiceButton(inner, R.string.fastdl_chunk, { DlPrefs.fastChunk(this) }, {
            listOf("4M", "8M", "16M", "32M").map { v -> v to { DlPrefs.setFastChunk(this, v) } }
        })
        switchLine(inner, "prefetch_info", true, R.string.prefetch_title, R.string.prefetch_hint)
        inner.addView(com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.speedtest_btn); isAllCaps = false
            setOnClickListener {
                val u = urlInput.text.toString().trim()
                if (!u.startsWith("http")) { toast(getString(R.string.speedtest_need_link)); return@setOnClickListener }
                isEnabled = false
                toast(getString(R.string.speedtest_running))
                lifecycleScope.launch {
                    val report = withContext(Dispatchers.IO) { SpeedTest.run(this@MainActivity, u) }
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("VidGrab speed report", report))
                    isEnabled = true
                    val parts = GlassDialog.build(this@MainActivity, getString(R.string.speedtest_btn), null,
                        getString(android.R.string.ok), null, null, null, positiveIcon = R.drawable.ic_check)
                    val tv = TextView(this@MainActivity).apply {
                        text = getString(R.string.speedtest_done) + "\n\n" + report.take(1500)
                        textSize = 14f; setTextColor(Ui.bodyText(this@MainActivity))
                    }
                    val sv = android.widget.ScrollView(this@MainActivity).apply { addView(tv) }
                    parts.body.addView(sv, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.5f).toInt()))
                    parts.dialog.show()
                }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * resources.displayMetrics.density).toInt() })
        return card
    }

    /** Settings > Notifications: one switch each for progress, complete and update prompt. */
    private fun buildNotificationsCard(col: LinearLayout): View {
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val card = com.google.android.material.card.MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(6), 0, px(6)) }
            radius = 26 * dp
            visibility = View.GONE
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(18), px(10), px(18), px(14))
        }
        fun row(key: String, title: Int, hint: Int) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, px(10), 0, px(10))
            }
            val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            tx.addView(TextView(this).apply {
                text = getString(title); textSize = 17f; paint.isFakeBoldText = true
                setTextColor(Ui.primaryText(this@MainActivity))
            })
            tx.addView(TextView(this).apply {
                text = getString(hint); textSize = 13f
                setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, px(2), 0, 0)
            })
            line.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12) })
            line.addView(androidx.appcompat.widget.SwitchCompat(this).apply {
                isChecked = Notifs.enabled(this@MainActivity, key)
                setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
            })
            inner.addView(line)
        }
        row(Notifs.KEY_PROGRESS, R.string.notif_progress, R.string.notif_progress_hint)
        row(Notifs.KEY_DONE, R.string.notif_done, R.string.notif_done_hint)
        row(Notifs.KEY_UPDATE, R.string.notif_update, R.string.notif_update_hint)
        inner.addView(com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.notif_system)
            setOnClickListener {
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
                } catch (_: Exception) {}
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        card.addView(inner)
        col.addView(card)
        return card
    }

    /** Share the installed APK (this phone's build) through the Android share sheet. */
    private fun shareApp() {
        toast(getString(R.string.share_app_preparing))
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                try {
                    val src = java.io.File(applicationInfo.sourceDir)
                    val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
                    val dir = java.io.File(cacheDir, "updates").apply { mkdirs() }
                    val out = java.io.File(dir, "VidGrab-" + ver.replace(Regex("[^A-Za-z0-9._-]"), "") + ".apk")
                    if (!out.exists() || out.length() != src.length()) src.copyTo(out, overwrite = true)
                    androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.updates", out)
                } catch (_: Exception) { null }
            }
            if (uri == null) { toast(getString(R.string.share_app_fail)); return@launch }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("VidGrab", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try { startActivity(Intent.createChooser(send, getString(R.string.share_app))) }
            catch (_: Exception) { toast(getString(R.string.share_app_fail)) }
        }
    }

    private fun setupSettingsMenu() {
        val scroll = findViewById<android.widget.ScrollView>(R.id.pageSettings)
        val col = scroll.getChildAt(0) as LinearLayout
        if (col.childCount < 9) return
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        settingsTitleViews = listOf(col.getChildAt(0), col.getChildAt(1))
        // The page's own cards, by their place in the layout: 2 theme, 3 language, 4 auto-paste, 5 personal YouTube lists, 6 player,
        // 7 FAQ and updates, 8 made by, 9 support. The cards built in code follow (10 notifications ... 15 topic words), then support as 16.
        val supportCard = col.getChildAt(9)
        val cards = (2..8).map { col.getChildAt(it) } + buildNotificationsCard(col) +
            buildSubtitlesCard(col) + buildSpeedCard(col) + buildAppLockCard(col) +
            buildDownloadsCard(col) + buildRelayCard(col) + buildTopicsCard(col) + supportCard
        cards.forEach { it.visibility = View.GONE }
        // index in the page, title, icon, tile; an action row runs the action instead of opening a sub-page
        class Row(val cards: List<Int>, val title: Int, val icon: Int, val tile: Int, val action: (() -> Unit)? = null)
        // Every setting card lives in exactly one entry; entries with several cards give each a small heading.
        val cardTitles = mapOf(2 to R.string.theme, 3 to R.string.language, 4 to R.string.autopaste_title, 5 to R.string.personal_feeds_title,
            6 to R.string.player_title, 7 to R.string.center_title, 8 to R.string.more_title, 9 to R.string.notif_title,
            10 to R.string.subs_title, 11 to R.string.speed_title, 12 to R.string.lock_title, 13 to R.string.dlset_title,
            14 to R.string.relay_setting_title, 15 to R.string.topic_words_title)
        val labels = HashMap<Int, TextView>()
        for (c in cardTitles.keys) {
            val lab = TextView(this).apply {
                text = getString(cardTitles.getValue(c)); textSize = 15f; paint.isFakeBoldText = true
                setTextColor(Ui.gold(this@MainActivity)); setPadding(px(6), px(14), px(6), px(2)); visibility = View.GONE
            }
            col.addView(lab, col.indexOfChild(cards[c - 2])); labels[c] = lab
        }
        val groups = listOf(
            listOf(Row(emptyList(), R.string.share_app, R.drawable.ic_share, R.drawable.tile_green) { shareApp() },
                Row(listOf(7), R.string.help_title, R.drawable.ic_compass, R.drawable.tile_orange),
                Row(listOf(8), R.string.more_title, R.drawable.ic_gear, R.drawable.tile_blue),
                Row(listOf(15), R.string.support_title, R.drawable.ic_heart, R.drawable.tile_pink)),
            listOf(Row(listOf(2, 3), R.string.settings_look, R.drawable.ic_palette, R.drawable.tile_pink),
                Row(listOf(13, 4, 5, 10, 11), R.string.dlset_title, R.drawable.ic_download, R.drawable.tile_blue),
                Row(listOf(14), R.string.relay_setting_title, R.drawable.ic_share, R.drawable.tile_green),
                Row(listOf(6, 9), R.string.settings_player_notif, R.drawable.ic_play, R.drawable.tile_orange),
                Row(listOf(12), R.string.lock_title, R.drawable.ic_lock, R.drawable.tile_blue),
                Row(emptyList(), R.string.clean_title, R.drawable.ic_trash, R.drawable.tile_orange) {
                    startActivity(Intent(this, CleanerActivity::class.java))
                },
                Row(emptyList(), R.string.wa_title, R.drawable.ic_inbox, R.drawable.tile_green) {
                    startActivity(Intent(this, StatusActivity::class.java))
                }))
        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        // back header, shown only inside a sub-page
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(px(4), px(4), px(4), px(4))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_back); setColorFilter(Ui.primaryText(context))
                contentDescription = getString(android.R.string.cancel)
                setPadding(px(10), px(10), px(10), px(10))
                setOnClickListener { closeSettingsSub() }
            }, LinearLayout.LayoutParams(px(48), px(48)))
        }
        val headerTitle = TextView(this).apply {
            textSize = 22f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(this@MainActivity))
        }
        header.addView(headerTitle)
        settingsHeader = header
        for (g in groups) {
            val card = com.google.android.material.card.MaterialCardView(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(6), 0, px(6)) }
                radius = 26 * dp
            }
            val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            g.forEachIndexed { i, r ->
                val line = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    isClickable = true; isFocusable = true
                    setPadding(px(16), px(14), px(16), px(14))
                    val out = android.util.TypedValue()
                    context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
                    foreground = getDrawable(out.resourceId)
                    setOnClickListener {
                        r.action?.let { run -> run(); return@setOnClickListener }
                        settingsMenu?.visibility = View.GONE
                        settingsTitleViews.forEach { it.visibility = View.GONE }
                        headerTitle.text = getString(r.title)
                        header.visibility = View.VISIBLE
                        val shown = ArrayList<View>()
                        for (c in r.cards) {
                            if (r.cards.size > 1) labels[c]?.let { it.visibility = View.VISIBLE; shown.add(it) }
                            cards[c - 2].visibility = View.VISIBLE; shown.add(cards[c - 2])
                        }
                        settingsSubs = shown
                        scroll.scrollTo(0, 0)
                    }
                }
                val tile = FrameLayout(this).apply { setBackgroundResource(r.tile) }
                tile.addView(ImageView(this).apply {
                    setImageResource(r.icon); setColorFilter(Ui.ink(this@MainActivity))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(px(22), px(22), android.view.Gravity.CENTER))
                line.addView(tile, LinearLayout.LayoutParams(px(42), px(42)))
                line.addView(TextView(this).apply {
                    text = getString(r.title); textSize = 17f; paint.isFakeBoldText = true
                    setTextColor(Ui.primaryText(this@MainActivity))
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(14) })
                line.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_back); setColorFilter(Ui.secondaryText(this@MainActivity))
                    rotation = if (rtl) 0f else 180f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(px(20), px(20)))
                inner.addView(line)
                if (i < g.size - 1) inner.addView(View(this).apply { setBackgroundColor(Ui.surfaceSoft(this@MainActivity)) },
                    LinearLayout.LayoutParams(-1, 1).apply { marginStart = px(72) })
            }
            card.addView(inner)
            menu.addView(card)
        }
        settingsMenu = menu
        col.addView(header, 2)
        col.addView(menu, 3)
    }

    /** The logo at the top of the Download page: the same theme colour and the same glyph rule as the big mark below. */
    private fun applyHomeMark() {
        (findViewById<View>(R.id.homeOrb))?.background = Ui.markOval(this)
        (findViewById<ImageView>(R.id.homeOrbIcon))?.setColorFilter(Ui.markInk(this))
    }

    /** Empty-home look: big round download button and tagline.
     *  Hidden as soon as something is typed or pasted, so it never pushes the quality list down. */
    private fun buildHomeHero() {
        val til = findViewById<View>(R.id.urlLayout) ?: return
        var cur: View = til
        while (cur.parent is View && (cur.parent as View).parent !is android.widget.ScrollView) cur = cur.parent as View
        val col = cur.parent as? LinearLayout ?: return
        if ((col.parent as? View) == null) return
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val block = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL }

        val hero = FrameLayout(this).apply {
            // The theme's own colour, with a glyph that contrasts with it: white on a dark or black mark, dark ink on
            // the sand gold. Same pair as the logo at the top of this page.
            background = Ui.markOval(this@MainActivity)
            elevation = 14 * dp
            isClickable = true; isFocusable = true
            contentDescription = getString(R.string.download)
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_download); setColorFilter(Ui.markInk(this@MainActivity))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(px(72), px(72), android.view.Gravity.CENTER))
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()?.trim()
                if (!t.isNullOrEmpty() && (t.startsWith("http://") || t.startsWith("https://"))) {
                    urlInput.setText(t)
                    fetchInfo()
                } else {
                    urlInput.requestFocus()
                    (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .showSoftInput(urlInput, 0)
                }
            }
            animate().scaleX(1.04f).scaleY(1.04f).setDuration(1400).withEndAction(object : Runnable {
                var up = false
                override fun run() {
                    animate().scaleX(if (up) 1.04f else 1f).scaleY(if (up) 1.04f else 1f).setDuration(1400).withEndAction(this).start()
                    up = !up
                }
            }).start()
        }
        block.addView(hero, LinearLayout.LayoutParams(px(168), px(168)).apply { topMargin = px(22) })
        block.addView(TextView(this).apply {
            text = getString(R.string.home_tagline); textSize = 17f; paint.isFakeBoldText = true
            gravity = android.view.Gravity.CENTER; setTextColor(Ui.secondaryText(this@MainActivity))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18); bottomMargin = px(16) })

        col.addView(block, minOf(1, col.childCount))
        // Browse lives on the Download page now (it is no longer a bottom tab).
        val browseBtn = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.tab_browse)
            setIconResource(R.drawable.ic_compass)
            iconTint = android.content.res.ColorStateList.valueOf(Ui.primaryText(this@MainActivity))
            setTextColor(Ui.primaryText(this@MainActivity))
            cornerRadius = (26 * dp).toInt()
            setOnClickListener { showOnly(this@MainActivity.findViewById<View>(R.id.pageBrowse)) }
        }
        col.addView(browseBtn, minOf(2, col.childCount), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = px(12); bottomMargin = px(4)
        })
        urlInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) {
                block.visibility = if (e.isNullOrBlank()) View.VISIBLE else View.GONE
                // Typing or pasting a different link drops the read that is running and the sheet it would have
                // opened on its own: an old answer must never arrive over a link he has already changed. The read
                // itself keeps running on its thread, but its result is dropped by the infoSeq check before it can
                // touch the screen, including the bounded fallback that opens the sheet.
                val pending = fetchUrl
                if (pending != null && urlRegex.find(e?.toString().orEmpty())?.value != pending) {
                    infoSeq++
                    fetchUrl = null
                }
            }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
    }

    /** Paste bar in the glass style: pill shape, link icon at the start, paste-from-clipboard icon at the end. */
    private fun styleUrlBar() {
        val til = findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.urlLayout) ?: return
        val dp = resources.displayMetrics.density
        til.setBoxCornerRadii(28 * dp, 28 * dp, 28 * dp, 28 * dp)
        til.boxBackgroundColor = Ui.surface(this@MainActivity)
        til.setBoxStrokeColor(Ui.strokeStrong(this@MainActivity))
        til.setStartIconDrawable(R.drawable.ic_link)
        til.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CUSTOM
        til.setEndIconDrawable(R.drawable.ic_clip)
        til.setEndIconOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (!t.isNullOrEmpty()) urlInput.setText(t)
        }
    }

    /** The player shapes: the one the app already had, then the seven faces, under the theme choices. */
    private fun buildShapePicker(parent: android.view.ViewGroup, after: android.view.View) {
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        if (parent.findViewWithTag<android.view.View>("shapePicker") != null) return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "shapePicker"
            setPadding(px(16), px(14), px(16), px(4))
        }
        box.addView(TextView(this).apply {
            text = getString(R.string.player_shape_title)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Ui.gold(this@MainActivity))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val names = intArrayOf(
            R.string.player_shape_original,
            R.string.player_shape_glass, R.string.player_shape_halves, R.string.player_shape_vinyl,
            R.string.player_shape_queue, R.string.player_shape_wave, R.string.player_shape_device,
            R.string.player_shape_line)
        val chips = ArrayList<TextView>()
        fun paint() {
            val cur = Skin.shape(this@MainActivity)
            chips.forEachIndexed { i, v ->
                val on = i == cur
                v.background = GradientDrawable().apply {
                    cornerRadius = 14 * dp
                    setColor(if (on) Ui.gold(this@MainActivity) else android.graphics.Color.TRANSPARENT)
                    setStroke(px(1).coerceAtLeast(1), if (on) Ui.gold(this@MainActivity) else Ui.strokeStrong(this@MainActivity))
                }
                v.setTextColor(if (on) Ui.ink(this@MainActivity) else Ui.gold(this@MainActivity))
            }
        }
        // Eight chips do not fit one row on a phone: two rows of four, each chip the same width.
        for (rowStart in intArrayOf(0, 4)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, if (rowStart == 0) px(10) else px(6), 0, 0)
            }
            for (i in rowStart until (rowStart + 4).coerceAtMost(names.size)) {
                val v = TextView(this).apply {
                    text = getString(names[i])
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    setPadding(px(4), px(7), px(4), px(7))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setOnClickListener {
                        Skin.setShape(this@MainActivity, i)
                        paint()
                        refreshMiniBarShape()
                    }
                }
                chips.add(v)
                row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > rowStart) marginStart = px(4) })
            }
            box.addView(row)
        }
        paint()
        val idx = parent.indexOfChild(after)
        parent.addView(box, (idx + 1).coerceAtMost(parent.childCount))
    }

    private fun setupSettings() {
        when (prefs.getString("theme", "dark")) {
            "light" -> findViewById<RadioButton>(R.id.themeLight).isChecked = true
            "glass" -> findViewById<RadioButton>(R.id.themeGlass).isChecked = true
            "black" -> findViewById<RadioButton>(R.id.themeBlack).isChecked = true
            "sky" -> findViewById<RadioButton>(R.id.themeSky).isChecked = true
            "custom", "photo" -> findViewById<RadioGroup>(R.id.themeGroup).clearCheck()
            else -> findViewById<RadioButton>(R.id.themeDark).isChecked = true
        }
        findViewById<View>(R.id.accentPickBtn).setOnClickListener { showColorPicker() }
        findViewById<View>(R.id.bgPickBtn).setOnClickListener { pickBg.launch("image/*") }
        findViewById<View>(R.id.iconPickBtn).setOnClickListener { showIconPicker() }
        val isArabic = resources.configuration.locales[0]?.language == "ar"
        findViewById<RadioButton>(if (isArabic) R.id.langAr else R.id.langEn).isChecked = true

        findViewById<android.widget.CompoundButton>(R.id.autoPasteSwitch).apply {
            isChecked = autoPasteEnabled()
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("autopaste", on).apply() }
        }
        findViewById<android.widget.CompoundButton>(R.id.personalFeedsSwitch).apply {
            isChecked = YtAuth.enabled(this@MainActivity)
            setOnCheckedChangeListener { _, on -> YtAuth.setEnabled(this@MainActivity, on); youtube?.ensureLoaded() }
        }
        findViewById<Button>(R.id.ytSignInButton).setOnClickListener {
            if (YtAuth.signedIn()) {
                YtAuth.signOut(); FeedSource.clearPersonal(this); updateYtSettingsRow(); youtube?.ensureLoaded()
            } else signInYoutube()
        }
        updateYtSettingsRow()
        findViewById<android.widget.CompoundButton>(R.id.autoplaySwitch).apply {
            isChecked = prefs.getBoolean("autoplay_next", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("autoplay_next", on).apply() }
        }
        findViewById<android.widget.CompoundButton>(R.id.loopSwitch).apply {
            isChecked = prefs.getBoolean("loop_video", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("loop_video", on).apply() }
        }
        // Theme choice by tap, not by "checked changed": when the screen is recreated Android restores the
        // old radio state and that used to fire the listener and silently put the theme back to Dark,
        // which made the color wheel and photo background look like they did nothing.
        val themeGroup = findViewById<RadioGroup>(R.id.themeGroup)
        themeGroup.isSaveEnabled = false
        for ((rid, name) in listOf(R.id.themeLight to "light", R.id.themeDark to "dark", R.id.themeGlass to "glass",
            R.id.themeSky to "sky", R.id.themeBlack to "black")) {
            findViewById<RadioButton>(rid).apply {
                isSaveEnabled = false
                setOnClickListener {
                    if (name != prefs.getString("theme", "dark")) {
                        prefs.edit().putString("theme", name).apply()
                        recreate()
                    }
                }
            }
        }
        (findViewById<android.view.ViewGroup>(R.id.themeGroup).parent as? android.view.ViewGroup)?.let { parent ->
            buildShapePicker(parent, findViewById(R.id.themeGroup))
        }
        findViewById<RadioGroup>(R.id.langGroup).setOnCheckedChangeListener { _, id ->
            val tag = if (id == R.id.langAr) "ar" else "en"
            val current = resources.configuration.locales[0]?.language ?: "en"
            if (tag != current) {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
            }
        }
    }

    /** After a search result is tapped, hide the other results so the options and Download are in view. */
    private fun collapseResults(keep: View) {
        val box = findViewById<android.widget.LinearLayout>(R.id.searchResults)
        for (i in 0 until box.childCount) {
            val c = box.getChildAt(i)
            if (c !== keep) c.visibility = View.GONE
        }
        val status = findViewById<TextView>(R.id.searchStatus)
        status.text = getString(R.string.search_show_all)
        status.setOnClickListener {
            for (i in 0 until box.childCount) box.getChildAt(i).visibility = View.VISIBLE
            status.text = ""
            status.setOnClickListener(null)
        }
    }

    // ------------------------------------------------------------- playlists

    private var playlistUrl: String? = null
    private var playlistPicked: List<String>? = null

    /** A pure YouTube playlist link (youtube.com/playlist?list=...). A watch link with &list= is treated as one video. */
    private fun isPlaylistUrl(u: String): Boolean {
        val uri = Uri.parse(u)
        val host = (uri.host ?: return false).lowercase()
        val yt = host == "youtube.com" || host.endsWith(".youtube.com")
        return yt && (uri.path ?: "").startsWith("/playlist") &&
            !uri.getQueryParameter("list").isNullOrEmpty()
    }

    private fun loadPlaylist(url: String) {
        infoText.text = getString(R.string.playlist_loading)
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try { Result.success(Search.playlist(this@MainActivity, url)) }
                catch (e: Exception) { Result.failure(e) }
            }
            res.onFailure {
                infoText.text = getString(R.string.playlist_failed, (it.message ?: "").take(200))
            }
            res.onSuccess { hits ->
                if (hits.isEmpty()) {
                    infoText.text = getString(R.string.playlist_empty)
                } else {
                    showPlaylistPicker(url, hits)
                }
            }
        }
    }

    private fun showPlaylistPicker(url: String, hits: List<SearchHit>) {
        infoText.text = getString(R.string.playlist_found, hits.size)
        val labels = hits.mapIndexed<SearchHit, CharSequence> { i, h ->
            val d = Search.formatDuration(h.durationSec)
            "${i + 1}. ${h.title}" + if (d.isEmpty()) "" else "  ($d)"
        }.toTypedArray()
        val dp = resources.displayMetrics.density
        val checked = BooleanArray(hits.size)
        val parts = GlassDialog.build(this, getString(R.string.playlist_found, hits.size), null,
            null, null, getString(R.string.playlist_cancel), null)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rows = hits.indices.map { i ->
            QualityPicker.glassRow(this, R.drawable.ic_play, labels[i].toString(), null, titleView = {
                it.textSize = 14f; it.maxLines = 2; it.ellipsize = android.text.TextUtils.TruncateAt.END
            }).also { r ->
                QualityPicker.setRowStyle(this, r, false)
                r.setOnClickListener { checked[i] = !checked[i]; QualityPicker.setRowStyle(this, r, checked[i]) }
                col.addView(r)
            }
        }
        val sv = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col) }
        parts.body.addView(sv, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.45f).toInt()))
        val all = GlassDialog.button(this, getString(R.string.playlist_select_all), false, R.drawable.ic_check) {
            val on = checked.any { !it }
            for (i in hits.indices) { checked[i] = on; QualityPicker.setRowStyle(this, rows[i], on) }
        }
        val go = GlassDialog.button(this, getString(R.string.playlist_download_selected), true, R.drawable.ic_download) {
            val chosen = hits.indices.filter { checked[it] }.map { hits[it].url }
            if (chosen.isEmpty()) {
                toast(getString(R.string.playlist_none_selected))
            } else {
                playlistUrl = url
                playlistPicked = chosen
                infoText.text = getString(R.string.playlist_selected, chosen.size, hits.size)
                parts.dialog.dismiss()
                showQualityPicker()
            }
        }
        parts.body.addView(all, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
        parts.body.addView(go, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
        parts.dialog.show()
    }

    // ------------------------------------------------------------- help

    private fun copyText(t: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("VidGrab", t))
        toast(getString(R.string.support_copied, t))
    }

    /** Copies the IPA, then opens the InstaPay payment link, or the InstaPay app (or its Play page). */
    private fun supportInstaPay() {
        if (INSTAPAY_IPA.isNotEmpty()) copyText(INSTAPAY_IPA)
        if (INSTAPAY_LINK.isNotEmpty()) {
            openLink(INSTAPAY_LINK)
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(INSTAPAY_PACKAGE)
        if (launch != null) {
            try { startActivity(launch) } catch (_: Exception) { toast(getString(R.string.link_open_failed)) }
        } else {
            openLink("https://play.google.com/store/apps/details?id=$INSTAPAY_PACKAGE")
        }
    }

    /** Copies the wallet number, then offers: open the provider app, dial its USSD menu, or just keep the copy. */
    private fun supportWallet() {
        copyText(WALLET_NUMBER)
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        items += getString(R.string.support_wallet_app)
        actions += {
            val launch = packageManager.getLaunchIntentForPackage(WALLET_APP_PACKAGE)
            if (launch != null) {
                try { startActivity(launch) } catch (_: Exception) { toast(getString(R.string.link_open_failed)) }
            } else {
                openLink("https://play.google.com/store/apps/details?id=$WALLET_APP_PACKAGE")
            }
        }
        if (WALLET_USSD.isNotEmpty()) {
            items += getString(R.string.support_wallet_dial, WALLET_USSD)
            actions += {
                try {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(WALLET_USSD))))
                } catch (_: Exception) { toast(getString(R.string.link_open_failed)) }
            }
        }
        GlassMenu.show(this, getString(R.string.support_wallet_title, WALLET_PROVIDER, WALLET_NUMBER),
            items.mapIndexed { i, label -> GlassMenu.Entry(R.drawable.ic_heart, label) { actions[i]() } })
    }

    /** Opens the link straight in the given app when it is installed, otherwise in the browser. */
    private fun openInApp(url: String, vararg packages: String) {
        for (pkg in packages) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg))
                return
            } catch (_: Exception) {
            }
        }
        openLink(url)
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            toast(getString(R.string.link_open_failed))
        }
    }

    /** Help / FAQ in the glass look: each block of the help text becomes a card with a gold heading. */
    private fun showHelp() {
        val dp = resources.displayMetrics.density
        val parts = GlassDialog.build(this, getString(R.string.help_title), null,
            getString(R.string.help_close), null, null, null, badge = R.drawable.ic_compass, positiveIcon = R.drawable.ic_check)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (block in (getString(R.string.help_body) + "\n\n" + getString(R.string.help_body_2) + "\n\n" + getString(R.string.help_body_3)).split("\n\n")) {
            val head = block.substringBefore('\n').trim()
            val text = block.substringAfter('\n', "").trim()
            if (head.isEmpty()) continue
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 16 * dp; setColor(Ui.surfaceFaint(this@MainActivity)); setStroke((1 * dp).toInt().coerceAtLeast(1), Ui.stroke(this@MainActivity))
                }
            }
            card.addView(TextView(this).apply {
                this.text = head; textSize = 13.5f; paint.isFakeBoldText = true; letterSpacing = 0.04f
                setTextColor(Ui.goldLight(this@MainActivity))
            })
            if (text.isNotEmpty()) card.addView(TextView(this).apply {
                this.text = text; textSize = 14f; setTextColor(Ui.bodyText(this@MainActivity)); setLineSpacing(0f, 1.12f)
                setPadding(0, (5 * dp).toInt(), 0, 0)
            })
            col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * dp).toInt() })
        }
        val sv = object : android.widget.ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec((resources.displayMetrics.heightPixels * 0.62f).toInt(), View.MeasureSpec.AT_MOST))
            }
        }
        sv.isVerticalScrollBarEnabled = false
        sv.addView(col)
        parts.body.addView(sv, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }

    private fun showWelcome() {
        GlassDialog.build(this, getString(R.string.welcome_title), getString(R.string.welcome_body),
            getString(R.string.welcome_open_help), {
                selectPage(7)   // Settings tab, where the Help card lives
                showHelp()
            }, getString(R.string.welcome_close), null, badge = R.drawable.ic_bolt, positiveIcon = R.drawable.ic_check).dialog.show()
    }

    // ------------------------------------------------------------- download

    private fun handleIntent(intent: Intent?) {
        // A launcher shortcut (long press the app icon): open the tab it names.
        if (intent?.action == OPEN_YT_ACTION) {
            val page = intent.getStringExtra(OPEN_YT_EXTRA)
            if (page != null) {
                // The YouTube tab builds its WebView the first time it is shown, so the page can still be missing on the
                // first attempt. Keep trying for a few seconds instead of silently opening nothing.
                val h = android.os.Handler(android.os.Looper.getMainLooper())
                var tries = 0
                val open = object : Runnable {
                    override fun run() {
                        tries++
                        var ok = false
                        try {
                            selectPage(5)
                            val yp = youtubePage()
                            if (yp != null) { yp.openUrl(page); ok = true }
                        } catch (_: Throwable) { }
                        if (!ok && tries < 8) h.postDelayed(this, 400L)
                    }
                }
                h.postDelayed(open, 250L)
            }
            return
        }
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable && intent?.action == NET_TEST_ACTION) {
            val path = intent.getStringExtra(NET_TEST_EXTRA) ?: return
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try { NetShareUi.send(this, Uri.fromFile(java.io.File(path))) } catch (_: Throwable) { }
            }, 800L)
            return
        }
        if (intent?.action == OPEN_TAB_ACTION) {
            val tab = intent.getIntExtra(OPEN_TAB_EXTRA, -1)
            if (tab in 0..7 && ::navBar.isInitialized) android.os.Handler(android.os.Looper.getMainLooper()).post { selectPage(tab) }
            return
        }
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                urlRegex.find(text)?.let {
                    urlInput.setText(it.value)
                    try { if (::navBar.isInitialized) selectPage(0) } catch (_: Throwable) { }
                    autoOpenPicker(it.value)
                }
            }
        }
    }

    private fun currentUrl(): String? =
        // A Drive share link is turned into the link that serves the file before anything reads it: the viewer page
        // and the uc form both answer with an HTML page, and the confirm link is the one the engine and the app's own
        // saver can actually download.
        urlRegex.find(urlInput.text.toString())?.value?.let { Drive.normalise(it) }.also {
            if (it == null) toast(getString(R.string.url_hint))
        }

    /** The read that is current. A slower read for an older link can no longer overwrite the sizes of the link
     *  now in the box: every result carries the number it started with and is dropped when that number moved. */
    private var infoSeq = 0

    /** The link the read in flight is for, so typing a different one cancels it and the sheet it would open. */
    private var fetchUrl: String? = null

    /** The title the last successful read of this link produced, so a started download is named from the first frame
     *  instead of showing a job number until the engine reads the page again. */
    private var lastReadTitle = ""

    /** The link this screen is reading now, and the two reads that carry it (the player read and the yt-dlp read).
     *  A second request for the same link while these are alive is the same read, not a new one. */
    private var readingUrl: String? = null
    private var readJobs: List<kotlinx.coroutines.Job> = emptyList()

    /** Run [block] now, or as soon as the app lock is gone: no dialog may sit on top of the lock screen. */
    private fun whenUnlocked(block: () -> Unit) {
        if (!AppLock.locked()) { block(); return }
        lifecycleScope.launch {
            while (AppLock.locked() && !isFinishing && !isDestroyed) kotlinx.coroutines.delay(300)
            if (!isFinishing && !isDestroyed) block()
        }
    }

    private fun fetchInfo() {
        val url = currentUrl() ?: return
        // Nothing is read behind the lock screen.
        if (AppLock.locked()) return
        // The link already being read is not read a second time: a second tap on Fetch (or a shared link arriving
        // while the paste read is still going) used to start a whole second extraction on the same connection, and
        // two Python processes competing is slower than either one alone. The screen is already in its reading
        // state, and the read in flight still owns it.
        if (url == readingUrl && readJobs.any { it.isActive }) return
        val my = ++infoSeq
        fetchUrl = url
        qualityChosen = false; updateDownloadButton()
        directUrl = null
        playlistUrl = null
        playlistPicked = null
        applySizes(null, 0)
        qualityCard?.visibility = View.GONE
        subInfo = null; subSel = null; refreshSubRow()
        if (isPlaylistUrl(url)) {
            openPlaylistSheet(url)
            return
        }
        infoText.text = getString(R.string.fetching)
        applySizes(null, 0, loading = true)
        // Sizes from YouTube's own player answer first: exact bytes in one small request, without starting yt-dlp.
        // The full read below still runs, for the subtitle list, and it fills the sizes only when this read came back
        // empty. The sheet opens on this read, because these are the numbers it shows: waiting for the yt-dlp read
        // first put its whole extraction in front of the quality choice.
        //
        // The rows are written exactly once, by the read the old flow would have shown them from: this one when it
        // succeeds, the yt-dlp read when it does not. Nothing rewrites them later, so a list he has opened and a
        // quality he has picked cannot change under his hand.
        val sizesApplied = java.util.concurrent.atomic.AtomicBoolean(false)
        val sheetOpened = java.util.concurrent.atomic.AtomicBoolean(false)
        /** True once the fast read has stopped waiting in front of the yt-dlp read: from then on the yt-dlp read
         *  no longer defers to it, and the fast read may only fill the rows if nothing has filled them yet. */
        val fastWindowClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val windowEnd = System.currentTimeMillis() + FAST_READ_LIMIT_MS
        fun openSheet() {
            if (sheetOpened.compareAndSet(false, true)) showQualityPicker()
        }
        // The quality list is on screen at once, with "…" where the sizes go. A sheet that waits for a read is the
        // wait he describes: the rows and the Download button already work before any read finishes (the service does
        // its own read), and the sizes drop into the rows the moment either read answers. A playlist link keeps its
        // own path, where the video list has to be read first.
        if (!isPlaylistUrl(url)) openSheet()
        /** Write the rows from the player read and open the sheet, unless the yt-dlp read got there first. */
        fun applyFast(fi: YtFast.Info?) {
            if (fi == null) return
            val fmts = try { YtFast.fmts(fi) } catch (_: Throwable) { null } ?: return
            runOnUiThread {
                if (isFinishing || isDestroyed || my != infoSeq) return@runOnUiThread
                if (sizesApplied.compareAndSet(false, true)) {
                    applySizes(fmts, fi.seconds, topAny = fi.topHeight)
                    // The same title and duration the yt-dlp line prints below, so the header and an open sheet
                    // agree instead of leaving "fetching" over a list he can already use.
                    if (fi.title.isNotBlank()) {
                        infoText.text = if (fi.seconds > 0) "${fi.title} - ${fi.seconds / 60} min" else fi.title
                        // The name the picker shows is the name the running row must carry: without this the row
                        // fell back to "#id" whenever the download started before the yt-dlp read returned.
                        lastReadTitle = fi.title.trim()
                    }
                    openSheet()
                }
            }
        }
        readingUrl = url
        val jobFast = lifecycleScope.launch(Dispatchers.IO) {
            // A TikTok link is read by the app itself: one page request gives the qualities, the sizes, the title and
            // the media URLs the download takes. No extractor is started for it, which is the whole of the wait his
            // 1.6.58 log shows (8,835 ms before the first byte on a 980 KiB file).
            if (TikTok.isTikTok(url)) {
                val ti = try { TikTok.cached(url) ?: TikTok.read(this@MainActivity, url) } catch (_: Throwable) { null }
                val fmts = ti?.let { i -> try { TikTok.fmts(i) } catch (_: Throwable) { null } }
                if (ti != null && fmts != null) runOnUiThread {
                    if (isFinishing || isDestroyed || my != infoSeq) return@runOnUiThread
                    if (sizesApplied.compareAndSet(false, true)) {
                        applySizes(fmts, ti.seconds, topAny = ti.topHeight)
                        if (ti.title.isNotBlank()) {
                            infoText.text = if (ti.seconds > 0) "${ti.title} - ${ti.seconds / 60} min" else ti.title
                            lastReadTitle = ti.title.trim()
                        }
                        openSheet()
                    }
                }
                fastWindowClosed.set(true)
                return@launch
            }
            // The read runs on its own thread because the HTTP calls inside it cannot be interrupted. It is waited
            // for in two windows: FAST_READ_LIMIT_MS, during which the yt-dlp read defers to it, then up to
            // FAST_READ_CEILING_MS, during which it can still fill the rows if the yt-dlp read has not. A late
            // answer used to be dropped on the floor, which put the whole yt-dlp extraction in front of the sheet
            // on a connection where the player answers in six or seven seconds instead of two.
            val fut = java.util.concurrent.CompletableFuture<YtFast.Info?>()
            try {
                Thread {
                    fut.complete(try { YtFast.info(url) } catch (_: Throwable) { null })
                }.apply { isDaemon = true; name = "fast-info"; start() }
                fun await(ms: Long): YtFast.Info? = try {
                    fut.get(ms.coerceAtLeast(1), java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: Exception) { null }
                val inWindow = await(FAST_READ_LIMIT_MS)
                if (inWindow != null) { applyFast(inWindow); return@launch }
                // The window closed with no answer: the yt-dlp read takes the rows from here.
                fastWindowClosed.set(true)
                val late = await(FAST_READ_CEILING_MS - FAST_READ_LIMIT_MS) ?: return@launch
                applyFast(late)
            } finally {
                // Set once this read can no longer be waited on, so the yt-dlp side never waits on a read that
                // will not come back (a cancelled scope reaches this too).
                fastWindowClosed.set(true)
            }
        }
        val jobYt = lifecycleScope.launch {
            // The TikTok read above is the whole read for that site: it has no subtitle list to fill in, and the rows
            // are already on screen, so the extractor is not started to repeat the same answer in eight seconds.
            if (TikTok.isTikTok(url)) {
                jobFast.join()
                if (sizesApplied.get()) { openSheet(); return@launch }
            }
            var ytFmts: List<Fmt>? = null
            var ytDur = 0L
            var dnsFailed = false
            val result = withContext(Dispatchers.IO) {
                Engine.ensureInit(this@MainActivity)
                if (!Engine.ready) return@withContext "Engine failed to start: ${Engine.error}"
                try {
                    // Read the link once and keep yt-dlp's JSON: the sizes, the subtitle list and the download all use it.
                    fun readInfo(fast: Boolean, ipv4: Boolean = false): String {
                        val req = YoutubeDLRequest(url)
                        Engine.jsRuntimeOption(this@MainActivity)?.let { req.addOption(it.first, it.second) }
                        Engine.cacheDirOption(this@MainActivity).let { req.addOption(it.first, it.second) }
                        if (fast) req.addOption(Engine.FAST_CLIENT_OPTION.first, Engine.FAST_CLIENT_OPTION.second)
                        req.addOption("--no-playlist")
                        req.addOption("--dump-json")
                        // Bounded on purpose: yt-dlp's own defaults are a 20 s socket wait, ten retries and three
                        // extractor retries, so one connection that stalls held "Fetching info..." for the better
                        // part of a minute, and the fallback below then read the whole link a second time.
                        req.addOption("--socket-timeout", READ_SOCKET_TIMEOUT)
                        req.addOption("--retries", READ_RETRIES)
                        req.addOption("--extractor-retries", READ_RETRIES)
                        // A name the engine could not look up is asked once more with the IPv4 lookup only: on a
                        // network whose IPv6 lookup answers with nothing this is the difference between a link that
                        // reads and a link that never opens.
                        if (ipv4) req.addOption("--force-ipv4")
                        return YoutubeDL.getInstance().execute(req, null, null).out
                    }
                    val fast = Engine.fastModeEnabled(this@MainActivity)
                    var usedFast = fast
                    // A read of this link from the last few hours, from this screen or another one, is used as it is
                    // instead of starting yt-dlp again. Same mode only: the stream links inside belong to the client
                    // that read them, which is why InfoCache refuses the other mode in the first place, and rows built
                    // from the other mode's list would be clipped to H.264 with no note.
                    val cached = InfoCache.fresh(this@MainActivity, url, fast)
                    // An entry that no longer parses is dropped and the link read again, instead of failing this link
                    // until the entry ages out four hours later.
                    val cachedJson = cached?.let { f ->
                        try {
                            val t = f.readText()
                            val l = t.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                                ?: throw IllegalStateException("no json")
                            org.json.JSONObject(l)
                        } catch (_: Exception) {
                            InfoCache.drop(this@MainActivity, url)
                            null
                        }
                    }
                    val json = cachedJson ?: run {
                        val raw = try { Engine.dnsRetry(this@MainActivity, url) { ipv4 -> readInfo(fast, ipv4) } }
                            catch (e: Exception) {
                                if (fast) { usedFast = false; Engine.dnsRetry(this@MainActivity, url) { ipv4 -> readInfo(false, ipv4) } } else throw e
                            }
                        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                            ?: throw IllegalStateException("No video information")
                        InfoCache.save(this@MainActivity, url, line, usedFast)
                        org.json.JSONObject(line)
                    }
                    val dur = json.optDouble("duration", 0.0).let { if (it.isNaN()) 0L else it.toLong() }
                    val mins = if (dur > 0) " - ${dur / 60} min" else ""
                    val arr = json.optJSONArray("formats")
                    val fmts = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }.map { SizeEstimate.fromJson(it) }
                    val subs = try { Subs.parse(json) } catch (_: Exception) { null }
                    runOnUiThread { if (my == infoSeq) onSubInfo(subs) }
                    ytFmts = fmts; ytDur = dur
                    "${json.optString("title", "")}$mins"
                } catch (e: Exception) {
                    dnsFailed = Engine.isDnsFailure(e.message) || Engine.isDnsFailure(e.cause?.message)
                    // Never wipe rows he is already looking at in a sheet the fast read opened.
                    runOnUiThread { if (my == infoSeq && !sheetOpened.get()) applySizes(null, 0) }
                    // yt-dlp has no extractor: maybe a plain direct file link.
                    val direct = DirectFetch.probe(url)
                    if (direct != null) {
                        if (my == infoSeq) directUrl = url
                        val sizeText = if (direct.size > 0) {
                            "%.1f MB".format(direct.size / 1e6)
                        } else {
                            getString(R.string.size_unknown)
                        }
                        return@withContext getString(
                            R.string.direct_file, direct.filename, sizeText)
                    }
                    "Could not read this link: ${e.message}"
                }
            }
            // The sheet can now be asked for without a tap (a shared or copied link), so he may have left the screen
            // while the link was being read: never show a dialog over an activity that is going away.
            if (isFinishing || isDestroyed || my != infoSeq) return@launch
            val ok = !result.startsWith("Could not") && !result.startsWith("Engine failed")
            // A sheet already open on the fast read's title must not have that title replaced by an error about a
            // read he no longer needs.
            if (ok || !sheetOpened.get()) infoText.text = result
            if (ok) lastReadTitle = result.substringBefore(" - ").trim()
            if (!ok) {
                // A name lookup failure is not the end of it: the download asks again on its own, with the IPv4 lookup
                // and its retries, so the sheet opens and the button is there instead of leaving him on a dead box.
                if (dnsFailed && my == infoSeq) openSheet()
                return@launch
            }
            // These numbers are only the sheet's when the fast read produced nothing inside its window, so wait for
            // that window to close first. The deadline is measured from the start of the read rather than from here,
            // so this can never add a second full wait on top of the first one.
            while (!fastWindowClosed.get() && System.currentTimeMillis() < windowEnd) kotlinx.coroutines.delay(50)
            if (isFinishing || isDestroyed || my != infoSeq) return@launch
            val f = ytFmts
            if (f != null && sizesApplied.compareAndSet(false, true)) applySizes(f, ytDur)
            openSheet()
        }
        // Both reads of this link, so a second request for the same link can tell that one is already running.
        readJobs = listOf(jobFast, jobYt)
    }

    /** Put an estimated size next to each quality (null formats = clear). [topAny] is the tallest picture the link
     *  has in any codec, so a row says the height the video does have instead of a dash when the only stream at that
     *  height is one the fast read leaves out. The row text itself comes from one place, shared with the sheet. */
    fun applySizes(fmts: List<Fmt>?, durationSec: Long, loading: Boolean = false, topAny: Int = 0) {
        QUALITIES.forEachIndexed { i, q ->
            qualityRows.getOrNull(i)?.setSize(when {
                fmts == null -> if (loading) "\u2026" else null
                else -> QualityPicker.rowSizeText(this, fmts, q, durationSec, topAny)
            })
        }
    }

    private fun selectQuality(i: Int) {
        selectedQuality = i
        qualityRows.forEachIndexed { k, r -> r.setSelected(k == i) }
        refreshSubRow()
        refreshQualityRow()
    }

    private var qualityCard: View? = null
    private var qualityValue: TextView? = null
    private var qualityDialog: android.app.Dialog? = null

    private fun refreshQualityRow() {
        qualityValue?.text = QUALITIES[selectedQuality.coerceIn(0, QUALITIES.size - 1)].label + "  \u00b7  " + getString(R.string.subs_tap_change)
    }

    /** A glass row where the quality list used to be: shows the chosen quality, tap to open the picker again. */
    private fun buildQualityRow() {
        val parent = qualityGroup.parent as? LinearLayout ?: return
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val card = com.google.android.material.card.MaterialCardView(this).apply {
            radius = 22 * dp; isClickable = true; isFocusable = true; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(8), 0, px(4)) }
            setOnClickListener { showQualityPicker() }
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(18), px(14), px(18), px(14))
        }
        line.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_download); setColorFilter(Ui.gold(this@MainActivity))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(24), px(24)))
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(TextView(this).apply {
            text = getString(R.string.quality_title); textSize = 16f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@MainActivity))
        })
        val value = TextView(this).apply { textSize = 14f; setTextColor(Ui.secondaryText(this@MainActivity)); setPadding(0, px(2), 0, 0) }
        tx.addView(value)
        line.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(14) })
        card.addView(line)
        parent.addView(card, parent.indexOfChild(qualityGroup))
        qualityCard = card; qualityValue = value
        refreshQualityRow()
    }

    /** Glass picker with the quality choices; choosing one closes it. The Download button then starts the download as before. */
    private fun showQualityPicker() {
        if (qualityDialog?.isShowing == true) return
        val orig = qualityGroup.parent as? android.view.ViewGroup
        val at = orig?.indexOfChild(qualityGroup) ?: -1
        val parts = GlassDialog.build(this, getString(R.string.quality_pick), getString(R.string.size_note), null, null, null, null)
        orig?.removeView(qualityGroup)
        qualityGroup.visibility = View.VISIBLE
        val maxH = (resources.displayMetrics.heightPixels * 0.62f).toInt()
        val sv = object : android.widget.ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
            }
        }.apply { isVerticalScrollBarEnabled = false; addView(qualityGroup) }
        parts.body.addView(sv, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.setOnDismissListener {
            sv.removeView(qualityGroup)
            qualityGroup.visibility = View.GONE
            if (orig != null) orig.addView(qualityGroup, at.coerceAtLeast(0))
            qualityDialog = null
            qualityCard?.visibility = View.VISIBLE
            refreshQualityRow()
        }
        qualityDialog = parts.dialog
        parts.dialog.show()
    }

    // ---------------------------------------------------------- auto-paste

    private fun autoPasteEnabled() = prefs.getBoolean("autopaste", true)

    /** Android 10+ lets only the focused foreground app read the clipboard,
     *  so this runs when the window gains focus. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (blockedCopy || !hasFocus || !autoPasteEnabled()) return
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = try {
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null }
        val url = ClipLink.pick(text, urlInput.text.toString(), prefs.getString("last_pasted", null))
            ?: return
        prefs.edit().putString("last_pasted", url).apply()
        urlInput.setText(url)
        directUrl = null
        qualityChosen = false; updateDownloadButton()
        toast(getString(R.string.pasted_toast))
        autoOpenPicker(url)
    }

    /** Open the quality sheet for a link the user shared or copied, so the only tap left is the quality itself.
     *  Once per link: a sheet he closed does not come back for the same link. A link he pasted or typed in the box
     *  himself never comes through here, a playlist still waits for his tap, and a link that points straight at a
     *  file has no quality to pick. */
    private fun autoOpenPicker(url: String) {
        if (url.isBlank() || !::urlInput.isInitialized) return
        if (urlRegex.find(urlInput.text.toString())?.value != url) return
        if (qualityDialog?.isShowing == true) return
        if (isPlaylistUrl(url) || looksLikeFileLink(url)) return
        if (!autoOpened.add(url)) return
        if (autoOpened.size > 20) autoOpened.remove(autoOpened.first())
        fetchInfo()
    }

    /** A link that ends at a media file: the direct save path takes it, so there is no quality to choose. */
    private fun looksLikeFileLink(u: String): Boolean {
        val path = u.substringBefore('?').substringBefore('#').lowercase()
        return listOf(".mp4", ".m4v", ".mov", ".webm", ".mkv", ".mp3", ".m4a", ".aac", ".opus", ".flac", ".wav",
            ".zip", ".pdf", ".apk", ".jpg", ".png").any { path.endsWith(it) }
    }

    private fun startDownload() {
        val url = currentUrl() ?: return
        val quality = QUALITIES[selectedQuality.coerceIn(0, QUALITIES.size - 1)]
        val picked = playlistPicked
        if (isPlaylistUrl(url) && (picked == null || playlistUrl != url)) {
            fetchInfo()   // playlist link: list the videos first so the user can choose
            return
        }
        val urls: Array<String> =
            if (picked != null && playlistUrl == url) picked.toTypedArray() else arrayOf(url)
        val sub = subSel.takeIf { urls.size == 1 && picked == null && !quality.audioOnly && directUrl != url }
        // A plain file link is saved as it is, so it cannot honour an audio-only choice: audio goes through yt-dlp instead.
        val go = {
            startDownloadFor(urls, quality, directUrl == url && !quality.audioOnly, sub)
            statusText.text = getString(R.string.download_starting)
        }
        // One link already in the downloads: say so and offer to download it again (a list pick goes straight through).
        if (urls.size == 1) askIfAlready(urls[0], go) else go()
    }

    private fun startDownloadFor(urls: Array<String>, quality: Quality, direct: Boolean, sub: SubSel? = null,
                                 autoSubs: Boolean = false) {
        downloadProgress?.begin()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // The card goes up at the tap on this path too. It was only shown for a download started from the browser, so
        // the paste-and-pick path, the one he actually uses, had no card at all.
        if ((pagerHost?.current ?: 0) != 1) {
            try { DownloadCard.show(this) { openDownloadsTab() } } catch (_: Exception) {}
        }
        startService(
            Intent(this, DownloadService::class.java)
                .putExtra(DownloadService.EXTRA_URL, urls[0])
                .putExtra(DownloadService.EXTRA_URLS, urls)
                .putExtra(DownloadService.EXTRA_FORMAT, quality.format)
                .putExtra(DownloadService.EXTRA_AUDIO_ONLY, quality.audioOnly)
                .putExtra(DownloadService.EXTRA_AUDIO_FORMAT, quality.audioFormat)
                .putExtra(DownloadService.EXTRA_DIRECT, direct)
                .putExtra(DownloadService.EXTRA_SUBS_AUTO, autoSubs)
                .putExtra(DownloadService.EXTRA_LABEL, if (urls.size == 1) lastReadTitle else null)
                // The tap itself, so the timing file can say how long he waited for the first byte, measured from the
                // moment he pressed the button rather than from the end of the read.
                .putExtra(DownloadService.EXTRA_TAP_MS, android.os.SystemClock.elapsedRealtime())
                .apply {
                    if (sub != null) {
                        putExtra(DownloadService.EXTRA_SUB_KIND, sub.kind.name)
                        putExtra(DownloadService.EXTRA_SUB_LANG, sub.lang)
                        putExtra(DownloadService.EXTRA_SUB_SAVE, prefs.getInt("sub_save", 2))
                    }
                }
        )
    }

    private fun qualityLabel(q: Quality): String = when (q.label) {
        "Best quality" -> getString(R.string.q_best_quality)
        "Audio MP3" -> getString(R.string.q_audio_mp3)
        "Audio M4A" -> getString(R.string.q_audio_m4a)
        else -> q.label
    }

    /** Runs [go] at once, or, when this link is already in the downloads (and the file is still there), says so first
     *  and lets the user choose to download it again. */
    private fun askIfAlready(url: String, go: () -> Unit) {
        Thread {
            val have = try { Dupes.find(this, url, LibraryPage.query(this)) } catch (_: Throwable) { null }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (have == null) { go(); return@runOnUiThread }
                // The quality he is asking for now, so the message can say which one is already there instead of
                // offering a blind second copy. Unknown (-1) keeps the old wording: the picker has not run yet.
                val asked = selectedQuality.takeIf { it in QUALITIES.indices }?.let { QUALITIES[it] }?.let { q ->
                    SizeEstimate.maxHeightOf(q.format) ?: 0
                } ?: 0
                val openIt = {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(have.uri, have.mime ?: "*/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (_: Throwable) { toast(getString(R.string.open_failed)) }
                    Unit
                }
                if (have.height > 0 && asked > 0 && have.height != asked) {
                    // Same video, different quality: say both and let him choose, never a silent second copy.
                    GlassDialog.build(this, getString(R.string.already_title),
                        getString(R.string.dupe_other, getString(R.string.dupe_hq, have.height), getString(R.string.dupe_hq, asked)),
                        getString(R.string.dupe_open), { openIt() }, getString(android.R.string.cancel), null,
                        neutral = getString(R.string.dupe_new), onNeutral = { go() }).dialog.show()
                } else {
                    val msg = if (have.height > 0) getString(R.string.dupe_same, getString(R.string.dupe_hq, have.height), have.name)
                        else getString(R.string.already_msg, have.name)
                    // Three actions in both cases: open the file, download it again, or cancel. Cancel closes the
                    // dialog and starts nothing, so no row is left behind.
                    GlassDialog.build(this, getString(R.string.already_title), msg,
                        getString(R.string.dupe_open), { openIt() }, getString(android.R.string.cancel), null,
                        neutral = getString(R.string.dupe_again), onNeutral = { go() }).dialog.show()
                }
            }
        }.start()
    }

    /** From the YouTube tab: pick a quality (video sizes and both audio formats), then download. */
    private fun showDownloadPicker(url: String) {
        val open = {
            QualityPicker.show(this, url, prefs) { q, sub, auto ->
                startDownloadFor(arrayOf(url), q, false, sub, auto)
                toast(getString(R.string.download_starting))
            }
        }
        // Already downloaded? Ask first (checked off the main thread; the files must still exist).
        askIfAlready(url, open)
    }

    /** A playlist card anywhere (a channel's Playlists tab, search results, the Music tab) opens its own page: the
     *  playlist's videos as rows, each one playable or downloadable, plus Download all and an audio-only button. */
    private fun openPlaylist(item: FeedItem) {
        PlaylistPage.show(this, item.url, item.title, item.thumb,
            onDownload = { showDownloadPicker(it.url) },
            onOpen = { v -> WatchPage.show(this, v, { showDownloadPicker(it.url) }) },
            onStartAll = { list, q ->
                startDownloadFor(list.map { it.url }.toTypedArray(), q, false, null)
                toast(getString(R.string.download_starting))
            })
    }

    private var deenyPage: DeenyPage? = null

    /** Direct MP3 links (Quran recitations) through the normal download queue, with names the Deeny tab chose. */
    private fun downloadDirectMp3(urls: List<String>, names: List<String>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        startService(Intent(this, DownloadService::class.java)
            .putExtra(DownloadService.EXTRA_URL, urls[0])
            .putExtra(DownloadService.EXTRA_URLS, urls.toTypedArray())
            .putExtra(DownloadService.EXTRA_NAMES, names.toTypedArray())
            .putExtra(DownloadService.EXTRA_DIRECT, true))
        toast(getString(R.string.download_starting))
    }
    private val importMushaf =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) deenyPage?.onPdfPicked(uri)
        }

    /** A playlist from the Deeny tab: online opens its page (watch, per-video download), download opens the pick-and-download sheet. */
    private fun deenyPlaylist(url: String, title: String, mode: String) {
        if (mode == "download") { openPlaylistSheet(url); return }
        PlaylistPage.show(this, url, title, null,
            onDownload = { showDownloadPicker(it.url) },
            onOpen = { v -> WatchPage.show(this, v, { showDownloadPicker(it.url) }) },
            onStartAll = { list, q ->
                startDownloadFor(list.map { it.url }.toTypedArray(), q, false, null)
                toast(getString(R.string.download_starting))
            })
    }

    /** A channel from the Deeny tab (Shaarawy's lists, the kids' channels). In download mode a tapped playlist opens the download sheet. */
    private fun deenyChannel(id: String, name: String, mode: String) {
        if (mode == "download") {
            ChannelPage.show(this, id, name, null, onDownload = { showDownloadPicker(it.url) },
                onPlaylist = { openPlaylistSheet(it.url) }, onPlaylistDownload = { openPlaylistSheet(it.url) })
        } else {
            ChannelPage.show(this, id, name, null, onDownload = { showDownloadPicker(it.url) }, onPlaylist = { openPlaylist(it) },
                onPlaylistDownload = { openPlaylistSheet(it.url) })
        }
    }

    /** The full-screen playlist download sheet, used for a pasted playlist link and for a playlist card's arrow. */
    private fun openPlaylistSheet(url: String) {
        PlaylistSheet.show(this, url, "", QualityPrefs.current(this)) { chosen, q ->
            startDownloadFor(chosen.map { it.url }.toTypedArray(), q, false, null)
            toast(getString(R.string.download_starting))
        }
    }

    /** Google's own sign-in page in a full-screen dialog; the personal lists read again when it closes. */
    private fun signInYoutube() {
        YtAuth.showSignIn(this) { ok ->
            updateYtSettingsRow()
            youtube?.ensureLoaded()
            if (ok) toast(getString(R.string.yt_signed_in_toast))
        }
    }

    private fun updateYtSettingsRow() {
        val b = findViewById<Button>(R.id.ytSignInButton) ?: return
        b.text = getString(if (YtAuth.signedIn()) R.string.set_yt_signout else R.string.set_yt_signin)
    }

    private fun refreshEngineVersion() {
        lifecycleScope.launch {
            val v = withContext(Dispatchers.IO) {
                Engine.ensureInit(this@MainActivity)
                if (Engine.ready) Engine.version(this@MainActivity) else "not started"
            }
            findViewById<Button>(R.id.updateEngineButton).text =
                getString(R.string.update_engine) + " (yt-dlp $v)"
        }
    }

    private fun updateEngine() {
        toast(getString(R.string.download_starting))
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                Engine.ensureInit(this@MainActivity)
                if (!Engine.ready) return@withContext "Engine failed to start: ${Engine.error}"
                try {
                    Engine.update(applicationContext, nightly = false)
                } catch (e: Exception) {
                    "Update failed: ${e.message}"
                }
            }
            toast(msg)
            refreshEngineVersion()
        }
    }

    private var lastErrorDialog: String? = null

    private fun render(s: ProgressBus.State) {
        progressBar.progress = s.percent.toInt()
        progressRunning = s.running
        progressCard?.let { card ->
            if (s.running || s.error != null) card.visibility = View.VISIBLE
            else if (s.done) {
                card.visibility = View.VISIBLE
                card.postDelayed({ if (!progressRunning) card.visibility = View.GONE }, 9000)
            } else card.visibility = View.GONE
        }
        glowBar?.setTarget(if (s.done) 100f else s.percent)
        val friendly = ProgressText.friendly(this, s)
        if (statusText.text.toString() != friendly) {
            statusText.alpha = 0.3f
            statusText.text = friendly
            statusText.animate().alpha(1f).setDuration(220).start()
        }
        glowBar?.setIndeterminate(s.running && s.phase in listOf(0, 2, 3, 4))
        // The button that started this job shows the same numbers, then goes back to being a button.
        downloadProgress?.let { p ->
            if (p.isRunning) {
                if (s.done || s.error != null) p.finish() else p.setPercent(if (s.done) 100f else s.percent)
            }
        }
        if (s.error != null) showErrorOnce(s.error, s.reason)
        if (s.done) refreshLibraries()
    }

    private fun showErrorOnce(err: String, reason: String? = null) {
        if (err == lastErrorDialog) return
        lastErrorDialog = err
        GlassDialog.build(
            this, getString(R.string.dl_failed_title), (if (reason != null) reason + "\n\n" else "") + getString(R.string.dl_failed_msg),
            getString(R.string.dl_copy_details), {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("VidGrab details", err))
                toast(getString(R.string.dl_details_copied))
            },
            getString(R.string.dl_close), null,
            badge = R.drawable.ic_close, positiveIcon = R.drawable.ic_file,
        ).dialog.show()
    }

    // ----------------------------------------------------------------- send

    private fun ensureDiscovery() {
        if (nsd == null) {
            nsd = Nsd(this).apply {
                onDevicesChanged = { list ->
                    devices = list.filter { it.deviceId != ownDeviceId() }
                    runOnUiThread { renderDevices() }
                }
            }
        }
        try {
            nsd?.startDiscovery()
        } catch (e: Exception) {
            // NSD unavailable (rare devices, restricted profiles, test
            // harnesses): stay on the empty "no devices" state instead of
            // crashing; the user can retry with the refresh action.
            devices = emptyList()
            runOnUiThread { renderDevices() }
        }
    }

    private fun setupSendMode() {
        sendModeGroup = findViewById(R.id.sendModeGroup)
        sendHint = findViewById(R.id.sendHint)
        sendMode = prefs.getString("send_mode", "nearby") ?: "nearby"
        sendModeGroup.check(if (sendMode == "wifi") R.id.sendModeWifi else R.id.sendModeNearby)
        tintSendMode()
        applySendModeLabels()
        sendModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            sendMode = if (checkedId == R.id.sendModeWifi) "wifi" else "nearby"
            prefs.edit().putString("send_mode", sendMode).apply()
            tintSendMode()
            applySendModeLabels()
            renderDevices()
        }
    }

    /** Selected pill in the app's sand accent with dark text, not the
     *  default violet Material tint. */
    private fun tintSendMode() {
        val sand = Ui.gold(this)
        val ink = Ui.ink(this@MainActivity)
        for (i in 0 until sendModeGroup.childCount) {
            val b = sendModeGroup.getChildAt(i) as? com.google.android.material.button.MaterialButton
                ?: continue
            val on = b.isChecked
            b.backgroundTintList =
                android.content.res.ColorStateList.valueOf(if (on) sand else 0x00000000)
            b.setTextColor(if (on) ink else Ui.secondaryText(this))
        }
    }

    private fun applySendModeLabels() {
        sendHint.text = getString(
            if (sendMode == "nearby") R.string.send_hint_nearby else R.string.send_hint)
        if (sendMode == "wifi") {
            nearbySender?.stopDiscovery()
            nearbyPeers = emptyList()
        } else {
            nsd?.stopDiscovery()
            devices = emptyList()
        }
    }

    /** Permissions the nearby transport needs on this Android version. */
    private fun nearbyPermissions(): List<String> {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            perms += Manifest.permission.BLUETOOTH_SCAN
            perms += Manifest.permission.BLUETOOTH_CONNECT
            perms += Manifest.permission.BLUETOOTH_ADVERTISE
        } else {
            perms += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.NEARBY_WIFI_DEVICES
        return perms
    }

    private fun missingNearbyPermissions(): Array<String> =
        nearbyPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

    private fun refreshDevices() {
        if (sendMode == "nearby") startNearbyDiscovery() else ensureDiscovery()
        renderDevices()
    }

    private fun startNearbyDiscovery() {
        if (!NearbyLink.available(this)) {
            devicesHint.text = getString(R.string.nearby_unavailable)
            return
        }
        val missing = missingNearbyPermissions()
        if (missing.isNotEmpty()) {
            pendingNearbyAction = { startNearbyDiscovery() }
            onNearbyDenied = { devicesHint.text = getString(R.string.nearby_perm_needed) }
            nearbyPermission.launch(missing)
            return
        }
        if (nearbySender == null) {
            nearbySender = NearbySender(this, "VidGrab-${ownDeviceId()}").apply {
                onPeers = { list ->
                    nearbyPeers = list.filter { it.deviceId != ownDeviceId() }
                    runOnUiThread { renderDevices() }
                }
                confirmCode = { peerName, digits -> askNearbyCode(peerName, digits) }
            }
        }
        nearbySender?.startDiscovery()
        devicesHint.text = getString(R.string.nearby_searching)
    }

    private fun renderDevices() {
        if (sendMode == "nearby") {
            devicesHint.text = if (nearbyPeers.isEmpty()) {
                getString(R.string.no_devices)
            } else ""
            val labels = nearbyPeers.map { it.name }
            deviceList.adapter =
                ArrayAdapter(this, android.R.layout.simple_list_item_single_choice, labels)
            if (nearbyPeers.isNotEmpty()) deviceList.setItemChecked(0, true)
            return
        }
        val all = wifiDevices()
        val own = lanAddresses().firstOrNull()
        val diag = getString(R.string.share_diag,
            own?.let { "${it.second} (${it.first})" } ?: getString(R.string.share_no_ip),
            nsd?.discoveryState ?: "not started")
        devicesHint.text = if (all.isEmpty()) getString(R.string.no_devices) + "\n" + diag else ""
        val labels = all.map { "${it.serviceName}   (${it.host.substringBefore(',')})" } + getString(R.string.send_scan_qr)
        deviceList.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_single_choice, labels)
        if (all.isNotEmpty()) deviceList.setItemChecked(0, true)
    }

    /** A receiver's pairing QR code was scanned: it joins the list and is chosen. */
    private fun onScanned(payload: String) {
        val link = QrLink.parse(payload)
        if (link == null) { sendStatus.text = getString(R.string.scan_not_wagha); return }
        qrDevices.removeAll { it.deviceId == link.deviceId }
        qrDevices.add(0, DiscoveredDevice(link.name, link.hosts.joinToString(","), link.port, link.deviceId, "", link.fingerprint))
        if (sendMode != "wifi") sendModeGroup.check(R.id.sendModeWifi)
        renderDevices()
        deviceList.setItemChecked(0, true)
        sendStatus.text = getString(R.string.scan_added, link.name)
    }

    private fun pairAndSend() {
        if (pickedUris.isEmpty()) {
            filesLabel.text = getString(R.string.pick_first)
            return
        }
        if (sendMode == "nearby") sendNearby() else sendSameWifi()
    }

    /** Nearby link: Bluetooth finds the phone, Wi-Fi Direct moves the bytes. */
    private fun sendNearby() {
        val idx = deviceList.checkedItemPosition
        if (idx < 0 || idx >= nearbyPeers.size) {
            sendStatus.text = getString(R.string.pick_device)
            return
        }
        val peer = nearbyPeers[idx]
        val items = mutableListOf<SendItem>()
        for (uri in pickedUris) {
            val name = displayName(uri)
            val size = querySize(uri)
            if (size <= 0) {
                sendStatus.text = getString(R.string.send_failed, "cannot determine size of $name")
                return
            }
            items += SendItem(name, size) {
                contentResolver.openFileDescriptor(uri, "r")
                    ?: throw TransferException("cannot read $name")
            }
        }
        sendStatus.text = getString(R.string.nearby_connecting)
        lifecycleScope.launch {
            val sender = nearbySender ?: return@launch
            var progressName = ""
            var progressStart = 0L
            try {
                val saved = sender.send(
                    peer, items,
                    onStatus = { name ->
                        handler.post { sendStatus.text = "${getString(R.string.sending)} $name" }
                    },
                    onProgress = { name, sent, total ->
                        if (name != progressName) {
                            progressName = name
                            progressStart = System.nanoTime()
                        }
                        val line = ProgressText.line(
                            this@MainActivity, name, sent, total, progressStart)
                        handler.post { sendStatus.text = line }
                    },
                )
                sendStatus.text = getString(R.string.sent_ok, saved.joinToString(", "))
            } catch (e: Exception) {
                sendStatus.text =
                    getString(R.string.send_failed, (e.message ?: e.toString()).take(200))
            }
        }
    }

    private fun sendSameWifi() {
        val idx = deviceList.checkedItemPosition
        val wifiList = wifiDevices()
        if (idx < 0 || idx >= wifiList.size) {
            sendStatus.text = getString(R.string.pick_device)
            return
        }
        val device = wifiList[idx]
        val viaQr = qrDevices.any { it === device }
        sendStatus.text = getString(R.string.sending)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // A scanned code can list several addresses of the receiver: each is tried in turn.
                    var connected: SendClient? = null
                    var lastErr: Exception? = null
                    for (h in device.host.split(',')) {
                        val c = SendClient(
                            h, device.port,
                            senderName = "VidGrab-${ownDeviceId()}",
                            pins = pinStore, deviceId = device.deviceId,
                        )
                        try { c.connect(); connected = c; break }
                        catch (e: PinChangedException) { throw e }
                        catch (e: Exception) { lastErr = e; try { c.close() } catch (_: Exception) {} }
                    }
                    val client = connected ?: throw (lastErr ?: TransferException("cannot connect"))
                    if (viaQr && !client.trusted) {
                        // The code was shown on the receiver's own screen: its fingerprint IS the verification.
                        if (client.presentedFingerprint == device.fingerprint) client.confirmTrust()
                        else { client.close(); throw TransferException("this is not the device whose code was scanned") }
                    }
                    if (!client.trusted) {
                        // Dialogs must be built on the main thread (has a Looper);
                        // this block runs on Dispatchers.IO.
                        val ok = withContext(Dispatchers.Main) {
                            askFingerprint(device.serviceName, client.presentedFingerprint!!)
                        }
                        if (!ok) {
                            client.close()
                            withContext(Dispatchers.Main) {
                                sendStatus.text = getString(R.string.pair_failed)
                            }
                            return@withContext
                        }
                        client.confirmTrust()
                    }
                    for (uri in pickedUris) {
                        val name = displayName(uri)
                        val size = querySize(uri)
                        if (size < 0) {
                            throw TransferException("cannot determine size of $name")
                        }
                        withContext(Dispatchers.Main) {
                            sendStatus.text = "${getString(R.string.sending)} $name"
                        }
                        val t0 = System.nanoTime()
                        val saved = client.send(name, size, onProgress = { sent, tot ->
                            val line = ProgressText.line(
                                this@MainActivity, name, sent, tot, t0)
                            handler.post { sendStatus.text = line }
                        }) {
                            contentResolver.openInputStream(uri)!!
                        }
                        withContext(Dispatchers.Main) {
                            sendStatus.text = getString(R.string.sent_ok, saved)
                        }
                    }
                    client.close()
                }
            } catch (e: PinChangedException) {
                sendStatus.text = getString(R.string.send_failed, "device identity changed - re-verify on its screen")
            } catch (e: Exception) {
                sendStatus.text = getString(R.string.send_failed, (e.message ?: e.toString()).take(200))
            }
        }
    }

    /** Full-fingerprint compare dialog; suspends for the user's decision. */
    private suspend fun askFingerprint(deviceName: String, fingerprint: String): Boolean =
        suspendCancellableCoroutine { cont ->
            val grouped = fingerprint.uppercase().chunked(8).chunked(4)
                .joinToString("\n") { it.joinToString("   ") }
            val parts = GlassDialog.build(this, getString(R.string.pairing_title),
                getString(R.string.pairing_instructions, deviceName) + "\n\n" + grouped,
                getString(R.string.code_matches), { if (cont.isActive) cont.resume(true) },
                getString(R.string.code_mismatch), { if (cont.isActive) cont.resume(false) },
                positiveIcon = R.drawable.ic_check)
            parts.dialog.setOnCancelListener { if (cont.isActive) cont.resume(false) }
            parts.dialog.show()
        }

    /** 4-digit code from Nearby's own connection token, compared on both screens. */
    private suspend fun askNearbyCode(peerName: String, digits: String): Boolean =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val parts = GlassDialog.build(this@MainActivity, getString(R.string.nearby_code_title),
                    getString(R.string.nearby_code_peer, peerName),
                    getString(R.string.code_matches), { if (cont.isActive) cont.resume(true) },
                    getString(R.string.code_mismatch), { if (cont.isActive) cont.resume(false) },
                    positiveIcon = R.drawable.ic_check)
                parts.body.addView(codeView(digits))
                parts.dialog.setOnCancelListener { if (cont.isActive) cont.resume(false) }
                parts.dialog.show()
                codeDialog = parts.dialog
            }
        }

    private fun codeView(digits: String): View {
        val tv = TextView(this)
        tv.text = NearbyLink.spaced(digits)
        tv.textSize = 40f
        tv.letterSpacing = 0.12f
        tv.gravity = android.view.Gravity.CENTER
        tv.setTextColor(Ui.primaryText(this))
        tv.setPadding(0, Ui.dp(tv, 22), 0, Ui.dp(tv, 18))
        return tv
    }

    /** Nearby phone asking to connect (receive side): confirm the code. */
    private fun showIncomingCode(peerName: String, digits: String) {
        val parts = GlassDialog.build(this, getString(R.string.nearby_code_title),
            getString(R.string.nearby_code_peer, peerName),
            getString(R.string.accept), {
                startService(Intent(this, ReceiveService::class.java)
                    .setAction(ReceiveService.ACTION_CODE_ACCEPT))
            },
            getString(R.string.decline), {
                startService(Intent(this, ReceiveService::class.java)
                    .setAction(ReceiveService.ACTION_CODE_DECLINE))
            }, positiveIcon = R.drawable.ic_check)
        parts.body.addView(codeView(digits))
        parts.dialog.setOnCancelListener {
            startService(Intent(this, ReceiveService::class.java)
                .setAction(ReceiveService.ACTION_CODE_DECLINE))
        }
        parts.dialog.show()
        codeDialog = parts.dialog
    }

    /** Copy picked audio files into the download folder so they appear in the library. Originals stay in place.
     *  A .vgpl/.zip file is treated as a VidGrab playlist bundle: its songs are imported and the playlist is recreated. */
    private fun importAudioFiles(uris: List<Uri>) {
        if (!beginOp()) return
        val post = progressPoster()
        Thread {
            var ok = 0; var pls = 0; var failed = 0
            val sizes = uris.map { querySize(it) }
            val known = sizes.all { it > 0 }
            val totalBytes = sizes.sumOf { it.coerceAtLeast(0) }
            var doneBytes = 0L
            for ((i, u) in uris.withIndex()) {
                if (opCancel.get()) break
                val name = displayName(u)
                val title = getString(R.string.op_importing, i + 1, uris.size)
                post(title, name, if (known && totalBytes > 0) doneBytes.toFloat() / totalBytes else i.toFloat() / uris.size)
                if (name.isEmpty()) { failed++; continue }
                if (name.endsWith(".vgpl", true) || name.endsWith(".zip", true)) {
                    val made = importPlaylistBundle(u) { n, total, song ->
                        post(title, name + " \u00b7 " + n + "/" + total + " " + song, if (total > 0) n.toFloat() / total else 0f)
                    }
                    if (made) pls++ else failed++
                    doneBytes += sizes[i].coerceAtLeast(0)
                    continue
                }
                var out: SaveTarget.Out? = null
                try {
                    val mime = contentResolver.getType(u) ?: mimeForName(name)
                    val target = SaveTarget.open(this, name, mime); out = target
                    val src = contentResolver.openInputStream(u)
                    if (src == null) { target.abort(); failed++; continue }
                    val base = doneBytes
                    val finished = src.use { input -> target.stream.use { o ->
                        copyWithProgress(input, o) { b ->
                            post(title, name, if (known && totalBytes > 0) (base + b).toFloat() / totalBytes else (i + 0.5f) / uris.size)
                        }
                    } }
                    if (finished) { target.commit(); ok++; doneBytes += sizes[i].coerceAtLeast(0) } else target.abort()
                } catch (_: Exception) { try { out?.abort() } catch (_: Exception) { }; if (!opCancel.get()) failed++ }
            }
            var msg = getString(R.string.import_result, ok, pls)
            if (failed > 0) msg += " \u00b7 " + getString(R.string.import_failed, failed)
            if (opCancel.get()) msg += " \u00b7 " + getString(R.string.op_stopped)
            endOp(msg)
        }.start()
    }

    /** Limits for one imported playlist bundle: entry count, total uncompressed size and per-song size.
     *  They stop zip bombs and runaway archives before storage or memory is touched. */
    private val bundleMaxFiles = 5000
    private val bundleMaxBytes = 8L * 1024 * 1024 * 1024
    private val bundleMaxFileBytes = 1L * 1024 * 1024 * 1024

    /** Audio mime for a name, or null when the extension is not one we play. Non-audio bundle entries are skipped. */
    private fun audioMimeForName(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        else -> null
    }

    /** Best-guess mime for a picked file whose provider did not report one. */
    private fun mimeForName(name: String): String = audioMimeForName(name)
        ?: when (name.substringAfterLast('.', "").lowercase()) {
            "mp4", "mkv", "mov", "avi" -> "video/mp4"
            "webm" -> "video/webm"
            else -> "audio/*"
        }

    /** Just the file part of a zip entry name: strips directories (../ and absolute paths) and control characters. */
    private fun entryBaseName(raw: String): String =
        raw.replace('\\', '/').substringAfterLast('/').filter { it >= ' ' }.trim().trimEnd('.')

    /** Read a .vgpl playlist bundle: extract its songs into the download folder, then recreate the playlist by name.
     *  Two passes: the first reads only the manifest and entry metadata and enforces the caps; the second streams
     *  each accepted song straight to disk, aborting any file that grows past the per-song limit. A failed or
     *  oversized bundle leaves nothing behind. */
    private fun importPlaylistBundle(u: Uri, onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }): Boolean {
        return try {
            var plName = ""
            var files = 0
            var total = 0L
            // Pass 1: playlist name and entry metadata, with caps checked before any byte is written.
            val okScan = contentResolver.openInputStream(u)?.use { raw ->
                java.util.zip.ZipInputStream(raw.buffered()).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        if (!e.isDirectory) {
                            if (e.name == "playlist.json") {
                                // The manifest only carries the name; a few KB are plenty.
                                val buf = java.io.ByteArrayOutputStream()
                                val tmp = ByteArray(4096)
                                var left = 64 * 1024
                                while (left > 0) {
                                    val n = zip.read(tmp, 0, minOf(tmp.size, left))
                                    if (n < 0) break
                                    buf.write(tmp, 0, n); left -= n
                                }
                                plName = try { org.json.JSONObject(buf.toString("UTF-8")).optString("name") } catch (_: Exception) { "" }
                            } else {
                                val base = entryBaseName(e.name)
                                if (base.isNotEmpty() && audioMimeForName(base) != null) {
                                    files++
                                    total += e.size.coerceAtLeast(0)
                                }
                            }
                        }
                        zip.closeEntry(); e = zip.nextEntry
                    }
                }
                true
            } ?: false
            if (!okScan || plName.isEmpty() || files == 0) return false
            if (files > bundleMaxFiles || total > bundleMaxBytes) return false
            // Sane playlist name even from a hostile manifest.
            val baseName = plName.trim().take(100)
            var final = baseName
            var n = 2
            while (!Playlists.create(this, final)) { final = baseName + " (" + n + ")"; n++ }
            var added = 0
            var writtenTotal = 0L
            // Every song this import has put on disk, so a stop or an over-size bundle can take them all back.
            val saved = ArrayList<Uri>()
            fun rollback() {
                saved.forEach { u -> try { contentResolver.delete(u, null, null) } catch (_: Exception) { } }
                saved.clear()
                try { Playlists.delete(this, final) } catch (_: Exception) { }
            }
            // Pass 2: stream each accepted entry to disk. Declared sizes can lie, so real bytes are capped too:
            // per song while writing, and in total before each new song starts.
            contentResolver.openInputStream(u)?.use { raw ->
                java.util.zip.ZipInputStream(raw.buffered()).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        if (writtenTotal > bundleMaxBytes || opCancel.get()) break
                        if (!e.isDirectory && e.name != "playlist.json") {
                            val base = entryBaseName(e.name)
                            val mime = if (base.isEmpty()) null else audioMimeForName(base)
                            if (mime != null) {
                                var out: SaveTarget.Out? = null
                                try {
                                    val target = SaveTarget.open(this, FileNames.limit(base), mime); out = target
                                    val buf = ByteArray(64 * 1024)
                                    var written = 0L
                                    var tooBig = false
                                    // The whole bundle is capped, not just each song: the room left decides how
                                    // much this file may still take, so the total can no longer pass the cap by a
                                    // whole file.
                                    val cap = minOf(bundleMaxFileBytes, bundleMaxBytes - writtenTotal)
                                    while (true) {
                                        val rd = zip.read(buf)
                                        if (rd < 0) break
                                        written += rd
                                        if (written > cap) { tooBig = true; break }
                                        target.stream.write(buf, 0, rd)
                                    }
                                    if (tooBig) target.abort()
                                    else {
                                        target.commit(); writtenTotal += written; saved.add(target.uri)
                                        added++; onProgress(added, files, base)
                                    }
                                } catch (_: Exception) { try { out?.abort() } catch (_: Exception) { } }
                            }
                        }
                        zip.closeEntry(); e = zip.nextEntry
                    }
                }
            }
            // One write for the whole bundle: Playlists.addMany reads and saves the playlist once, instead of
            // rewriting the whole JSON list for every song.
            if (saved.isNotEmpty()) Playlists.addMany(this, final, saved)
            // A stop, or a bundle that ran past the cap, leaves nothing behind: the songs already written and the
            // playlist are removed together.
            if (opCancel.get() || writtenTotal > bundleMaxBytes) { rollback(); return false }
            // All songs failed: remove the empty playlist again instead of leaving a shell behind.
            if (added == 0) { Playlists.delete(this, final); return false }
            true
        } catch (_: Exception) { false }
    }

    /** Selects the installed APK (the running, up-to-date copy) as the file to send. */
    private fun pickThisApp() {
        val info = applicationInfo
        val f = java.io.File(info.sourceDir)
        if (!f.isFile || f.length() <= 0L) {
            filesLabel.text = getString(R.string.send_app_unavailable)
            return
        }
        if (!info.splitSourceDirs.isNullOrEmpty()) {
            // Split install (e.g. from a store bundle): one base.apk would not install alone.
            filesLabel.text = getString(R.string.send_app_split)
            return
        }
        pickedUris = listOf(Uri.fromFile(f))
        filesLabel.text = getString(
            if (android.os.Process.is64Bit()) R.string.send_app_selected else R.string.send_app_selected_32,
            appApkName())
    }

    private fun appApkName(): String {
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) { "" }.replace(Regex("[^A-Za-z0-9._-]"), "")
        val abi = if (android.os.Process.is64Bit()) "64bit" else "32bit"
        return "WAGHA-" + (if (ver.isEmpty()) "" else "$ver-") + abi + ".apk"
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme == "file" && uri.path == applicationInfo.sourceDir) return appApkName()
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx)?.let { return it }
        }
        return uri.lastPathSegment ?: "file"
    }

    /** Declared size of a SAF document, or -1 when the provider won't say. */
    private fun querySize(uri: Uri): Long {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) return c.getLong(idx)
        }
        return try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    // -------------------------------------------------------------- receive

    private fun ownDeviceId(): String = Identity.loadOrCreate(this).deviceId

    private fun showOwnFingerprint() {
        val fp = Identity.loadOrCreate(this).fingerprint.uppercase()
        // Two 8-character blocks per line: four per line overflowed the
        // card on a 360dp screen.
        fingerprintText.text = fp.chunked(8).chunked(2)
            .joinToString("\n") { it.joinToString("   ") }
    }

    private fun toggleReceive() {
        if (receiving) {
            ReceiveService.stop(this)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = if (NearbyLink.available(this)) missingNearbyPermissions() else emptyArray()
        if (missing.isNotEmpty()) {
            pendingNearbyAction = { ReceiveService.start(this) }
            onNearbyDenied = { ReceiveService.start(this) }
            nearbyPermission.launch(missing)
            return
        }
        ReceiveService.start(this)
    }

    /** In-app accept/decline for an incoming offer; the notification action
     *  covers the backgrounded case. Auto-declines with the offer's TTL. */
    private fun showOfferDialog(text: String) {
        val autoDecline = Runnable {
            offerDialog?.let { if (it.isShowing) it.dismiss() }
            offerDialog = null
            startService(Intent(this, ReceiveService::class.java)
                .setAction(ReceiveService.ACTION_DECLINE))
        }
        fun answer(action: String) {
            handler.removeCallbacks(autoDecline)
            startService(Intent(this, ReceiveService::class.java).setAction(action))
        }
        val offerParts = GlassDialog.build(this, getString(R.string.offer_notification_title), text,
            getString(R.string.accept), { answer(ReceiveService.ACTION_ACCEPT) },
            getString(R.string.decline), { answer(ReceiveService.ACTION_DECLINE) },
            positiveIcon = R.drawable.ic_check)
        offerParts.dialog.setOnCancelListener { answer(ReceiveService.ACTION_DECLINE) }
        offerParts.dialog.show()
        offerDialog = offerParts.dialog
        handler.postDelayed(autoDecline, 60_000)
    }

    private fun renderReceive(s: ReceiveBus.State) {
        receiving = s.active
        receiveButton.text = getString(
            if (s.active) R.string.receive_stop else R.string.receive_start)
        receiveStatus.text = when {
            s.status != null -> s.status
            s.active && s.nearby -> getString(R.string.receive_active_nearby, s.deviceName ?: "")
            s.active -> getString(R.string.receive_active, s.deviceName ?: "")
            else -> getString(R.string.receive_idle)
        } + (if (s.active && s.status == null && s.port > 0)
            "\n" + getString(R.string.receive_addr, s.hosts.joinToString(", ") { "$it:${s.port}" }.ifBlank { getString(R.string.share_no_ip) }, s.mdns.ifBlank { "?" })
        else "")
        if (s.active && s.fingerprint != null) {
            val payload = if (s.hosts.isNotEmpty() && s.port > 0)
                QrLink.build(s.hosts, s.port, s.fingerprint, s.deviceName ?: "", s.deviceId)
            else "vidgrab://connect?h=&fp=${s.fingerprint}&n=${s.deviceName}"
            receiveQr.setImageBitmap(qrBitmap(payload, 180))
        } else {
            receiveQr.setImageBitmap(null)
        }
    }

    private fun qrBitmap(payload: String, sizeDp: Int): Bitmap {
        val size = (sizeDp * resources.displayMetrics.density).toInt()
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        }
        return bmp
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
