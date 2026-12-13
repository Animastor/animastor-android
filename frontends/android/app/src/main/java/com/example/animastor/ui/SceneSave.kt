package com.example.animastor.ui

// ═══════════════════════════════════════════════════════════════
//  The body of PATCH /book/:id/scene/:ch/:sc for the chapter / scene / unit
//  targets of the editor draft — pure, JVM-tested
// ═══════════════════════════════════════════════════════════════
//  EDITOR_LAYOUT_V2.md §6.1; ANDROID_WEB_PARITY.md 2026-12-12 «Сохранение
//  редактора». Web twin: frontends/app/src/features/editor/sceneSave.ts.
//
//  The server applies `fields` to the UNIT when the body has `unit_id` and to
//  the SCENE when it does not — so a body never mixes the two:
//    CHAPTER → { fields: {}, title }   (no unit_id)
//    SCENE   → scene fields, audio.*, look_patch.*   (no unit_id)
//    UNIT    → unit_id + unit fields
//  ONLY changed fields are sent. A repeated `text` rebuilds audio.full_text on
//  the server (a manual edit of it is lost), a repeated "" creates nulls — both
//  make the ready layers stale for nothing.
// ═══════════════════════════════════════════════════════════════

object SceneSave {
    enum class Kind { CHAPTER, SCENE, UNIT }

    val SCENE_FIELD_KEYS = listOf(
        "scene_title", "type", "style", "participants", "location.id",
        "env.time", "env.lighting", "env.weather", "env.mood", "env.atmosphere", "env.country", "env.epoch"
    )

    /** Contract paths: the bare `voice` would land at scene.voice, which nobody reads. */
    val SCENE_AUDIO_KEYS = listOf("audio.voice", "audio.full_text")
    val UNIT_FIELD_KEYS = listOf(
        "text", "audio.speaker", "audio.text", "image.shot", "image.prompt", "image.negative", "video.action"
    )
    const val LOOK_PATCH_PREFIX = "look_patch."

    /** Changed fields of one target → the PATCH body; null — nothing to send. */
    fun buildScenePatch(kind: Kind, changes: Map<String, String>, unitId: String? = null): Map<String, Any?>? {
        if (kind == Kind.CHAPTER) {
            return changes["title"]?.trim()?.takeIf { it.isNotEmpty() } // a chapter name is never cleared
                ?.let { mapOf("fields" to emptyMap<String, String>(), "title" to it) }
        }
        val fields = linkedMapOf<String, String>()
        for ((k, v) in changes) {
            val look = k.startsWith(LOOK_PATCH_PREFIX)
            val own = if (kind == Kind.UNIT) k in UNIT_FIELD_KEYS else look || k in SCENE_FIELD_KEYS || k in SCENE_AUDIO_KEYS
            if (own) fields[k] = if (look) v.trim() else v
        }
        if (fields.isEmpty()) return null
        if (kind == Kind.SCENE) return mapOf("fields" to fields)
        // Without the id the server would write unit fields into the scene.
        require(!unitId.isNullOrBlank()) { "No unit id" }
        return mapOf("fields" to fields, "unit_id" to unitId)
    }
}
