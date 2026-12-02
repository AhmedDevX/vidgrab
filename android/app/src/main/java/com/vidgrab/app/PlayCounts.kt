package com.vidgrab.app

import android.content.Context

/** How many times each song or video was started, counted from the update that added "Most played". */
object PlayCounts {
    private const val FILE = "vidgrab_plays"
    fun bump(ctx: Context, uri: String) {
        if (uri.isEmpty()) return
        val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        sp.edit().putInt(uri, sp.getInt(uri, 0) + 1).apply()
    }
    fun all(ctx: Context): Map<String, Int> =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap()
}
