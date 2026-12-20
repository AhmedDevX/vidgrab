package com.vidgrab.app

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

/** Lazy one-time init of the embedded yt-dlp + ffmpeg engine. */
object Engine {
    /** The bundled QuickJS runtime (a PIE executable shipped as libqjs.so).
     *  yt-dlp needs a JS runtime for current YouTube extraction; it is not
     *  used unless passed via --js-runtimes. */
    fun jsRuntimeOption(context: Context): Pair<String, String>? {
        val qjs = java.io.File(context.applicationInfo.nativeLibraryDir, "libqjs.so")
        return if (qjs.canExecute()) "--js-runtimes" to "quickjs:${qjs.absolutePath}" else null
    }

    /** "Fast YouTube mode": use the android_vr player client, which needs no JS challenge solving.
     *  ON by default (the Settings switch defaults on too): it can offer fewer formats and some
     *  videos are not available with it, which is why the fallback clients exist. Turning the
     *  default off is a product choice, not a code fix: change it here and in Settings together. */
    fun fastModeEnabled(context: Context): Boolean =
        context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getBoolean("fast_yt", true)

    /** yt-dlp's player/signature cache folder, the same one for every run (link reads and downloads), so the player script
     *  fetched and solved once is reused instead of being fetched and solved again on each run. */
    fun cacheDirOption(context: Context): Pair<String, String> =
        "--cache-dir" to java.io.File(context.cacheDir, "ytdlp-cache").apply { mkdirs() }.absolutePath

    val FAST_CLIENT_OPTION = "--extractor-args" to "youtube:player_client=android_vr"

    /** Player clients tried, in order, when the default one is refused (an HTTP 403 on the stream links): the
     *  default client's links are bound to it, so asking again with another client is the only way to get links
     *  that work. Which of them works today is a hypothesis: YouTube changes this often. */
    val FALLBACK_CLIENTS = listOf("ios", "tv", "mweb", "web")

    /** True when a run failed because a name could not be looked up inside the bundled Python runtime:
     *  "[Errno 7] No address associated with hostname", "[Errno -2] Name or service not known",
     *  "getaddrinfo failed", "Temporary failure in name resolution". */
    fun isDnsFailure(msg: String?): Boolean {
        val t = (msg ?: return false).lowercase()
        return "no address associated with hostname" in t || "name or service not known" in t ||
            "getaddrinfo" in t || "name resolution" in t
    }

    /** Asks the phone's own resolver the same question the bundled Python could not answer. The reply tells a
     *  device-wide name problem (a VPN or a Private DNS setting, which fails both) apart from a problem inside the
     *  bundled runtime (only the Python side fails). Written to the app's log, never shown as an error. */
    fun probeHost(url: String): String {
        val host = try { java.net.URI(url).host } catch (_: Exception) { null } ?: return "no-host"
        return try {
            val all = java.net.InetAddress.getAllByName(host)
            "ok n=" + all.size + " " + (all.firstOrNull()?.hostAddress ?: "?")
        } catch (e: Exception) { "fail " + ((e.message ?: e.toString()).take(70)) }
    }

    /** Runs one yt-dlp read, and when the bundled Python could not resolve the site's name the same read is tried
     *  once more with --force-ipv4: a network whose IPv6 lookup answers with nothing is the usual cause of that
     *  message, and the IPv4 lookup is a different question to the same resolver. [block] builds and runs the
     *  request, so every caller keeps its own options and the retry gets a request of its own. A failure that is not
     *  about names is rethrown untouched; a name failure that survives the retry is rethrown with the plain sentence
     *  the app shows, with the Python error kept as the cause. */
    fun <T> dnsRetry(context: Context, url: String, block: (ipv4: Boolean) -> T): T {
        return try {
            block(false)
        } catch (e: Exception) {
            if (!isDnsFailure(e.message)) throw e
            try {
                CrashLog.note(context, "name lookup failed url=" + url.take(120) +
                    "\nphone resolver: " + probeHost(url) + "\nerror: " + ((e.message ?: "").take(300)))
            } catch (_: Throwable) {}
            try { Thread.sleep(600) } catch (_: InterruptedException) {}
            try {
                block(true)
            } catch (e2: Exception) {
                if (!isDnsFailure(e2.message)) throw e2
                throw IllegalStateException(context.getString(R.string.fail_r_dns), e2)
            }
        }
    }

    /** The nightly yt-dlp is fetched at most once in this window, shared by every download: one refused link must
     *  not start a new download of yt-dlp for every song of a list. */
    private const val NIGHTLY_GAP_MS = 6L * 60 * 60 * 1000
    fun mayTryNightly(context: Context): Boolean {
        val p = context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)
        return System.currentTimeMillis() - p.getLong("nightly_try_at", 0L) > NIGHTLY_GAP_MS
    }
    fun markNightlyTried(context: Context) {
        context.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putLong("nightly_try_at", System.currentTimeMillis()).apply()
    }

    /** Starts the embedded runtime and runs one trivial yt-dlp command, so the first real read or download does not
     *  pay for the extraction and the Python start-up. Called once per process at app start, on a background thread:
     *  measured on a fast desktop the bare start-up is 0.9 s before any network request, and a phone is slower. */
    @Volatile
    private var warmed = false
    fun warm(context: Context) {
        if (warmed) return
        synchronized(this) { if (warmed) return }
        try {
            ensureInit(context)
            if (!ready) return
            val req = com.yausername.youtubedl_android.YoutubeDLRequest("--version")
            com.yausername.youtubedl_android.YoutubeDL.getInstance().execute(req, null, null)
            warmed = true
        } catch (_: Throwable) {
        }
    }

    /** Installed yt-dlp version (what the app actually runs), or "unknown". */
    fun version(context: Context): String = try {
        YoutubeDL.getInstance().versionName(context.applicationContext)
            ?: YoutubeDL.getInstance().version(context.applicationContext) ?: "unknown"
    } catch (e: Throwable) { "unknown" }

    /** Serializes yt-dlp updates (manual and nightly) against each other and against init.
     *  It cannot by itself keep an update out of a running download: downloads do not hold
     *  this lock, so the download side would have to take it around each engine run. */
    private val updateLock = Any()

    /** Update yt-dlp; returns a human line with real status and version. */
    fun update(context: Context, nightly: Boolean): String = synchronized(updateLock) {
        val ch = if (nightly) YoutubeDL.UpdateChannel._NIGHTLY else YoutubeDL.UpdateChannel._STABLE
        val st = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, ch)
        val name = if (nightly) "nightly" else "stable"
        when (st) {
            YoutubeDL.UpdateStatus.DONE -> "Updated ($name). yt-dlp ${version(context)}"
            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Already up to date ($name). yt-dlp ${version(context)}"
            else -> "Update finished ($name). yt-dlp ${version(context)}"
        }
    }

    @Volatile
    var ready = false
        private set

    @Volatile
    var error: String? = null
        private set

    /** Last failed init attempt; a failure is retried after a pause instead of sticking
     *  for the life of the process (a transient storage/extract failure used to disable
     *  every download until the app was force-stopped). */
    private var lastInitFailAt = 0L
    private const val INIT_RETRY_GAP_MS = 30_000L

    @Synchronized
    fun ensureInit(context: Context) {
        if (ready) return
        if (error != null && System.currentTimeMillis() - lastInitFailAt < INIT_RETRY_GAP_MS) return
        try {
            synchronized(updateLock) {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
            }
            error = null
            ready = true
        } catch (e: Throwable) {
            // Throwable, not Exception: a broken engine library surfaces as an
            // Error (NoClassDefFoundError from ZipUtils when R8 ate Commons
            // Compress, 1.6.17-twin) and must never take the whole app down at
            // open. The UI stays up, yt-dlp is marked unavailable, FastDl still
            // works, and init is retried lazily after the gap when a download
            // actually needs the engine.
            error = e.message ?: e.toString()
            lastInitFailAt = System.currentTimeMillis()
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                CrashLog.note(context, "yt-dlp engine init failed (app kept open):\n" + sw.toString())
            } catch (_: Throwable) {}
        }
    }
}
