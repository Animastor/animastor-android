package com.example.animastor.ui.editor

import com.example.animastor.repository.AudioConfig
import com.example.animastor.repository.BookData
import com.example.animastor.repository.BookMeta
import com.example.animastor.repository.BookPage
import com.example.animastor.repository.Chapter
import com.example.animastor.repository.HeroFixtures
import com.example.animastor.repository.HeroMutationResult
import com.example.animastor.repository.ImageSection
import com.example.animastor.repository.Location
import com.example.animastor.repository.PageAudio
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.google.gson.JsonParser
import java.io.IOException

/** The book of web `draft.test.tsx` (tapeFixture.ts with two locations and two heroes). */
fun draftBook(
    unitText: String = "text 0", title: String = "Повесть", parkName: String = "Парк",
    heroes: String = "[${HeroFixtures.yuraJson},${HeroFixtures.narratorJson}]",
) = BookData(
    book = BookMeta(
        book_id = "b1", title = title, author = "Иван Петров", language = "ru",
        cover = page("pg-cover", "cover", "Обложка"),
    ),
    chapters = listOf(
        Chapter(chapter_id = "ch-1", display_label = "Глава первая", title_page = page("pg-ch1", "chapter_title", "Титул: Глава первая"),
            scenes = listOf(Scene(scene_id = "sc-2", display_label = "Сцена 1", units = units(2, "text 0")), Scene(scene_id = "sc-3", display_label = "Сцена 2", units = emptyList()))),
        Chapter(chapter_id = "ch-0", display_label = "Пролог", title_page = page("pg-pro", "chapter_title", "Титул: Пролог"),
            scenes = listOf(Scene(scene_id = "sc-1", display_label = "Сцена 1", audio = AudioConfig("narrator", "старый"), units = units(2, unitText)))),
    ),
    locations = mapOf("park" to Location(name = parkName, description = "Аллеи"), "cafe" to Location(name = "Кафе")),
    heroes = JsonParser.parseString(heroes),
)

private fun page(id: String, kind: String, label: String) = BookPage(
    page_id = id, kind = kind, text = label, audio = PageAudio("narrator", label), style = "s", image = ImageSection(prompt = "p"), display_label = label)

private fun units(n: Int, first: String) = List(n) { SceneUnit(id = "iu000$it", type = "narration", text = if (it == 0) first else "text $it") }

fun BookData.withUnit(change: (SceneUnit) -> SceneUnit): BookData = copy(chapters = chapters!!.map { ch ->
    if (ch.chapter_id != "ch-0") ch
    else ch.copy(scenes = ch.scenes!!.map { sc -> sc.copy(units = sc.units!!.mapIndexed { i, u -> if (i == 0) change(u) else u }) })
})

/** Records the requests: «PATCH path» → body, as web `h.calls`. */
class FakeDraftApi(var book: BookData = draftBook()) : DraftApi {
    val calls = mutableListOf<Pair<String, Any?>>()
    /** Runs inside every PATCH; throws to refuse it. */
    var onPatch: (suspend (path: String) -> Unit)? = null
    var onBook: (() -> Unit)? = null
    var dirtyPage = 0
    var heroResult = HeroMutationResult()
    val sent get() = calls.filter { it.first != "GET" }

    private suspend fun patch(path: String, body: Any?) { calls += path to body; onPatch?.invoke(path) }

    override suspend fun book(bookId: String): BookData { calls += "GET" to bookId; onBook?.invoke(); return book }
    override suspend fun patchMetadata(bookId: String, fields: Map<String, String?>) = patch("metadata", fields)
    override suspend fun patchScene(bookId: String, chapterId: String, sceneId: String, body: Map<String, Any?>) = patch("scene/$chapterId/$sceneId", body)
    override suspend fun patchPage(bookId: String, pageId: String, fields: Map<String, Any?>): Int { patch("pages/$pageId", fields); return dirtyPage }
    override suspend fun patchLocation(bookId: String, locationId: String, fields: Map<String, String>) = patch("locations/$locationId", fields)
    override suspend fun patchHero(bookId: String, heroId: String, fields: Map<String, Any?>, ifRev: String?): HeroMutationResult {
        patch("heroes/$heroId", mapOf("fields" to fields, "if_rev" to ifRev)); return heroResult
    }
}

class MemoryDraftStorage : DraftStorage {
    val files = mutableMapOf<String, String>()
    override fun read(bookId: String): DraftEntries = files[bookId]?.let(DraftJson::decode).orEmpty()
    override fun write(bookId: String, entries: DraftEntries) { if (entries.isEmpty()) files.remove(bookId) else files[bookId] = DraftJson.encode(entries) }
}

val OFFLINE get() = IOException("offline")
