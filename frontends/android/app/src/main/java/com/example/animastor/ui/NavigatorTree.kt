package com.example.animastor.ui

import com.example.animastor.repository.BookData
import com.example.animastor.repository.PAGES_CHAPTER
import com.example.animastor.repository.PlaybackQueue
import com.example.animastor.repository.PlaybackQueueItem
import com.example.animastor.repository.SceneUnit
import com.example.animastor.repository.playbackOrder
import com.example.animastor.repository.positionLabels
import com.example.animastor.repository.unitIndex

// ═══════════════════════════════════════════════════════════════
//  Navigator tree — VBook 5 (VBOOK_V5_API.md §2, §4.1)
// ═══════════════════════════════════════════════════════════════
//  Rows in the order of `playback_order` (thin client):
//   - pages are their own rows («Обложка», «Титул: ЧАСТЬ ПЕРВАЯ», …);
//   - scenes are grouped under their chapter's `display_label` (a `body`
//     chapter has none — its rows stay top-level);
//   - the readiness caption of a row is the QUEUE `state` (решение 20) — an
//     element that is not generated yet is shown with its state, never hidden;
//   - nothing is numbered or translated on the client: captions are the
//     server's `label` / `display_label` strings.
//  Pure Kotlin (no Android framework) — JVM-tested in NavigatorTreeTest on the
//  same shapes as web `packages/animastor-web-navigator/src/NavigatePage.tsx`
//  (`buildStructure`, `stateCaption`).
// ═══════════════════════════════════════════════════════════════

/** One row of the navigator tree, ready for the adapter. */
sealed interface NavRow {
    data class Chapter(
        val id: String,
        val label: String,
        val expanded: Boolean,
        val chapterId: String
    ) : NavRow

    data class Page(
        val id: String,
        val label: String,
        val pageId: String,
        val nested: Boolean,
        val isActive: Boolean,
        /** Readiness state of the element (`ready` / `stale` / …), null when it plays. */
        val state: String?,
        val chapterId: String?
    ) : NavRow

    data class SceneRow(
        val id: String,
        /** Server label + scene title («Сцена 1 — Окно 2 А»). */
        val label: String,
        val type: String?,
        val style: String?,
        val expanded: Boolean,
        val state: String?,
        val chapterId: String?,
        val sceneId: String?,
        val units: List<SceneUnit>
    ) : NavRow

    data class UnitRow(
        val id: String,
        val label: String,
        val type: String?,
        val isActive: Boolean,
        val unit: SceneUnit,
        val index: Int,
        val chapterId: String?,
        val sceneId: String?,
        /** Versioned unit picture from the storyboard (`image.url`, state ready). */
        val imageUrl: String?
    ) : NavRow
}

/** Unit pictures of a scene: `chapterId|sceneId` → (unitId → versioned image URL). */
typealias SceneThumbs = Map<String, Map<String, String>>

fun sceneThumbKey(chapterId: String?, sceneId: String?): String? =
    if (chapterId != null && sceneId != null) "$chapterId|$sceneId" else null

/**
 * The readiness state to caption an element with: null when it plays; else the
 * first layer that is neither `ready` nor `none` (audio, then image), else
 * `pending`. The UI maps it to `navigate_state_<state>`.
 */
fun queueStateCaption(q: PlaybackQueueItem?): String? {
    if (q == null || q.playable) return null
    fun pick(s: String): Boolean = s != "ready" && s != "none"
    return when {
        pick(q.state.audio) -> q.state.audio
        pick(q.state.image) -> q.state.image
        else -> "pending"
    }
}

/** «Сцена 1 — Окно 2 А» — the server label + the scene title (first 60 chars). */
fun sceneRowLabel(label: String, sceneTitle: String?): String {
    val title = sceneTitle?.replace('\n', ' ')?.trim()?.take(60)?.takeIf { it.isNotEmpty() }
    return if (title != null) "$label — $title" else label
}

/**
 * The position bar caption from the server labels: a page → its display_label;
 * a scene → chapter display_label / scene display_label — title / «Юнит N».
 */
fun positionCaption(data: BookData, pos: ActivePosition, unitLabel: (Int) -> String): String {
    val chapterId = pos.chapterId ?: return ""
    if (chapterId == PAGES_CHAPTER) {
        val page = data.playbackOrder()?.firstOrNull { it.kind == "page" && it.gen_scene_id == pos.sceneId }
        return page?.label ?: ""
    }
    val labels = data.positionLabels(chapterId, pos.sceneId) ?: return ""
    val uIdx = data.unitIndex(chapterId, pos.sceneId, pos.unitIndex)
    val unit = if (uIdx > 0) unitLabel(uIdx) else null
    return com.example.animastor.repository.formatPositionLabel(labels, unit)
}

/**
 * playback_order → rows (pages, chapter headers, scenes, units). Pure; the
 * fragment only resolves the returned rows into views.
 */
fun buildStructure(
    data: BookData,
    queue: PlaybackQueue?,
    pos: ActivePosition,
    expandedScenes: Set<String>,
    chapterExpanded: Map<String, Boolean>,
    thumbs: SceneThumbs = emptyMap()
): List<NavRow> {
    val chapters = data.chapters.orEmpty().associateBy { it.chapter_id.orEmpty() }
    val queueByPair = queue?.items.orEmpty().associateBy { "${it.gen_chapter_id}|${it.gen_scene_id}" }
    val chapterCount = data.chapters?.size ?: 0
    // The chapter of the current position (a chapter title page belongs to its chapter).
    val posChapter = if (pos.chapterId == PAGES_CHAPTER) {
        data.playbackOrder().firstOrNull { it.gen_scene_id == pos.sceneId }?.chapter_id
    } else pos.chapterId

    val out = mutableListOf<NavRow>()
    var group: String? = null
    var groupExpanded = true
    for (item in data.playbackOrder()) {
        val pair = "${item.gen_chapter_id}|${item.gen_scene_id}"
        val inChapter = item.kind == "scene" || item.page_kind == "chapter_title"
        val chId = if (inChapter) item.chapter_id else null
        if (chId == null) {
            group = null
            groupExpanded = true
        } else if (chId != group) {
            group = chId
            val label = chapters[chId]?.display_label?.trim()
            if (!label.isNullOrEmpty()) {
                val expanded = chapterExpanded[chId] ?: (chId == posChapter || chapterCount <= 3)
                out += NavRow.Chapter(id = chId, label = label, expanded = expanded, chapterId = chId)
                groupExpanded = expanded
            } else {
                // a body chapter has no header — its rows stay visible
                groupExpanded = true
            }
        }
        if (!groupExpanded) continue

        val state = queueStateCaption(queueByPair[pair])
        if (item.kind == "page") {
            val pageId = item.page_id ?: item.gen_scene_id
            out += NavRow.Page(
                id = pageId,
                label = item.label,
                pageId = pageId,
                nested = chId != null,
                isActive = pos.chapterId == PAGES_CHAPTER && pos.sceneId == pageId,
                state = state,
                chapterId = item.chapter_id
            )
            continue
        }

        val chapter = chapters[item.chapter_id.orEmpty()]
        val scene = chapter?.scenes.orEmpty().firstOrNull { it.scene_id == item.scene_id }
        val key = sceneThumbKey(item.chapter_id, item.scene_id)
        val sceneExpanded = key != null && expandedScenes.contains(key)
        out += NavRow.SceneRow(
            id = item.scene_id ?: pair,
            label = sceneRowLabel(item.label, scene?.scene_title),
            type = scene?.type,
            style = scene?.style,
            expanded = sceneExpanded,
            state = state,
            chapterId = item.chapter_id,
            sceneId = item.scene_id,
            units = scene?.units.orEmpty()
        )
        if (!sceneExpanded) continue
        val pics = key?.let { thumbs[it] }
        scene?.units.orEmpty().forEachIndexed { uIdx, u ->
            val unitId = u.id ?: "iu${uIdx.toString().padStart(4, '0')}"
            out += NavRow.UnitRow(
                id = u.id ?: "u$uIdx",
                label = u.text?.replace('\n', ' ')?.trim().orEmpty(),
                type = u.type,
                isActive = item.chapter_id == pos.chapterId &&
                    item.scene_id == pos.sceneId && uIdx == pos.unitIndex,
                unit = u,
                index = uIdx,
                chapterId = item.chapter_id,
                sceneId = item.scene_id,
                imageUrl = pics?.get(unitId)
            )
        }
    }
    return out
}
