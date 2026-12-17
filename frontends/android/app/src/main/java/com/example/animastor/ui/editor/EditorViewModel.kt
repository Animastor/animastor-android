package com.example.animastor.ui.editor

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.animastor.network.BookEvents
import com.example.animastor.network.ConnectivityObserver
import com.example.animastor.network.RetrofitClient
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.ImageStatesResponse
import com.example.animastor.repository.NetworkRecoverySignal
import com.example.animastor.repository.ResourceInvalidations
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

/**
 * The state of the editor that outlives its screens (EDITOR_LAYOUT_V2.md §6):
 * the one draft of the open book, the running save, the open full-screen views,
 * the open row of the quick block and the question before the book is left. Scoped to the activity, so a
 * rotation or a window resize keeps all of it; the draft itself is also on disk
 * and comes back after the process was killed. The position on the tape lives
 * in SharedPositionManager. Web twins: draftWiring.ts, editorPlace.ts, leaveBook.ts.
 */
class EditorViewModel(
    storage: DraftStorage,
    api: DraftApi,
    /** Tests only; the app uses [viewModelScope]. */
    testScope: CoroutineScope? = null,
    /** The network is back: a save it has broken is repeated. */
    network: NetworkRecoverySignal? = null,
    /** Tests only. */
    events: BookEvents? = null,
    imageStates: suspend (bookId: String) -> ImageStatesResponse = { ImageStatesResponse() },
) : ViewModel() {
    private val scope = testScope ?: viewModelScope

    val store = DraftStore(storage)
    val saver = DraftSaver(store, api, scope) { ResourceInvalidations.emitLocal(ResourceInvalidations.Keys.book(it)) }

    /** Edits made on another device: outlives the views, so a hidden editor knows what it missed (§6.3). */
    val events = events ?: BookEvents(RetrofitClient.streamHttpClient, RetrofitClient.baseUrl)

    /** Outdated pictures of the tape (§7.5). */
    val images = ImageStates(scope, imageStates)

    /** The full-screen views over the editor, the top one last (§8). */
    var screens: List<BookScreen> = emptyList()
        set(value) {
            val heroes = field.any(::isHeroes)
            field = value
            // «Герои» (the list or a card) was closed: portraits and looks are written there past the draft.
            if (heroes && value.none(::isHeroes)) images.reread()
        }

    private fun isHeroes(screen: BookScreen) = screen is BookScreen.Heroes || screen is BookScreen.Hero

    /** The chosen «кадр» button: the open sheet, or the inspector of a tablet in landscape (§7.3); a
     *  rotation turns one into the other. null — no sheet, the inspector shows «Модуль». */
    var frame: EditorPlace? = null

    /** The open row of the quick block (a draft field) and «Ещё» of a page (§4). */
    val quickField = MutableStateFlow<String?>(null)
    val quickMore = MutableStateFlow(false)

    /** «Passport in this scene» blocks by scene target: their order and the hero id being typed. */
    val lookRows = mutableMapOf<String, List<LookRow>>()

    /** A draft field to focus once its place is on screen. */
    var pendingPlace: PendingPlace? = null

    /** A change made elsewhere (the assistant, another device): re-read the book before the next save.
     *  Any change, our own too, may have outdated a picture. */
    private val invalidations = scope.launch {
        ResourceInvalidations.events.collect { e ->
            if (e.resource != ResourceInvalidations.Keys.book(store.bookId)) return@collect
            if (e.kind == ResourceInvalidations.Kind.EXTERNAL) store.markBookStale()
            images.reread()
        }
    }

    private val recovery = network?.let { signal ->
        scope.launch {
            signal.restored.collect {
                // The first seconds of a new network may still fail.
                for (wait in listOf(0L, 2_000L, 5_000L)) {
                    if (saver.report.value?.network != true) break
                    delay(wait)
                    if (saver.report.value?.network == true && store.count > 0) saver.start().await()
                }
            }
        }
    }

    init { store.onFieldLeft = { saver.autosave() } }

    /** The draft follows the open book ("" — none). The same book — nothing happens. */
    fun openBook(bookId: String) {
        if (!store.activate(bookId)) return
        saver.dropReport()
        screens = emptyList()
        frame = null
        quickField.value = null
        quickMore.value = false
        pendingPlace = null
        lookRows.clear()
        images.follow(bookId)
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

    override fun onCleared() { invalidations.cancel(); recovery?.cancel() }

    data class PendingPlace(val key: String, val field: String)

    companion object {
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
                EditorViewModel(storageOf(context), BackendDraftApi(RetrofitClient.api, HeroRepository(RetrofitClient.heroApi)),
                    network = ConnectivityObserver(context), imageStates = RetrofitClient.api::getImageStates) as T
        }
    }
}
