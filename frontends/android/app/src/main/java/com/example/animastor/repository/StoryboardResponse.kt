package com.example.animastor.repository

/**
 * GET /scene/:book/:chapter/:scene/storyboard (VBOOK_V5_API.md §4.4).
 * Units, their text and order — from the book JSON; timings from PG when the
 * scene audio is ready. `duration_sec` is the exact duration of the ready audio
 * (or null) — the server's number, never re-derived here.
 */
data class StoryboardResponse(
    val book_id: String? = null,
    val chapter_id: String? = null,
    val scene_id: String? = null,
    val build_id: String? = null,
    val scene_type: String? = null,
    val duration_sec: Double? = null,
    val duration_source: String? = null,
    val ius: List<IuItem> = emptyList()
)

data class IuItem(
    val unit_id: String,
    val scene_id: String? = null,
    val text: String? = null,
    val text_proportion: Double? = null,
    val estimated_duration_sec: Double? = null,
    val audio_file: String? = null,
    val start_ms: Long? = null,
    val end_ms: Long? = null,
    /** Server-computed playback duration (interval → estimate → default). */
    val duration_ms: Long? = null,
    /** The unit picture: versioned URL + readiness (VBook 5). */
    val image: IuImage? = null
)

/** `image {url, state}` of a storyboard unit — URL with `?v=`, state ready|pending|… */
data class IuImage(
    val url: String? = null,
    val state: String? = null
)
