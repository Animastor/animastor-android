package com.example.animastor.ui.editor

import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.NetworkRecoverySignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val UNIT = "unit:ch-0/sc-1/iu0000"
private const val URL = "scene/ch-0/sc-1"

/** The triggers of §6.5 → DraftSaver: one request, never in parallel, errors and repeats. */
class AutosaveTest {
    private class Network : NetworkRecoverySignal {
        override val isOnline = true
        override val restored = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    }

    private val api = FakeDraftApi()
    private val network = Network()
    private val vm = EditorViewModel(MemoryDraftStorage(), api, CoroutineScope(Dispatchers.Unconfined), network)
        .also { it.openBook("b1"); it.store.reconcile(api.book) }
    private val store = vm.store
    private val field = Any()

    private fun type(value: String, name: String = "text", server: String = "text 0") {
        store.fieldEntered(field) { DraftStore.placeOf(UNIT, name) }
        store.setField(UNIT, name, value, server)
    }
    private fun unit(vararg f: Pair<String, String>) = URL to mapOf("unit_id" to "iu0000", "fields" to mapOf(*f))

    @Test fun `typing sends nothing, leaving the field sends one request`() {
        type("а"); type("аб")
        vm.saver.autosave() // another trigger while the field has the focus
        assertEquals(emptyList<Any>(), api.calls)
        store.fieldLeft(field)
        assertEquals(listOf(unit("text" to "аб")), api.sent)
        store.fieldLeft(field); vm.saver.autosave()
        assertEquals("nothing unsaved - no requests", 1, api.sent.size)
    }

    @Test fun `the field with the focus waits, the others go, the background sends all`() {
        store.setField("book", "title", "Новая", "Повесть")
        type("моё")
        vm.saver.autosave()
        assertEquals(listOf("metadata" to mapOf("title" to "Новая")), api.sent)
        assertEquals(1, store.count)
        vm.saver.start()
        assertEquals(unit("text" to "моё"), api.sent.last())
    }

    @Test fun `the next field takes the focus before the old one reports - the new one still waits`() {
        type("моё")
        val next = Any()
        store.fieldEntered(next) { DraftStore.placeOf(UNIT, "audio.text") }
        store.fieldLeft(field) // late
        assertEquals(DraftStore.placeOf(UNIT, "audio.text"), store.typingPlace())
    }

    @Test fun `any number of triggers during a save is one more save, not in parallel`() {
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        var now = 0
        var most = 0
        api.onPatch = { now++; most = maxOf(most, now); CompletableDeferred<Unit>().also { gates += it }.await(); now-- }
        type("раз"); store.fieldLeft(field)
        api.book = draftBook(unitText = "раз")
        type("ещё", "audio.text", ""); store.fieldLeft(field)
        vm.saver.autosave(); vm.saver.autosave()
        assertEquals(1, api.sent.size)
        gates[0].complete(Unit)
        assertEquals(listOf(unit("text" to "раз"), unit("audio.text" to "ещё")), api.sent)
        gates[1].complete(Unit)
        assertEquals(listOf(2, 1, 0), listOf(api.sent.size, most, store.count))
        assertFalse(vm.saver.saving.value)
    }

    @Test fun `a trigger during a save with nothing new sends nothing`() {
        val gate = CompletableDeferred<Unit>()
        api.onPatch = { gate.await() }
        type("раз"); store.fieldLeft(field)
        vm.saver.autosave()
        gate.complete(Unit)
        assertEquals(1, api.sent.size)
    }

    @Test fun `a refusal is not repeated by itself, the next trigger repeats it`() {
        api.onPatch = { throw HeroApiError(500, "boom", "boom", "boom", null) }
        type("раз"); store.fieldLeft(field)
        assertEquals(1, api.sent.size)
        assertEquals(1, vm.saver.report.value!!.failures.size)
        network.restored.tryEmit(Unit)
        assertEquals("not the network", 1, api.sent.size)
        api.onPatch = null
        vm.saver.autosave()
        assertEquals(listOf(2, 0), listOf(api.sent.size, store.count))
        assertEquals(null, vm.saver.report.value)
    }

    @Test fun `no network - the edits stay, the network is back - they go by themselves`() {
        api.onPatch = { throw OFFLINE }
        type("раз"); store.fieldLeft(field)
        assertTrue(vm.saver.report.value!!.network)
        assertEquals(1, store.count)
        api.onPatch = null
        network.restored.tryEmit(Unit)
        assertEquals(listOf(2, 0), listOf(api.sent.size, store.count))
    }

    @Test fun `a conflict waits for the choice, the rest goes`() {
        type("моё"); store.fieldLeft(Any())
        store.setField("book", "title", "Новая", "Повесть")
        api.book = draftBook(unitText = "чужое"); store.reconcile(api.book)
        store.fieldLeft(field)
        assertEquals(listOf("metadata" to mapOf("title" to "Новая")), api.sent)
        assertTrue(store.hasConflict(UNIT, "text"))
        store.keepMine(UNIT, "text"); vm.saver.autosave()
        assertEquals(unit("text" to "моё"), api.sent.last())
    }

    @Test fun `screens - a card lies over its list, from a chip it stands alone, closing a list closes its card`() {
        val card = BookScreen.Hero("yura")
        val fromList = BookScreen.open(listOf(BookScreen.Heroes), card)
        assertEquals(listOf(BookScreen.Heroes, card), fromList)
        assertEquals(listOf(BookScreen.Heroes, BookScreen.Hero("anna")), BookScreen.open(fromList, BookScreen.Hero("anna")))
        assertEquals(listOf(card), BookScreen.open(emptyList(), card))
        assertEquals(listOf(BookScreen.Location("park")), BookScreen.open(fromList, BookScreen.Location("park")))
        assertEquals(listOf(BookScreen.Heroes), BookScreen.close(fromList, card))
        assertEquals(emptyList<BookScreen>(), BookScreen.close(fromList, BookScreen.Heroes))
    }
}
