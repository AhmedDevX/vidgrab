package com.vidgrab.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Download progress published by DownloadService, collected by MainActivity. */
object ProgressBus {
    data class State(
        val running: Boolean,
        val percent: Float,
        val line: String,
        val done: Boolean = false,
        val error: String? = null,
        /** -1 = show [line] as is (file transfers); 0 preparing, 1 downloading, 2 merging, 3 subtitles, 4 finishing. */
        val phase: Int = -1,
        /** A short plain reason shown above the generic failure text. */
        val reason: String? = null,
    )

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state

    /** One row per active download, for the Running view: label, live percent and a detail line with the speed. */
    data class Item(val id: Int, val label: String, val percent: Float, val detail: String, val phase: Int, val paused: Boolean = false,
        val thumb: String? = null, val startMs: Long = -1L, val queued: Boolean = false,
        /** Smoothed bytes per second and seconds left, so every screen that shows a live row reads the same figures. */
        val bps: Double = 0.0, val etaSec: Long = -1L,
        /** Where a waiting job stands in the queue: 1 of 3, so the row says when its turn comes. */
        val qPos: Int = 0, val qSize: Int = 0)

    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items

    fun post(s: State) {
        _state.value = s
    }

    /** One event per job when it really ends, so a live row or the floating card switches to finished or failed
     *  from a fact instead of guessing from a row that stopped changing. [reason] is the plain sentence the user
     *  sees; null on a cancelled job, which is neither a success nor a failure. */
    data class Ended(val id: Int, val name: String, val ok: Boolean, val reason: String? = null, val cancelled: Boolean = false,
                     val url: String = "", val format: String = "", val audioOnly: Boolean = false, val audioFmt: String = "mp3")

    private val _ended = kotlinx.coroutines.flow.MutableSharedFlow<Ended>(extraBufferCapacity = 32)
    val ended: kotlinx.coroutines.flow.SharedFlow<Ended> = _ended

    fun postEnded(e: Ended) {
        _ended.tryEmit(e)
    }


    fun postItems(list: List<Item>) {
        _items.value = list
    }
}

/** Share-session state published by ShareServerService, collected by ShareActivity. */
object ShareBus {
    data class State(
        val running: Boolean,
        val url: String?,
        val fileCount: Int,
        val error: String? = null,
    )

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state

    fun post(s: State) {
        _state.value = s
    }
}
