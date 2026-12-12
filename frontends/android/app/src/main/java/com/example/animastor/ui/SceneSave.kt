package com.example.animastor.ui

// ═══════════════════════════════════════════════════════════════
//  What «Save» of the Chapter / Scene / Audio / Unit tabs sends — pure, JVM-tested
// ═══════════════════════════════════════════════════════════════
//  ANDROID_WEB_PARITY.md, 2026-12-12 «Сохранение редактора». Web twin:
//  frontends/app/src/features/editor/sceneSave.ts.
//
//  PATCH /book/:id/scene/:ch/:sc applies `fields` to the UNIT when the body has
//  `unit_id` and to the SCENE when it does not — so a body never mixes the two:
//    CHAPTER → { title }           (no unit_id)
//    SCENE   → scene fields        (no unit_id)
//    AUDIO   → audio.voice / audio.full_text of the scene (no unit_id)
//    UNIT    → unit_id + unit fields
//  ONLY changed fields are sent. A repeated `text` rebuilds audio.full_text on
//  the server (a manual edit of it is lost), a repeated "" creates nulls — both
//  make the ready layers stale for nothing.
// ═══════════════════════════════════════════════════════════════

object SceneSave {
    enum class Tab { CHAPTER, SCENE, AUDIO, UNIT }

    val SCENE_FIELD_KEYS = listOf(
        "scene_title", "type", "style", "participants", "location.id",
        "env.time", "env.lighting", "env.weather", "env.mood", "env.atmosphere", "env.country", "env.epoch"
    )
    val UNIT_FIELD_KEYS = listOf(
        "text", "audio.speaker", "audio.text", "image.shot", "image.prompt", "image.negative", "video.action"
    )

    /** Form key → contract path: the bare `voice` would land at scene.voice, which nobody reads. */
    private val AUDIO_FIELDS = linkedMapOf("voice" to "audio.voice", "full_text" to "audio.full_text")

    /**
     * The form value of a field, remembering the server value it started from.
     * An untouched field follows a newer server value; a typed one is kept.
     */
    fun seedField(values: MutableMap<String, String>, baseline: MutableMap<String, String>, key: String, server: String): String {
        if (key !in values || values[key] == baseline[key]) values[key] = server
        if (key !in baseline || values[key] == server) baseline[key] = server
        return values.getValue(key)
    }

    /** The form values of a tab that differ from what the server sent. */
    fun changedValues(tab: Tab, values: Map<String, String>, baseline: Map<String, String>): Map<String, String> {
        val keys: Collection<String> = when (tab) {
            Tab.CHAPTER -> listOf("chapter_title")
            Tab.SCENE -> SCENE_FIELD_KEYS
            Tab.AUDIO -> AUDIO_FIELDS.keys
            Tab.UNIT -> UNIT_FIELD_KEYS
        }
        val out = linkedMapOf<String, String>()
        keys.forEach { key -> values[key]?.let { if (it != baseline[key].orEmpty()) out[key] = it } }
        return out
    }

    /** The PATCH body of a tab; null — nothing changed, no request. */
    fun buildBody(tab: Tab, values: Map<String, String>, baseline: Map<String, String>, unitId: String? = null): Map<String, Any?>? {
        val changed = changedValues(tab, values, baseline)
        if (changed.isEmpty()) return null
        return when (tab) {
            Tab.CHAPTER -> changed.getValue("chapter_title").trim().takeIf { it.isNotEmpty() } // a chapter name is never cleared
                ?.let { mapOf("fields" to emptyMap<String, String>(), "title" to it) }
            Tab.SCENE -> mapOf("fields" to changed)
            Tab.AUDIO -> mapOf("fields" to changed.mapKeys { AUDIO_FIELDS.getValue(it.key) })
            Tab.UNIT -> {
                // Without the id the server would write unit fields into the scene.
                require(!unitId.isNullOrBlank()) { "No unit id" }
                mapOf("fields" to changed, "unit_id" to unitId)
            }
        }
    }
}
