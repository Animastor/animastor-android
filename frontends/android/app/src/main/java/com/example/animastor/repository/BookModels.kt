package com.example.animastor.repository

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import java.lang.reflect.Type

data class BookData(
    val manifest: Manifest? = null,
    val book: BookMeta? = null,
    val bible: Bible? = null,
    val chapters: List<Chapter>? = null,
    val locations: Map<String, Location>? = null,
    // VBook 4 heroes (VBOOK_FORMAT_V4.md §8.2, HERO_CARD.md): one hero = one
    // object, the narrator included. Kept raw and parsed entry by entry
    // (HeroModel.orderHeroes / parseIssues) — one odd entry never breaks the
    // book parse. The 3.1 maps characters / voices / behaviors are gone.
    val heroes: JsonElement? = null,
    val hero_issues: JsonElement? = null,
    /** behaviour.json — the global rules (schema animastor.behaviour-globals/1). */
    val behaviour: JsonElement? = null,
    // VBook 5 (VBOOK_V5_API.md §2): the ONE order of playback, navigation and
    // generation — pages and scenes with ready server labels. Never rebuilt
    // from chapters[].scenes on the client.
    val playback_order: List<PlaybackOrderItem>? = null
) {
    /** Heroes in display order: the narrator first (HeroModel.orderHeroes). */
    fun heroList(): List<Hero> = HeroModel.orderHeroes(heroes)

    fun heroIssues(): List<HeroIssue> = HeroModel.parseIssues(hero_issues)

    fun behaviourGlobals(): BehaviourGlobals? = behaviour?.takeIf { it.isJsonObject }?.let {
        runCatching { com.google.gson.Gson().fromJson(it, BehaviourGlobals::class.java) }.getOrNull()
    }

    /** Chapters as the look resolver reads them (looks, scenes with participants / looks / look_patch). */
    fun lookChapters(): List<LookChapter> = (chapters ?: emptyList()).map { it.toLookChapter() }
}

fun Chapter.toLookChapter(): LookChapter = LookChapter(
    chapter_id = chapter_id,
    display_label = display_label,
    title = title,
    looks = looks,
    scenes = (scenes ?: emptyList()).map { it.toLookScene() },
)

fun Scene.toLookScene(): LookScene = LookScene(
    scene_id = scene_id,
    scene_title = scene_title,
    display_label = display_label,
    participants = participants,
    looks = looks,
    look_patch = look_patch,
)

data class Manifest(
    val vbook_version: String? = null,
    val book_id: String? = null,
    val locked: Boolean? = null,
    val build_id: String? = null,
    val created_at: String? = null,
    val seed: Int? = null,
    val mode: String? = null,
    val render: RenderConfig? = null
)

data class RenderConfig(
    val mode: String? = null,
    val pipeline: String? = null,
    val fps: Int? = null,
    val resolution: String? = null
)

data class BookDefaults(
    val narration_voice: String? = null
)

@JsonAdapter(BookMetaAdapter::class)
data class BookMeta(
    val book_id: String? = null,
    val version: String? = null,
    val title: String? = null,
    val author: String? = null,
    val language: String? = null,
    val defaults: BookDefaults? = null,
    /** VBook 5: the cover page (VBOOK_V5_API.md §2) — null when the book has none. */
    val cover: BookPage? = null,
    /** VBook 5: parts with their title / epigraph pages. */
    val structure: BookStructure? = null,
    /** VBook 5 step 4c: the PG value (book.json never carries it). */
    val layer_config: LayerConfigResponse? = null
)

class BookMetaAdapter : JsonDeserializer<BookMeta> {
    override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): BookMeta {
        val obj = json.asJsonObject
        val defaultsEl = obj.get("defaults")
        val defaults = if (defaultsEl is JsonObject) {
            BookDefaults(
                narration_voice = defaultsEl.string("narration_voice")
            )
        } else null
        fun <T> nested(key: String, cls: Class<T>): T? =
            obj.get(key)?.takeIf { it.isJsonObject }?.let { runCatching { context.deserialize<T>(it, cls) }.getOrNull() }
        return BookMeta(
            book_id = obj.string("book_id"),
            version = obj.string("version"),
            title = obj.titleText(),
            author = obj.string("author"),
            language = obj.string("language"),
            defaults = defaults,
            cover = nested("cover", BookPage::class.java),
            structure = nested("structure", BookStructure::class.java),
            layer_config = nested("layer_config", LayerConfigResponse::class.java)
        )
    }
    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it is JsonPrimitive }?.asString

    private fun JsonObject.titleText(): String? {
        val el = get("title") ?: return null
        if (el is JsonPrimitive) return el.asString
        if (el is JsonObject) {
            el.get("subtitle")?.let { if (it is JsonPrimitive) return it.asString }
            el.get("main")?.let { if (it is JsonPrimitive) return it.asString }
        }
        return null
    }
}

data class Bible(
    val version: String? = null,
    val narrator: Narrator? = null,
    val locations: Map<String, Location>? = null,
    val render_rules: RenderRules? = null,
    val country: String? = null,
    val epoch: String? = null
)

data class Narrator(
    val voice: VoiceConfig? = null
)

data class VoiceConfig(
    val instruction: String? = null
)

data class Location(
    val id: String? = null,
    /** Edit counter (backend ≥ editor 0.13.0), sent back as `if_rev`; null — an older backend. */
    val rev: Int? = null,
    val name: String? = null,
    val description: String? = null,
    /** Global environment template — scene environments override it per-field. */
    val environment: EnvironmentData? = null
)

data class RenderRules(
    val style: String? = null,
    val lighting_default: String? = null,
    val character_consistency: Boolean? = null,
    val spatial_consistency: Boolean? = null
)

/**
 * VBook 5 chapter (VBOOK_V5_API.md §2): the stored `label` («Глава») is not a
 * caption — the caption is the ready server `display_label`, and the chapter
 * name is `title`. Cover chapters and `chapter_intro` scenes are gone; the
 * title page is a page.
 */
data class Chapter(
    val chapter_id: String? = null,
    /** Stored word from the book («Глава») — the caption is [display_label]. */
    val label: String? = null,
    /** «первая» / «ПЕРВАЯ» — the server number word, never re-derived. */
    val number_text: String? = null,
    /** The chapter name («Утро»). */
    val title: String? = null,
    val header_line: String? = null,
    /** chapter | prologue | epilogue | preface | introduction | afterword | appendix | body */
    val type: String? = null,
    val part_id: String? = null,
    val segment_index: Int? = null,
    /** Ready server caption («Глава первая — Утро»); null for a `body` chapter. */
    val display_label: String? = null,
    /** The chapter title page (a page with `kind: chapter_title`). */
    val title_page: BookPage? = null,
    val scenes: List<Scene>? = null,
    /** Look of a hero for the whole chapter: hero id → look id (VBOOK_FORMAT_V4.md §4a). */
    val looks: Map<String, String>? = null
)

data class Scene(
    val scene_id: String? = null,
    /** Edit counter (backend ≥ editor 0.13.0), sent back as `if_rev`; null — an older backend. */
    val rev: Int? = null,
    val scene_title: String? = null,
    /** Ready server caption («Сцена 2»), never numbered on the client. */
    val display_label: String? = null,
    val type: String? = null,
    val style: String? = null,
    val location: LocationData? = null,
    val participants: List<String>? = null,
    /** Look of a hero in this scene: hero id → look id or "base" (wins over the chapter). */
    val looks: Map<String, String>? = null,
    /** One-off patch of a hero's look in this scene (VBook 4; `passport.*` of a scene is gone). */
    val look_patch: Map<String, LookPatch?>? = null,
    val audio: AudioConfig? = null,
    val units: List<SceneUnit>? = null,
    /** Computed by GET /book: false — `audio.full_text` differs from the unit texts; null — a dialogue scene or an older backend. */
    val full_text_in_sync: Boolean? = null
)

// ======================================================
// VBook 5 — pages, parts, playback order and queue
// (animastor-docs 05-frontend/VBOOK_V5_API.md §1–§4). Thin client: order,
// labels, readiness, durations and media versions come from the server only.
// ======================================================

/** The generation / media chapter of pages (VBOOK_V5_API.md §1). */
const val PAGES_CHAPTER = "_pages"

/** Page kinds: cover | part_title | epigraph | chapter_title. */
data class PageAudio(
    val voice: String? = null,
    val text: String? = null
)

/** Page text layer (VBOOK_FORMAT_V5.md §6.5): how the text is laid over the background. */
data class TextLayer(
    val font: String? = null,
    val weight: String? = null,
    val italic: Boolean? = null,
    /** `"auto"` (String) or a share of the page height in [0.02, 0.2] (Double). */
    val size: Any? = null,
    val zone: String? = null,
    val align: String? = null,
    /** `"auto"` or `#rrggbb` (the server lower-cases it). */
    val color: String? = null,
    val effect: String? = null
)

/** One picture for the whole page duration (+ its own audio, optional). */
data class BookPage(
    val page_id: String = "",
    /** Edit counter (backend ≥ editor 0.13.0), sent back as `if_rev`; null — an older backend. */
    val rev: Int? = null,
    val kind: String? = null,
    /** The text on the picture (verbatim). */
    val text: String? = null,
    /** null — a page without narration. */
    val audio: PageAudio? = null,
    val style: String? = null,
    val image: ImageSection? = null,
    /** Duration of a page without audio; null → the server default (5 s). */
    val hold_seconds: Double? = null,
    val source_start: Int? = null,
    val source_end: Int? = null,
    /** The full normalized text layer returned by the server. */
    val text_layer: TextLayer? = null,
    /** null — by the image profile of the book language; overlay / model — this page's choice. */
    val text_rendering: String? = null,
    /** Ready server label («Обложка», «Титул: Глава первая»). */
    val display_label: String? = null
)

data class BookPart(
    val part_id: String = "",
    val label: String? = null,
    val number_text: String? = null,
    val title: String? = null,
    val header_line: String? = null,
    val first_segment_index: Int? = null,
    val start_offset: Int? = null,
    val title_page: BookPage? = null,
    val epigraph_page: BookPage? = null
)

data class BookStructure(
    val chapters_order: List<String>? = null,
    val parts: List<BookPart>? = null
)

// ── Page / cover / title page responses (VBOOK_V5_API.md §3) ──

data class PatchPageResponse(
    val saved: Boolean = false,
    /** The rev after the write; null — an older backend. */
    val rev: Int? = null,
    val book_id: String? = null,
    val page_id: String? = null,
    val page: BookPage? = null,
    /** Number of elements the change made stale (the server decides which). */
    val dirty_scenes: Int = 0
)

data class AddCoverResponse(
    val saved: Boolean = false,
    val book_id: String? = null,
    val page: BookPage? = null
)

data class CoverCleanup(
    val complete: Boolean = false,
    val failed_steps: List<String>? = null
)

data class DeleteCoverResponse(
    val saved: Boolean = false,
    val book_id: String? = null,
    val page_id: String? = null,
    val cleanup: CoverCleanup? = null
)

data class RebuildTitlePageResponse(
    val saved: Boolean = false,
    val chapter_id: String? = null,
    val created: Boolean = false,
    val page: BookPage? = null,
    val dirty_scenes: Int = 0
)

/** GET /book `playback_order[]` — the one order of playback, navigation and generation. */
data class PlaybackOrderItem(
    /** page | scene */
    val kind: String = "",
    val page_id: String? = null,
    val page_kind: String? = null,
    val scene_id: String? = null,
    /** The chapter of the element (a part page — the chapter opening the part; the cover — null). */
    val chapter_id: String? = null,
    /** Generation / media pair: a page is `_pages` / page_id. */
    val gen_chapter_id: String = "",
    val gen_scene_id: String = "",
    val label: String = ""
)

/** Readiness of a layer (VBOOK_FORMAT_V5 решение 20) — the server's word. */
data class QueueState(
    val audio: String = "none",
    val image: String = "none",
    val video: String = "none"
)

/** Versioned media reference of the queue (`?v=` changes with the content). */
data class MediaRef(
    val url: String = "",
    val version: String = ""
)

/** GET /book/:id/playback-queue element (VBOOK_V5_API.md §4.1). */
data class PlaybackQueueItem(
    val index: Int = 0,
    val kind: String = "",
    val label: String = "",
    val chapter_id: String? = null,
    val gen_chapter_id: String = "",
    val gen_scene_id: String = "",
    val state: QueueState = QueueState(),
    val playable: Boolean = false,
    val duration_sec: Double? = null,
    /** ready | preview | none (решение 21, поправка 10.12); null — server before player 0.4.0. */
    val mode: String? = null,
    /** Draft length of a preview element (seconds), else null. */
    val preview_duration_sec: Double? = null,
    /** A preview page: its text, shown over the curtains. */
    val preview_text: String? = null,
    val audio: MediaRef? = null,
    // scene
    val scene_id: String? = null,
    val storyboard: String? = null,
    val video: MediaRef? = null,
    // page
    val page_id: String? = null,
    val page_kind: String? = null,
    val has_audio: Boolean? = null,
    val hold_seconds: Double? = null,
    val image: String? = null
)

data class QueueBackground(
    val image: String? = null
)

data class PlaybackQueue(
    val book_id: String = "",
    val build_id: String = "",
    val total: Int = 0,
    val playable: Int = 0,
    /** Elements in mode=preview (player 0.4.0+). */
    val preview: Int? = null,
    val items: List<PlaybackQueueItem> = emptyList(),
    val background: QueueBackground? = null,
    val total_scenes: Int? = null,
    val windows_done: Boolean? = null
)

/** The element's mode; a server without `mode` (player < 0.4.0) → by `playable`. */
fun PlaybackQueueItem.queueMode(): String = when (mode) {
    "ready", "preview", "none" -> mode
    else -> if (playable) "ready" else "none"
}

/**
 * The SHOWN elements of the queue, in order (VBOOK_V5_API.md §4.1, решение 21
 * с поправкой 10.12): `ready` elements play their media; `preview` elements are
 * drafts — a scene runs silently on its storyboard timer, a page shows its
 * `preview_text` over the curtains, for `preview_duration_sec`; `none` is
 * skipped. A draft never requests audio or video. Readiness stays the server's
 * word (`playable` is not changed). Pure — JVM-tested.
 * Web parity: @animastor/web-player 0.3.0 models.ts queueRefs.
 */
fun queueRefs(queue: PlaybackQueue?): List<SceneRef> =
    queue?.items.orEmpty().mapNotNull { it ->
        val mode = it.queueMode()
        if (mode == "none") return@mapNotNull null
        val preview = mode == "preview"
        SceneRef(
            chapterId = it.gen_chapter_id,
            sceneId = it.gen_scene_id,
            kind = it.kind,
            index = it.index,
            label = it.label,
            audioUrl = if (preview) null else it.audio?.url,
            storyboardUrl = if (it.kind == "scene") it.storyboard else null,
            videoUrl = if (preview) null else it.video?.url,
            imageUrl = if (it.kind == "page") it.image else null,
            durationSec = if (preview) it.preview_duration_sec else it.duration_sec,
            preview = preview,
            previewText = if (preview && it.kind == "page") it.preview_text?.takeIf { t -> t.isNotBlank() } else null
        )
    }

/**
 * What makes two queues play differently: the order and every versioned URL
 * (web playbackStore.queueSignature parity). The Play tab shown again re-reads
 * GET /playback-queue and soft-refreshes only when this differs
 * (reports/2026-12-19/voice-pin-not-applied.md).
 */
fun queuePlaysDifferently(old: List<SceneRef>, new: List<SceneRef>): Boolean {
    fun sig(r: SceneRef) = listOf(r.chapterId, r.sceneId, r.audioUrl, r.storyboardUrl, r.videoUrl, r.imageUrl, r.durationSec, r.preview)
    return old.map(::sig) != new.map(::sig)
}

/** Server labels of a position (VBook 5, thin client) — nothing is computed or
 *  translated on the client. A page → its display_label; a scene → the
 *  chapter's display_label (null for a `body` chapter) and the scene's. */
data class PositionLabels(
    val isPage: Boolean,
    val chapter: String?,
    val scene: String?,
    val sceneTitle: String?,
    val units: Int
)

/** The playback order of the book as the server gives it (VBook 5). */
fun BookData.playbackOrder(): List<PlaybackOrderItem> = playback_order.orEmpty()

/** The position anchor of the first element (the cover page if any) — the generation pair. */
fun BookData.firstElementPosition(): Pair<String, String>? {
    val first = playback_order.orEmpty().firstOrNull() ?: return null
    return first.gen_chapter_id to first.gen_scene_id
}

/** The page of a book by id: cover, part pages, chapter title pages. */
fun BookData.findPage(pageId: String?): BookPage? {
    if (pageId == null) return null
    val cover = book?.cover
    if (cover != null && cover.page_id == pageId) return cover
    for (part in book?.structure?.parts.orEmpty()) {
        if (part.title_page?.page_id == pageId) return part.title_page
        if (part.epigraph_page?.page_id == pageId) return part.epigraph_page
    }
    for (ch in chapters.orEmpty()) {
        if (ch.title_page?.page_id == pageId) return ch.title_page
    }
    return null
}

/** The chapter of a page (the cover has none). */
fun BookData.pageChapterId(pageId: String?): String? =
    playback_order.orEmpty().firstOrNull { it.kind == "page" && it.gen_scene_id == pageId }?.chapter_id

fun BookData.positionLabels(chapterId: String?, sceneId: String?): PositionLabels? {
    if (chapterId.isNullOrBlank()) return null
    if (chapterId == PAGES_CHAPTER) {
        if (sceneId.isNullOrBlank()) return null
        val page = findPage(sceneId)
        val label = page?.display_label
            ?: playback_order.orEmpty().firstOrNull { it.gen_scene_id == sceneId }?.label
        return PositionLabels(isPage = true, chapter = null, scene = label, sceneTitle = null, units = 0)
    }
    val ch = chapters.orEmpty().firstOrNull { it.chapter_id == chapterId } ?: return null
    val sc = ch.scenes.orEmpty().firstOrNull { it.scene_id == sceneId }
    return PositionLabels(
        isPage = false,
        chapter = ch.display_label?.trim()?.takeIf { it.isNotEmpty() },
        scene = sc?.display_label?.trim()?.takeIf { it.isNotEmpty() },
        sceneTitle = sc?.scene_title?.trim()?.takeIf { it.isNotEmpty() },
        units = sc?.units?.size ?: 0
    )
}

/** «Глава первая — Утро / Сцена 2 — Заголовок / Юнит 3»; empty parts are skipped. */
fun formatPositionLabel(l: PositionLabels, unitLabel: String?): String {
    val scene = l.scene?.let { s -> if (l.sceneTitle != null) "$s — ${l.sceneTitle}" else s }
    return listOfNotNull(l.chapter, scene, unitLabel)
        .filter { it.isNotBlank() }
        .joinToString(" / ")
}

// ======================================================
// Lazy Book Models (TXT import)
// ======================================================

data class ImportTxtResponse(
    val book_id: String,
    val title: String? = null,
    val author: String? = null,
    val language: String? = null,
    val state: String? = null,
    val characters: Int = 0,
    val locations: Int = 0,
    val scenes: Int = 0,
    val dedup: Boolean = false,
    val message: String? = null
)

data class BookStatus(
    val bookId: String? = null,
    val state: String? = null,
    val source: String? = null,
    val title: String? = null,
    val author: String? = null,
    val language: String? = null,
    val hasSource: Boolean = false,
    val hasCharacters: Boolean = false,
    val hasBible: Boolean = false,
    val totalChapters: Int = 0,
    val parsedChapters: Int = 0,
    val totalScenes: Int = 0,
    val parsedScenes: Int = 0,
    val characterCount: Int = 0,
    val locationCount: Int = 0,
    val sourceSize: Int = 0,
    val updatedAt: String? = null,
    /** Server-decided readiness (bootstrapped/active with parsed content). */
    val ready: Boolean = false
)

// ======================================================
// Recent Books (GET /api/v1/books — session restore across clients)
// ======================================================

/** One entry of GET /api/v1/books: a book that exists on the server. */
data class RecentBook(
    val book_id: String = "",
    val build_id: String? = null,
    val title: String? = null,
    val state: String? = null,
    val source_type: String? = null,
    val file_hash: String? = null,
    /** Source shape: ISO string (manifest) or epoch seconds (PG) — Gson reads both as text; use [updated_at_ms]. */
    val updated_at: String? = null,
    val parsed_chapters: Int = 0,
    val total_scenes: Int = 0,
    // «Мои книги» (2026-11-22)
    /** Book format: "4" / "4.x" — current; "3.1" with [unsupported] — legacy (number or string on the wire). */
    val vbook_version: String? = null,
    /** true — a book of an unsupported format (VBook 3.1): only deletion is allowed. */
    val unsupported: Boolean = false,
    /** [updated_at] normalized to epoch ms. */
    val updated_at_ms: Long? = null,
    /** When the owner last opened the book (POST /book/{id}/opened), epoch ms. */
    val last_opened_at: Long? = null,
    /** Anything DELETE /book/{id}/cache would remove; null — unknown. */
    val has_generated_content: Boolean? = null
)

data class RecentBooksResponse(
    val books: List<RecentBook> = emptyList()
)

data class TextIndexChapter(
    val index: Int = 0,
    val title: String? = null,
    val startLine: Int = 0,
    val endLine: Int = 0,
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    val length: Int = 0
)

data class TextIndexPart(
    val index: Int = 0,
    val title: String? = null,
    val startLine: Int = 0,
    val endLine: Int = 0
)

data class TextIndex(
    val totalLength: Int = 0,
    val totalLines: Int = 0,
    val lineCount: Int = 0,
    val chapters: List<TextIndexChapter> = emptyList(),
    val parts: List<TextIndexPart> = emptyList()
)

data class ChapterSummary(
    val index: Int = 0,
    val title: String? = null,
    val startLine: Int = 0,
    val endLine: Int = 0,
    val status: String? = null,
    val chapterId: String? = null,
    val sceneCount: Int? = null,
    val sceneTitles: List<String>? = null
)

data class SourceChapter(
    val index: Int = 0,
    val title: String? = null,
    val startLine: Int = 0,
    val endLine: Int = 0,
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    val length: Int = 0
)

data class SourceChaptersResponse(
    val chapters: List<SourceChapter> = emptyList(),
    val total: Int = 0
)

data class ChaptersSummary(
    val bookId: String? = null,
    val state: String? = null,
    val totalChapters: Int = 0,
    val parsedChapters: Int = 0,
    val chapters: List<ChapterSummary> = emptyList()
)

data class BootstrapResponse(
    val book_id: String? = null,
    val title: String? = null,
    val author: String? = null,
    val language: String? = null,
    val state: String? = null,
    val characters: Int = 0,
    val locations: Int = 0,
    val scenes: Int = 0,
    /** true: the book was already bootstrapped — the call was a no-op (bootstrap idempotency). */
    val already_bootstrapped: Boolean = false,
)

data class AgentStatusResponse(
    val active: Boolean = false,
    val session_id: String? = null,
    val session_status: String? = null,
    val progress_msg: String? = null,
    val source_type: String? = null,
    val window_index: Int? = null,
    val created_scenes: Int? = null,
    val total_scenes: Int? = null,
    val remaining_cached: Int? = null,
    /** Backend scene cap; used only as fallback when exact block counters are absent. */
    val window_size: Int? = null,
    val window_start_scene: Int? = null,
    val window_total_scenes: Int? = null,
    val window_scene_index: Int? = null,
    /** Machine-readable step type from agent_steps (e.g. "create_scenes", "polish_storyboard").
     * Language-independent — used by the frontend to decide cyclic vs scene-counter progress. */
    val step_type: String? = null,
)

data class BootstrapNextWindowResponse(
    val book_id: String? = null,
    val title: String? = null,
    val state: String? = null,
    val characters: Int = 0,
    val locations: Int = 0,
    val scenes: Int = 0,
    val added_scenes: Int = 0,
    val remaining_cached: Int = 0,
    val all_done: Boolean = false,
    val cached: Boolean = false,
    val session_id: String? = null,
)

// ======================================================
// Unified Import Response (F14)
// ======================================================

data class ImportResponse(
    val book_id: String,
    val format: String = "",  // "vbook" or "txt"
    val build_id: String? = null,
    val title: String? = null,
    val state: String? = null,
    val chapter_count: Int = 0,
    val scene_count: Int = 0,
    val was_existing: Boolean = false,
    val dedup: Boolean = false
)


data class PreliminaryAnalysis(
    val title: String? = null,
    val author: String? = null,
    val description: String? = null,
    val language: String? = null,
    val genre: String? = null,
    val characters: List<PreliminaryCharacter>? = null,
    val locations: List<PreliminaryLocation>? = null,
    val worldObjects: List<PreliminaryObject>? = null,
    val worldDescription: String? = null,
    val estimatedChapterCount: Int = 0,
    val analysisTimestamp: String? = null
)

data class PreliminaryCharacter(
    val id: String? = null,
    val name: String? = null,
    val mentionCount: Int = 0,
    val role: String? = null,
    val description: String? = null
)

data class PreliminaryLocation(
    val id: String? = null,
    val name: String? = null,
    val type: String? = null,
    val description: String? = null
)

data class PreliminaryObject(
    val id: String? = null,
    val name: String? = null,
    val type: String? = null,
    val description: String? = null
)

// ======================================================
// Progress Panel Models (server-computed worker list, F2)
// ======================================================

data class ProgressPanelResponse(
    val book_id: String = "",
    val tasks: List<ProgressTask> = emptyList(),
    val overall_percent: Int = 0,
    val any_incomplete: Boolean = false
)

data class ProgressTask(
    /** AUTO_VOICE_REFERENCE.md: voices the audio command prepares (`narrator` = the narrator). */
    val voices_preparing: List<String>? = null,
    /** AUTO_VOICE_REFERENCE.md: scenes skipped because their voice could not be made. */
    val voice_skipped: Int = 0,
    /** IMAGE_REFERENCES.md §5: heroes whose references the image command prepares. */
    val image_refs_preparing: String? = null,
    /** IMAGE_REFERENCES.md §5.4: heroes drawn from the text and why. */
    val image_refs_text: List<GenImageRefsText>? = null,
    /** Scenes skipped for want of a hero reference. */
    val image_ref_skipped: Int = 0,
    val task_id: String? = null,
    val type: String = "",
    val scope: String = "whole_book",
    val chapter_id: String? = null,
    val scene_id: String? = null,
    /** Human-readable scene label from backend (e.g. "Scene 3 — The Forest"). */
    val scene_label: String? = null,
    /** Human-readable chapter label from backend (e.g. "Chapter 2"). */
    val chapter_label: String? = null,
    /** Human-readable end scene label for range scopes (e.g. "Scene 48"). */
    val end_scene_label: String? = null,
    /** Human-readable end chapter label for range scopes. */
    val end_chapter_label: String? = null,
    /** VBook 5 (§5): scenes and pages counted apart (by_layer[layer].items). */
    val items: GenItems? = null,
    val target_count: Int = 0,
    val started_at: Long? = null,
    val ready: Int = 0,
    val total: Int = 0,
    val percent: Int = 0,
    val done: Boolean = false,
    val visible: Boolean = true,
    val indeterminate: Boolean = false,
    /** Server-set — true when this task has been cancelled via cancel-worker API. */
    val cancelled: Boolean = false,
    /** Stage 155 (command-only generation): registry task status —
     *  active | completed | cancelled | blocked | interrupted | failed.
     *  Absent on older backends. */
    val status: String? = null,
    /** No live worker of the type — the command is blocked (no auto-retry). */
    val blocked: Boolean = false,
    /** "no_worker:<type>" when blocked, else null. */
    val blocked_reason: String? = null,
    /** Interrupted by a backend restart — resumed only by a new command. */
    val interrupted: Boolean = false,
    /** Terminally failed command (GPU retry policy 2026-11-02) — visible, not
     *  running, restarted only by a new explicit command. */
    val failed: Boolean = false,
    /** The scene the command failed on, or null. */
    val failed_scene: FailedSceneRef? = null,
    /** Class of the terminal error (`failed`) / of the last error while a
     *  retry pause runs (`active`); absent on older backends. */
    val error_class: String? = null,
    /** Refinement of error_class (comfy_rejected, cuda_oom, …) or null. */
    val error_code: String? = null,
    /** Short, stack-free error text (≤200 chars) or null. */
    val error_message: String? = null,
    /** true while an `active` row waits out a server-side retry pause. */
    val retrying: Boolean = false,
    /** Retry number / maximum (transient — 2, oom — 1) while retrying. */
    val retry_no: Int? = null,
    val retry_max: Int? = null,
    /** When the server retries (ms epoch) while retrying, else null. */
    val retry_at: Long? = null
)

/** The scene a failed command died on (wire shape of `failed_scene`). */
data class FailedSceneRef(
    val chapter_id: String? = null,
    val scene_id: String? = null
)

// ======================================================
// cancel-worker (VBook / cover stop; generation stops — GenerateApiV2.kt)
// ======================================================

data class CancelWorkerRequest(
    val type: String? = null,
    val task_id: String? = null
)

data class CancelWorkerResponse(
    val ok: Boolean = false,
    val book_id: String? = null,
    val cancelled: List<String>? = null,
    /** Task ids the backend cancelled (task_id cancel; задача K). */
    val task_ids: List<String>? = null
)




data class LocationData(
    val id: String? = null,
    val environment: EnvironmentData? = null
)

data class EnvironmentData(
    val time: String? = null,
    val season: String? = null,
    val lighting: String? = null,
    val weather: String? = null,
    val mood: String? = null,
    val atmosphere: String? = null,
    /** Per-scene override for a setting deviating from the book's default (flashbacks, travel). */
    val country: String? = null,
    val epoch: String? = null
)

data class AudioConfig(
    val voice: String? = null,
    val full_text: String? = null
)

// ======================================================
// Modal Section Models (Audio / Image / Video)
// ======================================================

data class AudioSection(
    val speaker: String? = null,
    val text: String? = null
)

data class ImageSection(
    val shot: String? = null,
    val prompt: String? = null,
    val negative: String? = null,
    val quality: String? = null,
    val style: String? = null,
    val lighting: String? = null,
    val character_binding: Boolean? = null
)

data class VideoSection(
    val action: String? = null
)

data class SceneUnit(
    val id: String? = null,
    val type: String? = null,
    val text: String? = null,
    val participants: List<String>? = null,
    val audio: AudioSection? = null,
    val image: ImageSection? = null,
    val video: VideoSection? = null,
    /** Hero id → the state in this frame; its keys are the heroes of the frame. Raw: one odd value never breaks the book parse. */
    val state: JsonElement? = null
)

fun BookData.unitIndex(chapterId: String?, sceneId: String?, unitOffset: Int): Int {
    if (chapterId == null || sceneId == null) return 0
    chapters?.forEach { ch ->
        if (ch.chapter_id == chapterId) {
            ch.scenes?.forEach { sc ->
                if (sc.scene_id == sceneId) return unitOffset + 1
            }
        }
    }
    return 0
}
