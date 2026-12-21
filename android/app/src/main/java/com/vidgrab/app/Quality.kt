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
    // An audio job must never fall back to a video format: the old tails ended in "/b", which is the best
    // *combined* stream, so a selector that found no audio-only stream quietly downloaded format 18 (360p video) and
    // then extracted its sound. Audio selectors now end at an audio-only format, and a job with none fails instead.
    Quality("Audio MP3", "ba[format_note*=original]/ba", audioOnly = true, audioFormat = "mp3"),
    Quality("Audio M4A", "ba[ext=m4a][format_note*=original]/ba[ext=m4a]/ba", audioOnly = true, audioFormat = "m4a"),
)
