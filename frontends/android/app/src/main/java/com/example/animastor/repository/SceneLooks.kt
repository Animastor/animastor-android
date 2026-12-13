package com.example.animastor.repository

// ======================================================
// Scene tab — the one-off look patch of a scene (VBOOK_FORMAT_V4.md §4a.4)
// ======================================================
// One to one with web features/heroes/sceneLooks.ts. The scene editor keeps
// «look in this scene» blocks {hero id, fields}; every field is a key of the
// editor draft, `look_patch.<hero_id>.<appearance|clothes|video_tokens>`
// — ONLY the changed ones; "" removes a field (the backend drops empty maps).
// `passport.*` of a scene is gone in VBook 4 (400 legacy_field) and is never sent.

object SceneLooks {
    val LOOK_PATCH_FIELDS = listOf("appearance", "clothes", "video_tokens")

    /** Stands for the hero id of a block while no valid id is typed: such a
     *  block is kept in the draft but cannot be saved. */
    const val NO_HERO_PREFIX = "?"

    /** A stored patch value as the editor text (video_tokens: "a, b"). */
    fun lookPatchText(value: Any?): String = when (value) {
        is List<*> -> value.filterIsInstance<String>().joinToString(", ")
        is String -> value
        else -> ""
    }

    fun patchValue(patch: LookPatch?, field: String): Any? = when (field) {
        "appearance" -> patch?.appearance
        "clothes" -> patch?.clothes
        "video_tokens" -> patch?.video_tokens
        else -> null
    }
}
