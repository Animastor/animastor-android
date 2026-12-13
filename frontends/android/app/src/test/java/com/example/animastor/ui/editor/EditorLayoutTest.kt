package com.example.animastor.ui.editor

import com.example.animastor.repository.Hero
import com.example.animastor.repository.HeroImageRef
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.example.animastor.ui.SceneSave
import com.example.animastor.ui.TapeItem
import com.example.animastor.ui.heroes.HeroCardLogic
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

    @Test fun `wide - only a tablet in landscape, and only when the column has room`() {
        assertTrue(EditorLayout.isWide(1280, 800, 800))
        assertTrue(EditorLayout.isWide(960, 600, 600))
        assertFalse("portrait", EditorLayout.isWide(800, 1280, 800))
        assertFalse("a phone in landscape", EditorLayout.isWide(915, 411, 411))
        assertFalse("a nearly square window", EditorLayout.isWide(660, 620, 620))
        assertEquals(420, EditorLayout.inspectorWidth(960))
        assertEquals(486, EditorLayout.inspectorWidth(1280))
    }

    @Test fun `inspector - the unit by default, the choice while there is such a button, more of a page`() {
        val unit = TapeItem.Unit("c", "s", SceneUnit(id = "u"), 0)
        val empty = TapeItem.Unit("c", "s", null, 0)
        val page = TapeItem.Page("_pages", "p", "c", "Титул")
        assertEquals(EditorPlace.UNIT, EditorLayout.inspected(unit, null))
        assertEquals(EditorPlace.AUDIO, EditorLayout.inspected(unit, EditorPlace.AUDIO))
        assertEquals(EditorPlace.MORE, EditorLayout.inspected(page, EditorPlace.AUDIO))
        assertEquals(EditorPlace.SCENE, EditorLayout.inspected(empty, EditorPlace.UNIT))
        assertEquals(EditorPlace.CHAPTER, EditorLayout.inspected(empty, EditorPlace.CHAPTER))
        assertNull(EditorLayout.inspected(null, EditorPlace.UNIT))
    }

    @Test fun `expanded row - the name and the field, nothing to close`() {
        assertEquals(emptySet<EditorLayout.RowPart>(), EditorLayout.rowParts(open = true, marked = true, limited = true, expanded = true))
    }

    @Test fun `grid of the heroes - as many as fit`() {
        fun columns(window: Int) = com.example.animastor.ui.heroes.HeroGrid.columnsOf(window - 24f)
        assertEquals(listOf(2, 2, 2, 3, 5, 6, 8), listOf(320, 360, 411, 480, 800, 960, 1280).map(::columns))
        assertEquals(1, com.example.animastor.ui.heroes.HeroGrid.columnsOf(0f))
    }

    @Test fun `quick block and sheet share the draft keys, every field has one place`() {
        val unit = EditorLayout.QUICK_UNIT_FIELDS + EditorLayout.UNIT_SHEET_FIELDS
        assertEquals(SceneSave.UNIT_FIELD_KEYS.toSet(), unit.toSet())
        assertEquals(unit.size, unit.toSet().size)
        val page = EditorLayout.QUICK_PAGE_FIELDS + EditorLayout.PAGE_MORE_FIELDS
        assertEquals(DraftFields.serverFields(draftBook(), "page:pg-cover")!!.keys, page.toSet())
        assertEquals(page.size, page.toSet().size)
        assertEquals(EditorPlace.QUICK, EditorLayout.placeOf("unit:c/s/u", "image.prompt"))
        assertEquals(EditorPlace.QUICK, EditorLayout.placeOf("unit:c/s/u", "text"))
        assertEquals(EditorPlace.AUDIO, EditorLayout.placeOf("scene:c/s", "audio.full_text"))
        assertEquals(EditorPlace.MORE, EditorLayout.placeOf("page:p", "hold"))
    }

    @Test fun `unit - the text first, the negative inside the prompt, only the audio in the sheet`() {
        assertEquals(listOf("text", "image.prompt", "video.action", "image.shot"), EditorLayout.quickUnitRows())
        assertEquals(listOf("text", "image.prompt", "image.negative", "video.action", "image.shot"), EditorLayout.QUICK_UNIT_FIELDS)
        assertEquals(listOf("audio.speaker", "audio.text"), EditorLayout.UNIT_SHEET_FIELDS)
        assertEquals(EditorPlace.QUICK, EditorLayout.placeOf("unit:c/s/u", "image.negative"))
        assertEquals("the jump opens the row of the prompt", "image.prompt", EditorLayout.QUICK_ROW_OF["image.negative"])
        for (field in EditorLayout.QUICK_ROW_OF.values) assertTrue(field in EditorLayout.quickUnitRows())
        for (field in EditorLayout.UNIT_SHEET_FIELDS) assertEquals(EditorPlace.UNIT, EditorLayout.placeOf("unit:c/s/u", field))
        assertEquals(listOf(true, false, false), listOf("blur", "", " \n").map(EditorLayout::hasNegativeMark))
    }

    @Test fun `chip - the portrait of the card, the monogram only without a picture`() {
        fun shown(vararg refs: HeroImageRef): String? {
            val hero = Hero(id = "yura", image_refs = refs.toList())
            return hero.image_refs?.getOrNull(HeroModel.portraitIndex(hero)).let { HeroCardLogic.shownSha(it, it?.state) }
        }
        assertEquals("b", shown(HeroImageRef(sha256 = "a", kind = "other"), HeroImageRef(sha256 = "b", kind = "portrait", state = "ok")))
        assertEquals("a", shown(HeroImageRef(sha256 = "a", kind = "portrait", state = "outdated")))
        for (state in listOf("missing", "mismatch")) assertNull(shown(HeroImageRef(sha256 = "a", kind = "portrait", state = state)))
        assertNull(shown())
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

    @Test fun `chips - the narrator is never shown, neither from the state nor from the scene`() {
        val heroes = listOf(Hero(id = "narrator", role = "narrator"), Hero(id = "yura"), Hero(id = "storyteller", role = "narrator"))
        val scene = Scene(participants = listOf("narrator", "yura", "storyteller"))
        fun chips(state: String?, book: List<Hero> = heroes) = EditorLayout.chipHeroIds(SceneUnit(state = state?.let(JsonParser::parseString)), scene, book)
        assertEquals(listOf("yura"), chips(null))
        assertEquals(listOf("yura"), chips("""{"narrator":"a","yura":"b","storyteller":"c"}"""))
        assertEquals("the frame of the server, not the whole scene", emptyList<String>(), chips("""{"narrator":"a"}"""))
        assertEquals("no narrator.json: the id is enough", listOf("yura", "storyteller"), chips(null, emptyList()))
    }

    @Test fun `an opened row has only its name, field and «Готово», the notice is one short line`() {
        for (marked in listOf(true, false)) for (limited in listOf(true, false))
            assertEquals(setOf(EditorLayout.RowPart.DONE), EditorLayout.rowParts(open = true, marked = marked, limited = limited))
        assertEquals(EditorLayout.RowPart.values().toSet() - EditorLayout.RowPart.DONE, EditorLayout.rowParts(open = false, marked = true, limited = true))
        assertEquals(setOf(EditorLayout.RowPart.PREVIEW), EditorLayout.rowParts(open = false, marked = false, limited = false))
        assertEquals(listOf("full_text_manual_short", "full_text_save_first"), listOf(false, true).map(EditorLayout::noticeText))
    }

    @Test fun `a closed row shows two lines, the text of a unit three`() {
        val unit = Targets.unit("ch-0", "sc-1", "iu0000")
        assertEquals(listOf(3, 2, 2, 2), EditorLayout.quickUnitRows().map { EditorLayout.previewLines(unit, it) })
        assertEquals("the text of a page is not the text of a unit", 2, EditorLayout.previewLines(Targets.page("pg-cover"), "text"))
    }

    @Test fun `the sheet «Модуль» of a unit without an id says so, in both languages`() {
        assertEquals(null, EditorLayout.unitSheetNote("iu0000"))
        for (id in listOf(null, "")) assertEquals("edit_unit_no_id", EditorLayout.unitSheetNote(id))
        fun text(dir: String) = Regex("name=\"edit_unit_no_id\">([^<]+)<").find(java.io.File("src/main/res/$dir/strings.xml").readText())?.groupValues?.get(1)
        assertEquals("У модуля нет id, поля недоступны", text("values-ru"))
        assertTrue(text("values").orEmpty().isNotBlank())
    }

    @Test fun `the preview is cut without double punctuation`() {
        fun cut(text: String, n: Int) = EditorLayout.cutPreview(text) { it.length <= n }
        assertEquals("Никого.", cut("Никого.", 7))
        assertEquals("Никого…", cut("Никого. Тихо.", 8))
        assertEquals("Никого…", cut("Никого.\nТихо.", 8))
        for (end in listOf(",", "!", "?!", "…", " —", ":", "...")) assertEquals("Фонарь…", cut("Фонарь$end и снег идёт", 7 + end.length))
        assertEquals("Фон…", cut("Фонарь", 4))
        assertEquals("…", EditorLayout.cutPreview("Фонарь") { false })
        assertEquals("a surrogate pair is not split", "а…", cut("а\uD83D\uDE00бв", 3))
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

    @Test fun `carousel sizes - the proportions of the picture, never higher than the limit`() {
        val phone = CarouselSizes.of(395f, 320f, listOf(9f / 16, 16f / 9, null))
        for (i in 0..1) assertEquals(listOf(9f / 16, 16f / 9)[i], phone[i].height / phone[i].width, 0.001f)
        assertEquals(140f, phone[2].height, 0.1f)
        assertTrue("the current one is larger", phone[1].width > phone[2].width)
        assertTrue(phone.sumOf { it.width.toDouble() } + 2 * CarouselSizes.GAP <= 395)
        // A tall picture on a tablet and a low window: the limit narrows the card instead of cropping.
        for (row in listOf(395f, 784f)) {
            val c = CarouselSizes.of(row, 150f, listOf(16f / 9, 16f / 9, 16f / 9))
            for (size in c) { assertTrue(size.height <= 150.01f); assertEquals(16f / 9, size.height / size.width, 0.001f) }
        }
    }

    @Test fun `unsaved marks - this unit, scene and chapter, and the whole book`() {
        fun e(vararg keys: Pair<String, String>): DraftEntries = keys.associate { (k, f) -> k to mapOf(f to DraftEntry("", "x")) }
        val here = TapeItem.Unit("ch", "sc", SceneUnit(id = "iu"), 0)
        assertEquals(setOf(EditorPlace.UNIT, EditorPlace.AUDIO, EditorPlace.CHAPTER, EditorPlace.HEROES), EditorLayout.unsavedPlaces(
            e(Targets.unit("ch", "sc", "iu") to "audio.text", Targets.scene("ch", "sc") to "audio.voice", Targets.chapter("ch") to "title", Targets.hero("yura") to "name"), here))
        assertEquals(setOf(EditorPlace.BOOK, EditorPlace.LOCATIONS), EditorLayout.unsavedPlaces(
            e(Targets.unit("ch", "sc", "other") to "text", Targets.scene("ch", "s2") to "type", Targets.BOOK to "title", Targets.location("park") to "name"), here))
    }

    @Test fun `neighbour after a delete`() {
        val was = listOf("a", "b", "c")
        assertEquals(1, EditorLayout.neighbour(listOf("a", "c"), "b", was)) // what took its place
        assertEquals(1, EditorLayout.neighbour(listOf("a", "b"), "c", was)) // the last one
        assertEquals(2, EditorLayout.neighbour(was, "c", was))
        assertEquals(0, EditorLayout.neighbour(emptyList(), "c", was))
    }

    @Test fun `rebuild of the voice text waits for unsaved texts of its scene only`() {
        fun e(key: String, field: String): DraftEntries = mapOf(key to mapOf(field to DraftEntry("", "x")))
        fun unsaved(entries: DraftEntries) = DraftFields.hasUnsavedVoiceText(entries, "ch", "sc")
        assertTrue(unsaved(e(Targets.unit("ch", "sc", "iu"), "text")))
        assertTrue(unsaved(e(Targets.scene("ch", "sc"), "audio.full_text")))
        assertFalse(unsaved(e(Targets.unit("ch", "sc", "iu"), "image.prompt")))
        assertFalse(unsaved(e(Targets.unit("ch", "s2", "iu"), "text")))
    }

    @Test fun `the sign of the draft - four states`() {
        val failed = SaveReport(network = true, total = 1)
        assertEquals(DraftSign.BUSY, draftSign(1, true, failed))
        assertEquals(DraftSign.ERROR, draftSign(1, false, failed))
        assertEquals(DraftSign.DIRTY, draftSign(1, false, null))
        assertEquals(DraftSign.SAVED, draftSign(0, false, failed))
    }
}
