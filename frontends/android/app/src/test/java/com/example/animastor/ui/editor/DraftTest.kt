package com.example.animastor.ui.editor

import com.example.animastor.repository.BookData
import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.HeroDirtyScene
import com.example.animastor.repository.HeroFixtures
import com.example.animastor.repository.HeroMutationResult
import com.example.animastor.repository.LookPatch
import com.example.animastor.ui.heroes.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SCENE = "scene:ch-0/sc-1"
private const val UNIT = "unit:ch-0/sc-1/iu0000"
private const val URL = "scene/ch-0/sc-1"

/** The same cases as web `features/editor/draft.test.tsx` (the screens of it — DraftViews — are not JVM). */
class DraftTest {
    private val storage = MemoryDraftStorage()
    private val api = FakeDraftApi()
    private val store = DraftStore(storage)
    private val savedBooks = mutableListOf<String>()
    private val saver = DraftSaver(store, api, CoroutineScope(Dispatchers.Unconfined)) { savedBooks += it }

    @Before fun setUp() {
        store.activate("b1")
        store.reconcile(api.book)
    }

    private fun refuse(status: Int, error: String) = HeroApiError(status, error, error, error, null)
    private fun save(only: String? = null) = runBlocking { saver.save(only) }
    private fun reload() { store.activate(""); store.activate("b1") }
    private fun scene(body: Map<String, String>) = URL to mapOf("fields" to body)
    private fun unit(vararg f: Pair<String, String>) = URL to mapOf("unit_id" to "iu0000", "fields" to mapOf(*f))

    // ── Request bodies ───────────────────────────────────────────────────

    @Test fun `one request per target, changed fields only, in the order of §6_2, then one GET`() {
        store.setField("hero:yura", "clothes", "grey coat", HeroFixtures.yura.passport!!.clothes!!)
        store.setField("location:park", "description", "", "Аллеи")
        store.setField("page:pg-pro", "noAudio", "1", "")
        store.setField(SCENE, "audio.full_text", "новый", "старый")
        store.setField(SCENE, "env.time", "night", "")
        store.setField(UNIT, "text", "Другой", "text 0")
        store.setField("chapter:ch-0", "title", "Начало", "")
        store.setField("book", "author", "", "Иван Петров")
        val r = save()
        assertEquals(listOf(
            "metadata" to mapOf("author" to null),
            URL to mapOf("fields" to emptyMap<String, String>(), "title" to "Начало"),
            unit("text" to "Другой"),
            scene(mapOf("audio.full_text" to "новый", "env.time" to "night")),
            "pages/pg-pro" to mapOf("audio" to null),
            "locations/park" to mapOf("description" to ""),
            "heroes/yura" to mapOf("fields" to mapOf("passport.clothes" to "grey coat"), "if_rev" to HeroFixtures.yura.rev),
            "GET" to "b1",
        ), api.calls)
        assertEquals(listOf(7, 7, 0), listOf(r.saved, r.total, store.count))
        assertEquals(listOf("b1"), savedBooks)
        assertNull("nothing to say after a clean save", saver.report.value)
    }

    @Test fun `nothing changed, or typed back to the start - no requests`() {
        store.setField(UNIT, "text", "Другой", "text 0")
        store.setField(UNIT, "text", "text 0", "text 0")
        assertEquals(emptyMap<String, Any>(), store.entries)
        save()
        assertEquals(emptyList<Any>(), api.calls)
    }

    @Test fun `a bad field is held back, the others go`() {
        store.promptLimit = 5
        store.setField(UNIT, "text", "Другой", "text 0")
        store.setField(UNIT, "video.action", "123456", "")
        store.setField("page:pg-cover", "hold", "601", "")
        store.setField("chapter:ch-0", "title", " ", "")
        store.setField("hero:yura", "videoTokens", "a, b, c, d, e", "")
        val r = save()
        assertEquals(listOf("chapter:ch-0|title", "$UNIT|video.action", "page:pg-cover|hold", "hero:yura|videoTokens"), r.issues.map { "${it.key}|${it.field}" })
        assertEquals(UiText.Key("draft_prompt_too_long", listOf(6, 5)), r.issues[1].message)
        assertEquals(listOf(unit("text" to "Другой")), api.sent)
        assertEquals(listOf(1, 1, 4), listOf(r.saved, r.total, store.count))
        assertEquals(r, saver.report.value)
    }

    @Test fun `the stale scenes of a hero and of a page are reported`() {
        api.dirtyPage = 2
        api.heroResult = HeroMutationResult(dirty_scenes = listOf(HeroDirtyScene("a", "b", dirty_layers = listOf("image"))))
        store.setField("hero:yura", "clothes", "grey coat", "")
        store.setField("page:pg-pro", "text", "X", "Титул: Пролог")
        val r = save()
        assertEquals(listOf(UiText.Key("page_saved_dirty", listOf(2)), UiText.Key("hero_dirty_scenes", listOf(1, "image"))), r.notices)
        assertEquals(r, saver.report.value)
    }

    @Test fun `a look block without a hero id asks for it, then goes as look_patch, a cleared field as an empty string`() {
        store.setField(SCENE, "look_patch.?1.appearance", " wet hair ", "")
        assertEquals(UiText.Key("draft_look_patch_no_hero"), save().issues.single().message)
        store.setField(SCENE, "look_patch.?1.appearance", "", "")
        store.setField(SCENE, "look_patch.yura.appearance", " wet hair ", "")
        save()
        assertEquals(listOf(scene(mapOf("look_patch.yura.appearance" to "wet hair"))), api.sent)
        api.calls.clear()
        api.book = api.book.copy(chapters = api.book.chapters!!.map { ch -> ch.copy(scenes = ch.scenes!!.map { it.copy(look_patch = mapOf("yura" to LookPatch(appearance = "wet hair"))) }) })
        store.reconcile(api.book)
        store.setField(SCENE, "look_patch.yura.appearance", "", "wet hair")
        save()
        assertEquals(listOf(scene(mapOf("look_patch.yura.appearance" to ""))), api.sent)
    }

    @Test fun `a chapter without scenes has no route for its name`() {
        api.book = api.book.copy(chapters = api.book.chapters!!.map { it.copy(scenes = emptyList()) })
        store.reconcile(api.book)
        store.setField("chapter:ch-0", "title", "Начало", "")
        val r = save()
        assertEquals(listOf(SaveFailure("chapter:ch-0", UiText.Key("draft_chapter_no_scene"))), r.failures)
        assertFalse(r.network)
    }

    // ── Failures ─────────────────────────────────────────────────────────

    private fun edit() {
        store.setField("book", "title", "Новая", "Повесть")
        store.setField(UNIT, "text", "Другой", "text 0")
        store.setField("location:park", "name", "Сад", "Парк")
    }

    @Test fun `a refused target keeps its edits, the others are saved, the next Save sends only the rest`() {
        edit()
        api.onPatch = { if (it == URL) throw refuse(500, "boom") }
        api.onBook = { api.book = draftBook(title = "Новая", parkName = "Сад") }
        val r = save()
        assertEquals(listOf(2, 3, false), listOf(r.saved, r.total, r.network))
        assertEquals(listOf(SaveFailure(UNIT, UiText.Raw("boom"))), r.failures)
        assertEquals(mapOf(UNIT to mapOf("text" to DraftEntry("Другой", "text 0"))), store.entries)
        api.calls.clear(); api.onPatch = null
        save()
        assertEquals(listOf(unit("text" to "Другой")), api.sent)
    }

    @Test fun `a network failure stops the rest, the next Save re-reads the book and does not repeat what was applied`() {
        edit()
        // the server applied the request, the answer was lost
        api.onPatch = { if (it == URL) { api.book = draftBook(title = "Новая", unitText = "Другой"); throw OFFLINE } }
        val r = save()
        assertEquals(listOf(1, 3, true), listOf(r.saved, r.total, r.network))
        assertEquals(2, api.sent.size)
        assertEquals(listOf(UNIT, "location:park"), store.entries.keys.toList())
        api.calls.clear(); api.onPatch = null
        save()
        assertEquals(listOf("GET" to "b1", "locations/park" to mapOf("name" to "Сад"), "GET" to "b1"), api.calls)
    }

    @Test fun `no network before the first request - nothing is sent, nothing is lost`() {
        edit()
        store.markBookStale()
        api.onBook = { throw OFFLINE }
        val r = save()
        assertTrue(r.network)
        assertEquals(listOf(0, 3), listOf(api.sent.size, store.count))
    }

    @Test fun `a failed re-read is not a failed Save - the saved text stays on screen`() {
        store.setField(UNIT, "text", "Другой", "text 0")
        api.onBook = { throw OFFLINE }
        val r = save()
        assertEquals(listOf(1, false, 0), listOf(r.saved, r.network, store.count))
        assertEquals("Другой", store.fieldValue(UNIT, "text", "text 0"))
        assertEquals("Другой", store.formOf(UNIT, mapOf("text" to "text 0"))["text"])
    }

    // ── Typing while the request runs ────────────────────────────────────

    @Test fun `what is typed during the request stays unsaved, on top of the sent value`() {
        store.setField(UNIT, "text", "раз", "text 0")
        api.onPatch = {
            store.setField(UNIT, "text", "раз два", "text 0"); store.setField(UNIT, "audio.text", "ещё", "")
            api.book = draftBook(unitText = "раз")
        }
        save()
        assertEquals(mapOf(UNIT to mapOf("text" to DraftEntry("раз два", "раз"), "audio.text" to DraftEntry("ещё", ""))), store.entries)
    }

    @Test fun `typed back to the old value during the request is a change again, after a failure there is nothing to save`() {
        store.setField(UNIT, "text", "раз", "text 0")
        api.onPatch = { store.setField(UNIT, "text", "text 0", "text 0"); api.book = draftBook(unitText = "раз") }
        save()
        assertEquals(mapOf(UNIT to mapOf("text" to DraftEntry("text 0", "раз"))), store.entries)

        store.clear(); store.reconcile(api.book)
        store.setField(UNIT, "text", "три", "раз")
        api.onPatch = { store.setField(UNIT, "text", "раз", "раз"); throw refuse(500, "x") }
        save()
        assertEquals(0, store.count)
    }

    @Test fun `a value the server normalised is not a conflict`() {
        store.setField("hero:yura", "clothes", "coat ", HeroFixtures.yura.passport!!.clothes!!)
        api.onPatch = {
            store.setField("hero:yura", "clothes", "coat  x", "")
            api.book = draftBook(heroes = "[${HeroFixtures.yuraJson.replace("worn brown leather jacket", "coat")}]")
        }
        save()
        assertEquals(DraftEntry("coat  x", "coat"), store.entryOf("hero:yura", "clothes"))
    }

    @Test fun `a second Save joins the running one`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        store.setField(UNIT, "text", "раз", "text 0")
        api.onPatch = { gate.await() }
        val first = async(Dispatchers.Unconfined) { saver.save() }
        assertTrue(saver.saving.value)
        val second = async(Dispatchers.Unconfined) { saver.save() }
        gate.complete(Unit)
        assertEquals(first.await(), second.await())
        assertFalse(saver.saving.value)
        assertEquals(1, api.sent.size)
    }

    @Test fun `the book was closed during the request - the stored draft of that book is settled`() {
        store.setField(UNIT, "text", "раз", "text 0")
        store.setField(UNIT, "audio.text", "ещё", "")
        api.onPatch = { store.activate("b2") }
        save()
        assertEquals("b2", store.bookId)
        assertEquals(0, store.count)
        store.activate("b1")
        assertEquals(0, store.count)
    }

    // ── Storage ──────────────────────────────────────────────────────────

    @Test fun `the draft comes back by book_id and is compared with the server`() {
        store.setField(UNIT, "text", "моё", "text 0")
        store.setField("location:park", "name", "Сад", "Парк")
        store.setField("book", "title", "Новая", "Повесть")
        store.activate("b2")
        assertEquals(0, store.count)
        reload()
        assertEquals(3, store.count)
        // the location was changed elsewhere, the title already has the same edit
        store.reconcile(draftBook(title = "Новая", parkName = "Лес"))
        assertEquals(mapOf(
            UNIT to mapOf("text" to DraftEntry("моё", "text 0")),
            "location:park" to mapOf("name" to DraftEntry("Сад", "Парк", "Лес")),
        ), store.entries)
    }

    @Test fun `a saved or discarded draft is gone after a reload`() {
        store.setField(UNIT, "text", "моё", "text 0")
        save(); reload()
        assertEquals(0, store.count)
        store.setField(UNIT, "text", "ещё", "text 0")
        store.clear(); reload()
        assertEquals(0, store.count)
        assertTrue(storage.files.isEmpty())
    }

    @Test fun `the draft of a deleted book is forgotten`() {
        store.setField(UNIT, "text", "моё", "text 0")
        store.activate("b2")
        store.forget("b1")
        store.activate("b1")
        assertEquals(0, store.count)
    }

    // ── Conflicts ────────────────────────────────────────────────────────

    private fun changedOnServer(text: String = "чужое") { api.book = draftBook(unitText = text); store.reconcile(api.book) }

    @Test fun `a field changed on both sides - nothing is sent until the choice, «Оставить моё» sends mine`() {
        store.setField(UNIT, "text", "моё", "text 0")
        changedOnServer()
        assertEquals("чужое", store.entryOf(UNIT, "text")!!.server)
        assertEquals(listOf(DraftIssue(UNIT, "text", UiText.Key("draft_conflict_choose"))), save().issues)
        assertEquals(emptyList<Any>(), api.calls)
        store.keepMine(UNIT, "text")
        assertEquals(DraftEntry("моё", "чужое"), store.entryOf(UNIT, "text"))
        save()
        assertEquals(listOf(unit("text" to "моё")), api.sent)
    }

    @Test fun `«Взять с сервера» drops the edit, typing the server value does the same, an untouched field follows the server`() {
        store.setField(UNIT, "text", "моё", "text 0")
        changedOnServer()
        store.takeServer(UNIT, "text")
        assertEquals(0, store.count)
        assertEquals("чужое", store.fieldValue(UNIT, "text", "чужое"))
        store.setField(UNIT, "text", "моё", "чужое")
        changedOnServer("третье")
        store.setField(UNIT, "text", "третье", "третье")
        assertEquals(0, store.count)
    }

    private fun heroChangedElsewhere() {
        store.setField("hero:yura", "name", "Юрий Петрович", "Юра")
        store.setField(UNIT, "text", "моё", "text 0")
        api.onPatch = { if (it.startsWith("heroes/")) throw refuse(409, "rev_conflict") }
        api.onBook = {
            api.book = draftBook(unitText = "моё", heroes = "[${HeroFixtures.yuraJson.replace("0123456789abcdef", "r-new").replace("protagonist", "другая роль")}]")
        }
        val r = save()
        assertEquals(listOf(1, 2), listOf(r.saved, r.total))
        assertEquals(listOf(SaveFailure("hero:yura", UiText.Key("hero_rev_conflict"))), r.failures)
        assertEquals(setOf("hero:yura"), store.revConflicts)
        assertEquals("Юрий Петрович", store.entryOf("hero:yura", "name")?.value)
        api.calls.clear(); api.onPatch = null
    }

    @Test fun `hero 409 rev_conflict - the edits stay, «Оставить моё» repeats with the fresh rev`() {
        heroChangedElsewhere()
        assertEquals("hero:yura", save().issues[0].key) // not silently repeated
        assertEquals(emptyList<Any>(), api.calls)
        store.keepMine("hero:yura")
        save("hero:yura")
        assertEquals(listOf("heroes/yura" to mapOf("fields" to mapOf("name" to "Юрий Петрович"), "if_rev" to "r-new")), api.sent)
        assertEquals(0, store.count)
    }

    @Test fun `hero 409 rev_conflict - «Взять с сервера» drops the edits of the hero`() {
        heroChangedElsewhere()
        store.takeServer("hero:yura")
        assertEquals(listOf(0, 0, 0), listOf(store.count, store.revConflicts.size, api.calls.size))
    }

    // ── rev of a scene, a page and a location (§6.3, задача 13в) ─────────

    private val page = "page:pg-pro"
    private val park = "location:park"
    private fun guarded(fields: Map<String, Any?>, rev: Int) = mapOf("fields" to fields, "if_rev" to rev)

    private fun withRevs(scene: Int = 4, page: Int = 2, park: Int = 0) {
        api.book = draftBook().withRevs(scene, page, park)
        store.reconcile(api.book)
    }

    @Test fun `every guarded target sends its rev, the second request of a scene - the rev of the first answer`() {
        withRevs()
        api.newRevs += mapOf(SCENE to 5, page to 3, park to 1)
        store.setField("book", "author", "X")
        store.setField("chapter:ch-0", "title", "Начало")
        store.setField(UNIT, "text", "Другой")
        store.setField(SCENE, "env.time", "night")
        store.setField(page, "noAudio", "1")
        store.setField(park, "name", "Сад")
        assertEquals(6, save().saved)
        assertEquals(listOf(
            "metadata" to mapOf("author" to "X"),
            URL to mapOf("fields" to emptyMap<String, String>(), "title" to "Начало"),
            URL to mapOf("unit_id" to "iu0000", "fields" to mapOf("text" to "Другой"), "if_rev" to 4),
            URL to guarded(mapOf("env.time" to "night"), 5),
            "pages/pg-pro" to guarded(mapOf("audio" to null), 2),
            "locations/park" to guarded(mapOf("name" to "Сад"), 0),
        ), api.sent)
    }

    @Test fun `the next save starts from the rev of the answer, even when an older book came late`() {
        withRevs()
        api.newRevs[SCENE] = 5
        store.setField(UNIT, "text", "раз")
        save() // the re-read answers a book read before the save
        store.setField(UNIT, "text", "два")
        api.calls.clear()
        save()
        assertEquals(listOf(5), api.sent.map { (it.second as Map<*, *>)["if_rev"] })
    }

    @Test fun `a backend without rev - the bodies are as before`() {
        store.setField(UNIT, "text", "раз")
        store.setField(page, "noAudio", "1")
        store.setField(park, "name", "Сад")
        save()
        assertEquals(listOf(unit("text" to "раз"), "pages/pg-pro" to mapOf("audio" to null), "locations/park" to mapOf("name" to "Сад")), api.sent)
    }

    @Test fun `409 rev_conflict - the edit waits for the choice, «Оставить моё» repeats with the fresh rev`() {
        val cases = listOf(
            listOf(UNIT, "text", "моё", "draft_rev_scene", URL, mapOf("unit_id" to "iu0000", "fields" to mapOf("text" to "моё"), "if_rev" to 9)),
            listOf(SCENE, "env.time", "night", "draft_rev_scene", URL, guarded(mapOf("env.time" to "night"), 9)),
            listOf(page, "noAudio", "1", "draft_rev_page", "pages/pg-pro", guarded(mapOf("audio" to null), 9)),
            listOf(park, "name", "Сад", "draft_rev_location", "locations/park", guarded(mapOf("name" to "Сад"), 9)),
        )
        for ((c, body) in cases.map { it to it[5] }) {
            val (key, field, value, text) = c.map { it.toString() }
            store.clear()
            withRevs()
            store.setField(key, field, value)
            api.calls.clear()
            api.book = draftBook().withRevs(9, 9, 9) // another field of the same element was saved elsewhere
            api.onPatch = { throw refuse(409, "rev_conflict") }
            assertEquals(key, listOf(SaveFailure(key, UiText.Key(text))), save().failures)
            assertEquals(key, listOf(setOf(key), value, true), listOf(store.revConflicts, store.entryOf(key, field)?.value, store.asksForTarget(key, field)))
            api.calls.clear()
            assertEquals(key, listOf(DraftIssue(key, field, UiText.Key(text), whole = true)), save().issues) // not silently repeated
            assertEquals(key, emptyList<Any>(), api.calls)
            api.onPatch = null
            store.keepMine(key)
            save(key)
            assertEquals(key, listOf(c[4] to body), api.sent)
            assertEquals(key, listOf(0, 0), listOf(store.count, store.revConflicts.size))
        }
    }

    @Test fun `409 rev_conflict - «Взять с сервера» drops the edits of the element`() {
        withRevs()
        store.setField(SCENE, "env.time", "night")
        api.onPatch = { throw refuse(409, "rev_conflict") }
        save()
        store.takeServer(SCENE)
        assertEquals(listOf(0, 0), listOf(store.count, store.revConflicts.size))
    }

    @Test fun `409 and the same field changed - one question at the field, its answer releases the rest`() {
        withRevs()
        store.setField(park, "description", "Мои аллеи")
        store.setField(park, "name", "Сад")
        api.book = draftBook(parkName = "Лес").withRevs(4, 2, 9)
        api.onPatch = { throw refuse(409, "rev_conflict") }
        save()
        assertEquals(listOf(false, true), listOf(store.asksForTarget(park, "description"), store.hasConflict(park, "name")))
        store.keepMine(park, "name")
        assertEquals(emptySet<String>(), store.revConflicts)
        api.onPatch = null
        api.calls.clear()
        save()
        assertEquals(listOf("locations/park" to guarded(mapOf("description" to "Мои аллеи", "name" to "Сад"), 9)), api.sent)
    }

    @Test fun `changed elsewhere and already re-read, my field untouched there - saved without a question`() {
        withRevs()
        store.setField(park, "name", "Сад")
        api.book = draftBook().withRevs(4, 2, 7)
        store.markBookStale()
        assertEquals(1, save().saved)
        assertEquals(listOf("locations/park" to guarded(mapOf("name" to "Сад"), 7)), api.sent)
    }

    @Test fun `an element deleted elsewhere - its edits are not lost silently and not sent`() {
        store.setField("location:park", "name", "Сад", "Парк")
        store.reconcile(api.book.copy(locations = api.book.locations!! - "park"))
        assertEquals(UiText.Key("draft_gone"), save().issues[0].message)
        assertEquals(listOf(0, 1), listOf(api.calls.size, store.count))
        store.takeServer("location:park")
        assertEquals(0, store.count)
    }

    @Test fun `a book changed while nobody watched is re-read before sending`() {
        store.setField(UNIT, "text", "моё", "text 0")
        api.book = draftBook(unitText = "чужое")
        store.markBookStale()
        assertEquals(1, save().issues.size)
        assertEquals(emptyList<Any>(), api.sent)
    }

    // ── Deleting, labels ─────────────────────────────────────────────────

    @Test fun `a deleted element takes its edits along - the chapter with its title page`() {
        val edits = listOf("chapter:ch-0" to "title", SCENE to "type", UNIT to "text", "page:pg-pro" to "text", "unit:ch-1/sc-2/iu0000" to "text", "book" to "title")
        edits.forEach { (key, field) -> store.setField(key, field, "x", "") }
        fun gone(kind: com.example.animastor.ui.SceneSave.Kind, sc: String?, unit: String?) =
            edits.map { it.first }.filter(DraftFields.structureTargets(api.book, kind, "ch-0", sc, unit))
        assertEquals(listOf(UNIT), gone(com.example.animastor.ui.SceneSave.Kind.UNIT, "sc-1", "iu0000"))
        assertEquals(listOf(SCENE, UNIT), gone(com.example.animastor.ui.SceneSave.Kind.SCENE, "sc-1", null))
        assertEquals(listOf("chapter:ch-0", SCENE, UNIT, "page:pg-pro"), gone(com.example.animastor.ui.SceneSave.Kind.CHAPTER, null, null))
        val match = DraftFields.structureTargets(api.book, com.example.animastor.ui.SceneSave.Kind.CHAPTER, "ch-0", null, null)
        assertEquals(4, store.countTargets(match))
        store.dropTargets(match)
        assertEquals(setOf("unit:ch-1/sc-2/iu0000", "book"), store.entries.keys)
    }

    @Test fun `the unsaved list names the target and the field`() {
        val labels = DraftLabels { it }
        val book: BookData = api.book
        assertEquals("Пролог · Сцена 1 · navigate_unit 1", labels.targetLabel(book, UNIT))
        assertEquals("draft_target_location · Парк", labels.targetLabel(book, "location:park"))
        assertEquals("draft_target_hero · Юра", labels.targetLabel(book, "hero:yura"))
        assertEquals("Титул: Пролог", labels.targetLabel(book, "page:pg-pro"))
        assertEquals("draft_target_location · gone", labels.targetLabel(book, "location:gone"))
        assertEquals("yura: field_clothes", labels.fieldLabel(SCENE, "look_patch.yura.clothes"))
        assertEquals("field_clothes", labels.fieldLabel(SCENE, "look_patch.?1.clothes"))
        assertEquals("page_field_hold", labels.fieldLabel("page:pg-pro", "hold"))
        // Every label is a real string resource in both languages.
        for (dir in listOf("values", "values-ru")) {
            val xml = java.io.File("src/main/res/$dir/strings.xml").readText()
            (DraftLabels.FIELD_KEYS.values + DraftLabels.PAGE_FIELD_KEYS.values + DraftLabels.HERO_FIELD_KEYS.values + listOf(
                "edit_global_tab", "navigate_unit", "field_chapter_title", "draft_unsaved", "draft_state_error", "draft_target_location", "draft_target_hero",
                "draft_conflict", "draft_conflict_empty", "draft_conflict_choose", "draft_take_server", "draft_keep_mine", "draft_gone", "draft_drop",
                "draft_fix_first", "draft_partial", "draft_network", "draft_chapter_title_required", "draft_chapter_no_scene", "draft_prompt_too_long",
                "draft_look_patch_no_hero", "draft_delete_warning", "draft_delete_warning_f", "draft_leave_title", "draft_leave_text", "draft_discard",
                "page_hold_invalid", "page_saved_dirty", "hero_dirty_scenes", "hero_rev_conflict", "draft_rev_scene", "draft_rev_page", "draft_rev_location",
            )).forEach { assertTrue("$dir: $it", xml.contains("name=\"$it\"")) }
        }
    }
}
