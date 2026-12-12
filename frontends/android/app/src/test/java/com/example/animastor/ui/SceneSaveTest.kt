package com.example.animastor.ui

import com.example.animastor.ui.SceneSave.Tab
import com.example.animastor.ui.SceneSave.buildBody
import com.example.animastor.ui.SceneSave.seedField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The same cases as web `features/editor/sceneSave.test.ts`. */
class SceneSaveTest {

    private val server = linkedMapOf(
        "chapter_title" to "Пролог",
        "scene_title" to "Утро", "type" to "narration", "style" to "oil", "participants" to "anna, yura", "location.id" to "park",
        "env.time" to "day", "env.lighting" to "", "env.weather" to "", "env.mood" to "", "env.atmosphere" to "", "env.country" to "", "env.epoch" to "",
        "voice" to "narrator", "full_text" to "Правка руками",
        "text" to "Текст", "audio.speaker" to "", "audio.text" to "", "image.shot" to "wide", "image.prompt" to "a park", "image.negative" to "", "video.action" to ""
    )
    private val values = mutableMapOf<String, String>()
    private val base = mutableMapOf<String, String>()

    /** The form after every tab was opened (one shared buffer), with the given edits typed. */
    private fun form(vararg edits: Pair<String, String>) {
        values.clear(); base.clear()
        server.forEach { (k, v) -> seedField(values, base, k, v) }
        values.putAll(edits)
    }

    private fun body(tab: Tab, unitId: String? = "iu0000") = buildBody(tab, values, base, unitId)

    @Test fun `D1 - the Scene tab sends only its changed fields, never unit_id`() {
        form("scene_title" to "Вечер", "env.time" to "night", "text" to "другое")
        assertEquals(mapOf("fields" to mapOf("scene_title" to "Вечер", "env.time" to "night")), body(Tab.SCENE))
    }

    @Test fun `D2 - the Audio tab sends audio fields of the scene, never unit_id or the bare keys`() {
        form("voice" to "anna", "full_text" to "Новый", "style" to "ink")
        assertEquals(mapOf("fields" to mapOf("audio.voice" to "anna", "audio.full_text" to "Новый")), body(Tab.AUDIO))
    }

    @Test fun `D3 - nothing changed means no request on any tab`() {
        form()
        Tab.values().forEach { assertNull(it.name, body(it)) }
    }

    @Test fun `D3 - an image edit does not repeat text, so full_text is not rebuilt`() {
        form("image.shot" to "close")
        assertEquals(mapOf("unit_id" to "iu0000", "fields" to mapOf("image.shot" to "close")), body(Tab.UNIT))
    }

    @Test fun `the Unit tab never carries scene keys`() {
        form(*server.keys.map { it to "x" }.toTypedArray())
        assertEquals(SceneSave.UNIT_FIELD_KEYS.toSet(), (body(Tab.UNIT)!!["fields"] as Map<*, *>).keys)
        assertEquals(SceneSave.SCENE_FIELD_KEYS.toSet(), (body(Tab.SCENE)!!["fields"] as Map<*, *>).keys)
    }

    @Test fun `a cleared field is sent as an empty string`() {
        form("image.prompt" to "")
        assertEquals(mapOf("image.prompt" to ""), body(Tab.UNIT)!!["fields"])
    }

    @Test fun `the Chapter tab sends the title only, a blank title is not sent`() {
        form("chapter_title" to " Глава 1 ", "style" to "ink")
        assertEquals(mapOf("fields" to emptyMap<String, String>(), "title" to "Глава 1"), body(Tab.CHAPTER))
        form("chapter_title" to "  ")
        assertNull(body(Tab.CHAPTER))
    }

    @Test fun `unit fields without a unit id are refused, not written into the scene`() {
        form("text" to "x")
        assertThrows(IllegalArgumentException::class.java) { body(Tab.UNIT, null) }
    }

    @Test fun `an untouched field follows a newer server value and is not sent`() {
        form()
        assertEquals("С сервера", seedField(values, base, "full_text", "С сервера"))
        assertNull(body(Tab.AUDIO))
    }

    @Test fun `a typed value survives a reload and is still sent`() {
        form("text" to "набрано")
        assertEquals("набрано", seedField(values, base, "text", "С сервера"))
        assertEquals(mapOf("text" to "набрано"), body(Tab.UNIT)!!["fields"])
    }
}
