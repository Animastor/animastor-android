package com.example.animastor.ui.editor

import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.example.animastor.ui.SceneSave
import com.example.animastor.ui.TapeItem
import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorLayoutTest {
    private val book = listOf(EditorPlace.HEROES, EditorPlace.LOCATIONS, EditorPlace.BOOK)

    @Test fun `buttons - a unit has all, a page only the book, a scene without units no unit`() {
        assertEquals(listOf(EditorPlace.UNIT, EditorPlace.SCENE, EditorPlace.AUDIO, EditorPlace.CHAPTER) + book,
            EditorLayout.buttonsOf(TapeItem.Unit("c", "s", SceneUnit(id = "u"), 0)))
        assertEquals(listOf(EditorPlace.SCENE, EditorPlace.AUDIO, EditorPlace.CHAPTER) + book, EditorLayout.buttonsOf(TapeItem.Unit("c", "s", null, 0)))
        assertEquals(book, EditorLayout.buttonsOf(TapeItem.Page("_pages", "p", "c", "Титул")))
        assertEquals(book, EditorLayout.buttonsOf(null))
    }

    @Test fun `quick block and sheet share the draft keys, every field has one place`() {
        val unit = EditorLayout.QUICK_UNIT_FIELDS + EditorLayout.UNIT_SHEET_FIELDS
        assertEquals(SceneSave.UNIT_FIELD_KEYS.toSet(), unit.toSet())
        assertEquals(unit.size, unit.toSet().size)
        val page = EditorLayout.QUICK_PAGE_FIELDS + EditorLayout.PAGE_MORE_FIELDS
        assertEquals(DraftFields.serverFields(draftBook(), "page:pg-cover")!!.keys, page.toSet())
        assertEquals(page.size, page.toSet().size)
        assertEquals(EditorPlace.QUICK, EditorLayout.placeOf("unit:c/s/u", "image.prompt"))
        assertEquals(EditorPlace.UNIT, EditorLayout.placeOf("unit:c/s/u", "text"))
        assertEquals(EditorPlace.AUDIO, EditorLayout.placeOf("scene:c/s", "audio.full_text"))
        assertEquals(EditorPlace.MORE, EditorLayout.placeOf("page:p", "hold"))
    }

    @Test fun `an unknown shot stays as its own option`() {
        assertEquals(7, EditorLayout.shotOptions("wide").size)
        assertEquals("low_angle", EditorLayout.shotOptions("low_angle").last())
    }

    @Test fun `heroes of the frame - the state in the order of the scene, others after, else the scene`() {
        val scene = Scene(participants = listOf("yura", "anna", "ivan"))
        fun ids(state: String?) = EditorLayout.frameHeroIds(SceneUnit(state = state?.let(JsonParser::parseString)), scene)
        assertEquals(listOf("yura", "ivan", "guest"), ids("""{"guest":{},"ivan":{},"yura":"x"}"""))
        for (none in listOf(null, "{}", "[]", "null", "\"x\"")) assertEquals(scene.participants, ids(none))
        assertEquals(emptyList<String>(), EditorLayout.frameHeroIds(null, null))
        assertEquals("u", Gson().fromJson("""{"id":"u","state":[1]}""", SceneUnit::class.java).id)
    }

    @Test fun `swipe - threshold, flick, edge of the tape and of the screen`() {
        fun step(dx: Float, speed: Float = 0f, prev: Boolean = true, next: Boolean = true) = CarouselSwipe.step(dx, speed, 200f, prev, next)
        assertEquals(listOf(0, 1, -1), listOf(step(-49f), step(-50f), step(50f)))
        assertEquals(listOf(1, 0, 0), listOf(step(-30f, -0.5f), step(-29f, -2f), step(-40f, 0.6f)))
        assertEquals(listOf(0, 0), listOf(step(-150f, -1f, next = false), step(150f, 1f, prev = false)))
        assertEquals(listOf(-10f, -40f), listOf(CarouselSwipe.offset(-40f, true, false), CarouselSwipe.offset(-40f, false, true)))
        assertEquals(listOf(false, true, false), listOf(23f, 24f, 337f).map { CarouselSwipe.canStart(it, 360f) })
        assertNull(CarouselSwipe.isSwipe(5f, 5f))
        assertTrue(CarouselSwipe.isSwipe(9f, 3f)!!)
        assertFalse(CarouselSwipe.isSwipe(9f, 12f)!!)
    }
}
