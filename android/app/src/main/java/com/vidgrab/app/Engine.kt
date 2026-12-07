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

    /** Installed yt-dlp version (what the app actually runs), or "unknown". */
    fun version(context: Context): String = try {
        YoutubeDL.getInstance().versionName(context.applicationContext)
            ?: YoutubeDL.getInstance().version(context.applicationContext) ?: "unknown"
    } catch (e: Exception) { "unknown" }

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
        } catch (e: Exception) {
            error = e.message ?: e.toString()
            lastInitFailAt = System.currentTimeMillis()
        }
    }
}
