package com.example.animastor.ui

import com.example.animastor.ui.SceneSave.Kind
import com.example.animastor.ui.SceneSave.buildScenePatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The same cases as web `features/editor/sceneSave.test.ts`. */
class SceneSaveTest {

    @Test fun `scene - scene fields, audio and look_patch together, never unit_id or unit fields`() {
        assertEquals(
            mapOf("fields" to mapOf("scene_title" to "Вечер", "env.time" to "night", "audio.full_text" to "Новый", "look_patch.anna.clothes" to "coat")),
            buildScenePatch(Kind.SCENE, linkedMapOf(
                "scene_title" to "Вечер", "env.time" to "night", "audio.full_text" to "Новый", "look_patch.anna.clothes" to " coat ",
                "text" to "чужое", "voice" to "чужое",
            ), "iu0000")
        )
    }

    @Test fun `unit - unit_id and its own changes only, text is not repeated, so full_text is not rebuilt`() {
        assertEquals(mapOf("unit_id" to "iu0000", "fields" to mapOf("image.shot" to "close")),
            buildScenePatch(Kind.UNIT, mapOf("image.shot" to "close", "style" to "ink"), "iu0000"))
    }

    @Test fun `nothing changed - no body`() {
        Kind.values().forEach { assertNull(it.name, buildScenePatch(it, emptyMap(), "iu0000")) }
    }

    @Test fun `a cleared field is sent as an empty string`() {
        assertEquals(mapOf("image.prompt" to ""), buildScenePatch(Kind.UNIT, mapOf("image.prompt" to ""), "iu0000")!!["fields"])
    }

    @Test fun `chapter - the trimmed title with empty fields, a blank title has no body`() {
        assertEquals(mapOf("fields" to emptyMap<String, String>(), "title" to "Глава 1"), buildScenePatch(Kind.CHAPTER, mapOf("title" to " Глава 1 ")))
        assertNull(buildScenePatch(Kind.CHAPTER, mapOf("title" to "  ")))
    }

    @Test fun `unit fields without a unit id are refused, not written into the scene`() {
        assertThrows(IllegalArgumentException::class.java) { buildScenePatch(Kind.UNIT, mapOf("text" to "x"), null) }
    }
}
