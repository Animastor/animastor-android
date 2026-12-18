package com.example.animastor.repository

import android.util.Log
import android.util.LruCache
import com.example.animastor.util.ByteCache
import com.example.animastor.util.SimpleDiskCache
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import retrofit2.HttpException
import java.io.File
import java.io.IOException

class Repository(
    private val api: BackendApi,
    diskCache: SimpleDiskCache? = null,
    /** API for the non-idempotent window runs (bootstrap / next window /
     *  resume) — production passes RetrofitClient.bootstrapApi (no OkHttp
     *  retry on connection failure). Defaults to [api] for tests. */
    private val bootstrapApi: BackendApi = api,
) {
    /** VBook 4 hero API (repository/HeroApi.kt) — the hero card and the scene look selector. */
    val heroes: HeroRepository by lazy { HeroRepository(com.example.animastor.network.RetrofitClient.heroApi) }

    private val cache = LruCache<String, ByteArray>(50 * 1024 * 1024)
    private val storyboardCache = LruCache<String, StoryboardResponse>(500)
    private val diskCache: SimpleDiskCache? = diskCache

    /**
     * VBook 5 media by its VERSIONED URL (VBOOK_V5_API.md §1): the cache key is
     * the full server URL with `?v=`. A regenerated element gets a new version
     * → a new URL → a cache miss → the new file; older versions of the same
     * path are evicted on write, so stale blobs never pile up. The client never
     * builds a media URL and never decides readiness.
     */
    suspend fun getMediaByUrl(url: String, type: String = "audio"): ByteArray {
        val memKey = "url:$url"
        cache.get(memKey)?.let { return it }
        val diskKey = "url:$url"
        diskCache?.getFile(diskKey, type)?.let { f ->
            val bytes = f.readBytes()
            cache.put(memKey, bytes)
            return bytes
        }
        val ext = when (type) {
            "audio" -> "mp3"
            "video" -> "mp4"
            else -> "png"
        }
        val bytes = api.getMediaByUrl(url).bytes()
        cache.put(memKey, bytes)
        // Only the current version of this path is kept.
        diskCache?.removeByPrefix(type, sanitizedMediaPath(url) + "_")
        diskCache?.put(diskKey, type, bytes, ext)
        return bytes
    }

    /** The URL without its query, reduced the way SimpleDiskCache sanitizes keys. */
    private fun sanitizedMediaPath(url: String): String {
        val path = url.substringBefore('?')
        return path.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    /** The last picture of each unit: its version on the server (null — not known then) and the file. */
    private val unitPictures = ByteCache<String?>(32 * 1024 * 1024)

    /** The original of a unit's picture; [state] — see [unitPicture]. */
    suspend fun getIuImage(bookId: String, chapterId: String, sceneId: String, iuId: String, buildId: String, state: ImageState? = null): ByteArray? =
        unitPicture("iu", "iu/${buildId}/${bookId}/${chapterId}/${sceneId}/${iuId}", state) {
            api.getIuImage(bookId, chapterId, sceneId, iuId, buildId, it)
        }

    /** The carousel's small copy of it. */
    suspend fun getIuPreview(bookId: String, chapterId: String, sceneId: String, iuId: String, buildId: String, state: ImageState? = null): ByteArray? =
        unitPicture("preview", "preview/${buildId}/${bookId}/${chapterId}/${sceneId}/${iuId}", state) {
            api.getIuPreview(bookId, chapterId, sceneId, iuId, buildId, it)
        }

    /**
     * A regenerated picture has the same path and build_id, only its version
     * (GET /image-states) is new: a copy of another version is not shown while the
     * server has the new file. Nothing is known ([state] null) — any copy will do.
     * null — there is no picture. One copy of each is kept.
     */
    private suspend fun unitPicture(type: String, key: String, state: ImageState?, fetch: suspend (version: String?) -> okhttp3.ResponseBody): ByteArray? {
        val version = state?.version
        when {
            state == null -> anyCopy(type, key)?.let { return it }
            version != null -> {
                unitPictures.get(key)?.takeIf { it.first == version }?.let { return it.second }
                diskCache?.getFile("$key/v/$version", type)?.let { f ->
                    return f.readBytes().also { unitPictures.put(key, version, it) }
                }
            }
        }
        val bytes = try {
            fetch(version).bytes()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A hiccup: the copy we have is better than «not generated».
            val gone = (e as? HttpException)?.code() == 404 || (state != null && version == null)
            return if (gone) null else anyCopy(type, key)
        }
        // The server knew of no picture when it was asked: the version of this one is not known.
        if (state != null && version == null) return bytes
        unitPictures.put(key, version, bytes)
        diskCache?.run {
            remove("$key.png", type)
            removeByPrefix(type, "$key/v/")
            put(if (version == null) key else "$key/v/$version", type, bytes, "png")
        }
        return bytes
    }

    private fun anyCopy(type: String, key: String): ByteArray? =
        unitPictures.get(key)?.second ?: (diskCache?.getFile(key, type) ?: diskCache?.findByPrefix(type, "$key/v/"))?.readBytes()

    /** ETag + bytes of the page pictures shown in the editor. */
    private val pageImages = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, Pair<String?, ByteArray>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Pair<String?, ByteArray>>) = size > 12
        }
    )

    /**
     * The picture of a page — GET /scene/:book/_pages/:page_id/image. The URL
     * does not change when the page is regenerated, so the copy in memory is
     * revalidated by ETag on every show. null — not generated (404).
     */
    suspend fun getPageImage(bookId: String, pageId: String, buildId: String): ByteArray? {
        val key = "$buildId/$bookId/$pageId"
        val cached = pageImages[key]
        val res = runCatching { api.getSceneImage(bookId, PAGES_CHAPTER, pageId, buildId, cached?.first) }.getOrNull()
            ?: return cached?.second
        if (res.code() == 404) {
            pageImages.remove(key)
            return null
        }
        // 304, or a server hiccup: the copy we have is better than «not generated».
        val bytes = res.takeIf { it.isSuccessful }?.body()?.bytes() ?: return cached?.second
        pageImages[key] = res.headers()["ETag"] to bytes
        return bytes
    }

    /** GET /book/:id/image-states — state and version of every picture of the book. */
    suspend fun getImageStates(bookId: String): ImageStatesResponse = api.getImageStates(bookId)

    suspend fun getBook(bookId: String): BookData {
        Log.d("Repo", "getBook: $bookId")
        return api.getBook(bookId)
    }

    /** GET /book/:id/playback-queue — the ONLY source of the player queue. */
    suspend fun getPlaybackQueue(bookId: String): PlaybackQueue {
        Log.d("Repo", "getPlaybackQueue: $bookId")
        return api.getPlaybackQueue(bookId)
    }

    /** POST /book/:id/cover {title, author?} — 409 cover_exists, 400 title_required. */
    suspend fun addCover(bookId: String, title: String, author: String?): AddCoverResponse {
        Log.d("Repo", "addCover: $bookId")
        val body = mutableMapOf<String, Any?>("title" to title)
        if (!author.isNullOrBlank()) body["author"] = author
        val res = api.addCover(bookId, body)
        notifyBookChanged(bookId)
        return res
    }

    /** DELETE /book/:id/cover — files go with the page; an incomplete cleanup is reported. */
    suspend fun deleteCover(bookId: String): DeleteCoverResponse {
        Log.d("Repo", "deleteCover: $bookId")
        val res = api.deleteCover(bookId)
        notifyBookChanged(bookId)
        return res
    }

    /** POST /book/:id/chapters/:chapterId/title-page/rebuild — only by this explicit action. */
    suspend fun rebuildTitlePage(bookId: String, chapterId: String): RebuildTitlePageResponse {
        Log.d("Repo", "rebuildTitlePage: $bookId/$chapterId")
        val res = api.rebuildTitlePage(bookId, chapterId)
        notifyBookChanged(bookId)
        return res
    }

    /** Replaces a manual voice text; a refusal (409 no_unit_text) is [HeroApiError]. */
    suspend fun rebuildFullText(bookId: String, chapterId: String, sceneId: String) {
        try {
            api.rebuildFullText(bookId, chapterId, sceneId)
        } catch (e: retrofit2.HttpException) {
            throw HeroRepository.toError(e.code(), runCatching { e.response()?.errorBody()?.string() }.getOrNull())
        }
        notifyBookChanged(bookId)
    }

    suspend fun updateBook(bookId: String, bookData: BookData) {
        Log.d("Repo", "updateBook: $bookId")
        api.updateBook(bookId, bookData)
        notifyBookChanged(bookId)
    }

    // ── Manual entity add/delete (Editor tables) ──
    // POST/DELETE through the dedicated endpoints; the id stays free-form — the
    // server transliterates non-canonical input (reusing its cyrToLatin util),
    // so the clients never duplicate the algorithm.

    suspend fun createLocation(bookId: String, body: Map<String, @JvmSuppressWildcards Any?>) {
        Log.d("Repo", "createLocation: $bookId body=${body.keys}")
        api.createLocation(bookId, body)
        notifyBookChanged(bookId)
    }

    suspend fun deleteLocation(bookId: String, locationId: String) {
        Log.i("Repo", "deleteLocation: $bookId/$locationId")
        api.deleteLocation(bookId, locationId)
        notifyBookChanged(bookId)
    }

    // ── Structure add/delete (Editor — chapters/scenes/units) ──
    // POSTs return the persisted ids (the server keeps the proposed id when
    // unique, otherwise regenerates it); units also get their appended index.

    suspend fun createBlankBook(languageTag: String): BlankBookResponse {
        AuthStore.noteUserAction() // explicit action: a 401 here may open sign-in even after «not now»
        Log.i("Repo", "createBlankBook language=$languageTag")
        // Web parity: frontends/app/src/app/theme.ts resolveLanguage() —
        // { language: 'ru' | 'en' }, no hardcoded title.
        return api.createBlankBook(mapOf("language" to resolveLanguage(languageTag)))
    }

    suspend fun createChapter(bookId: String, body: Map<String, @JvmSuppressWildcards Any?>): StructureCreateResponse {
        Log.d("Repo", "createChapter: $bookId body=${body.keys}")
        val res = api.createChapter(bookId, body)
        notifyBookChanged(bookId)
        return res
    }

    suspend fun deleteChapter(bookId: String, chapterId: String) {
        Log.i("Repo", "deleteChapter: $bookId/$chapterId")
        api.deleteChapter(bookId, chapterId)
        // Local Cache Invalidation: clear all caches so deleted entities
        // are not resurrected from stale data.
        clearCache()
        notifyBookChanged(bookId)
    }

    suspend fun createScene(bookId: String, chapterId: String, body: Map<String, @JvmSuppressWildcards Any?>): StructureCreateResponse {
        Log.d("Repo", "createScene: $bookId/$chapterId body=${body.keys}")
        val res = api.createScene(bookId, chapterId, body)
        notifyBookChanged(bookId)
        return res
    }

    suspend fun deleteScene(bookId: String, chapterId: String, sceneId: String) {
        Log.i("Repo", "deleteScene: $bookId/$chapterId/$sceneId")
        api.deleteScene(bookId, chapterId, sceneId)
        clearCache()
        notifyBookChanged(bookId)
    }

    suspend fun createUnit(bookId: String, chapterId: String, sceneId: String, body: Map<String, @JvmSuppressWildcards Any?>): StructureCreateResponse {
        Log.d("Repo", "createUnit: $bookId/$chapterId/$sceneId body=${body.keys}")
        val res = api.createUnit(bookId, chapterId, sceneId, body)
        notifyBookChanged(bookId)
        return res
    }

    suspend fun deleteUnit(bookId: String, chapterId: String, sceneId: String, unitId: String) {
        Log.i("Repo", "deleteUnit: $bookId/$chapterId/$sceneId/$unitId")
        api.deleteUnit(bookId, chapterId, sceneId, unitId)
        clearCache()
        notifyBookChanged(bookId)
    }

    suspend fun chatWithAiFull(request: AiChatRequest): AiChatResponse {
        Log.d("Repo", "chatWithAiFull: ${request.messages.size} messages")
        val response = api.chatWithAi(request)
        Log.i("Repo", "chatWithAiFull OK: ${response.reply.take(50)}...")
        return response
    }

    suspend fun listSessions(bookId: String): List<ChatSessionApi> {
        Log.d("Repo", "listSessions: $bookId")
        return runCatching {
            api.listSessions(bookId).sessions
        }.getOrDefault(emptyList())
    }

    suspend fun createSession(bookId: String, title: String? = null, topicId: String? = null, mode: String? = null): ChatSessionApi {
        Log.d("Repo", "createSession: $bookId")
        return api.createSession(CreateSessionRequest(bookId, title, topicId, mode)).session
    }

    suspend fun updateSessionTitle(sessionId: String, title: String) {
        Log.d("Repo", "updateSessionTitle: $sessionId → $title")
        api.updateSession(sessionId, mapOf("title" to title))
    }

    suspend fun deleteSession(sessionId: String) {
        Log.d("Repo", "deleteSession: $sessionId")
        api.deleteSession(sessionId)
    }

    suspend fun getSessionMessages(sessionId: String): List<SessionMessageApi> {
        Log.d("Repo", "getSessionMessages: $sessionId")
        return runCatching {
            api.getSessionMessages(sessionId).messages
        }.getOrDefault(emptyList())
    }

    /**
     * Stream a ResponseBody to a file with progress tracking.
     * Used by all download/export methods to avoid code duplication.
     */
    private suspend fun streamToFile(body: okhttp3.ResponseBody, destFile: File, tag: String, onProgress: ((Float) -> Unit)?): File {
        val total = body.contentLength()
        val input = body.byteStream()
        val output = destFile.outputStream()
        var read = 0L
        val buffer = ByteArray(8192)
        var n: Int
        while (input.read(buffer).also { n = it } >= 0) {
            output.write(buffer, 0, n)
            read += n
            if (total > 0) onProgress?.invoke(read.toFloat() / total.toFloat())
        }
        output.close()
        Log.i("Repo", "$tag done: ${destFile.length()} bytes")
        return destFile
    }

    suspend fun exportBookStream(bookId: String, buildId: String, destFile: File, onProgress: ((Float) -> Unit)? = null): File {
        AuthStore.noteUserAction() // explicit action: a 401 here may open sign-in even after «not now»
        Log.i("Repo", "exportBook: $bookId build=$buildId")
        try {
            return streamToFile(api.exportBook(bookId, buildId), destFile, "exportBook", onProgress)
        } catch (e: retrofit2.HttpException) {
            val errorBody = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
            throw IOException(errorBody ?: "Export failed (${e.code()})")
        }
    }

    suspend fun downloadStoryboardStream(bookId: String, buildId: String, destFile: File, onProgress: ((Float) -> Unit)? = null): File {
        Log.i("Repo", "downloadStoryboard: $bookId build=$buildId")
        try {
            return streamToFile(api.downloadStoryboard(bookId, buildId), destFile, "downloadStoryboard", onProgress)
        } catch (e: retrofit2.HttpException) {
            val errorBody = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
            throw IOException(errorBody ?: "Storyboard download failed (${e.code()})")
        }
    }

    suspend fun downloadAudioStream(bookId: String, buildId: String, destFile: File, onProgress: ((Float) -> Unit)? = null): File {
        Log.i("Repo", "downloadAudio: $bookId build=$buildId")
        try {
            return streamToFile(api.downloadAudio(bookId, buildId), destFile, "downloadAudio", onProgress)
        } catch (e: retrofit2.HttpException) {
            val errorBody = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
            throw IOException(errorBody ?: "Audio download failed (${e.code()})")
        }
    }

    suspend fun downloadBookStream(bookId: String, destFile: File, onProgress: ((Float) -> Unit)? = null): File {
        AuthStore.noteUserAction() // explicit action: a 401 here may open sign-in even after «not now»
        Log.i("Repo", "downloadBook: $bookId")
        try {
            return streamToFile(api.downloadBook(bookId), destFile, "downloadBook", onProgress)
        } catch (e: retrofit2.HttpException) {
            val errorBody = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
            throw IOException(errorBody ?: "Download failed (${e.code()})")
        }
    }

    suspend fun diffBook(bookId: String, newBook: BookData): DiffResponse {
        Log.d("Repo", "diffBook: $bookId")
        return api.diffBook(bookId, DiffRequest(new_book = newBook))
    }

    /** Generate API v2: POST /generate — one command per click (client_action_id). */
    suspend fun generate(bookId: String, body: GenerateRequestBody): GenerateResponse {
        AuthStore.noteUserAction() // explicit action: a 401 here may open sign-in even after «not now»
        Log.i("Repo", "generate: $bookId layers=${body.layers} mode=${body.mode} scope=${body.scope.level} ch=${body.scope.chapter_id} sc=${body.scope.scene_id} client_action_id=${body.client_action_id}")
        return api.generate(bookId, body)
    }

    suspend fun getLayerConfig(bookId: String): LayerConfigResponse {
        Log.d("Repo", "getLayerConfig: $bookId")
        return api.getLayerConfig(bookId)
    }

    suspend fun imageProfileAffected(bookId: String, mode: String): ImagesAffected =
        api.imageProfileAffected(bookId, mode)

    /** Only the mode: image_profile is ignored by the server (IMAGE_REFERENCES.md §2). Starts no generation. */
    suspend fun putImageProfile(bookId: String, mode: String): LayerConfigResponse =
        api.putLayerConfig(bookId, LayerConfigUpdate(image_reference_mode = mode))

    suspend fun putLayerConfig(bookId: String, update: LayerConfigUpdate): LayerConfigResponse {
        Log.i("Repo", "putLayerConfig: $bookId update=$update")
        return api.putLayerConfig(bookId, update)
    }

    suspend fun getAssetsState(
        bookId: String,
        scope: String? = null,
        chapterId: String? = null,
        sceneId: String? = null
    ): AssetsStateResponse {
        Log.d("Repo", "getAssetsState: $bookId scope=$scope chapter=$chapterId scene=$sceneId")
        return api.getAssetsState(bookId, scope, chapterId, sceneId)
    }

    suspend fun snapshotBook(bookId: String) {
        Log.d("Repo", "snapshotBook: $bookId")
        api.snapshotBook(bookId)
    }

    suspend fun reorderBook(bookId: String, chapters: List<ReorderChapter>): ReorderResponse {
        Log.d("Repo", "reorderBook: $bookId chapters=${chapters.size}")
        val res = api.reorderBook(bookId, ReorderRequest(chapters))
        notifyBookChanged(bookId)
        return res
    }

    fun cacheAudioFile(chunkId: String, bytes: ByteArray): File? {
        return diskCache?.put(chunkId, "audio", bytes, "mp3")
    }

    fun cacheVideoFile(chunkId: String, bytes: ByteArray): File? {
        return diskCache?.put(chunkId, "video", bytes, "mp4")
    }

    fun clearCache() {
        cache.evictAll()
        storyboardCache.evictAll()
        diskCache?.evictAll()
    }

    /** Drop only the storyboard cache. Used on external unit-seeks so the fresh
     *  scene storyboard (with up-to-date start_ms / video_start_ms timings) is
     *  always re-fetched instead of a potentially stale cached response. */
    fun clearStoryboardCache() {
        storyboardCache.evictAll()
    }

    /**
     * Drop the in-memory JSON metadata caches (storyboard + chunk) while
     * keeping binary media caches. Called when the book bundle is invalidated
     * (AI Assistant patch / local entity edit): unit text and prompts live in
     * these cached JSON payloads, so they must be re-read after any external
     * mutation of the book.
     */
    fun clearBookJsonCaches() {
        storyboardCache.evictAll()
    }

    /**
     * Single funnel for "this client just changed the book bundle on the
     * server" — every mutation method below reports through it so the
     * invalidation pipeline (cache eviction + view re-fetch) has exactly one
     * point of truth. The AI Assistant's own mutations arrive as the chat
     * response and are emitted by the caller as EXTERNAL.
     */
    fun notifyBookChanged(bookId: String) {
        if (bookId.isBlank()) return
        ResourceInvalidations.emitLocal(ResourceInvalidations.Keys.book(bookId))
    }

    suspend fun getWorkerCounts(): WorkerCounts {
        Log.d("Repo", "getWorkerCounts")
        return api.getWorkerCounts()
    }

    suspend fun getConfig(): AppConfig {
        Log.d("Repo", "getConfig")
        return api.getConfig()
    }

    suspend fun clearBookCache(bookId: String) {
        api.clearBookCache(bookId)
    }

    suspend fun deleteBook(bookId: String) {
        api.deleteBook(bookId)
    }

    /** Generate API v2: GET /generate/progress (ADR §9 aggregate). */
    suspend fun getGenerateProgress(bookId: String): GenProgress {
        Log.d("Repo", "getGenerateProgress: $bookId")
        return api.getGenerateProgress(bookId)
    }

    /** The Generator panel rows from GET /generate/progress (row model of computeProgressRows). */
    suspend fun getGenerateProgressPanel(bookId: String): ProgressPanelResponse =
        GenerateApiV2.aggregateToPanel(getGenerateProgress(bookId))

    /** Generate API v2: POST /generate/stop — {command_id} | {layer} | {} (whole book). */
    suspend fun generateStop(bookId: String, request: GenerateStopRequest): GenerateStopResponse {
        Log.i("Repo", "generateStop: $bookId command=${request.command_id} layer=${request.layer}")
        return api.generateStop(bookId, request)
    }

    /** VBook / cover stop only (not orchestration layers — задача H). */
    suspend fun cancelWorker(bookId: String, type: String, taskId: String? = null): CancelWorkerResponse {
        Log.i("Repo", "cancelWorker: $bookId type=$type taskId=$taskId")
        return api.cancelWorker(bookId, CancelWorkerRequest(type = type, task_id = taskId))
    }

    /** VBook 5: the scene storyboard by the queue's versioned URL, cached by
     *  that URL (a new version is a new key). */
    suspend fun getStoryboardByUrl(url: String): StoryboardResponse {
        val key = "url:$url"
        storyboardCache.get(key)?.let { return it }
        val result = api.getStoryboardByUrl(url)
        storyboardCache.put(key, result)
        return result
    }

    suspend fun getSceneStoryboard(bookId: String, chapterId: String, sceneId: String, buildId: String): StoryboardResponse {
        val cacheKey = "scene_sb_${bookId}_${chapterId}_${sceneId}_${buildId}"
        storyboardCache.get(cacheKey)?.let {
            Log.d("Repo", "getSceneStoryboard: mem HIT")
            return it
        }
        Log.d("Repo", "getSceneStoryboard: $bookId/$chapterId/$sceneId")
        val result = api.getSceneStoryboard(bookId, chapterId, sceneId, buildId)
        storyboardCache.put(cacheKey, result)
        return result
    }

    suspend fun getSceneVideo(bookId: String, chapterId: String, sceneId: String, buildId: String): ByteArray {
        val cacheKey = "scenevid_${bookId}_${chapterId}_${sceneId}_${buildId}"
        cache.get(cacheKey)?.let { return it }
        val dk = "scenevid/${buildId}/${bookId}_${chapterId}_${sceneId}"
        diskCache?.getFile(dk, "video")?.let { f ->
            val bytes = f.readBytes()
            cache.put(cacheKey, bytes)
            return bytes
        }
        val body = api.getSceneVideo(bookId, chapterId, sceneId, buildId)
        val bytes = body.bytes()
        cache.put(cacheKey, bytes)
        diskCache?.put(dk, "video", bytes, "mp4")
        return bytes
    }

    suspend fun getSceneAudio(bookId: String, chapterId: String, sceneId: String, buildId: String): ByteArray {
        val cacheKey = "sceneaudio_${bookId}_${chapterId}_${sceneId}_${buildId}"
        cache.get(cacheKey)?.let { return it }
        val dk = "sceneaudio/${buildId}/${bookId}_${chapterId}_${sceneId}"
        diskCache?.getFile(dk, "sceneaudio")?.let { f ->
            val bytes = f.readBytes()
            cache.put(cacheKey, bytes)
            return bytes
        }
        val body = api.getSceneAudio(bookId, chapterId, sceneId, buildId)
        val bytes = body.bytes()
        cache.put(cacheKey, bytes)
        diskCache?.put(dk, "sceneaudio", bytes, "mp3")
        return bytes
    }

    suspend fun getSceneWaveform(bookId: String, chapterId: String, sceneId: String, buildId: String): WaveformData {
        return api.getSceneWaveform(bookId, chapterId, sceneId, buildId)
    }

    suspend fun getSceneTimings(bookId: String, chapterId: String, sceneId: String, buildId: String): SceneTiming {
        return api.getSceneTimings(bookId, chapterId, sceneId, buildId)
    }

    suspend fun updateSceneTimings(
        bookId: String, chapterId: String, sceneId: String, buildId: String,
        unitBoundaries: List<TimingBoundary>
    ): TimingsUpdateResponse {
        return api.updateSceneTimings(bookId, chapterId, sceneId,
            TimingsUpdateRequest(buildId, unitBoundaries))
    }

    // ======================================================
    // TXT Import / Lazy Book Methods
    // ======================================================

    suspend fun importBook(file: File): ImportResponse {
        AuthStore.noteUserAction() // explicit action: a 401 here may open sign-in even after «not now»
        Log.i("Repo", "importBook: ${file.name}")
        val requestFile = file.asRequestBody()
        val multipart = MultipartBody.Part.createFormData("file", file.name, requestFile)
        return try {
            val response = api.importBook(multipart)
            Log.i("Repo", "importBook OK: book=${response.book_id} format=${response.format}")
            response
        } catch (e: HttpException) {
            val errorBody = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
            val backendMsg = if (errorBody != null) {
                try { JSONObject(errorBody).optString("error", e.message()) } catch (_: Exception) { e.message() }
            } else {
                e.message()
            }
            Log.w("Repo", "importBook FAILED (${e.code()}): $backendMsg")
            if (e.code() == 401) throw LoginRequiredException(backendMsg ?: "Sign in required")
            throw IOException(backendMsg ?: "Import failed (${e.code()})")
        }
    }

    suspend fun bootstrapBook(bookId: String): BootstrapResponse {
        AuthStore.noteUserAction() // «Generate VBook» click
        Log.i("Repo", "bootstrapBook: $bookId")
        return try {
            val response = bootstrapApi.bootstrapBook(bookId)
            Log.i("Repo", "bootstrapBook OK: ${response.characters} chars, ${response.locations} locs, ${response.scenes} scenes")
            response
        } catch (e: HttpException) {
            val errorBody = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
            val backendMsg = if (errorBody != null) {
                try { JSONObject(errorBody).optString("error", e.message()) } catch (_: Exception) { e.message() }
            } else {
                e.message()
            }
            if (BootstrapConflict.isBootstrapInProgress(e.code(), errorBody)) {
                Log.i("Repo", "bootstrapBook: bootstrap_in_progress (409) — another run of this book is alive")
                throw BootstrapInProgressException(BootstrapConflict.sessionId(errorBody))
            }
            Log.w("Repo", "bootstrapBook FAILED (${e.code()}): $backendMsg")
            throw IOException(backendMsg ?: "Bootstrap failed (${e.code()})")
        }
    }

    suspend fun getAgentStatus(bookId: String): AgentStatusResponse {
        return try {
            api.getAgentStatus(bookId)
        } catch (e: Exception) {
            Log.w("Repo", "getAgentStatus failed: ${e.message}")
            AgentStatusResponse(active = false)
        }
    }

    suspend fun bootstrapNextWindow(bookId: String): BootstrapNextWindowResponse {
        AuthStore.noteUserAction() // «Generate VBook» click
        Log.i("Repo", "bootstrapNextWindow: $bookId")
        return try {
            val response = bootstrapApi.bootstrapNextWindow(bookId)
            Log.i("Repo", "bootstrapNextWindow OK: added=${response.added_scenes} cached=${response.cached} all_done=${response.all_done}")
            response
        } catch (e: HttpException) {
            val errorBody = try { e.response()?.errorBody()?.string() } catch (_: Exception) { null }
            val backendMsg = if (errorBody != null) {
                try { JSONObject(errorBody).optString("error", e.message()) } catch (_: Exception) { e.message() }
            } else {
                e.message()
            }
            if (BootstrapConflict.isBootstrapInProgress(e.code(), errorBody)) {
                Log.i("Repo", "bootstrapNextWindow: bootstrap_in_progress (409) — another run of this book is alive")
                throw BootstrapInProgressException(BootstrapConflict.sessionId(errorBody))
            }
            Log.w("Repo", "bootstrapNextWindow FAILED (${e.code()}): $backendMsg")
            throw IOException(backendMsg ?: "Bootstrap next window failed (${e.code()})")
        }
    }

    suspend fun getLazyBookStatus(bookId: String): BookStatus {
        Log.d("Repo", "getLazyBookStatus: $bookId")
        return api.getBookStatus(bookId)
    }

    /**
     * Books that exist on the server, newest first (GET /api/v1/books).
     * Used by session restore: a fresh install / cold start can pick the most
     * recent book instead of showing the empty state.
     */
    /** «Мои книги»: the whole workspace list (the server caps one call at 500); throws on failure. */
    suspend fun fetchMyBooks(): List<RecentBook> = api.getRecentBooks(MY_BOOKS_LIMIT).books

    /** «Книга открыта» — best effort, never throws (opening must not depend on it). */
    suspend fun markBookOpened(bookId: String) {
        if (bookId.isBlank()) return
        runCatching { api.markBookOpened(bookId) }
    }

    suspend fun getRecentBooks(): List<RecentBook> {
        return runCatching {
            api.getRecentBooks().books
        }.getOrDefault(emptyList())
    }

    suspend fun getTextIndex(bookId: String): TextIndex {
        Log.d("Repo", "getTextIndex: $bookId")
        return api.getTextIndex(bookId)
    }

    suspend fun getPreliminary(bookId: String): PreliminaryAnalysis {
        Log.d("Repo", "getPreliminary: $bookId")
        return api.getPreliminary(bookId)
    }

    suspend fun getChaptersSummary(bookId: String): ChaptersSummary {
        Log.d("Repo", "getChaptersSummary: $bookId")
        return api.getChaptersSummary(bookId)
    }

    suspend fun getSourceText(bookId: String): String {
        Log.d("Repo", "getSourceText: $bookId")
        val body = api.getSourceText(bookId)
        return body.string()
    }

}

/**
 * Mirrors web `resolveLanguage()` (frontends/app/src/app/theme.ts): returns 'ru'
 * when the language tag starts with 'ru', otherwise 'en'. Pure — unit-testable.
 */
fun resolveLanguage(languageTag: String): String =
    if (languageTag.isNotBlank() && languageTag.lowercase().startsWith("ru")) "ru" else "en"

/** The server requires a signed-in user for this action (import / export). */
class LoginRequiredException(message: String) : IOException(message)
