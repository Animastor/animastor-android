package com.example.animastor.repository

data class LayerConfigResponse(
    val book_id: String? = null,
    val audio_enabled: Boolean = true,
    val image_enabled: Boolean = true,
    val video_enabled: Boolean = true,
    val vbook_enabled: Boolean = true,
    // VBook chunk size: how many scenes the AI agent generates per pass (1-5, default 3)
    val chunk_size: Int = 3,
    // Per-worker generation timeouts (minutes)
    val audio_timeout_minutes: Int? = null,
    val image_timeout_minutes: Int? = null,
    val video_timeout_minutes: Int? = null,
    // Parallel / Subagent AI Analysis (web parity f661a922): analysis_mode
    // selects the orchestrator path (sequential = legacy, parallel =
    // concurrent characters+locations+voices); analysis_parallelism caps
    // in-flight LLM calls (1..8). Both OPTIONAL on the wire — backend may
    // omit them; the UI falls back to defaults (sequential, 3) matching
    // the backend layer-config DEFAULTS.
    val analysis_mode: String? = null,
    val analysis_parallelism: Int? = null,
    /** IMAGE_REFERENCES.md §2: passport | reference; absent on a server before stage 2. */
    val image_profile: String? = null,
    /** Actual path reason: null | no_reference_worker (IMAGE_REFERENCES.md §8.1). */
    val image_path_reason: String? = null,
    /** quality | draft — of the profile `reference`. */
    val image_reference_mode: String? = null
)

data class LayerConfigUpdate(
    val audio_enabled: Boolean? = null,
    val image_enabled: Boolean? = null,
    val video_enabled: Boolean? = null,
    val vbook_enabled: Boolean? = null,
    val chunk_size: Int? = null,
    val audio_timeout_minutes: Int? = null,
    val image_timeout_minutes: Int? = null,
    val video_timeout_minutes: Int? = null,
    // Partial PUT contract: null fields are omitted by Gson so the backend
    // preserves the stored value (web LayerConfigUpdate parity).
    val analysis_mode: String? = null,
    val analysis_parallelism: Int? = null,
    val image_profile: String? = null,
    val image_reference_mode: String? = null
)

/**
 * One PLAYABLE element of the player queue (VBOOK_V5_API.md §4.1): a playable
 * item of GET /playback-queue. Identity = the generation pair
 * (`chapterId`/`sceneId`: a page is `_pages` / page_id). Media URLs are the
 * server's versioned URLs — the player never builds a media URL or decides
 * readiness itself.
 */
data class SceneRef(
    val chapterId: String?,
    val sceneId: String?,
    /** page | scene */
    val kind: String? = null,
    /** Index of the element in the playback order (navigation / position). */
    val index: Int = 0,
    val label: String? = null,
    /** Ready audio (versioned URL) — null: no ready audio. */
    val audioUrl: String? = null,
    /** Versioned storyboard URL of a scene. */
    val storyboardUrl: String? = null,
    /** Ready whole-scene video (versioned URL). */
    val videoUrl: String? = null,
    /** Ready page picture (versioned URL); null → curtains (решение 15). */
    val imageUrl: String? = null,
    /** Exact duration (ready audio), the page hold, or the draft length — the server's number. */
    val durationSec: Double? = null,
    /** A draft (mode=preview): nothing is generated yet — shown silently. */
    val preview: Boolean = false,
    /** A draft page: its text over the curtains. */
    val previewText: String? = null
)

/** Readiness counters of one layer (state → count). */
data class ReadinessCounts(
    val ready: Int = 0,
    val stale: Int = 0,
    val pending: Int = 0,
    val missing: Int = 0,
    val placeholder: Int = 0,
    val none: Int = 0
)

data class AssetsStates(
    val audio: ReadinessCounts = ReadinessCounts(),
    val image: ReadinessCounts = ReadinessCounts(),
    val video: ReadinessCounts = ReadinessCounts()
)

data class AssetsScenes(
    val total: Int = 0,
    val audio_ready: Int = 0,
    val image_ready: Int = 0,
    val video_ready: Int = 0
)

data class AssetsPages(
    val total: Int = 0,
    val audio_total: Int = 0,
    val audio_ready: Int = 0,
    val image_ready: Int = 0
)

/** GET /book/:id/assets-state — VBook 5 (§4.5): counters from the one readiness. */
data class AssetsStateResponse(
    val book_id: String? = null,
    val scope: String? = null,
    val total: Int = 0,
    val audio_ready: Int = 0,
    val image_ready: Int = 0,
    val video_ready: Int = 0,
    /** Legacy (server < player 0.4.0): placeholder-silence elements. Решение 23 — no more
     *  placeholders, the server no longer sends it (reads 0). */
    val audio_placeholder: Int = 0,
    val has_audio: Boolean = false,
    val has_image: Boolean = false,
    val has_video: Boolean = false,
    val all_audio_ready: Boolean = false,
    val all_image_ready: Boolean = false,
    val all_video_ready: Boolean = false,
    val has_assets: Boolean = false,
    val scope_total: Int = 0,
    val scope_audio_ready: Int = 0,
    val scope_image_ready: Int = 0,
    val scope_video_ready: Int = 0,
    val scope_all_audio_ready: Boolean = false,
    val scope_all_image_ready: Boolean = false,
    val scope_all_video_ready: Boolean = false,
    val scope_iu_total: Int = 0,
    val scope_iu_ready: Int = 0,
    val states: AssetsStates? = null,
    val scenes: AssetsScenes? = null,
    val pages: AssetsPages? = null
)

