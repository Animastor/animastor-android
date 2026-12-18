package com.example.animastor.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.animastor.network.RetrofitClient
import com.example.animastor.repository.PAGES_CHAPTER
import com.example.animastor.repository.PlaybackQueue
import com.example.animastor.repository.Repository
import com.example.animastor.repository.SceneRef
import com.example.animastor.repository.queuePlaysDifferently
import com.example.animastor.repository.queueRefs
import com.example.animastor.util.MediaDecoder
import com.example.animastor.util.SimpleDiskCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * ViewModel for the media player subsystem.
 * Handles ONLY playback logic: scene queue management, preloading, IU cycling,
 * position tracking, and UI state for the player.
 *
 * Designed to be independent of content generation — [loadQueue] reads the
 * server's GET /playback-queue (order, labels, readiness, durations, versioned
 * URLs and the background), so the player never derives any of them itself.
 */
class PlaybackViewModel(
    application: Application,
    private val _repository: Repository
) : AndroidViewModel(application) {

    val repository: Repository get() = _repository

    companion object {
        private const val TAG = "PlaybackVM"
        private const val PRELOAD_AHEAD = 3
        private const val POLL_TIMEOUT_MS = 300_000L
        private const val IMAGE_POLL_TIMEOUT_MS = 1_800_000L
        private const val POLL_INTERVAL_MS = 300L
        private const val MAX_BACKOFF_MS = 5_000L

        val factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = checkNotNull(extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])
                val diskCache = SimpleDiskCache(
                    cacheDir = java.io.File(app.cacheDir, "media-cache"),
                    maxSizeBytes = 256 * 1024 * 1024
                )
                val repo = Repository(RetrofitClient.api, diskCache, RetrofitClient.bootstrapApi)
                return PlaybackViewModel(application = app, _repository = repo) as T
            }
        }
    }

    // ── Public state ──────────────────────────────────────────────

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    // Signals to the fragment that a new preload has been completed
    val preloadCompleted: MutableSharedFlow<String> = MutableSharedFlow(extraBufferCapacity = 16)

    // ── Book / scene metadata (set by loadQueue from GET /playback-queue) ─

    var bookId: String = ""
        private set
    var buildId: String = ""
        private set

    /**
     * Scene queue: each entry is a "chapterId:sceneId" key.
     * The player iterates scenes from book JSON — not TTS chunks.
     * TTS pipeline manages its own data internally; the player
     * just tries to fetch audio/video for each scene and uses
     * placeholder if not ready.
     */
    private var sceneQueue = mutableListOf<String>()
    /** VBook 5: the queue element of each key — the server's URLs and duration. */
    private var queueRefsByKey = mutableMapOf<String, SceneRef>()
    /** background.image of the queue — the cover picture before the start (null → curtains). */
    private var backgroundUrl: String? = null
    private var currentIndex = 0

    val currentChapterId: String?
        get() = sceneQueue.getOrNull(currentIndex)?.substringBefore(':')
    val currentSceneId: String?
        get() = sceneQueue.getOrNull(currentIndex)?.substringAfter(':')
    var currentUnitIndex: Int = 0
        set(value) {
            if (value >= 0) {
                field = value
            }
        }

    // ── Scene data buffers ────────────────────────────────────────

    var currentIuSequence: List<IuImageItem>? = null
    var pendingSceneAudio: ByteArray? = null
    var pendingSceneVideo: ByteArray? = null
    var pendingSceneIuSequence: List<IuImageItem>? = null
    // Whether the CURRENT scene has a whole-scene video ready (`video` of the
    // queue). The fragment builds an audio-only ExoPlayer source without it.
    var pendingSceneHasVideo = false
    // Versioned video URL of the CURRENT element from the queue (`?v=` included).
    val currentVideoUrl: String? get() = queueRefsByKey[getCurrentSceneKey()]?.videoUrl
    var lastProcessedSceneSequence: Long = 0
    private var sceneSeqCounter = 0L

    // ── Rotation / navigation state ───────────────────────────────

    var savedPlaybackPositionMs: Long = 0
    var persistedImage: Bitmap? = null
    // unitId of the in-flight external unit seek. handleChunk resolves the
    // target unit in the STORYBOARD sequence by ID (authoritative): the
    // Navigator's unitIndex is over scene.units while the player's iuSequence
    // comes from the storyboard — the two lists can be offset (e.g. a leading
    // cover unit or dialogue-block units), and an index-only mapping landed on
    // the PREVIOUS unit ("select 2nd → see 1st"). Cleared when a non-external
    // advance takes over. Index remains the fallback when the id is absent.
    var pendingExternalUnitId: String? = null
    var pendingSeekPositionMs: Long = -1
    var needsRotationResume = false
    var pendingExternalSeek: ActivePosition? = null
    private var isExecutingExternalSeek = false

    // Set by executePendingSeek (external unit tap), consumed by the next
    // handleChunk: marks the computed seekMs as an EXPLICIT video target — even
    // when it is 0 (unit 1 / scene start). Parity with the web player: without
    // this, seeking to 0 fell into the "sync to audio position" branch.
    var explicitVideoSeekPending = false

    // ── Soft content refresh (regeneration completes while player is active) ─

    /**
     * Set by a soft-refresh [loadQueue] when regeneration finishes while the
     * player is paused or playing. The next [resumePlayback] re-fetches the
     * current element's content instead of resuming the stale MediaPlayer.
     */
    var needsContentRefresh = false
        private set

    // ── Layer toggles ────────────────────────────────────────────

    var imageEnabled: Boolean = true
        private set
    var videoEnabled: Boolean = true
        private set

    // ── On-demand video delivery ─────────────────────────────────
    // The whole-scene video is NOT part of the scene bundle anymore — the player
    // STREAMS it from its direct HTTP URL (MediaPlayer progressive download +
    // Range seeks; backend serves 206 Partial Content and the MP4s are
    // faststart'd). ensureSceneVideo() delivers the URL only when the scene
    // actually plays with the video layer enabled — the ~43 MB file is never
    // downloaded into memory/disk ahead of playback.

    data class VideoDelivery(
        val sceneKey: String,
        val url: String,
        val seekMs: Long,
        val explicitSeek: Boolean
    )

    private val _videoDelivery = Channel<VideoDelivery>(Channel.BUFFERED)
    val videoDelivery: Flow<VideoDelivery> = _videoDelivery.receiveAsFlow()

    // ── Preload ──────────────────────────────────────────────────

    private val preloadCache = mutableMapOf<String, PreloadedScene>()
    private val preloadJobs = mutableMapOf<String, Job>()
    private var preloadJob: Job? = null

    // ── Cleanup tracking ─────────────────────────────────────────

    var hasUnsavedChanges = false
        private set

    // ═══════════════════════════════════════════════════════════════
    //  PUBLIC API — called by activity coordinator
    // ═══════════════════════════════════════════════════════════════

    fun setVideoEnabled(enabled: Boolean) {
        videoEnabled = enabled
    }

    /**
     * Stream the whole-scene video for [sceneKey] from its direct HTTP URL
     * (MediaPlayer progressive download — moov + first samples → first frame
     * fast; seeks via backend Range/206). Delivered via [videoDelivery] only
     * when the scene is still current and the video layer is enabled. Skipped
     * entirely while [videoEnabled] is off — zero video traffic.
     */
    fun ensureSceneVideo(sceneKey: String, seekMs: Long, explicitSeek: Boolean) {
        if (!videoEnabled) return
        if (sceneKey != getCurrentSceneKey()) return
        val url = buildSceneVideoUrl() ?: return
        _videoDelivery.trySend(VideoDelivery(sceneKey, url, seekMs, explicitSeek))
    }

    /** The whole-scene video URL of the current element — the server's
     *  versioned URL from the queue (`?v=`), never assembled here. */
    fun buildSceneVideoUrl(): String? = currentVideoUrl

    fun buildSceneVideoUrl(chId: String, scId: String): String? =
        if (getCurrentSceneKey() == "$chId:$scId") currentVideoUrl else queueRefsByKey["$chId:$scId"]?.videoUrl

    /**
     * Set preview image (generated scene preview).
     */
    fun setPreviewImage(bitmap: Bitmap?) {
        _uiState.update { it.copy(previewImage = bitmap) }
    }

    /**
     * Update layer config (called when user toggles layers).
     */
    fun setImageEnabled(enabled: Boolean) {
        imageEnabled = enabled
    }

    /**
     * Pause playback. Updates the canonical phase to [PlayerPhase.PAUSED]
     * so the UI button driven by [PlaybackUiState.phase] reflects the
     * actual player state — the single source of truth.
     */
    fun pausePlayback() {
        _uiState.update { it.copy(phase = PlayerPhase.PAUSED) }
    }

    /**
     * Buffer gate (video underrun on a slow network): the WHOLE player pauses
     * into "Загрузка…" ([PlayerPhase.BUFFERING]) instead of the video freezing
     * while the audio keeps playing (desync). Mirrors the web buffer gate
     * (frontends/app/src/state/playbackStore.ts). The fragment drives these on
     * MediaPlayer MEDIA_INFO_BUFFERING_START/END.
     */
    fun enterBuffering() {
        _uiState.update { it.copy(phase = PlayerPhase.BUFFERING) }
    }

    /** Leave BUFFERING → PLAYING after the video can continue (fragment
     *  resyncs the video to the audio position before calling this). */
    fun exitBuffering() {
        _uiState.update { it.copy(phase = PlayerPhase.PLAYING) }
    }

    /**
     * Resume playback. Restores the phase to [PlayerPhase.PLAYING], or — if
     * [needsContentRefresh] is set (content was regenerated while paused) —
     * re-fetches the current scene from scratch so the user hears fresh audio.
     */
    fun resumePlayback() {
        if (needsContentRefresh) {
            needsContentRefresh = false
            Log.i(TAG, "resumePlayback: content changed, re-fetching current scene (index=$currentIndex)")
            // Re-fetch current scene — will set phase to DOWNLOADING → PLAYING
            viewModelScope.launch {
                _uiState.update { it.copy(phase = PlayerPhase.DOWNLOADING) }
                playNext()
            }
            return
        }
        _uiState.update { it.copy(phase = PlayerPhase.PLAYING) }
    }

    /**
     * Handle a media error that made the current [MediaPlayer] unusable.
     * Transitions the phase to [PlayerPhase.SCENE_READY] and records the
     * error so the UI can show the Play button and an error message.
     * The caller (PlayFragment) is responsible for releasing the broken
     * player.
     */
    fun handlePlaybackError(errorMsg: String) {
        Log.w(TAG, "handlePlaybackError: $errorMsg")
        _uiState.update { it.copy(phase = PlayerPhase.SCENE_READY, errorMessage = errorMsg) }
    }

    /**
     * Handle a null player returned by createPlayer.
     * The scene already emitted PLAYING but no player exists — reset to
     * SCENE_READY so the button shows Play and the user can retry.
     */
    fun handleNullPlayer(sceneKey: String) {
        Log.w(TAG, "handleNullPlayer: no player for $sceneKey — resetting to SCENE_READY")
        _uiState.update { it.copy(phase = PlayerPhase.SCENE_READY, errorMessage = "Audio playback failed: file corrupted") }
    }

    // ═══════════════════════════════════════════════════════════════
    //  PLAYBACK CONTROL
    // ═══════════════════════════════════════════════════════════════

    fun playSceneQueue() {
        if (sceneQueue.isEmpty()) {
            Log.w(TAG, "playSceneQueue: empty queue")
            return
        }
        Log.i(TAG, "playSceneQueue: ${sceneQueue.size} scenes")
        // Reset error state and IU sequence before starting
        _uiState.update { it.copy(errorMessage = null, missingIuPosition = null) }
        currentIuSequence = null
        currentUnitIndex = 0
        lastProcessedSceneSequence = 0
        currentIndex = 0
        preloadJobs.clear()
        preloadAhead(includeCurrent = true)
        playNext()
    }

    fun resumeFromCurrentScene() {
        needsRotationResume = false
        if (sceneQueue.isEmpty()) {
            Log.w(TAG, "resumeFromCurrentScene: empty queue")
            return
        }

        // Если контент был перегенерирован (needsContentRefresh=true),
        // сбрасываем savedPlaybackPositionMs — новый контент может иметь
        // другую длительность, и seek по старой позиции приведёт к ошибке.
        if (needsContentRefresh) {
            Log.i(TAG, "resumeFromCurrentScene: content was refreshed — discarding old seek position")
            pendingSeekPositionMs = -1L
            savedPlaybackPositionMs = 0L
            needsContentRefresh = false
            // Принудительно очищаем кеш репозитория, чтобы скачать свежий контент
            _repository.clearCache()
        } else {
            pendingSeekPositionMs = savedPlaybackPositionMs
        }

        preloadCache.clear()
        preloadJobs.clear()
        preloadAhead(includeCurrent = true)
        playNext()
    }

    fun rotationRecovery() {
        needsRotationResume = true
        _uiState.update { it.copy(phase = PlayerPhase.SCENE_READY) }
    }

    /** A scene with nothing to play: shown until the next scene starts (emitScene clears it). */
    fun reportNothingToPlay(sceneKey: String) {
        _uiState.update { it.copy(errorMessage = nothingToPlayMessage(sceneKey)) }
    }

    fun onAudioCompleted() {
        Log.i(TAG, "onAudioCompleted: index=$currentIndex")
        currentIndex++
        playNext()
    }

    fun getCurrentSceneKey(): String? {
        return sceneQueue.getOrNull(currentIndex)
    }

    val currentSceneIndex: Int get() = currentIndex
    val sceneQueueSize: Int get() = sceneQueue.size

    /** The current element is a draft (mode=preview) — the «Черновик» label. */
    val currentIsPreview: Boolean
        get() = getCurrentSceneKey()?.let { queueRefsByKey[it]?.preview } == true

    fun getPreloadedScene(index: Int): PreloadedScene? {
        if (index < 0 || index >= sceneQueue.size) return null
        val key = "${buildId}_${sceneQueue[index]}"
        return preloadCache[key]
    }

    fun tryPreloadNextScene(): PreloadedScene? {
        return getPreloadedScene(currentIndex + 1)
    }

    // ── External navigation (from Navigate/Edit fragments) ───────

    fun seekToPosition(chapterId: String, sceneId: String, unitIndex: Int, unitId: String? = null) {
        val sceneKey = "${chapterId}:${sceneId}"
        val idx = sceneQueue.indexOf(sceneKey)
        if (idx < 0) {
            Log.w(TAG, "seekToPosition: scene $sceneKey not found — trying refresh from backend")
            if (bookId.isBlank()) {
                // Player not initialized yet (cold start: the book session is
                // still being restored — GenVM already has the book, PlaybackVM
                // gets it only when loadQueue/ensureInitialized arrives).
                // Do NOT drop the command: keep it pending so it executes once
                // the queue is populated (the next uiState emission triggers
                // executePendingSeek via observeExternalNavigation /
                // checkPendingExternalSeek). Previously the seek was nulled
                // here, so the first quick unit tap after a fresh install was
                // silently lost (curtains → cover → nothing until the second
                // tap of the same unit).
                Log.i(TAG, "seekToPosition: player not initialized yet — deferring seek to $chapterId/$sceneId unit=$unitIndex")
                // chunkId = scene key: executePendingSeek derives the scene index
                // from it (currentIndex can still point at scene 0 after init).
                pendingExternalSeek = ActivePosition(chapterId, sceneId, unitId, sceneKey, unitIndex)
                return
            }
            // Refresh the queue from GET /playback-queue (the only queue source)
            viewModelScope.launch {
                val queue = runCatching { _repository.getPlaybackQueue(bookId) }.getOrNull()
                val allScenes = queueRefs(queue)
                val allKeys = allScenes.map { "${it.chapterId}:${it.sceneId}" }
                val newIdx = allKeys.indexOf(sceneKey)
                if (newIdx >= 0) {
                    sceneQueue.clear()
                    sceneQueue.addAll(allKeys)
                    queueRefsByKey = allScenes.associateByTo(HashMap()) { "${it.chapterId}:${it.sceneId}" }
                    currentIndex = newIdx
                    _uiState.update { it.copy(missingIuPosition = null) }
                    pendingExternalSeek = ActivePosition(chapterId, sceneId, unitId, sceneKey, unitIndex)
                    Log.i(TAG, "seekToPosition: found $sceneKey at index $newIdx after queue reload")
                } else {
                    Log.w(TAG, "seekToPosition: still not found after queue reload — not playable")
                    _uiState.update { it.copy(missingIuPosition = ActivePosition(chapterId, sceneId, unitId, null, unitIndex)) }
                    pendingExternalSeek = null
                }
            }
            return
        }
        Log.i(TAG, "seekToPosition: $chapterId/$sceneId unit=$unitIndex index=$idx")
        _uiState.update { it.copy(missingIuPosition = null) }
        pendingExternalSeek = ActivePosition(chapterId, sceneId, unitId, sceneKey, unitIndex)
        currentIndex = idx
    }

    fun clearMissingIu() {
        _uiState.update { it.copy(missingIuPosition = null) }
    }

    /**
     * Ensure the player is initialized for [targetBookId] (VBook 5): the queue
     * comes from GET /playback-queue only. Safe to call multiple times — a
     * no-op when the same book is already loaded.
     */
    fun ensureInitialized(targetBookId: String, targetBuildId: String) {
        if (bookId.isNotBlank() && bookId == targetBookId) {
            Log.i(TAG, "ensureInitialized: already initialized for $targetBookId (${sceneQueue.size} elements)")
            return
        }
        Log.i(TAG, "ensureInitialized: need init for $targetBookId build=$targetBuildId")
        loadQueue(targetBookId, targetBuildId)
    }

    /**
     * (Re)load the book's queue from GET /playback-queue — the only source of
     * order, labels, readiness, durations, versioned media URLs and the
     * background. A soft refresh (generation finished) keeps the current
     * position by scene key; the background follows the queue (web
     * playbackStore.loadQueue parity).
     */
    fun loadQueue(targetBookId: String, targetBuildId: String, softRefresh: Boolean = false) {
        viewModelScope.launch {
            val queue = runCatching { _repository.getPlaybackQueue(targetBookId) }.getOrElse { e ->
                Log.w(TAG, "loadQueue: playback-queue failed for $targetBookId: ${e.message}")
                return@launch
            }
            applyQueue(targetBookId, queue.build_id.ifBlank { targetBuildId }, queue, softRefresh)
            Log.i(TAG, "loadQueue: ${sceneQueue.size}/${queue.total} playable elements (background=${queue.background?.image != null})")
            backgroundUrl = queue.background?.image
            loadBackgroundIntoState(targetBookId, backgroundUrl)
        }
    }

    /**
     * The Play tab is shown again for the book already loaded: re-read GET
     * /playback-queue and apply it as a soft refresh only when it plays
     * differently ([queuePlaysDifferently]) — audio regenerated without the
     * generation-finished event (web: the Generator page closed) gets its new
     * versioned URL. Unchanged → nothing (position and phase stay). Web
     * playbackStore.refreshQueueIfChanged parity.
     */
    fun refreshQueueIfChanged(targetBookId: String, targetBuildId: String) {
        if (bookId.isBlank() || bookId != targetBookId) {
            ensureInitialized(targetBookId, targetBuildId)
            return
        }
        viewModelScope.launch {
            val queue = runCatching { _repository.getPlaybackQueue(targetBookId) }.getOrNull() ?: return@launch
            if (bookId != targetBookId) return@launch
            val current = sceneQueue.mapNotNull { queueRefsByKey[it] }
            if (!queuePlaysDifferently(current, queueRefs(queue))) return@launch
            Log.i(TAG, "refreshQueueIfChanged: queue of $targetBookId changed — soft refresh")
            applyQueue(targetBookId, queue.build_id.ifBlank { targetBuildId }, queue, softRefresh = true)
            backgroundUrl = queue.background?.image
            loadBackgroundIntoState(targetBookId, backgroundUrl)
        }
    }

    /** Map the server queue to the engine: playable elements only, in order. */
    private fun applyQueue(bookId: String, buildId: String, queue: PlaybackQueue, softRefresh: Boolean) {
        val scenes = queueRefs(queue)
        val keys = scenes.map { "${it.chapterId}:${it.sceneId}" }
        val prevBookId = this.bookId
        val currentKey = sceneQueue.getOrNull(currentIndex)
        val newIndex = if (bookId == prevBookId && currentKey != null) keys.indexOf(currentKey) else -1

        preloadCache.clear()
        preloadJobs.clear()
        this.bookId = bookId
        this.buildId = buildId
        sceneQueue.clear()
        sceneQueue.addAll(keys)
        queueRefsByKey = scenes.filter { it.chapterId != null && it.sceneId != null }
            .associateByTo(HashMap()) { "${it.chapterId}:${it.sceneId}" }

        // A soft refresh keeps the position by scene key (an element may have
        // appeared or disappeared); a new book starts at the first element.
        currentIndex = if (newIndex >= 0) newIndex else 0
        // VBook 5: no media-cache wipe — every URL carries its content version,
        // so a changed element is a different URL (a cache miss). A soft refresh
        // with the player paused re-fetches the current element on resume.
        _repository.clearStoryboardCache()
        if (softRefresh && newIndex < 0) currentIndex = 0
        if (softRefresh) {
            pendingSceneAudio = null
            pendingSceneVideo = null
            pendingSceneIuSequence = null
            pendingSceneHasVideo = false
            needsContentRefresh = true
            if (_uiState.value.phase == PlayerPhase.PLAYING) {
                _uiState.update { it.copy(phase = PlayerPhase.SCENE_READY) }
            }
            return
        }
        _uiState.update {
            it.copy(
                phase = if (keys.isNotEmpty()) PlayerPhase.SCENE_READY else PlayerPhase.IDLE,
                missingIuPosition = null
            )
        }

        // A unit tap that arrived before the queue (cold start) is executed
        // here, synchronously with the queue being ready, so the user pressing
        // Start can never race it with playSceneQueue (the reported "first unit
        // plays instead of the selected one"). Web parity.
        val deferred = pendingExternalSeek
        if (deferred != null) {
            val deferredIdx = deferred.chunkId?.let { keys.indexOf(it) } ?: -1
            if (deferredIdx >= 0) {
                currentIndex = deferredIdx
                executePendingSeek()
            } else {
                Log.w(TAG, "loadQueue: deferred seek target ${deferred.chunkId} not in queue — dropping")
                pendingExternalSeek = null
            }
        }
    }

    /** Background before the start = the cover picture from the queue
     *  (background.image, versioned URL); none → the curtains (решение 15). */
    private suspend fun loadBackgroundIntoState(bId: String, url: String?) {
        if (url == null) {
            if (bookId == bId) _uiState.update { it.copy(backgroundImage = null) }
            return
        }
        val bitmap = runCatching {
            MediaDecoder.decodeBitmap(_repository.getMediaByUrl(url, "image"))
        }.getOrNull()
        if (bitmap == null) {
            Log.w(TAG, "loadBackgroundIntoState: background picture not available — curtains")
            if (bookId == bId) _uiState.update { it.copy(backgroundImage = null) }
            return
        }
        if (bookId == bId) _uiState.update { it.copy(backgroundImage = bitmap) }
    }

    fun executePendingSeek() {
        val seek = pendingExternalSeek ?: return
        // Cold-start deferral: the tap may arrive before loadQueue
        // populated the queue (book session restore still in flight). Keep the
        // command pending — the next uiState emission (SCENE_READY after init)
        // re-triggers this via observeExternalNavigation / checkPendingExternalSeek.
        // Consuming and dropping it here was the other half of the lost-first-tap
        // bug: executePendingSeek fired early (empty queue) and nulled the seek.
        if (bookId.isBlank() || sceneQueue.isEmpty()) {
            Log.i(TAG, "executePendingSeek: player not initialized yet (queue=${sceneQueue.size}) — deferring")
            return
        }
        pendingExternalSeek = null

        // Derive the scene index from the seek itself (chunkId IS the scene
        // key) instead of trusting the module-level currentIndex: after the
        // cold-start deferral currentIndex can still point at scene 0 while the
        // seek targets a different scene — and if the user pressed Start in
        // between, playSceneQueue reset it to 0 (the reported "first unit plays
        // instead of the selected third"). Web parity: the web looks the scene
        // up by chunkId too. Legacy seeks without chunkId keep currentIndex.
        val seekIdx = seek.chunkId?.let { sceneQueue.indexOf(it) } ?: -1
        when {
            seekIdx >= 0 -> currentIndex = seekIdx
            seek.chunkId != null -> {
                // chunkId set but the scene is not in the queue — it is
                // genuinely missing; show the overlay instead of playing the
                // wrong scene via a stale currentIndex.
                Log.w(TAG, "executePendingSeek: scene ${seek.chunkId} not in queue — showing missing overlay")
                _uiState.update { it.copy(missingIuPosition = seek) }
                return
            }
        }

        if (currentIndex >= sceneQueue.size) {
            Log.w(TAG, "executePendingSeek: currentIndex out of bounds, falling back")
            playSceneQueue()
            return
        }

        _uiState.update { it.copy(missingIuPosition = null) }
        isExecutingExternalSeek = true
        currentUnitIndex = seek.unitIndex
        pendingExternalUnitId = seek.unitId
        SharedPositionManager.navigateTo(seek)
        explicitVideoSeekPending = true
        _uiState.update { it.copy(phase = PlayerPhase.DOWNLOADING) }
        needsContentRefresh = false

        // The seek re-fetches the scene — drop the in-memory storyboard so the
        // latest timings (start_ms AND video_start_ms) come from the server,
        // not from a possibly stale cached response without video_start_ms.
        _repository.clearStoryboardCache()

        // The seek re-fetches the current scene via playNext() — preloading it
        // here too (includeCurrent=true) would download the scene TWICE in
        // parallel. playNext() fetches it once, then preloadAhead() warms 1..3.
        preloadCache.clear()
        preloadJobs.clear()
        playNext()
    }

    // ── State reset ──────────────────────────────────────────────

    /** Index of the externally-selected unit inside [ius], resolved by ID first
     *  (the storyboard sequence and the Navigator's scene.units can be offset),
     *  falling back to the index-based [currentUnitIndex] when no id is present
     *  or the id is not found. */
    fun resolveUnitIndexForSequence(ius: List<IuImageItem>?): Int {
        val uid = pendingExternalUnitId
        if (!ius.isNullOrEmpty() && uid != null) {
            val byId = ius.indexOfFirst { it.unitId == uid }
            if (byId >= 0) return byId
        }
        return currentUnitIndex
    }

    fun clearPlaybackState() {
        preloadCache.clear()
        preloadJobs.clear()
        sceneQueue.clear()
        queueRefsByKey.clear()
        backgroundUrl = null
        currentIndex = 0
        currentUnitIndex = 0
        pendingExternalUnitId = null
        currentIuSequence = null
        pendingSceneAudio = null
        pendingSceneVideo = null
        pendingSceneIuSequence = null
        pendingSceneHasVideo = false
        lastProcessedSceneSequence = 0
        needsRotationResume = false
        pendingExternalSeek = null
        _uiState.update {
            PlaybackUiState()
        }
    }

    fun closeBook() {
        clearPlaybackState()
        bookId = ""
        buildId = ""
        persistedImage = null
        SharedPositionManager.navigateTo(chapterId = null, sceneId = null)
        _uiState.update {
            PlaybackUiState()
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  CACHE INVALIDATION — delete chapter/scene/unit
    // ═══════════════════════════════════════════════════════════════

    /**
     * Remove deleted scenes from the player queue and invalidate their
     * preloaded data. Called from EditFragment after a successful DELETE.
     * Does NOT trigger playback — only cleans state so the deleted
     * scene cannot be resurrected from cache.
     */
    fun removeDeletedScenesFromQueue(deletedSceneKeys: List<String>) {
        if (deletedSceneKeys.isEmpty()) return
        Log.i(TAG, "removeDeletedScenesFromQueue: removing ${deletedSceneKeys.size} scenes")
        val deleted = deletedSceneKeys.toSet()
        // Remove from preload cache
        for (key in deleted) {
            preloadCache.remove("${buildId}_$key")
        }
        // Remove from scene queue
        sceneQueue.removeAll { it in deleted }
        queueRefsByKey.keys.removeAll { it in deleted }
        // Clamp current index
        if (currentIndex >= sceneQueue.size) {
            currentIndex = maxOf(0, sceneQueue.size - 1)
        }
        // If queue is empty, reset to IDLE
        if (sceneQueue.isEmpty()) {
            Log.i(TAG, "removeDeletedScenesFromQueue: queue empty → IDLE")
            _repository.clearCache()
            _uiState.update { PlaybackUiState() }
            return
        }
        // Mark content stale so the next play/resume re-fetches
        if (_uiState.value.phase == PlayerPhase.PLAYING || _uiState.value.phase == PlayerPhase.PAUSED) {
            needsContentRefresh = true
        }
        // PlaybackUiState does not carry sceneCount/currentIndex — those are
        // module-level vars read directly by PlayFragment. The state update here
        // only needs to trigger recomposition if the phase changed.
    }

    // ═══════════════════════════════════════════════════════════════
    //  INTERNAL — playback logic
    // ═══════════════════════════════════════════════════════════════

    private fun playNext() {
        Log.d(TAG, "playNext: index=$currentIndex queueSize=${sceneQueue.size}")
        if (currentIndex >= sceneQueue.size) {
            Log.i(TAG, "playNext: end of queue → SCENE_READY (resetting index to 0 for replay)")
            currentIndex = 0
            _uiState.update { it.copy(phase = PlayerPhase.SCENE_READY) }
            return
        }

        val sceneKey = sceneQueue[currentIndex]
        val chId = sceneKey.substringBefore(':')
        val scId = sceneKey.substringAfter(':')
        Log.i(TAG, "playNext: loading scene[$currentIndex]=$sceneKey")

        if (!isExecutingExternalSeek) {
            currentUnitIndex = 0
            pendingExternalUnitId = null
            SharedPositionManager.navigateTo(
                chapterId = chId,
                sceneId = scId,
                unitId = null,
                chunkId = sceneKey,
                unitIndex = 0
            )
        }
        isExecutingExternalSeek = false

        val cached = preloadCache.remove("${buildId}_$sceneKey")
        if (cached != null) {
            Log.i(TAG, "playNext: using preloaded data for $sceneKey")
            emitScene(cached.audioBytes, cached.videoBytes, cached.iuSequence, cached.hasVideo)
            preloadAhead()
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(phase = PlayerPhase.DOWNLOADING) }

            preloadJobs[sceneKey]?.join()

            val cachedAfter = preloadCache.remove("${buildId}_$sceneKey")
            if (cachedAfter != null) {
                Log.i(TAG, "playNext: preload completed for $sceneKey")
                emitScene(cachedAfter.audioBytes, cachedAfter.videoBytes, cachedAfter.iuSequence, cachedAfter.hasVideo)
                preloadAhead()
                return@launch
            }

            val sceneData = runCatching {
                retryWithBackoff(maxRetries = 3, initialDelayMs = 1000, maxDelayMs = 5000) {
                    fetchSceneData(sceneKey)
                }
            }.getOrElse { err ->
                val msg = "Scene $sceneKey: ${err.message} (${err::class.simpleName})"
                Log.e(TAG, "playNext: failed to load $sceneKey after retries — $msg", err)
                Log.w(TAG, "playNext: → SCENE_READY (error)")
                _uiState.update { it.copy(phase = PlayerPhase.SCENE_READY, errorMessage = msg) }
                return@launch
            }

            Log.i(TAG, "delivering scene $sceneKey")
            _uiState.update { it.copy(previewImage = null) }
            emitScene(sceneData.audioBytes, sceneData.videoBytes, sceneData.iuSequence, sceneData.hasVideo)
            preloadAhead()
        }
    }

    private fun emitScene(audio: ByteArray, video: ByteArray?, iuSequence: List<IuImageItem>?, hasVideo: Boolean = false) {
        val seq = ++sceneSeqCounter
        Log.i(TAG, "emitScene #$seq: audio=${audio.size}B ius=${iuSequence?.size ?: 0} hasVideo=$hasVideo → PLAYING")
        pendingSceneAudio = audio
        pendingSceneVideo = video
        pendingSceneIuSequence = iuSequence
        pendingSceneHasVideo = hasVideo
        // A new scene clears the previous scene's message (web emitScene parity).
        _uiState.update { it.copy(phase = PlayerPhase.PLAYING, chunkSequence = seq, errorMessage = null) }
    }

    private fun preloadAhead(includeCurrent: Boolean = false) {
        val start = if (includeCurrent) 0 else 1
        val currentBldId = buildId
        if (currentBldId.isBlank()) {
            Log.w(TAG, "preloadAhead: buildId is blank, skipping")
            return
        }

        preloadJob?.cancel()

        val job = viewModelScope.launch {
            // Collect all scenes to preload (by scene key)
            val scenesToPreload = (start..PRELOAD_AHEAD).mapNotNull { offset ->
                val idx = currentIndex + offset
                if (idx < sceneQueue.size) sceneQueue[idx] else null
            }.filter { !preloadCache.containsKey("${currentBldId}_$it") }

            if (scenesToPreload.isEmpty()) return@launch

            Log.i(TAG, "preloading ${scenesToPreload.size} scenes ahead: ${scenesToPreload.joinToString(",")}")

            // Launch all fetchSceneData calls in parallel
            coroutineScope {
                scenesToPreload.map { sceneKey ->
                    async {
                        sceneKey to runCatching { fetchSceneData(sceneKey) }.getOrNull()
                    }
                }.forEach { deferred ->
                    val (sceneKey, data) = deferred.await()
                    if (data != null) {
                        preloadCache["${currentBldId}_$sceneKey"] = data
                        preloadCompleted.tryEmit(sceneKey)
                        Log.i(TAG, "preloaded scene: $sceneKey — ${data.iuSequence.size} IUs (build=$currentBldId)")
                    } else {
                        Log.w(TAG, "preload failed for scene: $sceneKey — will load on demand")
                    }
                }
            }
        }

        preloadJob = job

        preloadJobs.clear()
        val firstSceneKey = sceneQueue.getOrNull(currentIndex + start)
        if (firstSceneKey != null && !preloadCache.containsKey("${currentBldId}_$firstSceneKey")) {
            preloadJobs[firstSceneKey] = job
        }
    }

    /**
     * Everything comes from the QUEUE ELEMENT (VBOOK_V5_API.md §4.1, thin
     * client): ready audio = its versioned URL (no URL → silent element), a
     * scene's storyboard = its versioned URL (units, text, timings, unit
     * pictures with their readiness), a page = ONE picture for its whole
     * duration_sec (no picture → curtains, решение 15). There is no
     * GET /status anymore — readiness is the server's word.
     */
    private suspend fun fetchSceneData(sceneKey: String): PreloadedScene = coroutineScope {
        val ref = queueRefsByKey[sceneKey]
            ?: throw Exception("Element $sceneKey is not in the playback queue")
        Log.d(TAG, "fetchSceneData: $sceneKey kind=${ref.kind} duration=${ref.durationSec}")

        val audioDeferred = async {
            ref.audioUrl?.let { url ->
                runCatching {
                    _repository.getMediaByUrl(url, "audio").also {
                        Log.i(TAG, "audio fetched for $sceneKey: ${it.size} bytes")
                    }
                }.getOrElse { e ->
                    Log.w(TAG, "audio not available for $sceneKey: ${e.message} — silent element")
                    byteArrayOf()
                }
            } ?: byteArrayOf()
        }

        if (ref.kind == "page") {
            val imageDeferred = async {
                ref.imageUrl?.let { url ->
                    runCatching {
                        MediaDecoder.decodeBitmap(_repository.getMediaByUrl(url, "image"))
                    }.getOrNull()
                }
            }
            val audio = audioDeferred.await()
            val image = imageDeferred.await()
            return@coroutineScope PreloadedScene(audio, null, listOf(pageUnit(ref, image)))
        }

        val iuDeferred = async { fetchIuSequence(ref) }
        val audio = audioDeferred.await()
        val iuSequence = iuDeferred.await()

        // The whole-scene VIDEO is streamed on demand from its versioned queue
        // URL (ensureSceneVideo) — never downloaded as part of the bundle.
        PreloadedScene(audio, null, iuSequence, hasVideo = !ref.videoUrl.isNullOrBlank())
    }

    /** Storyboard by the queue's versioned URL → each unit picture by its own
     *  versioned URL when the server says it is ready; otherwise the "not
     *  generated" placeholder (never skip the index — DONT_DO #3). */
    private suspend fun fetchIuSequence(ref: SceneRef): List<IuImageItem> {
        val url = ref.storyboardUrl ?: return emptyList()
        return runCatching {
            val storyboard = _repository.getStoryboardByUrl(url)
            Log.i(TAG, "[UNITS] ${ref.chapterId}/${ref.sceneId} storyboard: ${storyboard.ius.size} IUs")
            if (storyboard.ius.isNotEmpty()) {
                coroutineScope {
                    storyboard.ius.map { iu ->
                        async {
                            // N1: duration_ms is server-computed (interval → estimate → default);
                            // the client never re-derives it. If the server ever omits it
                            // (contract violation), log and use a minimal floor rather than a
                            // silent magic default that hides the missing field.
                            val durationMs = iu.duration_ms ?: run {
                                Log.w(TAG, "IU ${iu.unit_id} missing server duration_ms — using floor")
                                200L
                            }
                            val iuText = iu.text
                            val image = iu.image
                            val bmp = if (image?.state == "ready" && !image.url.isNullOrBlank()) {
                                runCatching {
                                    val bytes = _repository.getMediaByUrl(image.url!!, "image")
                                    withContext(Dispatchers.Default) { MediaDecoder.decodeBitmap(bytes) }
                                }.getOrNull()
                            } else null
                            if (bmp != null) {
                                IuImageItem(bmp, durationMs, iu.unit_id, iuText, IuStatus.READY, startMs = iu.start_ms)
                            } else {
                                Log.w(TAG, "IU image NOT GENERATED: ${iu.unit_id} — using placeholder")
                                IuImageItem(null, durationMs, iu.unit_id, iuText, IuStatus.NOT_GENERATED, startMs = iu.start_ms)
                            }
                        }
                    }.awaitAll()
                }
            } else {
                Log.w(TAG, "storyboard empty: ${ref.chapterId}/${ref.sceneId}")
                emptyList()
            }
        }.getOrDefault(emptyList()).also {
            val missing = it.count { item -> item.status == IuStatus.NOT_GENERATED }
            Log.i(TAG, "IU sequence loaded: ${it.size} images ($missing not generated)")
        }
    }

    /** Retry a suspend block with exponential backoff on failure. */
    /** Retry a suspend block with exponential backoff on failure. */
    private suspend fun <T> retryWithBackoff(
        maxRetries: Int = 3,
        initialDelayMs: Long = 1000,
        maxDelayMs: Long = 10000,
        block: suspend () -> T
    ): T {
        var delayMs = initialDelayMs
        // First maxRetries-1 attempts with retry; last attempt throws on failure
        repeat(maxRetries - 1) { attempt ->
            runCatching { return block() }.getOrElse { e ->
                Log.w(TAG, "retry ${attempt + 1}/$maxRetries failed: ${e.message}")
                delay(delayMs)
                delayMs = (delayMs * 2).coerceAtMost(maxDelayMs)
            }
        }
        // Last attempt — let it throw
        return block()
    }

}

// ── Player UI State ──────────────────────────────────────────────

data class PlaybackUiState(
    val phase: PlayerPhase = PlayerPhase.IDLE,
    val previewImage: Bitmap? = null,
    /** Before the start: the queue's `background.image` (cover picture); null → curtains. */
    val backgroundImage: Bitmap? = null,
    val errorMessage: String? = null,
    val chunkSequence: Long = 0,
    val missingIuPosition: ActivePosition? = null
)
