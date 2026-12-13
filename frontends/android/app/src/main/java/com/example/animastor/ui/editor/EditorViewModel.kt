package com.example.animastor.ui.editor

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.animastor.network.RetrofitClient
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.ResourceInvalidations
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

/**
 * The state of the editor that outlives its screens (EDITOR_LAYOUT_V2.md §6):
 * the one draft of the open book, the running save, the open tab, the open hero
 * card and the question before the book is left. Scoped to the activity, so a
 * rotation or a window resize keeps all of it; the draft itself is also on disk
 * and comes back after the process was killed. The position on the tape lives
 * in SharedPositionManager. Web twins: draftWiring.ts, editorPlace.ts, leaveBook.ts.
 */
class EditorViewModel(
    storage: DraftStorage,
    api: DraftApi,
    /** Tests only; the app uses [viewModelScope]. */
    testScope: CoroutineScope? = null,
) : ViewModel() {
    private val scope = testScope ?: viewModelScope

    val store = DraftStore(storage)
    val saver = DraftSaver(store, api, scope) { ResourceInvalidations.emitLocal(ResourceInvalidations.Keys.book(it)) }

    /** Property tab of the editor; the default is the unit. */
    var tab = DEFAULT_TAB

    /** The hero whose card is open; null — no card. */
    var openHeroId: String? = null

    /** «Passport in this scene» blocks by scene target: their order and the hero id being typed. */
    val lookRows = mutableMapOf<String, List<LookRow>>()

    /** A draft field to focus once its place is on screen. */
    var pendingPlace: PendingPlace? = null

    /** A change made elsewhere (the assistant): re-read the book before the next save. */
    private val invalidations = scope.launch {
        ResourceInvalidations.events.collect { e ->
            if (e.kind == ResourceInvalidations.Kind.EXTERNAL && e.resource == ResourceInvalidations.Keys.book(store.bookId)) store.markBookStale()
        }
    }

    /** The draft follows the open book ("" — none). The same book — nothing happens. */
    fun openBook(bookId: String) {
        if (!store.activate(bookId)) return
        saver.dropReport()
        tab = DEFAULT_TAB
        openHeroId = null
        pendingPlace = null
        lookRows.clear()
    }

    // ── The question before the open book is replaced or deleted (§6.5) ──
    // Moving inside the book never asks: the draft stays.

    private val _leaveQuestion = MutableStateFlow<CompletableDeferred<Boolean>?>(null)

    /** Set while the question is asked; the dialog of the activity answers it. */
    val leaveQuestion: StateFlow<CompletableDeferred<Boolean>?> = _leaveQuestion.asStateFlow()

    /** True — go on (nothing unsaved, saved, or the person gave the edits up). */
    suspend fun confirmLeaveBook(): Boolean {
        if (store.count == 0) return true
        if (_leaveQuestion.value != null) return false // already asking
        val question = CompletableDeferred<Boolean>()
        _leaveQuestion.value = question
        try {
            return question.await()
        } finally {
            _leaveQuestion.value = null
        }
    }

    /** Ask, then run [action] — in this scope, so a rotation during the question loses nothing. */
    fun leaveBookThen(action: suspend () -> Unit) {
        scope.launch { if (confirmLeaveBook()) action() }
    }

    fun answerLeave(ok: Boolean) { _leaveQuestion.value?.complete(ok) }

    fun discardAndLeave() {
        store.clear()
        answerLeave(true)
    }

    /** «Сохранить» of the question: leaves only when everything was saved, else the question stays with the reason. */
    fun saveAndLeave() {
        scope.launch {
            saver.save()
            if (store.count == 0) answerLeave(true)
        }
    }

    override fun onCleared() { invalidations.cancel() }

    data class PendingPlace(val key: String, val field: String)

    companion object {
        const val DEFAULT_TAB = 4

        /** One writer for the whole process: two view models never race on a file. */
        private val io = Executors.newSingleThreadExecutor { Thread(it, "editor-draft").apply { isDaemon = true } }

        @Volatile private var storage: FileDraftStorage? = null

        private fun storageOf(context: Context): FileDraftStorage = storage ?: synchronized(this) {
            // Not in the cloud backup: an old copy of a draft must not come back on another device.
            storage ?: FileDraftStorage(File(context.applicationContext.noBackupFilesDir, "editor-drafts"), io).also { storage = it }
        }

        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                EditorViewModel(storageOf(context), BackendDraftApi(RetrofitClient.api, HeroRepository(RetrofitClient.heroApi))) as T
        }
    }
}
