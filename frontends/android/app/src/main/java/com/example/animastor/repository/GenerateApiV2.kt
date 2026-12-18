package com.example.animastor.repository

import com.google.gson.Gson
import com.google.gson.JsonParser
import java.text.SimpleDateFormat
import java.util.Locale

// ═══════════════════════════════════════════════════════════════
//  Generate API v2 (ADR ORCHESTRATION_V2 §11.1–11.2) — wire types + pure helpers
// ═══════════════════════════════════════════════════════════════
//  POST /book/{id}/generate          {scope, layers, mode, client_action_id} → {command_id, existing, summary}
//  POST /book/{id}/generate/stop     {command_id} | {layer} | {}
//  GET  /book/{id}/generate/progress ADR §9 aggregate (commands × layers × scenes)
//  GET  /book/{id}/generate/stream   SSE: {type:"gen_progress", reason:"connect"|"notify", progress}
//  build_id is not read any more (there is none in the answer).
//  The Generator rows keep their row model (ProgressPanelResponse →
//  computeProgressRows); [GenerateApiV2.aggregateToPanel] turns the NEW wire
//  format into it. Mirrors web features/generation/generateApi.ts.
// ═══════════════════════════════════════════════════════════════

/** `scope` of POST /generate. Null fields are not serialised (Gson default). */
data class GenScope(
    val level: String,
    val chapter_id: String? = null,
    val scene_id: String? = null,
    val scene_ids: List<String>? = null,
    val unit_id: String? = null,
)

data class GenerateRequestBody(
    val scope: GenScope,
    val layers: List<String>,
    /** "missing" (Сгенерировать недостающее) | "all" (Перегенерировать). */
    val mode: String,
    /** One per click (ADR §6.2: the server dedups a repeated click by it). */
    val client_action_id: String,
)

data class GenerateSummary(
    val jobs_created: Int = 0,
    val joined: Int = 0,
    val skipped_ready: Int = 0,
    val skipped_unsupported: List<String>? = null,
)

data class GenerateResponse(
    val book_id: String? = null,
    val command_id: String = "",
    val existing: Boolean = false,
    val status: String? = null,
    val mode: String? = null,
    val layers: List<String>? = null,
    val summary: GenerateSummary? = null,
    val skipped_layers: List<String>? = null,
)

/** Body of POST /generate/stop: {command_id} | {layer} | {} (both null → the whole book). */
data class GenerateStopRequest(
    val command_id: String? = null,
    val layer: String? = null,
)

data class GenerateStopResponse(
    val ok: Boolean = false,
    val book_id: String? = null,
    /** "command" | "layer" | "book" */
    val target: String? = null,
    val command_id: String? = null,
    val layer: String? = null,
    val commands_cancelled: Int = 0,
    val jobs_cancelled: Int = 0,
    val kept_shared: Int = 0,
    val vbook_cancelled: Boolean = false,
)

data class GenItems(
    val scenes: GenItemCount = GenItemCount(),
    val pages: GenItemCount = GenItemCount()
)

data class GenItemCount(val done: Int = 0, val total: Int = 0)

data class GenLayerProgress(
    val queued: Int = 0, val running: Int = 0, val done: Int = 0, val failed: Int = 0, val cancelled: Int = 0,
    val retrying: Int = 0, val joined_queued: Int = 0, val joined_running: Int = 0,
    val ready: Int = 0, val total: Int = 0, val percent: Int = 0, val scenes: Int = 0,
    /** VBook 5: scenes and pages apart ({scenes:{done,total}, pages:{…}}). */
    val items: GenItems? = null,
)

data class GenSceneProgress(
    val chapter_id: String? = null, val scene_id: String? = null, val layer: String? = null,
    val queued: Int = 0, val running: Int = 0, val done: Int = 0, val failed: Int = 0, val cancelled: Int = 0,
    /** The server label of a line — a scene or a page («Титул: Глава первая»). */
    val label: String? = null,
)

data class GenLabels(
    val chapter_label: String? = null,
    val scene_label: String? = null,
    val scene_count: Int? = null,
)

data class GenCommand(
    val command_id: String = "",
    val kind: String? = null,
    /** active | done | partial | failed | cancelled */
    val status: String = "active",
    val mode: String? = null,
    val scope: GenScope? = null,
    val layers: List<String> = emptyList(),
    val created_at: String? = null,
    val finished_at: String? = null,
    val error: String? = null,
    val summary: GenerateSummary? = null,
    val labels: GenLabels? = null,
    val by_layer: Map<String, GenLayerProgress> = emptyMap(),
    val scenes: List<GenSceneProgress> = emptyList(),
    /** skip reason → scene ids (ORCHESTRATION_V2 §9) */
    val skipped: Map<String, List<String>>? = null,
    /** AUTO_VOICE_REFERENCE.md: voices this audio command makes first (name null = narrator) */
    val voices_preparing: List<GenVoicePreparing>? = null,
    /** IMAGE_REFERENCES.md §5: hero references the images of this command wait for */
    val image_refs_preparing: List<GenImageRefPreparing>? = null,
    /** IMAGE_REFERENCES.md §5.4: heroes drawn from the text and why */
    val image_refs_text: List<GenImageRefsText>? = null,
    /** IMAGE_REFERENCES.md §8.1: the path the command drew by, when by text for want of a node */
    val image_path: GenImagePath? = null,
)

data class GenImageRefsText(
    val hero_id: String = "",
    val look: String? = null,
    val name: String? = null,
    val reason: String? = null,
)

data class GenImagePath(
    val image_profile: String? = null,
    val reason: String? = null,
)

data class GenImageRefPreparing(
    val hero_id: String = "",
    val look: String? = null,
    val name: String? = null,
    val status: String? = null,
)

data class GenVoicePreparing(
    val hero_id: String = "",
    val name: String? = null,
    val status: String? = null,
)

data class GenProgress(
    val book_id: String? = null,
    val active: Boolean = false,
    val commands: List<GenCommand> = emptyList(),
    val disabled: Boolean = false,
)

data class GenStreamEvent(
    val type: String? = null,
    val reason: String? = null,
    val command_ids: List<String>? = null,
    val progress: GenProgress? = null,
)

object GenerateApiV2 {
    const val MODE_MISSING = "missing"
    const val MODE_ALL = "all"

    /** The scope dialog id + the position → the /generate scope; null: the position is missing. */
    fun toGenerateScope(
        scope: String,
        chapterId: String?,
        sceneId: String?,
        pageChapterId: String? = null
    ): GenScope? = when (scope) {
        "whole_book" -> GenScope(level = "book")
        // A page position («с текущего места» from a page) starts at its chapter;
        // the cover has none → no chapter scope (web toGenerateScope).
        "current_chapter" -> (if (chapterId == PAGES_CHAPTER) pageChapterId else chapterId)
            ?.let { GenScope(level = "chapter", chapter_id = it) }
        "current_scene" -> if (chapterId != null && sceneId != null) GenScope(level = "scene", chapter_id = chapterId, scene_id = sceneId) else null
        "from_current_scene" -> if (chapterId != null && sceneId != null) GenScope(level = "from_current_scene", chapter_id = chapterId, scene_id = sceneId) else null
        else -> null
    }

    /** «Перегенерировать» (mode all) asks first when the scope is wider than one scene (ADR §11.2). */
    fun regenerateNeedsConfirm(scope: String): Boolean = scope != "current_scene"

    /** Row ■ → {command_id}; section ■ → {layer}; «Стоп всё» → {}. null: not an
     *  orchestration layer (vbook) — the caller keeps cancel-worker (задача H). */
    fun stopBody(type: String?, commandId: String?): GenerateStopRequest? = when {
        !commandId.isNullOrBlank() -> GenerateStopRequest(command_id = commandId)
        type == "audio" || type == "image" || type == "video" -> GenerateStopRequest(layer = type)
        type == null || type == "book" -> GenerateStopRequest()
        else -> null
    }

    /** A row ■ succeeded only when the backend stopped exactly that command. */
    fun stopSucceeded(commandId: String?, res: GenerateStopResponse?): Boolean =
        if (commandId == null) res?.ok == true else res?.ok == true && res.command_id == commandId

    private val LEGACY_SCOPE = mapOf(
        "book" to "whole_book", "chapter" to "current_chapter", "scene" to "current_scene",
        "unit" to "current_scene", "scenes" to "from_current_scene",
    )

    /** ISO-8601 of the server (`2026-11-27T10:00:00.000Z`) → epoch ms (minSdk 24: no java.time). */
    private fun epochMs(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSX", "yyyy-MM-dd'T'HH:mm:ssX")) {
            val t = runCatching { SimpleDateFormat(pattern, Locale.US).parse(iso)?.time }.getOrNull()
            if (t != null) return t
        }
        return null
    }

    private fun taskOf(c: GenCommand, layer: String): ProgressTask {
        val t = c.by_layer[layer] ?: GenLayerProgress()
        val scenes = c.scenes.filter { it.layer == layer }
        val scope = c.scope ?: GenScope(level = "book")
        val firstScene = if (scope.level == "scenes") scope.scene_ids?.firstOrNull() else scope.scene_id
        val chapterId = scope.chapter_id ?: firstScene?.let { s -> c.scenes.firstOrNull { it.scene_id == s }?.chapter_id }
        val done = c.status == "done"
        val cancelled = c.status == "cancelled"
        val failed = c.status == "failed" || c.status == "partial"
        val total = t.total
        return ProgressTask(
            task_id = c.command_id,
            type = layer,
            scope = LEGACY_SCOPE[scope.level] ?: "whole_book",
            chapter_id = chapterId,
            scene_id = firstScene,
            scene_label = c.labels?.scene_label,
            chapter_label = c.labels?.chapter_label,
            target_count = scenes.size,
            items = t.items,
            started_at = epochMs(c.created_at),
            ready = if (done) total else t.ready,
            total = total,
            percent = if (done) 100 else t.percent,
            done = done,
            visible = true,
            indeterminate = false,
            cancelled = cancelled,
            status = when { done -> "completed"; cancelled -> "cancelled"; failed -> "failed"; else -> "active" },
            failed = failed,
            error_class = if (failed) "gen_v2" else null,
            error_message = if (failed) c.error else null,
            retrying = !failed && !done && !cancelled && t.retrying > 0,
            voices_preparing = if (layer == "audio") voicesPreparing(c) else null,
            voice_skipped = if (layer == "audio") voiceSkippedCount(c) else 0,
            image_refs_preparing = if (layer == "image") imageRefsPreparingNames(c) else null,
            image_refs_text = if (layer == "image") c.image_refs_text else null,
            image_ref_skipped = if (layer == "image") imageRefSkippedCount(c) else 0,
        )
    }

    // ── AUTO_VOICE_REFERENCE.md (2026-12-06); mirror of web generateApi.ts ──
    val VOICE_SKIP_REASONS = listOf("skipped_voice_auto_failed", "skipped_voice_reference_broken")

    /** Voice ids / names the command prepares, narrator as the literal id `narrator`; null — none. */
    fun voicesPreparing(c: GenCommand?): List<String>? =
        c?.voices_preparing?.takeIf { it.isNotEmpty() }?.map { v ->
            if (v.hero_id == "narrator") "narrator" else v.name?.takeIf { it.isNotBlank() } ?: v.hero_id
        }

    /** «диктор, Иван» — `narrator` replaced by the localized label. */
    fun voicesPreparingNames(c: GenCommand?, narratorLabel: String): String? =
        voicesPreparing(c)?.joinToString(", ") { if (it == "narrator") narratorLabel else it }

    /** Scenes skipped because a voice could not be made (В2) or is broken (В6), unique. */
    fun voiceSkippedCount(c: GenCommand?): Int =
        VOICE_SKIP_REASONS.flatMap { c?.skipped?.get(it).orEmpty() }.toSet().size

    // ── IMAGE_REFERENCES.md §5 (2026-12-17); mirror of web generateApi.ts ──
    /** Scenes whose hero reference could not be made / is broken / was lost. */
    val IMAGE_REF_SKIP_REASONS = listOf("skipped_image_reference_failed", "skipped_image_reference_broken", "skipped_image_reference_wait_lost")

    /** «Юра, Анна» — the heroes whose references an image command prepares, each once; null — none. */
    fun imageRefsPreparingNames(c: GenCommand?): String? =
        c?.image_refs_preparing?.takeIf { it.isNotEmpty() }?.distinctBy { it.hero_id }?.joinToString(", ") { it.name?.ifBlank { null } ?: it.hero_id }

    fun imageRefSkippedCount(c: GenCommand?): Int =
        IMAGE_REF_SKIP_REASONS.flatMap { c?.skipped?.get(it).orEmpty() }.toSet().size

    /** IMAGE_REFERENCES.md §5.4: the reason → the string key of its text. */
    fun imageRefsTextReasonKey(reason: String?): String = when (reason) {
        "clothes_empty" -> "image_ref_text_clothes_empty"
        "auto_failed" -> "image_ref_text_auto_failed"
        "auto_exhausted" -> "image_ref_text_auto_exhausted"
        "reference_broken" -> "image_ref_text_reference_broken"
        else -> "image_ref_text_unknown"
    }

    /** «По тексту: Светлана — одежда не описана; …»; null — none drawn from the text. */
    fun imageRefsTextLine(items: List<GenImageRefsText>?, text: (String, List<Any>) -> String): String? {
        if (items.isNullOrEmpty()) return null
        val body = items.joinToString("; ") { x ->
            val name = x.name?.takeIf { it.isNotBlank() } ?: x.hero_id
            "$name — ${text(imageRefsTextReasonKey(x.reason), emptyList())}"
        }
        return text("gen_image_refs_text", listOf(body))
    }

    /** GET /generate/progress (or a stream event's `progress`) → the Generator row model. */
    fun aggregateToPanel(agg: GenProgress?): ProgressPanelResponse {
        val tasks = agg?.commands.orEmpty().flatMap { c -> c.layers.map { taskOf(c, it) } }
        val anyIncomplete = tasks.any { !it.done && !it.cancelled && !it.failed }
        val overall = if (tasks.isEmpty()) 0 else Math.round(tasks.sumOf { it.percent }.toDouble() / tasks.size).toInt()
        return ProgressPanelResponse(book_id = agg?.book_id ?: "", tasks = tasks, overall_percent = overall, any_incomplete = anyIncomplete)
    }

    /** A /generate/stream `data:` payload → the event, or null (malformed / other type). */
    fun parseGenStreamEvent(data: String, gson: Gson = Gson()): GenStreamEvent? {
        val obj = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull() ?: return null
        if (obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString != "gen_progress") return null
        val progress = obj.get("progress")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if (progress.get("commands")?.isJsonArray != true) return null
        return runCatching { gson.fromJson(obj, GenStreamEvent::class.java) }.getOrNull()
            ?.let { it.copy(reason = if (it.reason == "connect") "connect" else "notify", command_ids = it.command_ids.orEmpty()) }
    }
}
