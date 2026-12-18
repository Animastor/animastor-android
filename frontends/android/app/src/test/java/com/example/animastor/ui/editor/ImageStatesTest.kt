package com.example.animastor.ui.editor

import com.example.animastor.repository.ImageState
import com.example.animastor.repository.ImageStatesResponse
import com.example.animastor.repository.ResourceInvalidations
import com.example.animastor.repository.SceneUnit
import com.example.animastor.ui.TapeItem
import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.Executor

/** Outdated pictures of the tape (EDITOR_LAYOUT_V2.md §7.5). Web twin: EditPage.imageStates.test.tsx. */
class ImageStatesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun answer(state: String, version: String?) = Gson().fromJson(
        """{"book_id":"b1","build_id":"build_b1","items":[
            {"gen_chapter_id":"_pages","gen_scene_id":"pg-1","units":{"page":{"state":"stale","version":"p1"}}},
            {"gen_chapter_id":"ch-1","gen_scene_id":"sc-0","units":{}},
            {"gen_chapter_id":"ch-1","gen_scene_id":"sc-1","units":{
                "iu-a":{"state":"$state","version":${version?.let { "\"$it\"" }}},
                "iu0001":{"state":"pending","version":null}}}]}""",
        ImageStatesResponse::class.java
    )

    private val asked = mutableListOf<String>()
    private var reply: suspend (String) -> ImageStatesResponse = { answer("stale", "v1") }
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val ask: suspend (String) -> ImageStatesResponse = { asked += it; reply(it) }
    private val images = ImageStates(scope, ask)

    private fun unit(id: String?, index: Int = 0, scene: String = "sc-1") = TapeItem.Unit("ch-1", scene, SceneUnit(id = id), index)
    private val page = TapeItem.Page("_pages", "pg-1", null, "Обложка")
    private suspend fun settle() = delay(ImageStates.SETTLE_MS + 150)

    @Test fun `one request tells the state of every unit and page`() {
        images.follow("b1")
        assertEquals(ImageState(true, "v1"), images.of(unit("iu-a")))
        assertEquals(ImageState(true, "p1"), images.of(page))
        assertEquals(ImageState(false, null), images.of(unit(null, 1))) // by its number, as the server names it
        assertNull(images.of(unit("iu-a", scene = "sc-2"))) // ids repeat from scene to scene
        assertNull(images.of(TapeItem.Unit("ch-1", "sc-0", null, 0)))
        assertEquals(listOf("b1"), asked)
    }

    @Test fun `no_reference is its own state, not stale`() {
        val fx = Gson().fromJson(javaClass.getResource("/imageProfile.fixture.json")!!.readText(), com.google.gson.JsonObject::class.java).getAsJsonObject("image_states")
        val answer = Gson().fromJson(fx, ImageStatesResponse::class.java)
        reply = { answer }
        images.follow("b1")
        val a = TapeItem.Unit("ch-0", "sc-1", SceneUnit(id = "iu0000"), 0)
        val b = TapeItem.Unit("ch-0", "sc-1", SceneUnit(id = "iu0001"), 1)
        assertEquals(ImageState(false, "nr1", true), images.of(a))
        assertEquals(ImageState(true, "st1"), images.of(b))
    }

    @Test fun `a failure clears both stale and no_reference`() = runBlocking {
        val fx = Gson().fromJson(javaClass.getResource("/imageProfile.fixture.json")!!.readText(), com.google.gson.JsonObject::class.java).getAsJsonObject("image_states")
        reply = { Gson().fromJson(fx, ImageStatesResponse::class.java) }
        images.follow("b1")
        val a = TapeItem.Unit("ch-0", "sc-1", SceneUnit(id = "iu0000"), 0)
        assertEquals(true, images.of(a)!!.noReference)
        reply = { throw IOException("offline") }
        images.reread()
        settle()
        assertEquals(ImageState(false, "nr1", false), images.of(a))
    }

    @Test fun `changes in a row make one request, a failure removes the marks and keeps the versions`() = runBlocking {
        images.follow("b1")
        reply = { throw IOException("offline") }
        repeat(3) { images.reread() }
        settle()
        assertEquals(2, asked.size)
        assertEquals(ImageState(false, "v1"), images.of(unit("iu-a")))
        reply = { answer("ready", "v2") }
        images.reread()
        settle()
        assertEquals(ImageState(false, "v2"), images.of(unit("iu-a")))
    }

    @Test fun `a change during the request is asked about again`() = runBlocking {
        val first = CompletableDeferred<ImageStatesResponse>()
        reply = { first.await() }
        images.follow("b1")
        images.reread()
        settle()
        assertEquals(1, asked.size)
        reply = { answer("ready", "v2") }
        first.complete(answer("stale", "v1"))
        assertEquals(2, asked.size)
        assertEquals(ImageState(false, "v2"), images.of(unit("iu-a")))
    }

    @Test fun `an old backend marks nothing, the answer of the last book is not used`() {
        reply = { throw IOException("404") }
        images.follow("b1")
        assertNull(images.known.value)
        val slow = CompletableDeferred<ImageStatesResponse>()
        reply = { slow.await() }
        images.follow("b2")
        reply = { answer("ready", "v9") }
        images.follow("b3")
        slow.complete(answer("stale", "v1"))
        assertEquals(ImageState(false, "v9"), images.of(unit("iu-a")))
        images.follow("")
        assertNull(images.known.value)
        assertEquals(listOf("b1", "b2", "b3"), asked)
    }

    @Test fun `asked about after opening, any write and the closed heroes, not on other screens`() = runBlocking {
        val model = EditorViewModel(FileDraftStorage(tmp.root, Executor { it.run() }), FakeDraftApi(), scope, imageStates = ask)
        model.openBook("b1")
        model.openBook("b1")
        assertEquals(1, asked.size)
        ResourceInvalidations.emitLocal(ResourceInvalidations.Keys.book("b1"))
        ResourceInvalidations.emitLocal(ResourceInvalidations.Keys.book("other"))
        settle()
        assertEquals(2, asked.size)
        model.screens = listOf(BookScreen.Heroes, BookScreen.Hero("yura"))
        model.screens = listOf(BookScreen.Heroes)
        settle()
        assertEquals(2, asked.size)
        model.screens = emptyList()
        settle()
        assertEquals(3, asked.size)
        model.screens = listOf(BookScreen.Locations)
        model.screens = emptyList()
        settle()
        assertEquals(listOf("b1", "b1", "b1"), asked)
    }
}
