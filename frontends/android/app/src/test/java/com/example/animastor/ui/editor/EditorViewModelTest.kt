package com.example.animastor.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.example.animastor.network.BookEvents
import com.example.animastor.network.ClientId
import com.example.animastor.repository.BackendApi
import com.example.animastor.repository.HeroApi
import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.ResourceInvalidations
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File
import java.util.concurrent.Executor

private const val UNIT = "unit:ch-0/sc-1/iu0000"

/** The draft outlives the screens (rotation) and the process (file); leaving the book asks. */
class EditorViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = Executor { it.run() }
    private val api = FakeDraftApi()

    private fun factory() = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            EditorViewModel(FileDraftStorage(tmp.root, now), api, CoroutineScope(Dispatchers.Unconfined)) as T
    }

    private fun model(store: ViewModelStore = ViewModelStore()) = ViewModelProvider(store, factory())[EditorViewModel::class.java]

    private fun opened(store: ViewModelStore = ViewModelStore()) = model(store).also { it.openBook("b1"); it.store.reconcile(api.book) }

    @Test fun `a rotation keeps the edits, the open screens and the open row`() {
        val activity = ViewModelStore() // survives a configuration change
        val before = opened(activity)
        before.store.setField(UNIT, "text", "моё", "text 0")
        before.quickField.value = "video.action"
        before.screens = listOf(BookScreen.Heroes, BookScreen.Hero("yura"))

        val after = model(activity)
        after.openBook("b1") // the recreated activity reports the same open book
        assertSame(before, after)
        assertEquals(listOf<Any?>(1, "video.action", BookScreen.Hero("yura")), listOf(after.store.count, after.quickField.value, after.screens.last()))
    }

    @Test fun `a rotation during a save does not cut it`() = runBlocking {
        val activity = ViewModelStore()
        val gate = CompletableDeferred<Unit>()
        val before = opened(activity)
        before.store.setField(UNIT, "text", "моё", "text 0")
        api.onPatch = { gate.await() }
        val save = before.saver.start()
        val after = model(activity)
        assertTrue(after.saver.saving.value)
        gate.complete(Unit)
        assertEquals(1, save.await().saved)
        assertEquals(0, after.store.count)
    }

    @Test fun `the process was killed in the background - the draft comes back from the file and is compared with the server`() {
        val before = opened()
        before.store.setField(UNIT, "text", "моё", "text 0")
        before.store.setField("location:park", "name", "Сад", "Парк")

        val after = model()
        assertNotSame(before, after)
        after.openBook("b1")
        assertEquals(2, after.store.count)
        api.book = draftBook(parkName = "Лес")
        after.store.reconcile(api.book)
        assertEquals(DraftEntry("моё", "text 0"), after.store.entryOf(UNIT, "text"))
        assertEquals(DraftEntry("Сад", "Парк", "Лес"), after.store.entryOf("location:park", "name"))
    }

    @Test fun `another book has its own draft and starts without open screens`() {
        val vm = opened()
        vm.store.setField(UNIT, "text", "моё", "text 0")
        vm.quickField.value = "text"; vm.quickMore.value = true; vm.screens = listOf(BookScreen.Book)
        vm.openBook("../b 2")
        assertEquals(listOf<Any?>(0, null, false, 0), listOf(vm.store.count, vm.quickField.value, vm.quickMore.value, vm.screens.size))
        vm.store.setField("book", "title", "Вторая", "")
        assertTrue("files stay in their folder", tmp.root.listFiles()!!.size == 2)
        vm.openBook("b1")
        assertEquals("моё", vm.store.entryOf(UNIT, "text")?.value)
    }

    @Test fun `a change made by the assistant - the book is re-read before sending`() {
        val vm = opened()
        assertFalse(vm.store.needsBook)
        ResourceInvalidations.emitExternal(ResourceInvalidations.Keys.book("other"))
        assertFalse(vm.store.needsBook)
        ResourceInvalidations.emitExternal(ResourceInvalidations.Keys.book("b1"))
        assertTrue(vm.store.needsBook)
    }

    @Test fun `another device changed the book - re-read, an untouched field follows, a field with an edit asks, our own edit - nothing`() {
        val server = MockWebServer()
        fun events(vararg clients: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"type\":\"ready\",\"version\":1}\n\n" +
                clients.mapIndexed { i, c -> "data: {\"type\":\"book_changed\",\"version\":${i + 2},\"targets\":[],\"client_id\":\"$c\"}\n\n" }.joinToString(""),
        )
        server.enqueue(events(ClientId.value)); server.enqueue(events("web-other"))
        val vm = EditorViewModel(FileDraftStorage(tmp.root, now), api, CoroutineScope(Dispatchers.Unconfined),
            events = BookEvents(OkHttpClient(), server.url("/").toString(), BookEvents.Times(reconnect = 300, settle = 20)))
        vm.openBook("b1"); vm.store.reconcile(api.book)
        vm.store.setField("location:park", "name", "Сад", "Парк")
        runBlocking {
            val scope = CoroutineScope(Dispatchers.Default)
            val told = CompletableDeferred<Unit>()
            scope.launch {
                vm.events.follow("b1") {
                    ResourceInvalidations.emitExternal(ResourceInvalidations.Keys.book("b1")); told.complete(Unit)
                }
            }
            server.takeRequest()
            delay(150)
            assertFalse("our own event", vm.store.needsBook)
            withTimeout(3_000) { told.await() }
            scope.cancel()
        }
        assertTrue(vm.store.needsBook)
        // what EditFragment does on the invalidation: GET /book → reconcile
        api.book = draftBook(parkName = "Лес")
        vm.store.reconcile(api.book)
        assertFalse(vm.store.needsBook)
        assertEquals(DraftEntry("Сад", "Парк", "Лес"), vm.store.entryOf("location:park", "name"))
        server.shutdown()
    }

    // ── Files ────────────────────────────────────────────────────────────

    private val entries: DraftEntries = mapOf(UNIT to mapOf("text" to DraftEntry("моё «»\n\"", "", "чужое")))

    @Test fun `the file has the shape of web, no temporary file is left, an empty draft leaves no file`() {
        val s = FileDraftStorage(tmp.root, now)
        s.write("b1", entries)
        assertEquals(listOf("draft-b1.json"), tmp.root.list()!!.toList())
        assertEquals(JsonParser.parseString("""{"v":1,"entries":{"$UNIT":{"text":{"value":"моё «»\n\"","base":""}}}}"""),
            JsonParser.parseString(File(tmp.root, "draft-b1.json").readText()))
        assertEquals(mapOf(UNIT to mapOf("text" to DraftEntry("моё «»\n\"", ""))), s.read("b1"))
        s.write("b1", emptyMap())
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test fun `a broken file, another version, an odd entry - never an exception`() {
        val s = FileDraftStorage(tmp.root, now)
        val file = File(tmp.root, "draft-b1.json")
        for (text in listOf("{broken", "", "[]", """{"v":2,"entries":{"a":{"b":{"value":"x","base":""}}}}""", """{"v":1}""", """{"v":1,"entries":{"a":null,"b":{"c":{"value":1,"base":""}}}}""")) {
            file.writeText(text)
            assertEquals(text, emptyMap<String, Any>(), s.read("b1"))
        }
        file.writeText("""{"v":1,"entries":{"a":{"bad":null,"ok":{"value":"x","base":"y"}}}}""")
        assertEquals(mapOf("a" to mapOf("ok" to DraftEntry("x", "y"))), s.read("b1"))
    }

    @Test fun `no place to write - the draft works from memory`() {
        val notADir = tmp.newFile("occupied")
        val vm = EditorViewModel(FileDraftStorage(File(notADir, "x"), now), api, CoroutineScope(Dispatchers.Unconfined))
        vm.openBook("b1")
        vm.store.setField(UNIT, "text", "моё", "text 0")
        assertEquals("моё", vm.store.fieldValue(UNIT, "text", "text 0"))
    }

    @Test fun `a burst of changes is written once with the last text, and is readable before it is written`() {
        val tasks = mutableListOf<Runnable>()
        val s = FileDraftStorage(tmp.root) { tasks += it }
        s.write("b1", mapOf("a" to mapOf("b" to DraftEntry("1", ""))))
        s.write("b1", mapOf("a" to mapOf("b" to DraftEntry("12", "", "srv"))))
        assertEquals(1, tasks.size)
        val want = mapOf("a" to mapOf("b" to DraftEntry("12", "")))
        assertEquals(want, s.read("b1"))
        tasks.single().run()
        assertEquals(want, FileDraftStorage(tmp.root, now).read("b1"))
    }

    // ── Leaving the book ─────────────────────────────────────────────────

    private fun ask(vm: EditorViewModel) = CoroutineScope(Dispatchers.Unconfined).async { vm.confirmLeaveBook() }

    @Test fun `nothing unsaved - no question`() {
        val vm = opened()
        assertTrue(ask(vm).getCompletedNow())
        assertNull(vm.leaveQuestion.value)
    }

    @Test fun `«Отмена» stays, «Не сохранять» drops, «Сохранить» saves first`() {
        val vm = opened()
        vm.store.setField(UNIT, "text", "моё", "text 0")
        var answer = ask(vm)
        assertFalse("a second question is refused", ask(vm).getCompletedNow())
        vm.answerLeave(false)
        assertFalse(answer.getCompletedNow()); assertEquals(1, vm.store.count); assertNull(vm.leaveQuestion.value)

        answer = ask(vm)
        vm.discardAndLeave()
        assertTrue(answer.getCompletedNow()); assertEquals(listOf(0, 0), listOf(vm.store.count, api.sent.size))

        vm.store.setField(UNIT, "text", "моё", "text 0")
        answer = ask(vm)
        vm.saveAndLeave()
        assertTrue(answer.getCompletedNow()); assertEquals(listOf(0, 1), listOf(vm.store.count, api.sent.size))
    }

    @Test fun `a failed «Сохранить» keeps the question with the reason`() {
        val vm = opened()
        vm.store.setField(UNIT, "text", "моё", "text 0")
        api.onPatch = { throw HeroApiError(500, "boom", "boom", "boom", null) }
        val answer = ask(vm)
        vm.saveAndLeave()
        assertFalse(answer.isCompleted)
        assertEquals(1, vm.saver.report.value!!.failures.size)
        vm.answerLeave(false)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> kotlinx.coroutines.Deferred<T>.getCompletedNow(): T { assertTrue(isCompleted); return getCompleted() }

    // ── The wire: nulls stay in the body, a refusal carries the server's text ──

    @Test fun `null clears a field on the wire, an error body becomes a readable refusal`() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            val retrofit = Retrofit.Builder().baseUrl(server.url("/")).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
            val real = BackendDraftApi(retrofit.create(BackendApi::class.java), HeroRepository(retrofit.create(HeroApi::class.java)))
            fun answer(code: Int, body: String) = server.enqueue(MockResponse().setResponseCode(code).setBody(body))
            fun sent() = server.takeRequest().let { "${it.method} ${it.path}" to JsonParser.parseString(it.body.readUtf8()) }

            answer(200, "{}")
            real.patchMetadata("b1", mapOf("author" to null))
            assertEquals("PATCH /api/v1/book/b1/metadata" to JsonParser.parseString("""{"author":null}"""), sent())
            answer(200, """{"saved":true,"dirty_scenes":3}""")
            assertEquals(SavedPage(null, 3), real.patchPage("b1", "pg-1", mapOf("audio" to null, "hold_seconds" to null), null))
            assertEquals("PATCH /api/v1/book/b1/pages/pg-1" to JsonParser.parseString("""{"fields":{"audio":null,"hold_seconds":null}}"""), sent())
            answer(200, "{}")
            real.patchScene("b1", "c", "s", mapOf("fields" to mapOf("text" to ""), "unit_id" to "iu"))
            assertEquals("PATCH /api/v1/book/b1/scene/c/s" to JsonParser.parseString("""{"fields":{"text":""},"unit_id":"iu"}"""), sent())
            // `rev` of the answer and `if_rev` of the request (backend with rev)
            answer(200, """{"saved":true,"rev":8,"dirty_scenes":1}""")
            assertEquals(SavedPage(8, 1), real.patchPage("b1", "pg-1", mapOf("audio" to null), 7))
            assertEquals("PATCH /api/v1/book/b1/pages/pg-1" to JsonParser.parseString("""{"fields":{"audio":null},"if_rev":7}"""), sent())
            answer(200, """{"saved":true,"rev":1}""")
            assertEquals(1, real.patchLocation("b1", "park", mapOf("name" to "x"), 0))
            assertEquals("PATCH /api/v1/book/b1/locations/park" to JsonParser.parseString("""{"fields":{"name":"x"},"if_rev":0}"""), sent())
            answer(200, """{"saved":true,"rev":5}""")
            assertEquals(5, real.patchScene("b1", "c", "s", mapOf("fields" to mapOf("text" to ""), "if_rev" to 4)))
            assertEquals("PATCH /api/v1/book/b1/scene/c/s" to JsonParser.parseString("""{"fields":{"text":""},"if_rev":4}"""), sent())
            answer(400, """{"error":"legacy_field","message":"Так нельзя"}""")
            val e = runCatching { real.patchLocation("b1", "park", mapOf("name" to "x"), null) }.exceptionOrNull() as HeroApiError
            assertEquals(listOf<Any?>(400, "Так нельзя", "legacy_field"), listOf(e.status, e.message, e.code))
        } finally { server.shutdown() }
    }
}
