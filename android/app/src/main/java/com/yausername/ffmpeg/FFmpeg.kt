package com.yausername.ffmpeg

import android.content.Context

/** Stub: Sama Grab bundles no ffmpeg engine; muxing is FastDl's own MP4 join. */
class FFmpeg private constructor() {
    fun init(context: Context) {}
    companion object {
        private val instance = FFmpeg()
        @JvmStatic fun getInstance(): FFmpeg = instance
    }
}
