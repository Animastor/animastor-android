package com.example.animastor.ui

import com.example.animastor.repository.BookData
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.example.animastor.repository.findPage
import com.example.animastor.repository.playbackOrder

// ═══════════════════════════════════════════════════════════════
//  The editor tape (VBOOK_V5_API.md «Лента редактора») — pure, JVM-tested
// ═══════════════════════════════════════════════════════════════
//  One flat list the unit carousel, its arrows and the zoom walk over:
//    a scene of playback_order → its units, in their JSON order;
//    a page (cover, part title, epigraph, chapter title) → ONE element.
//  The order is the server's playback_order only; chapters[].scenes[] is read
//  as a dictionary of scene contents, never walked to find a neighbour.
//  Web twin: frontends/app/src/features/editor/editorTape.ts.
// ═══════════════════════════════════════════════════════════════

sealed interface TapeItem {
    val chapterId: String
    val sceneId: String
    val unitIndex: Int

    /** `unit == null` — a scene without units: it still takes one element. */
    data class Unit(
        override val chapterId: String,
        override val sceneId: String,
        val unit: SceneUnit?,
        override val unitIndex: Int
    ) : TapeItem

    /** The pair of a page is `_pages` / page_id; [label] is the server's.
     *  [pageKind] is the card's type badge (VBOOK_V5_API.md §8), [text] the text
     *  on the picture — the card shows it when there is no picture. */
    data class Page(
        override val chapterId: String,
        override val sceneId: String,
        /** The chapter the page belongs to (the cover — null). */
        val ownerChapterId: String?,
        val label: String,
        val pageKind: String? = null,
        val text: String? = null
    ) : TapeItem {
        override val unitIndex: Int get() = 0
    }

    /** Stable id of the element within the book. */
    val key: String get() = "$chapterId:$sceneId:$unitIndex"
}

/** The unit id the picture routes know; null — a scene without units. */
val TapeItem.Unit.unitId: String? get() = unit?.let { it.id ?: String.format(java.util.Locale.ROOT, "iu%04d", unitIndex) }

fun buildEditorTape(book: BookData?): List<TapeItem> {
    if (book == null) return emptyList()
    val scenes = HashMap<String, Scene>()
    for (ch in book.chapters.orEmpty()) {
        for (sc in ch.scenes.orEmpty()) scenes["${ch.chapter_id}:${sc.scene_id}"] = sc
    }
    return book.playbackOrder().flatMap { el ->
        if (el.kind == "page") {
            listOf(
                TapeItem.Page(
                    el.gen_chapter_id, el.gen_scene_id, el.chapter_id, el.label,
                    pageKind = el.page_kind, text = book.findPage(el.gen_scene_id)?.text
                )
            )
        } else {
            val units = scenes["${el.gen_chapter_id}:${el.gen_scene_id}"]?.units.orEmpty()
            if (units.isEmpty()) listOf(TapeItem.Unit(el.gen_chapter_id, el.gen_scene_id, null, 0))
            else units.mapIndexed { i, u -> TapeItem.Unit(el.gen_chapter_id, el.gen_scene_id, u, i) }
        }
    }
}

/** The tape index of a position; a unit index past the end of its scene means
 *  the last unit (a unit was deleted). -1 — the element is not in the book. */
fun List<TapeItem>.indexOfPosition(chapterId: String?, sceneId: String?, unitIndex: Int): Int {
    val first = indexOfFirst { it.chapterId == chapterId && it.sceneId == sceneId }
    if (first < 0) return -1
    val last = indexOfLast { it.chapterId == chapterId && it.sceneId == sceneId }
    return (first + unitIndex).coerceIn(first, last)
}
