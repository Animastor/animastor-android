package com.example.animastor.ui

import com.example.animastor.repository.BookData
import com.example.animastor.repository.BookMeta
import com.example.animastor.repository.BookPage
import com.example.animastor.repository.BookPart
import com.example.animastor.repository.BookStructure
import com.example.animastor.repository.Chapter
import com.example.animastor.repository.PageAudio
import com.example.animastor.repository.PlaybackOrderItem
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as web `features/editor/editorTape.test.ts`. */
class EditorTapeTest {

    private fun page(id: String, chapter: String?, label: String, kind: String? = null) = PlaybackOrderItem(
        kind = "page", page_id = id, page_kind = kind, chapter_id = chapter, gen_chapter_id = "_pages", gen_scene_id = id, label = label
    )

    private fun scene(ch: String, sc: String) = PlaybackOrderItem(
        kind = "scene", scene_id = sc, chapter_id = ch, gen_chapter_id = ch, gen_scene_id = sc, label = "Сцена 1"
    )

    private fun units(n: Int) = List(n) { SceneUnit(id = "iu000$it", type = "narration") }

    private fun book(cover: Boolean = true) = BookData(
        // The array order is deliberately NOT the reading order.
        chapters = listOf(
            Chapter(chapter_id = "ch-2", scenes = listOf(Scene(scene_id = "sc-4", units = units(1)))),
            Chapter(
                chapter_id = "ch-1",
                scenes = listOf(Scene(scene_id = "sc-2", units = units(2)), Scene(scene_id = "sc-3"))
            ),
            Chapter(chapter_id = "ch-0", scenes = listOf(Scene(scene_id = "sc-1", units = units(2))))
        ),
        playback_order = listOfNotNull(
            page("pg-cover", null, "Обложка").takeIf { cover },
            page("pg-pro", "ch-0", "Титул: Пролог"),
            scene("ch-0", "sc-1"),
            page("pg-part", "ch-1", "Титул: ЧАСТЬ ПЕРВАЯ"),
            page("pg-epi", "ch-1", "Эпиграф: ЧАСТЬ ПЕРВАЯ"),
            page("pg-ch1", "ch-1", "Титул: Глава первая"),
            scene("ch-1", "sc-2"),
            scene("ch-1", "sc-3"),
            scene("ch-2", "sc-4")
        )
    )

    private val full = listOf(
        "_pages:pg-cover:0",
        "_pages:pg-pro:0", "ch-0:sc-1:0", "ch-0:sc-1:1",
        "_pages:pg-part:0", "_pages:pg-epi:0", "_pages:pg-ch1:0",
        "ch-1:sc-2:0", "ch-1:sc-2:1", "ch-1:sc-3:0", "ch-2:sc-4:0"
    )

    @Test fun `cover first, part pages before the first chapter of the part, chapter title before its scenes`() {
        assertEquals(full, buildEditorTape(book()).map { it.key })
    }

    @Test fun `a book without a cover starts with the next element`() {
        assertEquals(full.drop(1), buildEditorTape(book(cover = false)).map { it.key })
    }

    @Test fun `a page is one element with the server label and its chapter`() {
        val tape = buildEditorTape(book())
        assertEquals(TapeItem.Page("_pages", "pg-cover", null, "Обложка"), tape[0])
        assertEquals(TapeItem.Page("_pages", "pg-ch1", "ch-1", "Титул: Глава первая"), tape[6])
        assertNull((tape[9] as TapeItem.Unit).unit) // a scene without units is not skipped
    }

    @Test fun `a page carries its kind and text — the card badge and the paper`() {
        val tape = buildEditorTape(
            book().copy(
                book = BookMeta(
                    cover = BookPage(page_id = "pg-cover", kind = "cover", text = "Повесть\nИван Петров"),
                    structure = BookStructure(
                        parts = listOf(BookPart(title_page = BookPage(page_id = "pg-part", kind = "part_title", text = "ЧАСТЬ ПЕРВАЯ")))
                    )
                ),
                playback_order = listOf(
                    page("pg-cover", null, "Обложка", "cover"),
                    page("pg-part", "ch-1", "Титул: ЧАСТЬ ПЕРВАЯ", "part_title"),
                    page("pg-notes", "ch-1", "Страница", "notes")
                )
            )
        )
        val cover = tape[0] as TapeItem.Page
        assertEquals("cover", cover.pageKind)
        assertEquals("Повесть\nИван Петров", cover.text)
        val part = tape[1] as TapeItem.Page
        assertEquals("part_title", part.pageKind)
        assertEquals("ЧАСТЬ ПЕРВАЯ", part.text)
        // An unknown kind is kept as is; a page with no text in the book has nothing on paper.
        assertEquals("notes", (tape[2] as TapeItem.Page).pageKind)
        assertNull((tape[2] as TapeItem.Page).text)
    }

    @Test fun `no book or no playback_order gives an empty tape`() {
        assertTrue(buildEditorTape(null).isEmpty())
        assertTrue(buildEditorTape(book().copy(playback_order = null)).isEmpty())
    }

    @Test fun `navigation crosses page and scene in both directions`() {
        val tape = buildEditorTape(book())
        fun step(ch: String, sc: String, unit: Int, delta: Int) =
            tape[tape.indexOfPosition(ch, sc, unit) + delta].key
        assertEquals("ch-0:sc-1:0", step("_pages", "pg-pro", 0, 1))
        assertEquals("_pages:pg-pro:0", step("ch-0", "sc-1", 0, -1))
        assertEquals("_pages:pg-part:0", step("ch-0", "sc-1", 1, 1))
        assertEquals("ch-0:sc-1:1", step("_pages", "pg-part", 0, -1))
    }

    @Test fun `a unit past the end is the last one, an unknown element is -1`() {
        val tape = buildEditorTape(book())
        assertEquals("ch-1:sc-2:1", tape[tape.indexOfPosition("ch-1", "sc-2", 9)].key)
        assertEquals(-1, tape.indexOfPosition("_pages", "pg-gone", 0))
        assertEquals(-1, tape.indexOfPosition(null, null, 0))
    }

    @Test fun `the untouched page form sends nothing, a comma in the duration is accepted`() {
        val page = BookPage(page_id = "pg-1", text = "Т", audio = PageAudio(voice = "narrator", text = "Т"), hold_seconds = 8.0)
        assertEquals(PageFieldsResult.Ok(emptyMap()), buildPageFields(pageFormOf(page), page))
        assertEquals(PageFieldsResult.Ok(emptyMap()), buildPageFields(pageFormOf(page.copy(audio = null)), page.copy(audio = null)))
        assertEquals(PageFieldsResult.Ok(mapOf("hold_seconds" to 2.5)), buildPageFields(pageFormOf(page).copy(holdSeconds = "2,5"), page))
    }
}
