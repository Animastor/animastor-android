package com.example.animastor.ui.editor

import com.example.animastor.repository.BackendApi
import com.example.animastor.repository.BookData
import com.example.animastor.repository.HeroMutationResult
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.PatchPageResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException

/**
 * The requests of «Сохранить» over the app's Retrofit APIs. A refusal becomes
 * [com.example.animastor.repository.HeroApiError] with the server's text; null
 * values of a body stay in it (they mean «clear»).
 */
class BackendDraftApi(private val api: BackendApi, private val heroes: HeroRepository) : DraftApi {
    private val json = "application/json; charset=utf-8".toMediaType()

    private fun body(value: Map<String, Any?>): RequestBody = HeroRepository.heroGson.toJson(value).toRequestBody(json)

    private fun guarded(fields: Map<String, Any?>, ifRev: Int?): Map<String, Any?> =
        if (ifRev == null) mapOf("fields" to fields) else mapOf("fields" to fields, "if_rev" to ifRev)

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: HttpException) {
        throw HeroRepository.toError(e.code(), runCatching { e.response()?.errorBody()?.string() }.getOrNull())
    }

    override suspend fun book(bookId: String): BookData = call { api.getBook(bookId) }

    override suspend fun patchMetadata(bookId: String, fields: Map<String, String?>) {
        call { api.patchBookMetadata(bookId, body(fields)) }
    }

    override suspend fun patchScene(bookId: String, chapterId: String, sceneId: String, body: Map<String, Any?>): Int? =
        call { api.patchScene(bookId, chapterId, sceneId, body).rev }

    override suspend fun patchPage(bookId: String, pageId: String, fields: Map<String, Any?>, ifRev: Int?): SavedPage {
        val res = patchPageFull(bookId, pageId, fields, ifRev)
        return SavedPage(res.rev, res.dirty_scenes)
    }

    override suspend fun patchPageFull(bookId: String, pageId: String, fields: Map<String, Any?>, ifRev: Int?): PatchPageResponse = call {
        api.patchPage(bookId, pageId, body(guarded(fields, ifRev)))
    }

    override suspend fun patchLocation(bookId: String, locationId: String, fields: Map<String, String>, ifRev: Int?): Int? =
        call { api.patchLocation(bookId, locationId, guarded(fields, ifRev)).rev }

    override suspend fun patchHero(bookId: String, heroId: String, fields: Map<String, Any?>, ifRev: String?): HeroMutationResult =
        heroes.patchHero(bookId, heroId, fields, ifRev)
}
