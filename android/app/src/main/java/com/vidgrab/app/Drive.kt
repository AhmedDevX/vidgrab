package com.vidgrab.app

/**
 * Google Drive share links, and the link the app has to build for them.
 *
 * A Drive file link does not serve the file. `/file/d/<id>/view` is the viewer page, and
 * `uc?export=download&id=<id>` answers 303 to drive.usercontent.google.com and then returns a 2,456-byte
 * "Virus scan warning" HTML page until the request carries `confirm=t`. yt-dlp's own Drive extractor builds the
 * confirm link itself, which is why the bundled engine downloads these links correctly; the app's own HTTP saver,
 * which is the path a download taken from the in-app browser uses, did not, and saved the web page instead.
 *
 * Measured 21-22 Dec 2026 against the public test file: the engine with the app's exact flags reads both forms and
 * downloads 18,397,173 bytes, while a plain GET of the `uc` link returns 2,456 bytes of text/html.
 */
object Drive {

    private val ID_PATTERNS = listOf(
        Regex("""/file/d/([A-Za-z0-9_-]{10,})"""),
        Regex("""/document/d/([A-Za-z0-9_-]{10,})"""),
        Regex("""/spreadsheets/d/([A-Za-z0-9_-]{10,})"""),
        Regex("""/presentation/d/([A-Za-z0-9_-]{10,})"""),
        Regex("""[?&]id=([A-Za-z0-9_-]{10,})"""),
    )

    private fun hostOf(url: String): String = try {
        (java.net.URI(url).host ?: "").lowercase()
    } catch (_: Throwable) { "" }

    fun isDrive(url: String): Boolean {
        val h = hostOf(url)
        return h == "drive.google.com" || h == "drive.usercontent.google.com" || h == "docs.google.com" ||
            h == "drive.googleusercontent.com"
    }

    /** The file id inside a Drive share link, or null when there is none to read. */
    fun idOf(url: String): String? {
        if (!isDrive(url)) return null
        for (p in ID_PATTERNS) {
            val m = p.find(url) ?: continue
            val id = m.groupValues.getOrNull(1) ?: continue
            if (id.isNotEmpty()) return id
        }
        return null
    }

    /** The link that serves the file itself: the one yt-dlp builds for its `source` format. */
    fun downloadUrl(id: String) = "https://drive.usercontent.google.com/download?id=" + id + "&export=download&confirm=t"

    /**
     * The link the rest of the app should use. Anything that is not a Drive link is returned untouched, and a Drive
     * link whose id cannot be read is left alone rather than turned into a broken one.
     */
    fun normalise(url: String): String {
        val id = idOf(url) ?: return url
        return downloadUrl(id)
    }

    /** True when [normalised] is a different host from [original], so a cookie taken for one is not sent to the other. */
    fun hostChanged(original: String, normalised: String): Boolean = hostOf(original) != hostOf(normalised)
}
