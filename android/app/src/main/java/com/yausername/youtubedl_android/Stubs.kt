package com.yausername.youtubedl_android

import android.content.Context

/**
 * Sama Grab ships NO yt-dlp. These stubs exist only so legacy call sites
 * compile; every execute() throws a clear unsupported-site error and no
 * caller may silently fall back to yt-dlp. Real extraction is InnerTube
 * (YtFast) and real downloading is FastDl.
 */
class YoutubeDLRequest(val url: String) {
    fun addOption(option: String): YoutubeDLRequest = this
    fun addOption(option: String, value: String): YoutubeDLRequest = this
}

class YoutubeDLResponse(val out: String = "")

class YoutubeDL private constructor() {
    enum class UpdateChannel { _STABLE, _NIGHTLY }
    enum class UpdateStatus { DONE, ALREADY_UP_TO_DATE }

    fun init(context: Context) {
        throw IllegalStateException("Sama Grab does not bundle yt-dlp")
    }

    fun execute(
        request: YoutubeDLRequest,
        processId: String?,
        callback: ((Float, Long, String) -> Unit)?,
    ): YoutubeDLResponse {
        throw IllegalStateException(
            "الموقع ده لسه مش مدعوم في Sama Grab. روابط يوتيوب وروابط الملفات المباشرة شغالة."
        )
    }

    fun destroyProcessById(processId: String): Boolean = false

    fun versionName(context: Context): String? = null
    fun version(context: Context): String? = null

    fun updateYoutubeDL(context: Context, channel: UpdateChannel): UpdateStatus =
        UpdateStatus.ALREADY_UP_TO_DATE

    companion object {
        private val instance = YoutubeDL()
        @JvmStatic fun getInstance(): YoutubeDL = instance
    }
}
