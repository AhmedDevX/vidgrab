package com.vidgrab.app

data class Quality(
    val label: String,
    val format: String,
    val audioOnly: Boolean = false,
    /** Target container for audioOnly: "mp3" or "m4a" (MP4 audio). */
    val audioFormat: String = "mp3",
)

/** yt-dlp format selectors presented to the user as quality choices. */
val QUALITIES = listOf(
    Quality("Best quality", "bv*+ba[format_note*=original]/bv*+ba/b"),
    Quality("1080p", "bv*[height<=1080]+ba[format_note*=original]/bv*[height<=1080]+ba/b[height<=1080]"),
    Quality("720p", "bv*[height<=720]+ba[format_note*=original]/bv*[height<=720]+ba/b[height<=720]"),
    Quality("480p", "bv*[height<=480]+ba[format_note*=original]/bv*[height<=480]+ba/b[height<=480]"),
    Quality("360p", "bv*[height<=360]+ba[format_note*=original]/bv*[height<=360]+ba/b[height<=360]"),
    Quality("Audio MP3", "ba[format_note*=original]/ba/b", audioOnly = true, audioFormat = "mp3"),
    Quality("Audio M4A", "ba[ext=m4a][format_note*=original]/ba[ext=m4a]/ba/b", audioOnly = true, audioFormat = "m4a"),
)
