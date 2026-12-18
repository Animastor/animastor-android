package com.example.animastor.repository

/** GET /book/:id/image-states (VBOOK_V5_API.md §4.6): every picture of the book. */
data class ImageStatesResponse(val items: List<Item>? = null) {
    data class Item(val gen_chapter_id: String, val gen_scene_id: String, val units: Map<String, Picture>? = null)

    /** [state]: ready | stale | pending | missing | no_reference; [version] — of the file on the server, null — there is none. */
    data class Picture(val state: String? = null, val version: String? = null, val reason: String? = null)
}

/** What the server says about one picture. */
data class ImageState(
    /** There is a picture, but the frame changed after it was made. */
    val stale: Boolean,
    /** null — there is no picture. */
    val version: String?,
    /** Drawn from the text for want of a node with Edit-2511 — not stale. */
    val noReference: Boolean = false,
)
