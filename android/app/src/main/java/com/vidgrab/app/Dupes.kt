package com.vidgrab.app

import android.content.Context

/** Which quality each saved download was made at, remembered per saved file name so a second tap on the same link
 *  can say what is already on the phone instead of downloading it twice. The link itself is already remembered by
 *  [OrganizeStore] (keyed on the video id, not the file name), so this only adds the one fact that is missing there:
 *  the height that was picked. Nothing here touches the network and nothing leaves the phone. */
object Dupes {
    private const val PREFS = "vidgrab_settings"
    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Remembered height for a saved file, or 0 when the app saved it before this existed. */
    fun heightOf(c: Context, savedName: String): Int = p(c).getInt("dlh:" + savedName, 0)

    fun remember(c: Context, savedName: String, height: Int) {
        if (savedName.isBlank() || height <= 0) return
        try { p(c).edit().putInt("dlh:" + savedName, height).apply() } catch (_: Throwable) {}
    }

    /** What is already on the phone for this link: the saved file, its size, and the height it was made at (0 when
     *  it was saved before the height was recorded). Null when nothing matches a file that still exists. */
    class Found(val name: String, val size: Long, val mime: String?, val uri: android.net.Uri, val height: Int)

    fun find(c: Context, url: String, items: List<LibItem>): Found? {
        val names = try { OrganizeStore.namesForLink(c, url).toSet() } catch (_: Throwable) { emptySet() }
        if (names.isEmpty()) return null
        val hit = items.firstOrNull { it.name in names } ?: return null
        return Found(hit.name, hit.size, hit.mime, hit.uri, heightOf(c, hit.name))
    }
}
