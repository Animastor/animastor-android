package com.example.animastor.ui

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.animastor.network.ProgressStream
import com.example.animastor.network.GenProgressStream
import com.example.animastor.repository.GenProgress
import com.example.animastor.repository.GenerateApiV2
import com.example.animastor.repository.GenImageRefsText
import com.example.animastor.repository.GenerateStopRequest
import com.example.animastor.network.ConnectivityObserver
import com.example.animastor.network.RetrofitClient
import com.example.animastor.repository.AssetsStateResponse
import com.example.animastor.repository.BootstrapInProgressException
import com.example.animastor.repository.BookSessionStore
import com.example.animastor.repository.ResilientReloader
import com.example.animastor.repository.ResourceInvalidations
import com.example.animastor.repository.SharedPrefsKeyValueStore
import java.util.concurrent.ConcurrentHashMap
import com.example.animastor.repository.DirtyScene
import com.example.animastor.repository.FailedSceneRef
import com.example.animastor.repository.firstElementPosition
import com.example.animastor.repository.playbackOrder
import com.example.animastor.repository.ImportTxtResponse
import com.example.animastor.repository.LayerConfigUpdate
import com.example.animastor.repository.ReorderChapter
import com.example.animastor.repository.Repository
import com.example.animastor.util.MediaDecoder
import com.example.animastor.util.SimpleDiskCache
import java.io.File
import java.util.Locale
import com.example.animastor.network.PollRequests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * ViewModel for content generation, book loading, and import pipeline.
 *
 * Does NOT manage playback state — that is handled by [PlaybackViewModel].
 * Communicates new chunk availability via [playbackPrepared] so the activity
 * coordinator can inform the player.
 */
class GenerateViewModel(
    application: Application,
    private val _repository: Repository
) : AndroidViewModel(application) {

    val repository: Repository get() = _repository

    companion object {
        private const val TAG = "GenVM"
        const val HERO_SERIES_POLL_MS = 1500L

        val factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = checkNotNull(extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])
                val diskCache = SimpleDiskCache(
                    cacheDir = java.io.File(app.cacheDir, "media-cache"),
                    maxSizeBytes = 256 * 1024 * 1024
                )
                val repo = Repository(RetrofitClient.api, diskCache, RetrofitClient.bootstrapApi)
                return GenerateViewModel(application = app, _repository = repo) as T
            }
        }
    }

    // ── Shared playback data — consumed by MainActivity → PlaybackViewModel ─

    /**
     * Emitted when playback should (re)read the book's queue. VBook 5: it names
     * only the book (and whether it is a soft refresh) — the queue, the order,
     * the background and the media URLs come from GET /playback-queue.
     */
    data class PlaybackPreparation(
        val bookId: String,
        val buildId: String,
        val softRefresh: Boolean = false
    )

    private val _playbackPrepared = MutableSharedFlow<PlaybackPreparation>(replay = 1, extraBufferCapacity = 4)
    val playbackPrepared: SharedFlow<PlaybackPreparation> = _playbackPrepared.asSharedFlow()


    // ── Elapsed timer (client-side) ──────────────────────────────

    /**
     * Wall-clock start timestamp (ms). 0 = not running.
     * MainActivity timer loop reads this directly — no coroutine/StateFlow.
     * When stopped (timerStartedAt == -1L), check [finalElapsedSeconds].
     */
    @Volatile
    var timerStartedAt: Long = 0L
        private set

    /** Final elapsed seconds when timer was stopped (0L if never stopped). */
    @Volatile
    var finalElapsedSeconds: Long = 0L
        private set

    /**
     * True once a generation session has fully completed and the 10s
     * DoneRow display window has expired. Prevents the poll loop from
     * re-displaying stale completed workers from the server.
     * Reset to false when a new generation starts.
     */
    @Volatile
    private var _generationCompleted = false

    /**
     * True when a new generation has just been started but the server may still
     * return stale completed workers from a previous generation. Used to suppress
     * the false green 100% flash on screen.
     * Cleared in [computeProgressRows] when actual new progress is detected.
     */
    @Volatile
    private var _newGenerationPending = false

    /** Start the timer — records wall-clock timestamp. */
    private fun startTimer() {
        timerStartedAt = System.currentTimeMillis()
        finalElapsedSeconds = 0L
    }

    /** The session as [GenerationStartArming] sees it (startGeneration only). */
    private val startPort = object : GenerationStartPort {
        override var timerStartedAt: Long
            get() = this@GenerateViewModel.timerStartedAt
            set(v) { this@GenerateViewModel.timerStartedAt = v }
        override var finalElapsedSeconds: Long
            get() = this@GenerateViewModel.finalElapsedSeconds
            set(v) { this@GenerateViewModel.finalElapsedSeconds = v }
        override var isRegenerating: Boolean
            get() = _isRegenerating.value
            set(v) { _isRegenerating.value = v }
        override var newGenerationPending: Boolean
            get() = _newGenerationPending
            set(v) { _newGenerationPending = v }
        override var generationStatus: GenerationStatus
            get() = _generationStatus.value
            set(v) { _generationStatus.value = v }
        override fun startTimer() = this@GenerateViewModel.startTimer()
        override fun startProgressStream(bookId: String) = this@GenerateViewModel.startProgressStream(bookId)
        override fun stopProgressStream() = this@GenerateViewModel.stopProgressStream()
    }

    /**
     * POST /generate refused up front (409 layer_disabled, 422 book_has_no_text):
     * no task exists — undo what the click armed ([GenerationStartArming.settleRefused]:
     * IDLE / flags false, or, when a generation was already running, its flags
     * and status as they were). Not for the generic failure path (network, 429).
     */
    private fun settleRefusedStart(armed: ArmedStart) {
        GenerationStartArming.settleRefused(startPort, armed)
    }

    /** Stop the timer — preserves final elapsed value, sets state to stopped (-1). */
    private fun stopTimer() {
        if (timerStartedAt > 0L) {
            finalElapsedSeconds = (System.currentTimeMillis() - timerStartedAt) / 1000L
        }
        timerStartedAt = -1L  // -1 = stopped, finalElapsedSeconds holds the final value
    }

    // ═══════════════════════════════════════════════════════════════
    //  GENERATION STATUS (bottom nav icon indicator)
    // ═══════════════════════════════════════════════════════════════

    private val _generationStatus = MutableStateFlow(GenerationStatus.IDLE)
    val generationStatus: StateFlow<GenerationStatus> = _generationStatus.asStateFlow()

    /**
     * Reset generation status to IDLE (called when user opens Generate screen).
     */
    fun resetGenerationStatus() {
        _generationStatus.value = GenerationStatus.IDLE
    }

    /**
     * При входе на экран Generator — проверить, есть ли активная GPU-генерация
     * (унаследованная от предыдущей сессии, восстановленная после restart backend'а).
     *
     * WorkerCounts.active_audio/image/video > 0 означает, что scheduler уже
     * диспатчит задачи на GPU Hub. Восстанавливаем UI-состояние:
     *   - task-aware progress panel state
     *   - _generationStatus = RUNNING (чтобы nav-иконка пульсировала)
     *   - timer (чтобы показывать прошедшее время)
     *
     * Вызывается один раз при загрузке GenerateFragment.onViewCreated.
     */
    /**
     * A hero-card portrait/outfit series was started (POST …/image-refs/candidates
     * returned command_id). It is a real orchestration command, but it did not go
     * through startGeneration, so the Generator nav icon would not pulse. Arm the
     * RUNNING status, the timer and the progress poll; poll GET /generate/progress
     * until this command is terminal, then SUCCESS (or ERROR) — like an ordinary
     * generation (web parity: generateStore.trackHeroSeries).
     */
    fun noteHeroSeriesStarted(commandId: String?) {
        val cid = commandId?.takeIf { it.isNotBlank() } ?: return
        val bid = bookId.takeIf { it.isNotBlank() } ?: return
        val token = ++heroSeriesToken
        val wasRunning = _isRegenerating.value
        _generationStatus.value = GenerationStatus.RUNNING
        _isRegenerating.value = true
        if (timerStartedAt <= 0L) startTimer()
        if (!wasRunning) startProgressStream(bid)
        heroSeriesJob?.cancel()
        heroSeriesJob = viewModelScope.launch {
            var misses = 0
            while (isActive && token == heroSeriesToken) {
                delay(HERO_SERIES_POLL_MS)
                val agg = runCatching { _repository.getGenerateProgress(bid) }.getOrNull() ?: continue
                if (token != heroSeriesToken) return@launch
                val cmd = agg.commands.firstOrNull { it.command_id == cid }
                if (cmd == null) {
                    misses += 1
                    if (misses >= 3) { settleHeroSeries(token, "done", false); return@launch }
                    continue
                }
                if (cmd.status == "active") { misses = 0; continue }
                val othersActive = agg.commands.any { it.command_id != cid && it.status == "active" }
                settleHeroSeries(token, cmd.status, othersActive)
                return@launch
            }
        }
    }

    private fun settleHeroSeries(token: Int, status: String, othersActive: Boolean) {
        if (token != heroSeriesToken) return
        heroSeriesToken += 1
        if (othersActive) return // another generation keeps the pulse and its stream
        _isRegenerating.value = false
        stopProgressStream()
        stopTimer()
        _generationStatus.value = if (status == "failed" || status == "partial") GenerationStatus.ERROR else GenerationStatus.SUCCESS
    }

    suspend fun checkAndRestoreGenerationState() {
        val currentBookId = bookId
        if (currentBookId.isBlank()) return

        if (_isRegenerating.value) {
            Log.d(TAG, "checkAndRestoreGenerationState: user generation already active — skipping restore")
            return
        }

        try {
            val panel = _repository.getGenerateProgressPanel(currentBookId)
            val counts = _repository.getWorkerCounts()
            // The VBook window's source of truth after a reload is /agent-status,
            // not the aborted POST answer (a phone can drop the long POST).
            val agentStatus = runCatching { _repository.getAgentStatus(currentBookId) }.getOrNull()
            restoreVBookProgressFromAgentStatus(agentStatus)
            val hasActiveGpuTasks = panel.any_incomplete
            val vbookRunning = agentStatus?.active == true
            val hasActiveWorkers = hasActiveGpuTasks || counts.active_vbook > 0 || vbookRunning

            if (hasActiveWorkers) {
                Log.i(TAG, "checkAndRestoreGenerationState: active workers found (a=${counts.active_audio} i=${counts.active_image} v=${counts.active_video} vb=${counts.active_vbook}) — restoring generation state")
                _isRegenerating.value = hasActiveGpuTasks
                _generationStatus.value = GenerationStatus.RUNNING
                if (timerStartedAt <= 0L) startTimer()  // Не сбрасываем таймер, если уже запущен
                startProgressStream(currentBookId)
                resetProgressState()
                _uiState.update { it.copy(phase = PlayerPhase.GENERATING) }
            } else {
                Log.d(TAG, "checkAndRestoreGenerationState: no active workers")
            }
        } catch (e: Exception) {
            pollLoginPause.onFailure(e)
            Log.w(TAG, "checkAndRestoreGenerationState failed: ${e.message}")
        }
    }

    /**
     * Fill the VBook progress from the /agent-status poll taken at screen open
     * (web parity, bug 8 of the 01.12 recon): a window that is still running
     * shows its spinner row again; a window that failed while the app was
     * closed shows the red FAILED row (unless that session's row was removed).
     * A paused window stays quiet — its green row belongs to the click that
     * ran it, not to a fresh screen open.
     */
    private fun restoreVBookProgressFromAgentStatus(status: com.example.animastor.repository.AgentStatusResponse?) {
        if (status == null) return
        if (status.session_status == "failed") {
            updateVBookProgress(status)
            val restored = _uiState.value.vbookProgress ?: return
            if (VBookFailures.isFailedAndDismissed(restored, dismissedVBookFailureSessionId)) {
                clearVBookProgress()
                return
            }
            _generationStatus.value = GenerationStatus.ERROR
            return
        }
        if (status.active) {
            updateVBookProgress(status)
            _generationStatus.value = GenerationStatus.RUNNING
        }
    }

    // ── Explicit navigation events (emitted by importBookFromFile) ─
    // FileFragment collects this and switches to the appropriate tab.
    // MainActivity does NOT collect this to avoid double switchToPlayTab().
    sealed class NavigationEvent {
        data class NavigateToGenerate(val reason: String = "") : NavigationEvent()
        data class NavigateToPlay(val reason: String = "") : NavigationEvent()
        data class NavigateToEdit(val reason: String = "") : NavigationEvent()
    }

    // ── «Мои книги» (2026-11-22) ──────────────────────────────────────

    /** A VBook 3.1 book the user tried to open (GET /book → 409 unsupported_vbook_version). */
    data class UnsupportedOpen(val bookId: String, val version: String, val supported: Int)

    /** Where «Открыть» of the Library leads (web openFromLibrary parity). */
    sealed class OpenResult {
        object Play : OpenResult()
        object Generate : OpenResult()
        data class Unsupported(val info: UnsupportedOpen) : OpenResult()
        data class Failed(val message: String) : OpenResult()
    }

    private val _unsupportedBook = MutableStateFlow<UnsupportedOpen?>(null)
    /** The File screen shows it with «Удалить книгу» (the one action left, VBOOK_FORMAT_V4 §9). */
    val unsupportedBook: StateFlow<UnsupportedOpen?> = _unsupportedBook.asStateFlow()

    fun clearUnsupportedBook(bookId: String? = null) {
        if (bookId == null || _unsupportedBook.value?.bookId == bookId) _unsupportedBook.value = null
    }

    /** «Книга открыта» on the server — fire-and-forget, never blocks opening. */
    private fun markOpened(bookId: String) {
        viewModelScope.launch { _repository.markBookOpened(bookId) }
    }

    private fun unsupportedOf(bookId: String, e: Throwable): UnsupportedOpen? {
        val http = e as? retrofit2.HttpException ?: return null
        if (http.code() != 409) return null
        val body = runCatching {
            com.google.gson.JsonParser.parseString(http.response()?.errorBody()?.string() ?: "").asJsonObject
        }.getOrNull()
        val info = com.example.animastor.repository.HeroModel.unsupportedVbook(body) ?: return null
        return UnsupportedOpen(bookId, info.version, info.supported)
    }

    /**
     * «Открыть» of the Library: the book by id, the same warm-up as the
     * import path (position, cover, playbackPrepared), «книга открыта» on the
     * server, then where to go — Play when the book has media, else Generate.
     * A VBook 3.1 book: [OpenResult.Unsupported] + [unsupportedBook] (the
     * previous book stays open).
     */
    suspend fun openBookById(id: String): OpenResult {
        Log.i(TAG, "openBookById: $id")
        resetProgressState()
        clearVBookProgress()
        vbookPollToken++
        generationJob?.cancel()
        generationJob = null
        stopTimer()
        _isRegenerating.value = false
        _unsupportedBook.value = null
        _uiState.update { it.copy(phase = PlayerPhase.LOADING_BOOK, errorMessage = null) }

        val bookData = try {
            _repository.getBook(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val legacy = unsupportedOf(id, e)
            if (legacy != null) {
                _unsupportedBook.value = legacy
                _uiState.update { it.copy(phase = PlayerPhase.IDLE, errorMessage = null) }
                return OpenResult.Unsupported(legacy)
            }
            val msg = e.message ?: "Book not found"
            _uiState.update { it.copy(phase = PlayerPhase.IDLE, errorMessage = msg) }
            return OpenResult.Failed(msg)
        }

        hasUnsavedChanges = false
        _dirtyScenes.value = emptyList()
        persistBookId(id)
        persistBuildId(bookData.manifest?.build_id ?: "")
        markOpened(id)

        // VBook 5: the position after opening is the FIRST element of the
        // server's playback_order (usually the cover page).
        val first = bookData.firstElementPosition()
        if (first != null) {
            SharedPositionManager.navigateTo(chapterId = first.first, sceneId = first.second, unitIndex = 0)
        } else {
            SharedPositionManager.navigateTo(chapterId = null, sceneId = null)
        }
        val hasElements = bookData.playbackOrder().isNotEmpty()
        _playbackPrepared.tryEmit(PlaybackPreparation(bookId = id, buildId = buildId))
        _uiState.update {
            it.copy(
                phase = if (hasElements) PlayerPhase.SCENE_READY else PlayerPhase.IDLE,
                previewImage = null,
                coverImage = null,
                errorMessage = null
            )
        }
        val assets = runCatching { _repository.getAssetsState(id) }.getOrNull()
        return if (hasElements && assets?.has_assets == true) OpenResult.Play else OpenResult.Generate
    }

    private val _navigationEvent = MutableSharedFlow<NavigationEvent>(extraBufferCapacity = 4)
    val navigationEvent: SharedFlow<NavigationEvent> = _navigationEvent.asSharedFlow()

    // ── UI State (generation/import related only) ─────────────────

    private val _uiState = MutableStateFlow(GenUiState())
    val uiState: StateFlow<GenUiState> = _uiState.asStateFlow()

    private val _openBookId = MutableStateFlow("")

    /** The open book as a flow ("" — none): the editor draft follows it (EditorViewModel). */
    val openBookId: StateFlow<String> = _openBookId.asStateFlow()
    var bookId: String
        get() = _openBookId.value
        private set(value) { _openBookId.value = value }
    var buildId: String = ""
        private set

    /**
     * Single source of truth for the persisted book session + per-user
     * logout/login stash (web parity: generateStore.ts BOOK_STORE_KEY /
     * userStashKey). Backed by the "animastor" SharedPreferences.
     */
    val bookSessionStore: BookSessionStore by lazy {
        BookSessionStore(
            SharedPrefsKeyValueStore(
                getApplication<Application>().getSharedPreferences("animastor", 0)
            )
        )
    }

    /**
     * Reload retry/recovery layer on top of ResourceInvalidations
     * (invalidation → reload → network failure → retry/recovery → reload).
     * Shared by Edit/Navigate/Generate/Assistant reload paths. Bounded
     * backoff 1s→2s→5s→10s + a connectivity-restore fast path; no polling.
     */
    val resilientReloader: ResilientReloader by lazy {
        ResilientReloader(ConnectivityObserver(getApplication()))
    }

    @Volatile private var _firstWindowDone = false

    /** Generator polls got 401: paused until sign-in, the screen shows «sign in» ([PollLoginPause]). */
    val pollLoginPause = PollLoginPause()
    val pollsNeedLogin: StateFlow<Boolean> get() = pollLoginPause.paused

    /** Set true when SSE import_complete event arrives (F10). */
    @Volatile private var _importCompleteReceived = false

    init {
        val live = bookSessionStore.loadLive()
        bookId = live.bookId
        buildId = live.buildId

        // ── Invalidation pipeline (data layer) ──────────────────────────
        // When the book bundle is invalidated (AI Assistant patch = EXTERNAL,
        // this client's own entity/structure writes = LOCAL), evict the JSON
        // metadata caches so the next read of any screen re-fetches fresh
        // data. Screen-level re-fetches live in the fragments (Edit/Navigate/
        // Generate/AiAssistant collect the same bus).
        viewModelScope.launch {
            ResourceInvalidations.events.collect { event ->
                val res = event.resource
                if (res == ResourceInvalidations.Keys.BOOK_PREFIX || res.startsWith(ResourceInvalidations.Keys.BOOK_PREFIX)) {
                    _repository.clearBookJsonCaches()
                    Log.d(TAG, "invalidation: $event — cleared book JSON caches")
                }
            }
        }
        // Signed in (or out — the next 401 pauses again): the paused polls run again.
        viewModelScope.launch {
            com.example.animastor.repository.AuthStore.state
                .map { it.user?.id ?: it.user?.username }
                .distinctUntilChanged()
                .collect { pollLoginPause.resume() }
        }
    }

    private fun persistBookId(id: String) {
        bookId = id
        bookSessionStore.persistLive(id, buildId)
    }

    private fun persistBuildId(id: String) {
        buildId = id
        bookSessionStore.persistLive(bookId, id)
    }

    /**
     * Logout isolation (web parity: stashBookSessionForUser). Stash the open
     * book session under the outgoing user's own key and clear the live session
     * (persisted + in-memory), so the previous user's book never survives into
     * the anonymous/guest context. The book itself stays owned by the user in
     * the DB — only the client-side session pointer moves.
     */
    fun stashBookSessionForUser(userId: String?) {
        bookSessionStore.stashForUser(userId)
        bookId = ""
        buildId = ""
        _uiState.update {
            it.copy(
                phase = PlayerPhase.IDLE,
                previewImage = null,
                coverImage = null,
                errorMessage = null
            )
        }
        Log.i(TAG, "stashBookSessionForUser: stashed + cleared live session for user=$userId")
    }

    /**
     * Login restore (web parity: restoreStashedBookSessionForUser). Re-attach
     * this user's stashed session (unless a live one already exists) and sync
     * the in-memory pointers so restoreBookSession() picks it up.
     */
    fun restoreStashedBookSessionForUser(userId: String?) {
        bookSessionStore.restoreStashedForUser(userId)
        val live = bookSessionStore.loadLive()
        bookId = live.bookId
        buildId = live.buildId
        if (live.bookId.isNotBlank()) {
            Log.i(TAG, "restoreStashedBookSessionForUser: re-attached ${live.bookId} for user=$userId")
        }
    }

    private var generationJob: Job? = null

    /** Hero-card series (a real image_reference command): the nav-icon pulse watcher. */
    private var heroSeriesJob: Job? = null
    private var heroSeriesToken = 0

    /**
     * Monotonic token for VBook poll generations: incremented on every
     * startVBookGeneration so a cancelled/superseded poll loop (or its failure
     * handler) can detect it is stale and never touch the UI or timer of a
     * newer session. Mirrors the mobile web's vbookPollToken.
     */
    private var vbookPollToken = 0

    /** The agent session whose FAILED row the user removed with ✕ (the backend
     *  keeps reporting the same terminal session until a new window runs). */
    private var dismissedVBookFailureSessionId: String? = null

    /** `true` while this client's POST /bootstrap | /bootstrap-next-window is
     *  in flight (repeated-tap guard; web parity: poll.isBootstrapInFlight). */
    @Volatile
    private var bootstrapInFlight = false

    // ── Layer defaults ────────────────────────────────────────────

    var imageEnabled: Boolean = true
        private set

    private val _audioEnabled = MutableStateFlow(true)
    val audioEnabledFlow: StateFlow<Boolean> = _audioEnabled.asStateFlow()

    private val _videoEnabled = MutableStateFlow(true)
    val videoEnabledFlow: StateFlow<Boolean> = _videoEnabled.asStateFlow()

    private val _vbookEnabled = MutableStateFlow(true)
    val vbookEnabledFlow: StateFlow<Boolean> = _vbookEnabled.asStateFlow()

    private val _hasAssets = MutableStateFlow(false)
    val hasAssetsFlow: StateFlow<Boolean> = _hasAssets.asStateFlow()

    private val _layerConfigLoaded = MutableStateFlow(false)
    val layerConfigLoadedFlow: StateFlow<Boolean> = _layerConfigLoaded.asStateFlow()

    /** IMAGE_REFERENCES.md §2, §8.1: the actual path of the book from GET /layer-config. */
    private val _imagePath = MutableStateFlow<ImageProfile?>(null)
    val imagePathFlow: StateFlow<ImageProfile?> = _imagePath.asStateFlow()

    // ── Layer-config write serialization (E2E 02.11) ─────────────
    // One PUT per user action: LayerConfigSync coalesces one action's
    // setters, keeps at most one PUT on the wire and always sends the latest
    // flags (a stale image=true landed 0.36 s after the user switched it off).

    /** True while a layer-config PUT is unconfirmed — toggle chips disabled. */
    private val _layerConfigSaving = MutableStateFlow(false)
    val layerConfigSavingFlow: StateFlow<Boolean> = _layerConfigSaving.asStateFlow()

    /** VBook 5: PUT /layer-config of a book without a `books` row → 409
     *  `book_not_registered`. The screen says so in plain words (i18n key). */
    private val _layerConfigError = MutableStateFlow<String?>(null)
    val layerConfigErrorFlow: StateFlow<String?> = _layerConfigError.asStateFlow()

    fun consumeLayerConfigError() {
        _layerConfigError.value = null
    }

    private val layerSync = LayerConfigSync(
        initial = LayerFlags(
            audio = _audioEnabled.value,
            image = imageEnabled,
            video = _videoEnabled.value,
            vbook = _vbookEnabled.value
        ),
        persist = { flags -> persistLayerFlags(flags) },
        onChange = { state ->
            _layerConfigSaving.value = state.pending
            state.lastError?.let { Log.w(TAG, "persistLayerConfig failed: $it (will retry on next toggle)") }
        }
    )

    // ── Parallel / Subagent AI Analysis (web parity f661a922) ────
    // analysisMode governs the orchestrator path the backend uses for the
    // first AI phase (characters + locations + voices). Defaults to
    // 'sequential' so every existing book keeps legacy behaviour until
    // VBook settings opts in. analysisParallelism caps the number of
    // concurrent LLM requests the orchestrator dispatches (1..8).
    // Both are sourced from /book/:id/layer-config on every loadLayerConfig
    // call — backend authoritative, defaults match layer-config DEFAULTS
    // on the server so a missing field never flips the mode.

    /** Coerced to "sequential" | "parallel" (backend _clampAnalysisMode parity). */
    var analysisMode: String = "sequential"
        private set

    /** Concurrency limit 1..8, default 3 (backend _clampInt parity). */
    var analysisParallelism: Int = 3
        private set

    fun setAnalysisMode(mode: String) {
        val clamped = analysisModeFromWire(mode)
        analysisMode = clamped
        viewModelScope.launch {
            runCatching {
                bookId.takeIf { it.isNotBlank() }?.let {
                    _repository.putLayerConfig(it, LayerConfigUpdate(analysis_mode = clamped))
                }
            }.onFailure { e -> Log.w(TAG, "setAnalysisMode failed: ${e.message}") }
        }
    }

    fun setAnalysisParallelism(value: Int) {
        val clamped = value.coerceIn(1, 8)
        analysisParallelism = clamped
        viewModelScope.launch {
            runCatching {
                bookId.takeIf { it.isNotBlank() }?.let {
                    _repository.putLayerConfig(it, LayerConfigUpdate(analysis_parallelism = clamped))
                }
            }.onFailure { e -> Log.w(TAG, "setAnalysisParallelism failed: ${e.message}") }
        }
    }

    fun audioEnabled(): Boolean = _audioEnabled.value
    fun videoEnabled(): Boolean = _videoEnabled.value
    fun vbookEnabled(): Boolean = _vbookEnabled.value
    fun hasAssets(): Boolean = _hasAssets.value

    fun setAudioEnabled(enabled: Boolean) {
        _audioEnabled.value = enabled
        requestLayerConfig()
    }

    fun setImageEnabled(enabled: Boolean) {
        imageEnabled = enabled
        requestLayerConfig()
    }

    fun setVideoEnabled(enabled: Boolean) {
        _videoEnabled.value = enabled
        requestLayerConfig()
    }

    fun setVBookEnabled(enabled: Boolean) {
        _vbookEnabled.value = enabled
        requestLayerConfig()
    }

    /**
     * Hand the CURRENT flags to the writer and flush. Rapid clicks collapse:
     * every flush re-reads the desired flags, so at most one PUT is on the
     * wire and it always carries the final state.
     */
    private fun requestLayerConfig() {
        layerSync.request(
            LayerFlags(
                audio = _audioEnabled.value,
                image = imageEnabled,
                video = _videoEnabled.value,
                vbook = _vbookEnabled.value
            )
        )
        viewModelScope.launch { layerSync.flush() }
    }

    suspend fun loadLayerConfig() {
        val currentBookId = bookId
        if (currentBookId.isBlank()) {
            _imagePath.value = null
            _layerConfigLoaded.value = true
            return
        }
        runCatching { _repository.getLayerConfig(currentBookId) }
            .onSuccess { cfg ->
                _imagePath.value = ImageProfile.of(cfg)
                _audioEnabled.value = cfg.audio_enabled
                imageEnabled = cfg.image_enabled
                _videoEnabled.value = cfg.video_enabled
                _vbookEnabled.value = cfg.vbook_enabled
                // Milestone #2 — backend authoritative. Any value other than
                // "parallel" maps to "sequential"; parallelism clamped to [1,8]
                // (same coercion as the Settings page).
                analysisMode = analysisModeFromWire(cfg.analysis_mode)
                cfg.analysis_parallelism?.let { analysisParallelism = it.coerceIn(1, 8) }
                // Server state is the new baseline; a PUT already on the wire
                // is not clobbered (reset is a no-op while in flight).
                layerSync.reset(
                    LayerFlags(
                        audio = cfg.audio_enabled,
                        image = cfg.image_enabled,
                        video = cfg.video_enabled,
                        vbook = cfg.vbook_enabled
                    )
                )
                _layerConfigLoaded.value = true
                Log.i(TAG, "loadLayerConfig: a=${cfg.audio_enabled} i=${cfg.image_enabled} v=${cfg.video_enabled} vb=${cfg.vbook_enabled} am=$analysisMode ap=$analysisParallelism")
            }
            .onFailure { e ->
                pollLoginPause.onFailure(e)
                Log.w(TAG, "loadLayerConfig failed: ${e.message}")
                _imagePath.value = null
                _layerConfigLoaded.value = true
            }
    }

    suspend fun refreshAssetsState() {
        val currentBookId = bookId
        if (currentBookId.isBlank()) {
            _hasAssets.value = false
            return
        }
        if (pollLoginPause.paused.value) return // 401 — no use asking again until sign-in
        runCatching { _repository.getAssetsState(currentBookId) }
            .onSuccess { state ->
                _hasAssets.value = state.has_assets
                Log.d(TAG, "refreshAssetsState: has_assets=${state.has_assets} (audio=${state.audio_ready}/${state.total}, pages=${state.pages?.total})")
            }
            .onFailure { e ->
                pollLoginPause.onFailure(e)
                Log.w(TAG, "refreshAssetsState failed: ${e.message}")
            }
    }

    private suspend fun persistLayerFlags(flags: LayerFlags) {
        val currentBookId = bookId
        if (currentBookId.isBlank()) return
        val cfg = try {
            _repository.putLayerConfig(currentBookId, LayerConfigUpdate(
                audio_enabled = flags.audio,
                image_enabled = flags.image,
                video_enabled = flags.video,
                vbook_enabled = flags.vbook
            ))
        } catch (e: retrofit2.HttpException) {
            // 409 book_not_registered: the book has no `books` row — the same key
            // as web (`layer_config_not_registered`), never the server's English.
            if (e.code() == 409) {
                val body = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                if (body?.contains("book_not_registered") == true) {
                    _layerConfigError.value = "layer_config_not_registered"
                }
            }
            throw e
        }
        Log.i(TAG, "persistLayerConfig: a=${cfg.audio_enabled} i=${cfg.image_enabled} v=${cfg.video_enabled} vb=${cfg.vbook_enabled}")
    }

    // ── Generation ───────────────────────────────────────────────

    data class GenerationRequest(
        val workerTypes: List<String>,
        val scope: String,
        val chapterId: String?,
        val sceneId: String?,
        /** The chapter of the current page (null for the cover) — `current_chapter` at `_pages`. */
        val pageChapterId: String? = null,
        /** «Сгенерировать недостающее» = missing (default), «Перегенерировать» = all (ADR §11.2). */
        val mode: String = GenerateApiV2.MODE_MISSING,
    )

    /** The last command the Generator sent (POST /generate answer). */
    @Volatile private var _lastCommandId: String? = null
    val lastCommandId: String? get() = _lastCommandId

    sealed class GenerationResult {
        data class Started(
            val dirty: Int,
            val scope: String,
            val commandId: String = "",
            val existing: Boolean = false,
            val jobsCreated: Int = 0,
            val skippedReady: Int = 0,
        ) : GenerationResult()
        data class Failed(val message: String) : GenerationResult()
        /** Stage 155: POST /generate 409 layer_disabled — no task was created. */
        data class LayerDisabled(val workerTypes: List<String>) : GenerationResult()
        /** 2026-11-24: POST /generate 422 book_has_no_text — a blank book, no task was created. */
        object BookHasNoText : GenerationResult()
        /** AUTO_VOICE_REFERENCE.md: 409 voice_reference_required / auto_exhausted — no task was created. */
        data class VoiceRequired(val autoExhausted: Boolean, val characterIds: List<String>) : GenerationResult()
        /** IMAGE_REFERENCES.md §5.2: 409 image_reference_required / image_reference_auto_exhausted — no task was created. */
        data class ImageRefRequired(val autoExhausted: Boolean, val characterIds: List<String>) : GenerationResult()
    }

    fun startGeneration(
        req: GenerationRequest,
        action: GeneratorCommands.UserAction?,
        onResult: (GenerationResult) -> Unit
    ) {
        if (bookId.isBlank()) {
            onResult(GenerationResult.Failed("No book"))
            return
        }
        // reports/2026-11-04/regenerate-sweep-fix.md — fail-closed: a GPU
        // command only from a click handler (no action → no request, no
        // RUNNING state). Web parity: generateStore.startGeneration.
        if (!GeneratorCommands.mayStart(action)) {
            Log.w(TAG, "startGeneration refused: no explicit user action")
            onResult(GenerationResult.Failed("no_user_action"))
            return
        }
        val clickAction = action!!
        // Status RUNNING, session flags, timer and progress stream — armed
        // before the POST and recorded (with the session as it was) so that an
        // up-front refusal can undo them (web parity: settleRefusedStart).
        val armed = GenerationStartArming.arm(startPort, bookId)
        // «Следующая команда генерации тоже убирает её»: a new GPU command
        // removes the red VBook failure row (a terminal notice, not live work).
        if (_uiState.value.vbookProgress?.stage == VBookStage.FAILED) dismissVBookFailure()

        // 🔧 FIX: Don't cancel previous generationJob — parallel generations are
        // independent. The POST /generate call is fire-and-forget; its response
        // handler only updates local state (buildId, cache). Cancelling would
        // prevent the new generation from updating buildId, but more importantly
        // it would break the pattern of independent parallel workers.
        viewModelScope.launch {
            // Preserve VBook progress and import messages when GPU generation starts
            // while VBook (AI agent) is still processing text windows.
            val prevVBook = _uiState.value.vbookProgress
            val prevImportMsgs = _uiState.value.importProgressMessages
            _uiState.update { it.copy(
                phase = PlayerPhase.GENERATING,
                vbookProgress = prevVBook,
                importProgressMessages = prevImportMsgs
            )}
            runCatching {
                // Generate API v2 (ADR §11.1): POST /generate, one client_action_id
                // per click (the UserAction id); the answer is {command_id, existing,
                // summary} — build_id is not read (there is none).
                val body = GeneratorCommands.request(
                    req.workerTypes, req.scope, req.chapterId, req.sceneId,
                    clickAction, req.mode, req.pageChapterId
                )
                    ?: throw IllegalStateException("no position for scope ${req.scope}")
                _repository.generate(bookId, body)
            }.onSuccess { res ->
                Log.i(TAG, "startGeneration: command ${res.command_id} existing=${res.existing} mode=${res.mode} summary=${res.summary}")
                _lastCommandId = res.command_id
                hasUnsavedChanges = false
                _repository.clearCache()
                _uiState.update { it.copy(phase = PlayerPhase.SCENE_READY) }
                onResult(GenerationResult.Started(
                    dirty = 0, scope = req.scope, commandId = res.command_id, existing = res.existing,
                    jobsCreated = res.summary?.jobs_created ?: 0, skippedReady = res.summary?.skipped_ready ?: 0,
                ))
                viewModelScope.launch { refreshAssetsState() }
            }.onFailure { e ->
                if (e is CancellationException) {
                    Log.i(TAG, "startGeneration cancelled")
                    onResult(GenerationResult.Failed("cancelled"))
                } else {
                    Log.e(TAG, "startGeneration failed: ${e.message}", e)
                    val http = e as? retrofit2.HttpException
                    val body = runCatching { http?.response()?.errorBody()?.string() }.getOrNull()
                    when (val err = TaskStatusHelpers.classifyStartError(http?.code(), body, e.message ?: "unknown", req.workerTypes)) {
                        is TaskStatusHelpers.StartError.LayerDisabled -> {
                            // Nothing runs — do not leave the session "regenerating",
                            // nor the timer / stream this click armed.
                            settleRefusedStart(armed)
                            onResult(GenerationResult.LayerDisabled(err.workerTypes))
                        }
                        is TaskStatusHelpers.StartError.Other -> onResult(GenerationResult.Failed(err.message))
                        is TaskStatusHelpers.StartError.BookHasNoText -> {
                            // Nothing runs — do not leave the session "regenerating",
                            // nor the timer / stream this click armed.
                            settleRefusedStart(armed)
                            onResult(GenerationResult.BookHasNoText)
                        }
                        is TaskStatusHelpers.StartError.VoiceRequired -> {
                            settleRefusedStart(armed)
                            onResult(GenerationResult.VoiceRequired(err.autoExhausted, err.characterIds))
                        }
                        is TaskStatusHelpers.StartError.ImageRefRequired -> {
                            settleRefusedStart(armed)
                            onResult(GenerationResult.ImageRefRequired(err.autoExhausted, err.characterIds))
                        }
                    }
                }
            }
        }
    }

    /**
     * Stage 155 — «Повторить» / «Продолжить» for a blocked / interrupted row.
     * Never automatic: the user presses the button and a NEW explicit
     * POST /generate with the row's worker type and scope is sent.
     * Returns false when the row has nothing to repeat.
     */
    fun retryStoppedTask(row: TaskRow, action: GeneratorCommands.UserAction, onResult: (GenerationResult) -> Unit): Boolean {
        val cmd = TaskStatusHelpers.retryCommandFor(row.state, row.type, row.scope, row.chapterId, row.sceneId)
            ?: return false
        startGeneration(GenerationRequest(cmd.workerTypes, cmd.scope, cmd.chapterId, cmd.sceneId), action, onResult)
        return true
    }

    /**
     * Apply whatever generation results are available — refreshes the player
     * with the latest scenes so the user hears newly generated content.
     *
     * Builds scene list from book JSON (the canonical source of truth),
     * not from chunk metadata. TTS pipeline is decoupled from playback.
     *
     * Called when:
     *   - All workers complete successfully (DoneRow cycle expires)
     *   - Generation is cancelled but some content was generated
     *   - Progress is stuck and deemed complete (backend idle, no progress)
     */
    fun applyGenerationResults() {
        if (!_isRegenerating.value) {
            stopTimer()
        }

        viewModelScope.launch {
            // VBook 5: the event names only the book — the player re-reads
            // GET /playback-queue itself (its URLs, order and readiness).
            Log.i(TAG, "applyGenerationResults: emitting playbackPrepared (softRefresh) for $bookId")
            _playbackPrepared.tryEmit(PlaybackPreparation(
                bookId = bookId,
                buildId = buildId,
                softRefresh = true
            ))
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  VBOOK GENERATION (AI agent bootstrap, not GPU)
    // ═══════════════════════════════════════════════════════════════

    /**
     * Start VBook AI agent generation. Calls bootstrap or resume on the
     * backend and shows real-time progress via SSE + polling.
     * This is NOT GPU generation — it creates/updates the book structure.
     */
    fun startVBookGeneration() {
        val bid = bookId.takeIf { it.isNotBlank() } ?: return
        // Repeated-tap guard (bootstrap idempotency): while this client's POST
        // /bootstrap | /bootstrap-next-window is in flight a second start is
        // ignored — before, it cancelled the first call (the server run went
        // on) and sent a second POST = a second run of the window.
        if (bootstrapInFlight) {
            Log.w(TAG, "startVBookGeneration: bootstrap already in flight — repeated start ignored")
            return
        }
        Log.i(TAG, "startVBookGeneration: $bid")
        _generationStatus.value = GenerationStatus.RUNNING
        // Mark the session regenerating (mirrors startGeneration) so the shared
        // wall-clock timer is NOT stopped when the VBook agent finishes — both
        // while audio/image/video stages are still running, and in the pure-VBook
        // flow at the end of each window. Without this, stopTimer() in
        // pollVBookProgress/applyGenerationResults ran BEFORE the frozen elapsed
        // of the green COMPLETED row was computed, so the 100% row showed
        // 00:00:00 instead of the real window time — the reported "timer shows
        // zeros at 100%" bug. (The timer is stopped later by the normal
        // finalise path ~10s after the completed row appears.)
        _isRegenerating.value = true

        // Don't reset _generationCompleted here — let _newGenerationPending
        // gate the UI until VBook progress or server workers appear.
        _newGenerationPending = true
        _uiState.update { it.copy(vbookProgress = VBookProgress(stage = VBookStage.ANALYZING)) }
        // Parallel AI Analysis (Milestone #2): wipe per-task rows from a
        // previous run before the new generation's events arrive — the
        // first SSE 'analysis' events re-populate the panel fresh.
        resetAnalysisState()
        // Manual per-window mode: one click = one window = one generation. The
        // timer always starts fresh for the new window (no survival across
        // windows); the previous window's finalise already stopped it.
        startTimer()
        startProgressStream(bid)
        _importCompleteReceived = false

        generationJob?.cancel()
        val token = ++vbookPollToken
        bootstrapInFlight = true
        generationJob = viewModelScope.launch {
            runCatching {
                try {
                    val status = runCatching { _repository.getLazyBookStatus(bid) }.getOrNull()
                    val needsBootstrap = status?.ready != true
                    // One POST, no retry (Repository → RetrofitClient.bootstrapApi).
                    if (needsBootstrap) {
                        Log.i(TAG, "startVBookGeneration: calling bootstrapBook")
                        _repository.bootstrapBook(bid)
                    } else {
                        Log.i(TAG, "startVBookGeneration: calling bootstrapNextWindow")
                        _repository.bootstrapNextWindow(bid)
                    }
                } finally {
                    bootstrapInFlight = false
                }
            }.onSuccess {
                pollVBookProgress(bid, token)
            }.onFailure { e ->
                // A superseded generation (new startVBookGeneration / import /
                // cancel) cancelled this job — its failure must not tear down
                // the UI or timer of the newer session.
                if (token != vbookPollToken) return@onFailure
                if (e is BootstrapInProgressException) {
                    // 409: another run of this book holds the server lock —
                    // follow its progress, not an error (web parity).
                    Log.i(TAG, "startVBookGeneration: bootstrap_in_progress — following the running window")
                    pollVBookProgress(bid, token)
                    return@onFailure
                }
                Log.w(TAG, "startVBookGeneration failed: ${e.message}")
                // A client-side abort (OkHttp timeout / network blip) does NOT
                // stop the backend agent — the bootstrap route keeps processing
                // the window. Reconcile with the real agent state before tearing
                // the UI down: if it is still running (or the window already
                // finished, paused), keep the progress block + timer alive and
                // let the poller track it to completion. Only tear down on a
                // genuine failure (no active session). Mirrors the mobile web.
                val agentStatus = runCatching { _repository.getAgentStatus(bid) }.getOrNull()
                val agentStillAlive = agentStatus != null &&
                    (agentStatus.active || agentStatus.session_status == "paused")
                if (agentStillAlive) {
                    Log.i(TAG, "startVBookGeneration: agent still active after client-side failure — keeping UI alive")
                    pollVBookProgress(bid, token)
                } else if (agentStatus?.session_status == "failed") {
                    // The window died (a phone can drop the long POST): show the
                    // reason instead of silently clearing the progress block.
                    Log.w(TAG, "startVBookGeneration: window failed — showing the FAILED row")
                    updateVBookProgress(agentStatus)
                    _generationStatus.value = GenerationStatus.ERROR
                } else {
                    Log.w(TAG, "startVBookGeneration: no active agent session — tearing down")
                    clearVBookProgress()
                    stopTimer()
                }
            }
        }
    }

    /**
     * Poll /agent-status until the VBook agent completes.
     * Updates [vbookProgress] for the Generate screen progress display.
     * Exits early when SSE import_complete event arrives.
     */
    private suspend fun pollVBookProgress(bId: String, token: Int) {
        var consecutiveInactive = 0
        val maxInactive = 2
        // Safety net against a stuck backend (agent-status reports active
        // forever). NOT a generation deadline: the loop terminates on its own
        // once the agent reports inactive twice. Long single-window runs (the
        // reported multi-minute stages) must never be cut short by this cap, so
        // it sits far above any realistic generation — matching the mobile web.
        val maxPollTimeMs = 60 * 60 * 1000L
        val startTime = System.currentTimeMillis()
        var safetyCapTripped = false

        while (consecutiveInactive < maxInactive) {
            // A newer generation superseded this poll — leave its UI alone.
            if (token != vbookPollToken) return
            if (_importCompleteReceived) {
                Log.i(TAG, "[VBookPoll] import_complete SSE received — marking completed")
                // Preserve the last-known window counters: the completed row
                // must show the real final counter (e.g. "3/3"), not "1/1".
                _uiState.update { state ->
                    state.copy(vbookProgress = state.vbookProgress?.copy(stage = VBookStage.COMPLETED))
                }
                break
            }
            if (System.currentTimeMillis() - startTime > maxPollTimeMs) {
                safetyCapTripped = true
                Log.w(TAG, "[VBookPoll] safety timeout (${maxPollTimeMs}ms)")
                break
            }
            delay(2000)
            try {
                val status = _repository.getAgentStatus(bId)

                // 'paused' = the current window is complete; the agent is idle,
                // waiting for the user to press "Генерировать далее" (manual
                // continuation — one window per click). Finalize this window
                // immediately with the real counter (e.g. "3/3") — never
                // auto-advance to the next window.
                // Failed window: terminal. Show the reason (FAILED row) and stop
                // this loop WITHOUT the success handoff (no SUCCESS, no
                // applyGenerationResults, no green “Done”).
                if (status.session_status == "failed") {
                    updateVBookProgress(status)
                    _generationStatus.value = GenerationStatus.ERROR
                    return
                }

                if (status.session_status == "paused") {
                    if (status.progress_msg != null) {
                        updateVBookProgress(status)
                    }
                    _uiState.update { state ->
                        state.copy(vbookProgress = state.vbookProgress?.copy(stage = VBookStage.COMPLETED))
                    }
                    break
                }

                if (status.active && status.progress_msg != null) {
                    consecutiveInactive = 0
                    updateVBookProgress(status)
                } else if (!status.active) {
                    consecutiveInactive++
                    if (status.progress_msg != null) {
                        updateVBookProgress(status)
                    }
                    if (consecutiveInactive >= maxInactive) {
                        // Preserve the last-known window counters so the
                        // completed row shows the real final counter (e.g.
                        // "3/3"), not "1/1".
                        _uiState.update { state ->
                            state.copy(vbookProgress = state.vbookProgress?.copy(stage = VBookStage.COMPLETED))
                        }
                    }
                } else {
                    // active=true but no message — agent between steps
                    consecutiveInactive = 0
                }
            } catch (e: Exception) {
                // Never swallow cancellation — a cancelled poll must exit via the
                // token guard (or propagate), not continue to stopTimer() below.
                if (e is CancellationException) throw e
                consecutiveInactive++
                Log.w(TAG, "[VBookPoll] failed: ${e.message} (x$consecutiveInactive)")
                delay(3000)
            }
        }
        // A newer generation superseded this poll while it was running.
        if (token != vbookPollToken) return

        // If the safety cap tripped, probe the real agent state before deciding:
        // a still-working agent (running, or paused between windows) must NOT be
        // finalised — SUCCESS + stopTimer would freeze the timer mid-generation.
        // The 1.5s panel poll (checkVBookAgentStatus) keeps tracking it instead.
        if (safetyCapTripped) {
            Log.w(TAG, "[VBookPoll] safety cap reached — probing agent state")
            try {
                val status = _repository.getAgentStatus(bId)
                if (!status.active) {
                    _uiState.update { state ->
                        state.copy(vbookProgress = state.vbookProgress?.copy(stage = VBookStage.COMPLETED))
                    }
                    _generationStatus.value = GenerationStatus.SUCCESS
                    if (!_isRegenerating.value) stopTimer()
                    applyGenerationResults()
                } else {
                    Log.w(TAG, "[VBookPoll] agent still active after safety cap — leaving UI alive")
                }
                return
            } catch (e: Exception) {
                // Never swallow cancellation (same reason as the poll loop above).
                if (e is CancellationException) throw e
                Log.w(TAG, "[VBookPoll] safety-cap probe failed: ${e.message}")
            }
        }

        _generationStatus.value = GenerationStatus.SUCCESS
        if (!_isRegenerating.value) stopTimer()
        Log.i(TAG, "[VBookPoll] done — refreshing player with new scenes")
        applyGenerationResults()
    }

    fun cancelGeneration() {
        Log.i(TAG, "cancelGeneration: $bookId")
        if (bookId.isBlank()) return
        _generationStatus.value = GenerationStatus.IDLE
        _newGenerationPending = false
        stopTimer()  // 🕐 отмена — останавливаем таймер
        stopProgressStream()  // ❄ закрываем SSE канал
        resetProgressState()
        // Parallel AI Analysis (Milestone #2): when the user cancels mid-run,
        // any in-flight analysis rows must be frozen/cleared so the UI stops
        // spinning. Backend may publish a few late SSE events after this;
        // they will only re-populate rows on the next run's events.
        resetAnalysisState()
        viewModelScope.launch {
            runCatching {
                // Generate API v2: the book stop ({} — commands, jobs and VBook sessions)
                _repository.generateStop(bookId, GenerateStopRequest())
            }.onSuccess {
                Log.i(TAG, "cancelGeneration: backend cancelled successfully")
            }.onFailure { e ->
                Log.w(TAG, "cancelGeneration: backend call failed: ${e.message}")
            }
            generationJob?.cancel()
            generationJob = null
            _isRegenerating.value = false
            _uiState.update { it.copy(phase = PlayerPhase.IDLE, errorMessage = null) }

            // Refresh player with whatever content was generated so far.
            // Even if some layers failed or the user cancelled mid-generation,
            // any successfully generated content should be playable immediately
            // instead of the player staying on stale cache.
            if (hasAnyProgress()) {
                Log.i(TAG, "cancelGeneration: content was generated — refreshing player")
                applyGenerationResults()
            } else {
                Log.i(TAG, "cancelGeneration: no content generated — skipping player refresh")
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  UNIFIED IMPORT (F14) — server-side format detection
    // ═══════════════════════════════════════════════════════════════

    fun importBookFromFile(file: File) {
        Log.i(TAG, "importBookFromFile: ${file.name}")
        // Сброс worker tracking и vbook прогресса от предыдущей сессии,
        // чтобы избежать двух прогресс-баров при повторном открытии.
        resetProgressState()
        clearVBookProgress()
        // A new import starts a fresh session: invalidate any in-flight VBook
        // poll job (so its failure handler can never touch the new UI) and stop
        // the previous session's timer explicitly — the old implicit stop came
        // from the cancelled job's teardown, which the token guard now suppresses.
        vbookPollToken++
        generationJob?.cancel()
        generationJob = null
        stopTimer()
        hasUnsavedChanges = false
        _dirtyScenes.value = emptyList()
        _isRegenerating.value = false
        _importCompleteReceived = false

        generationJob = viewModelScope.launch {
            try {
                _uiState.update { it.copy(phase = PlayerPhase.LOADING_BOOK, errorMessage = null) }

                val importRes = _repository.importBook(file)
                val bId = importRes.book_id
                persistBookId(bId)
                markOpened(bId)
                _unsupportedBook.value = null

                when (importRes.format) {
                    "vbook" -> {
                        // ── VBOOK path ──
                        persistBuildId(importRes.build_id ?: "")
                        runCatching { _repository.snapshotBook(bId) }

                        // VBook 5: position after import = the first element of
                        // the server's playback_order.
                        val bookData = runCatching { _repository.getBook(bId) }.getOrNull()
                        val first = bookData?.firstElementPosition()
                        if (first != null) {
                            SharedPositionManager.navigateTo(
                                chapterId = first.first,
                                sceneId = first.second,
                                unitIndex = 0
                            )
                        } else {
                            SharedPositionManager.navigateTo(chapterId = null, sceneId = null)
                        }
                        val hasElements = bookData?.playbackOrder()?.isNotEmpty() == true

                        _uiState.update {
                            it.copy(
                                phase = PlayerPhase.DOWNLOADING,
                                previewImage = null,
                                coverImage = null,
                                errorMessage = null
                            )
                        }

                        _playbackPrepared.tryEmit(PlaybackPreparation(
                            bookId = bId,
                            buildId = buildId
                        ))

                        _uiState.update { it.copy(phase = if (hasElements) PlayerPhase.SCENE_READY else PlayerPhase.IDLE) }

                        // VBook: есть элементы → Play, иначе → Generate
                        if (hasElements) {
                            _navigationEvent.tryEmit(
                                NavigationEvent.NavigateToPlay("vbook_import_complete")
                            )
                        } else {
                            _navigationEvent.tryEmit(
                                NavigationEvent.NavigateToGenerate("vbook_no_scenes")
                            )
                        }
                    }
                    "txt" -> {
                        // ── TXT path (SIMPLIFIED: import only, no auto-generation) ──
                        // build_id is owned by the backend (resolved from manifest.json).
                        // The thin client just stores whatever the import response carries.
                        persistBuildId(importRes.build_id ?: "")

                        _uiState.update { it.copy(
                            phase = PlayerPhase.IMPORTING_TXT,
                            importStage = ImportStage.VALIDATING,
                            importProgress = 0.1f,
                            importProgressMessages = listOf(
                                "✓ File selected",
                                "✓ TXT read",
                                "✓ Encoding detected",
                                "✓ VBook structure created"
                            )
                        )}

                        // Position = the first element of playback_order.
                        val bookForNav = runCatching { _repository.getBook(bId) }.getOrNull()
                        val first = bookForNav?.firstElementPosition()
                        if (first != null) {
                            SharedPositionManager.navigateTo(
                                chapterId = first.first,
                                sceneId = first.second,
                                unitIndex = 0
                            )
                        } else {
                            SharedPositionManager.navigateTo(chapterId = null, sceneId = null)
                        }
                        val txtHasElements = bookForNav?.playbackOrder()?.isNotEmpty() == true

                        _playbackPrepared.tryEmit(PlaybackPreparation(
                            bookId = bId,
                            buildId = buildId
                        ))

                        _generationCompleted = true
                        _uiState.update { it.copy(
                            importStage = ImportStage.DONE,
                            importProgress = 1f,
                            vbookProgress = VBookProgress(stage = VBookStage.IDLE),
                            phase = if (txtHasElements) PlayerPhase.SCENE_READY else PlayerPhase.IDLE,
                        )}

                        // TXT: если есть ассеты → Play (контент уже сгенерирован),
                        // иначе → Generate (нужно запустить VBook генерацию).
                        val txtAssets = runCatching { _repository.getAssetsState(bId) }.getOrNull()
                        val txtHasAssets = txtAssets?.has_assets == true
                        if (txtHasAssets) {
                            _navigationEvent.tryEmit(
                                NavigationEvent.NavigateToPlay("txt_reimport_has_assets")
                            )
                        } else {
                            _navigationEvent.tryEmit(
                                NavigationEvent.NavigateToGenerate("txt_import_complete")
                            )
                        }
                        Log.i(TAG, "importBookFromFile (txt): ready, has_elements=$txtHasElements has_assets=$txtHasAssets")
                    }
                    else -> {
                        throw java.io.IOException("Unknown file format: ${importRes.format}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "importBookFromFile failed: ${e.message}", e)
                val msg = when {
                    e is com.example.animastor.repository.LoginRequiredException ->
                        getApplication<android.app.Application>().getString(com.example.animastor.R.string.auth_login_required_import)
                    e is java.io.IOException && e.message != null -> e.message!!
                    else -> "Import failed: ${e.message}"
                }
                _uiState.update { it.copy(phase = PlayerPhase.IDLE, errorMessage = msg) }
                stopTimer()  // 🕐 ошибка импорта — останавливаем таймер
            }
        }
    }

    /**
     * Create New Visual Book → Editor. POST /book/blank scaffolds the minimal
     * valid structure (zero chapter → one scene → one unit); we load it, anchor
     * the shared position at its first scene and route the user to the Edit tab.
     * The AI assistant stays available but is no longer the mandatory entry point.
     */
    fun createBlankBook() {
        Log.i(TAG, "createBlankBook")
        resetProgressState()
        clearVBookProgress()
        vbookPollToken++
        generationJob?.cancel()
        generationJob = null
        stopTimer()
        hasUnsavedChanges = false
        _dirtyScenes.value = emptyList()
        _isRegenerating.value = false
        _importCompleteReceived = false

        generationJob = viewModelScope.launch {
            try {
                _uiState.update { it.copy(phase = PlayerPhase.LOADING_BOOK, errorMessage = null) }
                // App language (settings choice already applied to the locale by
                // MainActivity.attachBaseContext); web parity with resolveLanguage().
                val res = _repository.createBlankBook(Locale.getDefault().language)
                val bId = res.book_id
                if (bId.isNullOrBlank()) {
                    throw java.io.IOException("Empty book_id from /book/blank")
                }
                persistBookId(bId)
                persistBuildId("")
                markOpened(bId)
                _unsupportedBook.value = null

                val bookData = runCatching { _repository.getBook(bId) }.getOrNull()
                val first = bookData?.firstElementPosition()
                if (first != null) {
                    SharedPositionManager.navigateTo(
                        chapterId = first.first,
                        sceneId = first.second,
                        unitIndex = 0
                    )
                } else {
                    SharedPositionManager.navigateTo(chapterId = null, sceneId = null)
                }

                _uiState.update {
                    it.copy(
                        phase = if (bookData?.playbackOrder()?.isNotEmpty() == true) PlayerPhase.SCENE_READY else PlayerPhase.IDLE,
                        previewImage = null,
                        coverImage = null,
                        errorMessage = null
                    )
                }
                _navigationEvent.tryEmit(NavigationEvent.NavigateToEdit("blank_book_created"))
            } catch (e: Exception) {
                Log.e(TAG, "createBlankBook failed: ${e.message}", e)
                _uiState.update { it.copy(phase = PlayerPhase.IDLE, errorMessage = "Create book failed: ${e.message}") }
            }
        }
    }

    /**
     * Poll /agent-status until the agent session becomes inactive (completed/failed).
     * Updates [msgs] with progress messages. Updates [vbookProgress] for GPU panel.
     *
     * Exits early when [importCompleteReceived] is set by the SSE import_complete event (F10).
     * Primary completion signal is the SSE event — polling is a fallback.
     *
     * @return true if the session was still active, false if no session was found
     */
    private suspend fun pollAgentProgress(bId: String, msgs: MutableList<String>, initialLastMsg: String = ""): Boolean {
        var lastProgressMsg = initialLastMsg
        var consecutiveInactive = 0
        val maxInactive = 2
        val maxPollTimeMs = 5 * 60 * 1000L // 5 min safety timeout
        val startTime = System.currentTimeMillis()

        while (consecutiveInactive < maxInactive) {
            if (_importCompleteReceived) {
                Log.i(TAG, "[POLL] import_complete SSE received — exiting early")
                // Backend reported all windows done via SSE, but we still need
                // to mark VBook as completed since poller owns that transition.
                // Preserve the last-known window counters so the completed row
                // shows the real final counter (e.g. "3/3"), not "1/1".
                _uiState.update { state ->
                    state.copy(vbookProgress = state.vbookProgress?.copy(stage = VBookStage.COMPLETED))
                }
                break
            }
            if (System.currentTimeMillis() - startTime > maxPollTimeMs) {
                Log.w(TAG, "[POLL] safety timeout reached (${maxPollTimeMs}ms), exiting poll loop")
                break
            }
            delay(2000)
            try {
                val status = _repository.getAgentStatus(bId)
                if (status.active && status.progress_msg != null) {
                    // Agent actively running with a message — reset inactivity counter
                    consecutiveInactive = 0
                    val currentMsg = status.progress_msg
                    if (currentMsg != lastProgressMsg) {
                        _uiState.update { state ->
                            state.copy(importProgressMessages = state.importProgressMessages + currentMsg)
                        }
                        msgs.add(currentMsg)
                        lastProgressMsg = currentMsg
                    }
                    updateVBookProgress(status)
                } else if (!status.active) {
                    // Agent truly inactive — count consecutively, transition to COMPLETED
                    consecutiveInactive++
                    if (status.progress_msg != null && status.progress_msg != lastProgressMsg) {
                        val currentMsg = status.progress_msg
                        _uiState.update { state ->
                            state.copy(importProgressMessages = state.importProgressMessages + currentMsg)
                        }
                        msgs.add(currentMsg)
                        lastProgressMsg = currentMsg
                        updateVBookProgress(status)
                    }
                    if (consecutiveInactive >= maxInactive) {
                        // Preserve the last-known window counters so the
                        // completed row shows the real final counter (e.g.
                        // "3/3"), not "1/1".
                        _uiState.update { state ->
                            state.copy(vbookProgress = state.vbookProgress?.copy(stage = VBookStage.COMPLETED))
                        }
                    }
                } else {
                    // active=true but progress_msg=null — agent between steps, don't count as inactive
                    consecutiveInactive = 0
                }
            } catch (e: Exception) {
                consecutiveInactive++
                Log.w(TAG, "[POLL] agent-status failed: ${e.message} (x$consecutiveInactive)")
                delay(3000)
            }
        }

        Log.i(TAG, "[POLL] agent polling finished (consecutiveInactive=$consecutiveInactive)")
        return consecutiveInactive < maxInactive
    }

    /**
     * Reset vbook progress to IDLE.
     * Called by MainActivity after the COMPLETED display cycle finishes.
     */
    fun clearVBookProgress() {
        _uiState.update { it.copy(vbookProgress = VBookProgress(stage = VBookStage.IDLE)) }
        // Parallel AI Analysis (Milestone #2): clear per-task rows in lockstep
        // with the legacy signal so a new generation / re-open never shows
        // stale per-task rows from the previous run. Idempotent — safe to
        // call even when the analysis state was never touched (sequential).
        resetAnalysisState()
    }

    /**
     * Poll /agent-status and update [vbookProgress] in [GenUiState].
     * Designed to be called periodically from the MainActivity progress poller
     * @return the current [VBookProgress] after the poll (may be IDLE if inactive).
     */
    suspend fun checkVBookAgentStatus(): VBookProgress {
        val bid = bookId.takeIf { it.isNotBlank() } ?: return VBookProgress(stage = VBookStage.IDLE)
        return try {
            val status = _repository.getAgentStatus(bid)
            // A failed agent session is a TERMINAL window outcome, not
            // “inactive → Done”: the backend reports status `failed` with the
            // human reason in progress_msg (and no machine code). Show the
            // FAILED row and keep it — only the user (✕ / the next command)
            // removes it. A fresh POST of this screen may already be running
            // while the previous failed session is still the latest row —
            // never resurrect it then.
            if (status.session_status == "failed") {
                if (bootstrapInFlight) {
                    return _uiState.value.vbookProgress ?: VBookProgress(stage = VBookStage.IDLE)
                }
                updateVBookProgress(status)
                val restored = _uiState.value.vbookProgress ?: VBookProgress(stage = VBookStage.IDLE)
                return if (VBookFailures.isFailedAndDismissed(restored, dismissedVBookFailureSessionId)) {
                    clearVBookProgress()
                    _uiState.value.vbookProgress ?: VBookProgress(stage = VBookStage.IDLE)
                } else restored
            }
            // 'paused' = the current window finished and the agent is idle,
            // waiting for the user to press "Генерировать далее" (manual
            // continuation) — that is a terminal state for this window, so it
            // counts as inactive and finalizes COMPLETED with the real counter.
            if (status.active && status.progress_msg != null) {
                // ── Update the GPU-style progress panel (no chat messages for subsequent windows) ──
                updateVBookProgress(status)
            } else if (!status.active) {
                val current = _uiState.value.vbookProgress
                if (current != null) {
                    when (current.stage) {
                        VBookStage.ANALYZING, VBookStage.CREATING_SCENES -> {
                            // Agent just finished — re-read the now-saved window
                            // counters (window_total_scenes from window_data)
                            // before marking COMPLETED, so the final counter
                            // reflects the real window size (e.g. "3/3", or
                            // "2/2" for a partial final window), not the
                            // mid-pipeline estimate. Then preserve those
                            // counters through the COMPLETED transition instead
                            // of replacing VBookProgress with a fresh object
                            // (which would reset the counter to "1/1").
                            if (status.progress_msg != null) {
                                updateVBookProgress(status)
                            }
                            _uiState.update { state ->
                                state.copy(vbookProgress = state.vbookProgress?.copy(stage = VBookStage.COMPLETED))
                            }
                        }
                        VBookStage.COMPLETED -> { /* keep — the 10s display window finalises the session normally */ }
                        VBookStage.FAILED -> { /* keep — only the user removes the row */ }
                        VBookStage.IDLE -> { /* keep idle */ }
                    }
                }
            }
            // active=true but progress_msg=null → agent between steps, keep current VBookProgress
            _uiState.value.vbookProgress ?: VBookProgress(stage = VBookStage.IDLE)
        } catch (_: Exception) {
            _uiState.value.vbookProgress ?: VBookProgress(stage = VBookStage.IDLE)
        }
    }

    /**
     * Parse [AgentStatusResponse] into structured [VBookProgress] and store in [GenUiState].
     * Uses server-provided window counters directly — no regex-based Russian text parsing.
     *
     * Stage is determined by [status.step_type] — a language-independent machine label
     * from the backend (e.g. "create_scenes", "polish_storyboard").
     *
     * window_scene_index is always null from agent-status endpoint (set null by
     * buildWindowProgressMeta), so window-relative index is computed from
     * cumulative created_scenes and window_start_scene when both are available.
     * Early stages (extracting_chars, analyzing) have no counters → cyclic display.
     */
    private fun updateVBookProgress(status: com.example.animastor.repository.AgentStatusResponse) {
        val prev = _uiState.value.vbookProgress
        // Failed session → a terminal FAILED row with the reason (agent-status
        // carries no machine code; the UI still lets the user repeat it).
        if (status.session_status == "failed") {
            val failed = VBookFailures.failedProgress(prev, status)
            _uiState.update { state -> state.copy(vbookProgress = failed) }
            return
        }
        val stage = when (status.step_type) {
            // Scene-unit steps — show scene counter (x/y).
            // "create_scenes" is excluded because AI hasn't determined
            // the exact scene count yet — the counter would be unreliable.
            "create_units", "create_visual_prompts" ->
                VBookStage.CREATING_SCENES
            // All other steps (analysis, enrichment, post-processing) — cyclic
            else ->
                VBookStage.ANALYZING
        }

        val windowTotal = (status.window_total_scenes ?: status.window_size ?: 1).coerceAtLeast(1)

        // Compute window-relative scene index from cumulative created_scenes and
        // window_start_scene. window_scene_index is always null from this endpoint.
        val windowSceneIndex = when {
            status.window_scene_index != null -> status.window_scene_index
            status.created_scenes != null && status.window_start_scene != null ->
                (status.created_scenes - status.window_start_scene + 1).coerceAtLeast(1)
            else -> null
        }

        // Preserve existing sceneIndex from SSE when agent-status can't provide one.
        // The agent-status endpoint always returns window_scene_index=null, so we
        // rely on the fallback computation. If that also fails (e.g. window_data
        // not yet saved), keep the SSE-set value rather than resetting to -1.
        val fallbackIdx = _uiState.value.vbookProgress?.sceneIndex ?: -1
        val sceneIndex = windowSceneIndex
            ?.let { (it - 1).coerceIn(0, windowTotal - 1) }
            ?: if (fallbackIdx >= 0) fallbackIdx else -1
        val total = status.created_scenes ?: status.total_scenes

        val messageText = status.progress_msg?.takeIf { it.isNotBlank() }

        _uiState.update { state ->
            val prevStepType = state.vbookProgress?.stepType
            state.copy(
                vbookProgress = VBookProgress(
                    stage = stage,
                    sceneIndex = sceneIndex,
                    scenesInWindow = windowTotal,
                    totalScenes = total,
                    windowIndex = status.window_index ?: 0,
                    message = messageText,
                    // Preserve the last known stage id when agent-status reports
                    // none (between steps / at window end the running-step lookup
                    // returns null) — otherwise every poll would fall back to the
                    // backend's Russian progress message in English UIs for a
                    // render cycle. startVBookGeneration resets VBookProgress, so
                    // it never leaks across runs.
                    stepType = status.step_type ?: prevStepType,
                    sessionId = status.session_id ?: state.vbookProgress?.sessionId
                )
            )
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  BOOK MANAGEMENT
    // ═══════════════════════════════════════════════════════════════

    var hasUnsavedChanges = false
        private set

    // (The Edit «book changed» indicator — dirtySummary — is removed, owner
    // decision 28.11: its only source was the /regenerate answer. Web parity.)

    private val _dirtyScenes = MutableStateFlow<List<DirtyScene>>(emptyList())
    val dirtyScenes: StateFlow<List<DirtyScene>> = _dirtyScenes.asStateFlow()

    private val _isRegenerating = MutableStateFlow(false)
    val isRegenerating: StateFlow<Boolean> = _isRegenerating.asStateFlow()

    fun markUnsavedChanges() { hasUnsavedChanges = true }

    fun snapshotCurrentBook() {
        if (bookId.isNotBlank()) {
            viewModelScope.launch {
                runCatching { _repository.snapshotBook(bookId) }
            }
        }
    }

    fun reorderChapters(chapters: List<ReorderChapter>) {
        if (bookId.isNotBlank()) {
            viewModelScope.launch {
                runCatching { _repository.reorderBook(bookId, chapters) }
                    .onSuccess { Log.i(TAG, "reorderChapters OK: ${it.chapter_count} chapters") }
                    .onFailure { Log.e(TAG, "reorderChapters FAILED: ${it.message}") }
            }
        }
    }

    /**
     * Restore the last-opened book session after a cold start.
     *
     * Previously MainActivity wiped the persisted bookId on every cold start
     * ("drop any persisted session"), so the app forgot the open book whenever
     * the process restarted. Now we keep it and validate it against the server:
     *   1. The persisted book_id (from SharedPreferences) — if it still exists
     *      on the server, restore it.
     *   2. Otherwise fall back to the most recent book known to the server
     *      (GET /api/v1/books) — this covers books imported/opened from the
     *      web app or another device, which this client has never seen.
     * The player is warmed with the book's scenes so Play/Navigate/Edit work
     * immediately (same payload as the vbook import path).
     *
     * @return true if a book was restored.
     */
    suspend fun restoreBookSession(): Boolean {
        // Re-read the persisted session: a login may have re-attached a per-user
        // stash (restoreStashedBookSessionForUser) after this ViewModel cached a
        // blank session, and a process recreation reads it fresh in init. Prefer
        // the in-memory pointer when present, else fall back to the store.
        val persisted = bookSessionStore.loadLive()
        val savedId = bookId.ifBlank { persisted.bookId }.takeIf { it.isNotBlank() }
        val restoredBuildId = buildId.ifBlank { persisted.buildId }.takeIf { it.isNotBlank() }
        var candidateId: String? = null
        var candidateBuildId: String? = null

        // 1. Validate the persisted book id against the server.
        if (savedId != null) {
            val status = try {
                _repository.getLazyBookStatus(savedId)
            } catch (e: java.io.IOException) {
                // Server unreachable — keep the persisted book optimistically
                // (a transient network blip must not hide the open book). The
                // prefs are never wiped, so this self-heals on the next launch.
                Log.w(TAG, "restoreBookSession: server unreachable, keeping $savedId optimistically")
                savedId
            } catch (e: Exception) {
                // 404 or other — the book is gone from the server.
                Log.w(TAG, "restoreBookSession: saved book $savedId no longer on server")
                null
            }
            if (status != null) {
                candidateId = savedId
                candidateBuildId = restoredBuildId
            }
        }

        // 2. Fallback: the most recent book known to the server.
        if (candidateId == null) {
            val recent = runCatching { _repository.getRecentBooks() }.getOrDefault(emptyList())
            // A VBook 3.1 book cannot be opened — never restore into it.
            recent.firstOrNull { !it.unsupported }?.let { r ->
                if (r.book_id.isNotBlank()) {
                    candidateId = r.book_id
                    candidateBuildId = r.build_id ?: restoredBuildId
                    Log.i(TAG, "restoreBookSession: picked most recent server book ${r.book_id} (${r.state ?: "?"})")
                }
            }
        }

        val bid = candidateId ?: return false
        persistBookId(bid)
        val restoreBuild = candidateBuildId?.takeIf { it.isNotBlank() } ?: restoredBuildId
        if (restoreBuild != null) persistBuildId(restoreBuild)

        // 3. Warm the player + position so Play/Navigate/Edit work immediately.
        viewModelScope.launch {
            val bookData = runCatching { _repository.getBook(bid) }.getOrNull()
            val bookBuild = bookData?.manifest?.build_id?.takeIf { it.isNotBlank() }
            if (bookBuild != null) persistBuildId(bookBuild)
            if (bookData != null) {
                // A user import / .vbook intent may have opened another book
                // while we were restoring — never clobber it with a stale
                // warmup payload for the old book.
                if (bookId != bid) return@launch
                val first = bookData.firstElementPosition()
                if (first != null) {
                    SharedPositionManager.navigateTo(
                        chapterId = first.first,
                        sceneId = first.second,
                        unitIndex = 0
                    )
                }
                val hasElements = bookData.playbackOrder().isNotEmpty()
                _playbackPrepared.tryEmit(PlaybackPreparation(
                    bookId = bid,
                    buildId = buildId
                ))
                _uiState.update {
                    it.copy(
                        phase = if (hasElements) PlayerPhase.SCENE_READY else PlayerPhase.IDLE,
                        errorMessage = null
                    )
                }
                Log.i(TAG, "restoreBookSession: restored $bid, has_elements=$hasElements")
            } else {
                Log.w(TAG, "restoreBookSession: book $bid restored, but GET /book failed")
            }
        }
        return true
    }

    fun clearBookCache() {
        if (bookId.isBlank()) return
        viewModelScope.launch {
            runCatching {
                _repository.clearBookCache(bookId)
                _repository.clearCache()
                persistBookId("")
                persistBuildId("")
                bookId = ""
                buildId = ""
                _uiState.update { it.copy(
                    phase = PlayerPhase.IDLE,
                    previewImage = null,
                    coverImage = null,
                    errorMessage = null
                )}
                Log.i(TAG, "Clear cache OK for $bookId")
            }.onFailure { e ->
                Log.e(TAG, "Clear cache failed: ${e.message}")
            }
        }
    }

    fun closeBook() {
        // Invalidate any in-flight VBook poll job so its failure handler can
        // never touch the fresh state (mirrors the mobile web closeBook).
        vbookPollToken++
        generationJob?.cancel()
        _generationStatus.value = GenerationStatus.IDLE
        stopTimer()  // 🕐 закрыли книгу — сбрасываем таймер
        persistBookId("")
        persistBuildId("")
        hasUnsavedChanges = false
        _isRegenerating.value = false
        SharedPositionManager.navigateTo(chapterId = null, sceneId = null)
        _unsupportedBook.value = null
        _uiState.update { GenUiState() }
    }

    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

    private val _exportProgress = MutableStateFlow(0f)
    val exportProgress: StateFlow<Float> = _exportProgress.asStateFlow()

    fun setExporting(exporting: Boolean) {
        _isExporting.value = exporting
        if (!exporting) _exportProgress.value = 0f
    }

    fun setExportProgress(progress: Float) {
        _exportProgress.value = progress
    }

    // ═══════════════════════════════════════════════════════════════
    //  WORKER PROGRESS PANEL (moved from MainActivity in F2)
    // ═══════════════════════════════════════════════════════════════

    private val COMPLETED_TASK_DISPLAY_MS = 10_000L

    /**
     * Tolerance for comparing server task started_at against the client session
     * clock (System.currentTimeMillis()): absorbs small client/server clock skew
     * so a task that legitimately started right after the user started generation
     * is never wrongly classified as stale. Safe against the reported flash: the
     * no-session branch (timerStartedAt <= 0) still suppresses every done row on
     * fresh screen open.
     */
    private val STALE_DONE_TOLERANCE_MS = 3_000L

    /**
     * Row-unique tracking key for one progress row.
     *
     * A generation task can emit MULTIPLE rows: the generate API aggregate
     * emits one row per target scene for `current_scene` tasks, and a task can
     * legitimately span several scenes. Keying the monotonic floor / completion
     * timestamp by task_id ALONE made sibling rows of the same task share one
     * record: when the first sibling finished (e.g. the cover's fast 1/1 row),
     * its `completedAt` was recorded under the shared key, and the 10s done-row
     * expiry then dropped the STILL-RUNNING sibling (the real scene) the moment
     * it reached 5/5 — so the final green "5/5 → 100%" row never rendered and
     * the panel finalised early (the reported "4/5 → drop, no final 100%" bug).
     * The shared floor also leaked ready counts across rows (e.g. a cover row
     * showing "4/1"). Mirrors rowTaskKey in the mobile web generateStore.
     */
    private fun rowTaskKey(taskId: String?, type: String, chapterId: String?, sceneId: String?): String =
        if (taskId != null) "$taskId:$type:${chapterId ?: ""}:${sceneId ?: ""}" else "legacy:$type"

    /** Floor per generation task — prevents progress rollback. */
    private val taskReadyFloor = ConcurrentHashMap<String, Int>()

    /** Track when each generation task completed. */
    private val taskCompletedAt = mutableMapOf<String, Long>()

    /**
     * Per-task frozen elapsed seconds at the moment that task reached 100%.
     * Once set for a taskKey, the timer display for that task stays frozen.
     * Cleared in [resetProgressState].
     */
    private val taskFrozenElapsed = mutableMapOf<String, Long>()

    // ── О1: progress re-poll requests (web: state/panelRefresh.ts) ──
    // CONFLATED: several requests while a poll is in flight collapse into one
    // immediate re-poll, none is lost.
    private val panelRefreshRequests = Channel<Unit>(Channel.CONFLATED)

    /** Ask the Generator's progress poll loop to poll now (SSE / screen resumed). */
    fun requestPanelRefresh() {
        panelRefreshRequests.trySend(Unit)
    }

    /** Interruptible sleep between progress polls: [ms], or less on [requestPanelRefresh]. */
    suspend fun awaitNextPanelPoll(ms: Long) {
        withTimeoutOrNull(ms) { panelRefreshRequests.receive() }
    }

    /**
     * SSE push client for real-time GPU + VBook progress.
     * Started/stopped by [startProgressStream] / [stopProgressStream].
     */
    private val progressStream: ProgressStream by lazy {
        ProgressStream(viewModelScope).apply {
            onProgressEvent = eventLoop@ { event ->
                // О1 (web parity, state/panelRefresh.ts): generation_complete or a
                // v2 `progress` (command_id) → the Generator re-polls the panel now.
                if (PollRequests.sseEventRequestsPanelRefresh(event.type, event.command_id)) {
                    requestPanelRefresh()
                }
                // Parallel AI Analysis (Milestone #2, web parity): route the
                // additive 'analysis' events + the analysis_parallel vbook
                // heartbeat into the per-task progress state BEFORE the
                // existing switch so the legacy vbook handling is untouched.
                if (event.type == "analysis" || (event.type == "vbook" && event.stage == "analysis_parallel")) {
                    _uiState.update { it.copy(
                        analysisProgress = applyProgressEventToAnalysis(
                            prev = it.analysisProgress ?: resetAnalysisProgress(),
                            type = event.type,
                            stage = event.stage,
                            task = event.task,
                            status = event.status,
                            durationMs = event.duration_ms,
                            error = event.error,
                            analysisCompleted = event.analysis_completed,
                            analysisFailed = event.analysis_failed,
                            analysisTotal = event.analysis_total,
                            nowMs = System.currentTimeMillis(),
                        )
                    )}
                }
                if (event.type == "vbook" || event.isVBook()) {
                    // A terminal window error (bootstrap.js `_progress({stage:'error'})`)
                    // carries the reason; it must not degrade into an “Analyzing”
                    // spinner that later disappears as “Done” (web parity).
                    if (event.vbookStage == "error") {
                        val reason = event.vbookMessage?.takeIf { it.isNotBlank() }
                        _uiState.update { it.copy(
                            vbookProgress = VBookProgress(
                                stage = VBookStage.FAILED,
                                sceneIndex = -1,
                                scenesInWindow = 1,
                                message = null,
                                stepType = "error",
                                errorMessage = reason,
                                errorCode = event.error_code
                            )
                        )}
                        _generationStatus.value = GenerationStatus.ERROR
                        return@eventLoop
                    }
                    // VBook progress via SSE — update VBookProgress directly
                    val stage = when (event.vbookStage) {
                        // Only show scene counter on unit-stage SSE events.
                        // "creating_scenes" has no window_scene_index yet.
                        "creating_units", "creating_visuals" -> VBookStage.CREATING_SCENES
                        else -> VBookStage.ANALYZING
                    }
                    // Use server-provided fields directly. The backend sends
                    // window_scene_index for scene-level progress and all window
                    // counters. Early stages (extracting_chars, analyzing) have
                    // null window_* fields → sceneIndex=-1 (cyclic/indeterminate).
                    val windowTotal = (event.vbookWindowTotalScenes ?: event.window_size ?: 1).coerceAtLeast(1)
                    val sceneIdx = event.vbookWindowSceneIndex
                        ?.let { (it - 1).coerceIn(0, windowTotal - 1) }
                        ?: -1
                    val totalScenes = (event.vbookTotalScenes ?: event.vbookSceneIndex ?: 1).coerceAtLeast(1)
                    val vbookMsg = event.vbookMessage?.takeIf { it.isNotBlank() }
                    _uiState.update { it.copy(
                        vbookProgress = VBookProgress(
                            stage = stage,
                            sceneIndex = sceneIdx,
                            scenesInWindow = windowTotal,
                            totalScenes = totalScenes,
                            windowIndex = 0,
                            message = vbookMsg,
                            stepType = event.vbookStage
                        )
                    )}
                    // SSE only updates GPU panel. Chat messages come from pollAgentProgress
                    // using the same msgs.add + copy(toList) pattern as status messages.
                } else if (event.type == "generation_complete") {
                    // A completion event belongs to one server-side generation
                    // scope and is not proof that every parallel worker type is
                    // finished. The progress poll remains authoritative
                    // and finalises only after all visible workers are done.
                    Log.i(TAG, "SSE generation_complete received — waiting for progress poll reconciliation")
                } else if (event.type == "import_complete") {
                    // F10: Server-pushed terminal event — all agent windows
                    // processed. The pollAgentProgress loop will exit on next
                    // check when it sees consecutiveInactive >= maxInactive.
                    // Set a flag so the next poll iteration finishes quickly.
                    Log.i(TAG, "SSE import_complete received — stopping agent poll")
                    _importCompleteReceived = true
                }
            }
        }
    }

    /**
     * Generate API v2: GET /generate/stream — the §9 aggregate of every event
     * (right after connect / reconnect too) → [genProgress] + panel re-poll.
     * Web parity: generateStore runGenStream.
     */
    private val _genProgress = MutableStateFlow<GenProgress?>(null)
    val genProgress: StateFlow<GenProgress?> = _genProgress.asStateFlow()
    private val genProgressStream: GenProgressStream by lazy {
        GenProgressStream(viewModelScope).apply {
            onGenProgress = { agg ->
                _genProgress.value = agg
                requestPanelRefresh()
            }
        }
    }

    /** Start the SSE push channels for the given [bookId]: /generate/stream
     *  (generation) + /progress-stream (VBook / analysis events, задача H). */
    fun startProgressStream(bookId: String) {
        progressStream.start(bookId)
        genProgressStream.start(bookId)
    }

    /** Start SSE specifically for VBook progress (separate start to allow VBook-only SSE). */
    fun startVBookProgressStream(bookId: String) {
        progressStream.start(bookId)
    }

    /** Stop the SSE push channels and cancel reconnection. */
    fun stopProgressStream() {
        progressStream.cancel()
        genProgressStream.cancel()
        _genProgress.value = null
    }

    /**
     * Cancel a specific worker type via the backend cancel-worker API.
     * The backend handles per-type cancellation (leases, counters, GPU hub).
     * The frontend just tells the backend what to cancel.
     */
    fun cancelTask(type: String, taskId: String? = null, onResult: ((Boolean) -> Unit)? = null) {
        Log.i(TAG, "cancelTask: type=$type taskId=$taskId bookId=$bookId")
        if (bookId.isBlank()) return

        // If VBook was cancelled, clear its progress immediately and stop the poller.
        // Also bump vbookPollToken so the cancelled poll job's failure handler
        // sees a stale token and returns early — it must NOT run stopTimer()
        // while parallel GPU stages are still generating (that would freeze the
        // session timer and freeze later GPU done rows at 00:00:00).
        if (type == "vbook") {
            _uiState.update { it.copy(vbookProgress = VBookProgress(stage = VBookStage.IDLE)) }
            // Web cancelTask('vbook') clears the analysis rows too (single-point
            // clearVBookProgress reset — failure isolation is unaffected).
            resetAnalysisState()
            vbookPollToken++
            generationJob?.cancel()
            generationJob = null
        }

        viewModelScope.launch {
            runCatching {
                // Generate API v2: row ■ → {command_id}, section ■ → {layer}.
                // VBook is not an orchestration layer — cancel-worker (задача H).
                val body = GenerateApiV2.stopBody(type, taskId)
                if (body != null) {
                    val res = _repository.generateStop(bookId, body)
                    GenerateApiV2.stopSucceeded(taskId, res)
                } else {
                    val res = _repository.cancelWorker(bookId, type, taskId)
                    taskId == null || GeneratorCommands.dismissSucceeded(taskId, res.task_ids)
                }
            }.onSuccess { ok ->
                Log.i(TAG, "cancelTask: type=$type taskId=$taskId ok=$ok")
                onResult?.invoke(ok)
            }.onFailure { e ->
                Log.w(TAG, "cancelTask: backend call failed: ${e.message}")
                onResult?.invoke(false)
            }
        }
    }

    /** Task ids of stopped rows the user removed with «■ Снять» (задача K).
     *  The backend keeps a cancelled task ~30 s as a «cancelled» row; the
     *  Generator hides it at once instead. */
    private val _dismissedTaskIds = mutableSetOf<String>()
    val dismissedTaskIds: Set<String> get() = _dismissedTaskIds

    /**
     * Задача K — «■ Снять» on a stopped (failed / blocked / interrupted) row:
     * the same cancel-worker request as the ■ of an active row; on success the
     * row disappears. Never sends a generate command.
     */
    fun dismissStoppedTask(row: TaskRow, onResult: (Boolean) -> Unit) {
        val taskId = row.taskId ?: return onResult(false)
        cancelTask(row.type, taskId) { ok ->
            if (ok) _dismissedTaskIds.add(taskId)
            onResult(ok)
        }
    }

    /**
     * ✕ of the red VBook failure row — local only: no backend call, the failed
     * window is already terminal on the server. The next generation command
     * removes the row anyway (startVBookGeneration resets the progress;
     * startGeneration calls this when the stage is FAILED).
     */
    fun dismissVBookFailure() {
        dismissedVBookFailureSessionId = _uiState.value.vbookProgress?.sessionId
        clearVBookProgress()
    }

    /**
     * Reset all worker tracking state for a new generation session.
     * Call when new GPU generation or VBook work is detected.
     */
    fun resetProgressState() {
        // НЕ останавливаем таймер — он живёт от startGeneration до applyGenerationResults/cancel.
        // resetWorkerState вызывается poller'ом при детекте новой генерации,
        // и стоп таймера здесь убил бы только что запущенный startTimer().
        taskCompletedAt.clear()
        taskReadyFloor.clear()
        taskFrozenElapsed.clear()
        _generationCompleted = false
    }

    /**
     * Reset the parallel analysis progress to a fresh empty state (web
     * resetAnalysisProgress parity). Called from every clearVBookProgress()
     * call site (restore / cancelTask / book switch / close / new import) so
     * per-task rows from a previous run never leak into the next run.
     * Idempotent — safe even when the analysis state was never touched
     * (e.g. sequential mode).
     */
    fun resetAnalysisState() {
        _uiState.update { it.copy(analysisProgress = resetAnalysisProgress()) }
    }

    /**
     * Check if any content was generated during the current generation session.
     * Used to decide whether to refresh the player after cancel or partial failure.
     * Returns true if any worker type has ever had non-zero progress.
     */
    private fun hasAnyProgress(): Boolean {
        return taskReadyFloor.values.any { it > 0 } ||
            taskCompletedAt.isNotEmpty()
    }

    /**
     * Build the progress panel state from server-computed worker list + local VBook.
     * Server provides ready/total/percent/done/visible for each GPU worker.
     * Client keeps: 10s "Done" row timing, monotonic floor, VBook progress rendering.
     *
     * Parallel-worker policy (F15 fix):
     * - Completed workers stay visible at 100% while ANY worker is still active.
     * - When ALL workers are done, they show completed for COMPLETED_TASK_DISPLAY_MS,
     *   then applyGenerationResults() is called and the panel hides.
     * - Workers NEVER disappear mid-generation just because 10s elapsed.
     */
    fun computeProgressRows(
        panel: com.example.animastor.repository.ProgressPanelResponse?,
        vbookProgress: VBookProgress?,
        labels: TaskLabels
    ): ProgressPanelState {
        // NEW-GEN GATE: If a new generation just started, wait until we see actual
        // new worker activity on the server before showing anything. The server may
        // still return stale completed workers from the previous generation for a
        // brief window after startGeneration() / startVBookGeneration() is called.
        // Without this gate, those stale 100%-done workers would flash green on screen.
        if (_newGenerationPending) {
            val hasVBook = vbookProgress != null &&
                (vbookProgress.stage == VBookStage.ANALYZING || vbookProgress.stage == VBookStage.CREATING_SCENES)
            val hasGpuActivity = panel?.tasks?.any { !it.done && !it.cancelled && it.visible } == true
            if (hasVBook || hasGpuActivity) {
                _generationCompleted = false
                _newGenerationPending = false
            } else {
                return ProgressPanelState.Hidden
            }
        }

        // Once generation has been finalised, never re-show stale workers
        // from a previous session until a new generation starts.
        if (_generationCompleted) return ProgressPanelState.Hidden

        val now = System.currentTimeMillis()
        val rows = mutableListOf<TaskRow>()

        fun addFromServer(
            sw: com.example.animastor.repository.ProgressTask,
            label: String
        ) {
            val preState = TaskStatusHelpers.taskRowState(sw.status, sw.done, sw.cancelled, sw.blocked, sw.interrupted, sw.failed)
            val stopped = TaskStatusHelpers.isStopped(preState)
            // A stopped command stays visible even without countable units.
            if (sw.total <= 0 && !stopped) return
            // Per-ROW key: sibling rows of one task (per-target rows) keep their
            // own floor and their own 10s done-window — a fast sibling can never
            // expire a still-running one, and ready counts never cross-pollute.
            val taskKey = rowTaskKey(sw.task_id, sw.type, sw.chapter_id, sw.scene_id)
            val ready = maxOf(sw.ready, taskReadyFloor[taskKey] ?: 0)
            val done = !stopped && preState != TaskRowState.CANCELLED &&
                (sw.done || (ready >= sw.total && ready > 0))
            val state = TaskStatusHelpers.taskRowState(sw.status, done, sw.cancelled, sw.blocked, sw.interrupted, sw.failed)
            // STALE-DONE GATE (identical to mobile web) — the backend keeps
            // recently-completed tasks in the panel for ~30s (TERMINAL_RETENTION_MS)
            // and can report a task whose assets are all ready as done. On screen
            // open these done rows from a PREVIOUS generation must NOT flash as
            // fresh green 100% bars: only work that started within the current
            // session (timerStartedAt) may render its "Done" state. Rows started
            // before the session (or with no session at all) are skipped before
            // they reach the ready-floor / completedAt maps.
            val sessionStarted = timerStartedAt > 0L
            val staleDone = done && !sw.cancelled &&
                (!sessionStarted ||
                    (sw.started_at != null && sw.started_at + STALE_DONE_TOLERANCE_MS < timerStartedAt))
            if (staleDone) return
            taskReadyFloor[taskKey] = ready
            if (done && !sw.cancelled && !taskCompletedAt.containsKey(taskKey)) {
                taskCompletedAt[taskKey] = now
            }
            // Per-worker elapsed: frozen at completion, live while active
            val elapsedSeconds: Long = if (done) {
                taskFrozenElapsed.getOrPut(taskKey) {
                    if (timerStartedAt > 0L) (now - timerStartedAt) / 1000L else 0L
                }
            } else {
                if (timerStartedAt > 0L) (now - timerStartedAt) / 1000L else 0L
            }
            rows.add(TaskRow(
                taskId = sw.task_id,
                type = sw.type,
                label = label,
                scope = sw.scope,
                chapterId = sw.chapter_id,
                sceneId = sw.scene_id,
                sceneLabel = sw.scene_label,
                chapterLabel = sw.chapter_label,
                endSceneLabel = sw.end_scene_label,
                endChapterLabel = sw.end_chapter_label,
                ready = ready,
                total = sw.total,
                countText = labels.itemsCountText(sw.items),
                percent = if (done) 100 else sw.percent.coerceIn(0, 99),
                done = done,
                indeterminate = if (stopped) false else sw.indeterminate,
                cancelled = sw.cancelled,
                elapsedSeconds = elapsedSeconds,
                state = state,
                blockedType = if (state == TaskRowState.BLOCKED) TaskStatusHelpers.blockedWorkerType(sw.blocked_reason, sw.type) else null,
                errorClass = sw.error_class,
                errorCode = sw.error_code,
                errorMessage = sw.error_message,
                failedScene = sw.failed_scene,
                retrying = sw.retrying,
                retryNo = sw.retry_no,
                retryMax = sw.retry_max,
                retryAt = sw.retry_at,
                voicesPreparing = sw.voices_preparing,
                voiceSkipped = sw.voice_skipped,
                imageRefsPreparing = sw.image_refs_preparing,
                imageRefsText = sw.image_refs_text.orEmpty(),
                imageRefSkipped = sw.image_ref_skipped
            ))
        }

        // ── GPU tasks (from the server aggregate, GET /generate/progress) ──
        if (panel != null) {
            for (sw in panel.tasks) {
                if (!sw.visible) continue
                val label = when (sw.type) {
                    "audio" -> labels.audio
                    "image" -> labels.image
                    "video" -> labels.video
                    else -> sw.type
                }
                addFromServer(sw, label)
            }
        }

        // ── VBook worker (local state) ──
        if (vbookProgress != null && vbookProgress.stage != VBookStage.IDLE) {
            if (vbookProgress.stage == VBookStage.FAILED) {
                // Failed window: an ordinary red status row with the reason,
                // no spinner and no 10s display window (done=false ⇒ never
                // expired); only the user (✕ / next command) removes it.
                rows.add(TaskRow(
                    taskId = "vbook",
                    type = "vbook",
                    label = labels.vbookLabel,
                    ready = 0,
                    total = 1,
                    percent = 0,
                    done = false,
                    state = TaskRowState.FAILED,
                    errorCode = vbookProgress.errorCode,
                    errorMessage = vbookProgress.errorMessage
                ))
            } else if (vbookProgress.stage == VBookStage.COMPLETED) {
                val vbookKey = rowTaskKey("vbook", "vbook", null, null)
                // Record completion timestamp if not already set
                if (!taskCompletedAt.containsKey(vbookKey)) {
                    taskCompletedAt[vbookKey] = now
                }
                val vbookElapsed = taskFrozenElapsed.getOrPut(vbookKey) {
                    if (timerStartedAt > 0L) (now - timerStartedAt) / 1000L else 0L
                }
                // Preserve the final window counter (e.g. "3/3") instead of
                // resetting to "1/1": derive ready/total from the last known
                // window state. When no scene-level index was ever reported,
                // show the full window count (best available estimate).
                val finalTotal = vbookProgress.scenesInWindow.coerceAtLeast(1)
                val hasSceneProgress = vbookProgress.sceneIndex >= 0 && vbookProgress.scenesInWindow > 0
                val finalReady = if (hasSceneProgress) {
                    (vbookProgress.sceneIndex + 1).coerceAtMost(finalTotal)
                } else {
                    finalTotal
                }
                rows.add(TaskRow(
                    taskId = "vbook",
                    type = "vbook",
                    label = labels.vbookLabel,
                    ready = finalReady,
                    total = finalTotal,
                    percent = 100,
                    done = true,
                    countText = labels.vbookScenesFormat(finalReady, finalTotal),
                    elapsedSeconds = vbookElapsed
                ))
            } else {
                val stageMsg = vbookProgress.message?.takeIf { it.isNotBlank() }
                // Localize by machine stage id first (follows the UI language); fall
                // back to the backend's Russian progress message, then the generic label.
                val label = if (ReasoningSettings.isReasoningBudgetError(stageMsg)) {
                    // reasoning_budget_exhausted — plain words; who fixes it follows the provider (step 6).
                    labels.reasoningBudget(ReasoningSettings.budgetProvider(stageMsg)).ifEmpty { stageMsg!! }
                } else labels.vbookStageLabel(vbookProgress.stepType, vbookProgress.sceneIndex)
                    ?: stageMsg ?: labels.vbookLabel
                val ready: Int; val totalVBook: Int; val pctVBook: Int; val countText: String; val indeterminate: Boolean
                val vbookElapsed: Long = if (timerStartedAt > 0L) (now - timerStartedAt) / 1000L else 0L
                when (vbookProgress.stage) {
                    VBookStage.ANALYZING -> {
                        ready = 0; totalVBook = 1; pctVBook = 0
                        countText = ""; indeterminate = true
                    }
                    VBookStage.CREATING_SCENES -> {
                        totalVBook = vbookProgress.scenesInWindow.coerceAtLeast(1)
                        ready = (vbookProgress.sceneIndex + 1).coerceIn(0, totalVBook)
                        pctVBook = if (ready >= totalVBook) 100 else (ready * 100 / totalVBook).coerceIn(0, 99)
                        countText = labels.vbookScenesFormat(ready, totalVBook)
                        indeterminate = false
                    }
                    else -> {
                        ready = 0; totalVBook = 1; pctVBook = 0
                        countText = ""; indeterminate = true
                    }
                }
                rows.add(TaskRow(
                    taskId = "vbook",
                    type = "vbook",
                    label = label,
                    ready = ready,
                    total = totalVBook,
                    percent = pctVBook,
                    done = false,
                    countText = countText,
                    indeterminate = indeterminate,
                    elapsedSeconds = vbookElapsed
                ))
            }
        }

        // ── All-cancelled guard: if every remaining worker is cancelled,
        // hide the panel immediately since there's nothing to show.
        val allCancelled = rows.isNotEmpty() && rows.all { it.cancelled }
        if (allCancelled) {
            taskCompletedAt.clear()
            _isRegenerating.value = false
            return ProgressPanelState.Hidden
        }

        // ── No workers at all → Hidden (no generation running) ──
        if (rows.isEmpty()) {
            taskCompletedAt.clear()
            _isRegenerating.value = false
            return ProgressPanelState.Hidden
        }

        // ── Per-worker expiry: filter out done workers whose 10s display window expired ──
        // Uses the ROW-unique key (task + type + target), so each sibling row of
        // a multi-target task expires by its OWN completion time — the real
        // scene's green 5/5 stays visible for its full 10s window and only then
        // finalises.
        rows.removeAll { row ->
            if (row.done && !row.cancelled) {
                val taskKey = rowTaskKey(row.taskId, row.type, row.chapterId, row.sceneId)
                val completedAt = taskCompletedAt[taskKey]
                completedAt != null && (now - completedAt) >= COMPLETED_TASK_DISPLAY_MS
            } else false
        }

        // ── All workers expired → finalise generation ──
        if (rows.isEmpty()) {
            _generationCompleted = true
            stopProgressStream()
            taskCompletedAt.clear()
            if (vbookProgress?.stage == VBookStage.COMPLETED) {
                _uiState.update { it.copy(vbookProgress = VBookProgress(stage = VBookStage.IDLE)) }
            }
            _generationStatus.value = GenerationStatus.SUCCESS
            _isRegenerating.value = false
            applyGenerationResults()
            return ProgressPanelState.Hidden
        }

        // Check if any worker is still active (non-done, non-cancelled, not
        // stopped: a blocked/interrupted row waits for a new command)
        val anyActive = rows.any { it.state == TaskRowState.ACTIVE }

        if (!anyActive) {
            // All remaining workers are done but still within 10s display window.
            // Only stopped rows left (failed VBook window / a stopped GPU
            // command) → nothing is running any more: release the session latch
            // so the header stops claiming work in flight and the button offers
            // the next command (web parity).
            if (rows.none { it.done }) _isRegenerating.value = false
            return ProgressPanelState.Rows(rows)
        }

        // ── Some workers still active — show ALL visible remaining workers ──
        _isRegenerating.value = true
        return ProgressPanelState.Rows(rows)
    }
}

// ── Worker Progress Panel types ──────────────────────────────────

/**
 * One row in the GPU progress panel.
 */
data class TaskRow(
    val taskId: String? = null,
    val type: String,
    val label: String,
    val scope: String = "whole_book",
    val chapterId: String? = null,
    val sceneId: String? = null,
    /** Human-readable scene label from backend (e.g. "Scene 3 — The Forest"). */
    val sceneLabel: String? = null,
    /** Human-readable chapter label from backend (e.g. "Chapter 2"). */
    val chapterLabel: String? = null,
    /** Human-readable end scene label for range scopes (e.g. "Scene 48"). */
    val endSceneLabel: String? = null,
    /** Human-readable end chapter label for range scopes. */
    val endChapterLabel: String? = null,
    val ready: Int,
    val total: Int,
    val percent: Int,
    val done: Boolean,
    val countText: String? = null,
    /** Show cyclic/indeterminate progress bar (spinner). Hides x/y count and z%. */
    val indeterminate: Boolean = false,
    /** Server-set — true when this worker type has been cancelled via cancel-worker API. */
    val cancelled: Boolean = false,
    /**
     * Elapsed seconds this worker should display.
     * Frozen at the moment this worker reached 100% (done=true), or live via
     * (now - timerStartedAt) while the worker is still active.
     * -1 means the timer is not running (should not happen for visible workers).
     */
    val elapsedSeconds: Long = -1L,
    /** Stage 155 display state: blocked / interrupted / failed rows are
     *  stopped (no spinner, no timer) and wait for a new command. */
    val state: TaskRowState = if (done) TaskRowState.DONE else if (cancelled) TaskRowState.CANCELLED else TaskRowState.ACTIVE,
    /** Missing worker type of a blocked row (from blocked_reason). */
    val blockedType: String? = null,
    /** Classified terminal/last error (GPU retry policy): failureText input. */
    val errorClass: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    /** Scene the command failed on (failed rows; aggregated rows only). */
    val failedScene: FailedSceneRef? = null,
    /** true while an active row waits out a server-side retry pause. */
    val retrying: Boolean = false,
    val retryNo: Int? = null,
    val retryMax: Int? = null,
    /** Retry due time (ms epoch); drives the client-side countdown. */
    val retryAt: Long? = null,
    /** AUTO_VOICE_REFERENCE.md: «Готовим голоса: …» (`narrator` = the narrator). */
    val voicesPreparing: List<String>? = null,
    /** AUTO_VOICE_REFERENCE.md: «Пропущено сцен: N — голос не удалось создать». */
    val voiceSkipped: Int = 0,
    /** IMAGE_REFERENCES.md §5: «Готовим референсы: Юра, Анна». */
    val imageRefsPreparing: String? = null,
    /** IMAGE_REFERENCES.md §5.4: heroes drawn from the text and why. */
    val imageRefsText: List<GenImageRefsText> = emptyList(),
    /** «Пропущено сцен: N — нет референса героя». */
    val imageRefSkipped: Int = 0
)

/**
 * Encapsulates the display state of the GPU progress panel.
 * - [Workers]: one or more worker rows to render
 * - [DoneRow]: all workers complete — show the green "Done" row
 * - [Hidden]: no progress to display
 */
sealed class ProgressPanelState {
    data class Rows(val rows: List<TaskRow>) : ProgressPanelState()
    object DoneRow : ProgressPanelState()
    object Hidden : ProgressPanelState()
}

/**
 * Localized label strings for the worker progress panel.
 * Provided by the Activity (which has access to Android string resources).
 */
data class TaskLabels(
    /** VBook 5 §5: «сцены N/M · страницы N/M» from by_layer[layer].items. */
    val itemsCountText: (com.example.animastor.repository.GenItems?) -> String? = { null },
    val audio: String,
    val image: String,
    val video: String,
    val generationDone: String,
    val vbookLabel: String,
    val vbookAnalyzing: String,
    val vbookScenesFormat: (Int, Int) -> String,
    /**
     * Localized VBook agent stage status by machine stage id (SSE `stage` /
     * agent-status `step_type`). Returns null for unknown ids — the caller then
     * falls back to the backend progress message / generic vbookLabel.
     * @param stepType wire stage id (may be null)
     * @param sceneIndex 0-based window-relative scene index (VBookProgress.sceneIndex)
     */
    val vbookStageLabel: (stepType: String?, sceneIndex: Int) -> String?,
    /** reasoning_budget_exhausted in plain words for the provider ("system" | "personal" | null). */
    val reasoningBudget: (provider: String?) -> String = { "" }
)

// ── UI State (generation only) ───────────────────────────────────

data class GenUiState(
    val phase: PlayerPhase = PlayerPhase.IDLE,
    val previewImage: Bitmap? = null,
    val coverImage: Bitmap? = null,
    val errorMessage: String? = null,
    val mode: String = "full",
    val importStage: ImportStage? = null,
    val importProgress: Float = 0f,
    val importProgressMessages: List<String> = emptyList(),
    /** Structured VBook agent progress for the GPU-style panel */
    val vbookProgress: VBookProgress? = null,
    /** Parallel AI Analysis per-task progress (web parity f661a922).
     *  Only populated in parallel mode — sequential never sees analysis
     *  events, so the legacy single-row VBook UI stays untouched. */
    val analysisProgress: AnalysisProgress? = null
)

enum class PlayerPhase {
    IDLE,
    LOADING_BOOK,
    GENERATING,
    DOWNLOADING,
    SCENE_READY,
    PLAYING,
    PAUSED,
    BUFFERING,
    IMPORTING_TXT
}

enum class ImportStage(val label: String) {
    VALIDATING("Validating file..."),
    LOADING("Loading file..."),
    ANALYZING("Analyzing text..."),
    EXTRACTING_CHARACTERS("Extracting characters..."),
    EXTRACTING_LOCATIONS("Extracting locations..."),
    CREATING_STRUCTURE("Creating book structure..."),
    CREATING_SCENES("Creating first scenes..."),
    COMPLETING("Finalizing..."),
    DONE("Import completed");

    companion object {
        fun fromString(s: String): ImportStage {
            return entries.find { it.name.lowercase() == s.lowercase() } ?: COMPLETING
        }
    }
}

/**
 * Structured progress for the VBook/AI agent pipeline.
 * Displayed as a row in the GPU progress panel (alongside audio/image/video workers).
 */
data class VBookProgress(
    val stage: VBookStage = VBookStage.IDLE,
    /** 0-based scene index within the current generated block; -1 means no scene yet. */
    val sceneIndex: Int = 0,
    /** Backend-reported actual scene count for the current generated block. */
    val scenesInWindow: Int = 0,
    /** Total scenes known so far across generated blocks (can grow). */
    val totalScenes: Int? = null,
    /** Current window index (0-based) */
    val windowIndex: Int = 0,
    /** Human-readable PROGRESS_STAGES message from the backend (Russian fallback), e.g. "⟳ Извлекаю персонажей..." */
    val message: String? = null,
    /** Machine stage id (SSE `stage` / agent-status `step_type`) — mapped to a
     *  localized status via TaskLabels.vbookStageLabel; null when the backend
     *  didn't report one. */
    val stepType: String? = null,
    /** Human-readable reason of a FAILED window (backend progress_msg /
     *  SSE error message). Shown as the row's status; null when unknown. */
    val errorMessage: String? = null,
    /** Machine error code of a FAILED window when the backend reports one
     *  (SSE `error_code`, e.g. reasoning_budget_exhausted). /agent-status has
     *  no code field today — the row falls back to errorMessage. */
    val errorCode: String? = null,
    /** Session this progress belongs to (`/agent-status` session_id) — the
     *  host keys «✕ remove the failed row» on it. */
    val sessionId: String? = null
)

enum class VBookStage {
    /** No import in progress */
    IDLE,
    /** AI is analyzing text, extracting characters/locations */
    ANALYZING,
    /** AI is creating scenes and writing units */
    CREATING_SCENES,
    /** All windows processed */
    COMPLETED,
    /** The window failed (backend agent session `failed`) — the reason is in
     *  errorMessage; nothing is shown as “Done” and nothing auto-restarts. */
    FAILED
}

// ── Shared data types ────────────────────────────────────────────

data class IuImageItem(
    val bitmap: Bitmap?,
    val durationMs: Long,
    val unitId: String? = null,
    val text: String? = null,
    val status: IuStatus = IuStatus.READY,
    // Server-computed start offset (ms) of this unit on the AUDIO master
    // timeline (image_units.start_ms). Null when the backend hasn't timed the
    // scene yet — callers then fall back to cumulative durationMs. This is the
    // same anchor the Edit screen preview seeks to. The player seeks BOTH the
    // audio and the video to this value — there is no separate video timeline.
    val startMs: Long? = null,
    // A draft page (mode=preview): its text, shown large over the curtains —
    // not a subtitle (VBook 5 решение 21, поправка 10.12).
    val pageText: String? = null
)

enum class IuStatus {
    READY,
    NOT_GENERATED,
    FAILED,
    /** A page whose picture is not ready (VBook 5) — the player shows the curtains. */
    CURTAINS
}

class PreloadedScene(
    val audioBytes: ByteArray,
    val videoBytes: ByteArray?,
    val iuSequence: List<IuImageItem>,
    val hasVideo: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreloadedScene) return false
        return audioBytes.contentEquals(other.audioBytes) &&
               videoBytes.contentEquals(other.videoBytes) &&
               iuSequence == other.iuSequence &&
               hasVideo == other.hasVideo
    }
    override fun hashCode(): Int {
        var result = audioBytes.contentHashCode()
        result = 31 * result + (videoBytes?.contentHashCode() ?: 0)
        result = 31 * result + iuSequence.hashCode()
        result = 31 * result + if (hasVideo) 1 else 0
        return result
    }
}

/**
 * Generation status for the bottom nav icon indicator.
 * Priority order for display: ERROR > RUNNING > SUCCESS > IDLE.
 */
enum class GenerationStatus { IDLE, RUNNING, ERROR, SUCCESS }

data class ActivePosition(
    val chapterId: String? = null,
    val sceneId: String? = null,
    val unitId: String? = null,
    val chunkId: String? = null,
    val unitIndex: Int = 0
) {
    fun formatUnitLabel(): String = unitId ?: String.format("iu%04d", unitIndex)
}
