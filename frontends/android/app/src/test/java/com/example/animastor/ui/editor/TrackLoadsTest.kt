package com.example.animastor.ui.editor

import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The audio track is read per scene or page, not per unit. Web twin: pages/EditPage.track.test.tsx. */
class TrackLoadsTest {
    private fun scene(vararg units: String) = Scene(scene_id = "sc-1", units = units.map { SceneUnit(id = it) })
    private fun key(sceneId: String = "sc-1", scene: Scene? = scene("iu0", "iu1"), audio: Boolean = false, build: String = "b") =
        TrackLoads.keyOf("b1", build, "ch-0", sceneId, scene, audio)

    @Test fun `another unit of the same scene reads nothing, another scene does`() {
        val t = TrackLoads()
        val first = t.begin(key())
        assertNotNull(first)
        assertNull("the same scene, still loading or loaded", t.begin(key()))
        assertTrue(t.holds(key()) && t.isCurrent(first!!))
        val second = t.begin(key("sc-2"))
        assertNotNull(second)
        assertFalse("a late answer of the scene left behind", t.isCurrent(first!!))
        assertFalse(t.holds(key()))
        assertNotNull("and back", t.begin(key()))
    }

    @Test fun `the key follows the units, the narration of a page and the build`() {
        val all = listOf(key(), key(scene = scene("iu0")), key(build = "b2"), key("pg", null), key("pg", null, audio = true))
        assertEquals(all.size, all.toSet().size)
        val text = scene("iu0", "iu1").let { s -> s.copy(units = s.units!!.map { it.copy(text = "новый") }) }
        assertEquals("a saved text changes nothing", key(), key(scene = text))
    }

    @Test fun `a failed read and a finished generation are read again`() {
        val t = TrackLoads()
        val first = t.begin(key())!!
        t.failed(first)
        val second = t.begin(key())!!
        assertNotEquals(first, second)
        t.failed(first) // an old failure does not touch the read in progress
        assertNull(t.begin(key()))
        t.stale()
        assertNotNull(t.begin(key()))
        t.reset()
        assertFalse(t.isCurrent(second + 1) || t.holds(key()) || t.holds(null))
    }
}
