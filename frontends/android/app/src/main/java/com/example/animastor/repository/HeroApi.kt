package com.example.animastor.repository

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Multipart
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

// ======================================================
// Hero API — the write side of the hero card
// ======================================================
// animastor-docs VBOOK_FORMAT_V4.md §12е (step 4 contract), HERO_CARD.md §6.
// Web twin: frontends/app/src/features/heroes/heroApi.ts — the same routes and
// bodies (HeroApiTest checks every row against MockWebServer).
//
//  - Every call returns the raw Response: 201 is a success like 200; an error
//    body {error: <code>, message} becomes [HeroApiError] (message shown,
//    code for branches — rev_conflict etc.).
//  - Bodies are serialized with nulls kept: `passport: null`, `voice: null`,
//    `fields.clothes: null` and `look_id: null` are meaningful (the app-wide
//    Gson drops nulls).
//  - Generation commands (design, upload) carry `client_action` built from a
//    real click (GeneratorCommands.userAction) — never synthesized.
//  - After a successful mutation the caller re-reads GET /book; this layer
//    never patches local state.

interface HeroApi {
    @POST("/api/v1/book/{bookId}/heroes")
    suspend fun createHero(@Path("bookId") bookId: String, @Body body: RequestBody): Response<ResponseBody>

    @PATCH("/api/v1/book/{bookId}/heroes/{heroId}")
    suspend fun patchHero(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Body body: RequestBody): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}", hasBody = false)
    suspend fun deleteHero(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Query("broken") broken: Int?): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/hero-files", hasBody = false)
    suspend fun deleteBrokenHeroFile(@Path("bookId") bookId: String, @Query("file") file: String): Response<ResponseBody>

    @POST("/api/v1/book/{bookId}/heroes/{heroId}/rules")
    suspend fun createRule(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Body body: RequestBody): Response<ResponseBody>

    @PATCH("/api/v1/book/{bookId}/heroes/{heroId}/rules/{ruleId}")
    suspend fun patchRule(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Path("ruleId") ruleId: String, @Body body: RequestBody): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}/rules/{ruleId}", hasBody = false)
    suspend fun deleteRule(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Path("ruleId") ruleId: String): Response<ResponseBody>

    @POST("/api/v1/book/{bookId}/heroes/{heroId}/looks")
    suspend fun createLook(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Body body: RequestBody): Response<ResponseBody>

    @PATCH("/api/v1/book/{bookId}/heroes/{heroId}/looks/{lookId}")
    suspend fun patchLook(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Path("lookId") lookId: String, @Body body: RequestBody): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}/looks/{lookId}", hasBody = false)
    suspend fun deleteLook(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Path("lookId") lookId: String): Response<ResponseBody>

    @POST("/api/v1/book/{bookId}/looks/assign")
    suspend fun assignLook(@Path("bookId") bookId: String, @Body body: RequestBody): Response<ResponseBody>

    @GET("/api/v1/book/{bookId}/heroes/{heroId}/voice/candidates")
    suspend fun listVoiceCandidates(@Path("bookId") bookId: String, @Path("heroId") heroId: String): Response<ResponseBody>

    @POST("/api/v1/book/{bookId}/heroes/{heroId}/voice/candidates/design")
    suspend fun designVoiceCandidates(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Body body: RequestBody): Response<ResponseBody>

    @Multipart
    @POST("/api/v1/book/{bookId}/heroes/{heroId}/voice/candidates/upload")
    suspend fun uploadVoiceCandidate(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Part file: MultipartBody.Part,
        @Part refText: MultipartBody.Part?,
        @Part clientAction: MultipartBody.Part,
    ): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}/voice/candidates/{name}", hasBody = false)
    suspend fun deleteVoiceCandidate(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Path("name") name: String): Response<ResponseBody>

    @POST("/api/v1/book/{bookId}/heroes/{heroId}/voice/reference")
    suspend fun pinVoiceReference(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Body body: RequestBody): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}/voice/reference", hasBody = false)
    suspend fun clearVoiceReference(@Path("bookId") bookId: String, @Path("heroId") heroId: String): Response<ResponseBody>

    /** AUTO_VOICE_REFERENCE.md: «Создать заново» — unpin a broken reference, reset the auto-series count. */
    @POST("/api/v1/book/{bookId}/heroes/{heroId}/voice/auto-reset")
    suspend fun resetAutoVoice(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Body body: RequestBody): Response<ResponseBody>

    /** AUTO_VOICE_REFERENCE.md: scenes voiced with a previous reference (a READ). */
    @GET("/api/v1/book/{bookId}/heroes/{heroId}/voice/affected")
    suspend fun voiceAffected(@Path("bookId") bookId: String, @Path("heroId") heroId: String): Response<ResponseBody>

    /** «Перегенерировать N сцен» — an ordinary POST /generate command. */
    @POST("/api/v1/book/{bookId}/generate")
    suspend fun generate(@Path("bookId") bookId: String, @Body body: RequestBody): Response<ResponseBody>

    /** Image references — backend step 7; until then 404 and the card degrades the block. */
    @Multipart
    @POST("/api/v1/book/{bookId}/heroes/{heroId}/image-refs")
    suspend fun uploadImageRef(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Part file: MultipartBody.Part,
        @Part kind: MultipartBody.Part,
    ): Response<ResponseBody>

    // Files (portraits, voice) are NOT @Streaming: the repository reads the body on the caller's
    // (main) thread, so Retrofit must buffer it on the OkHttp thread first.

    /** The list image_refs[] — make an entry THE base portrait / rename / lock it (stage 1 contract). */
    @PATCH("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/{index}")
    suspend fun patchImageRef(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("index") index: Int,
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}/image-refs/{index}", hasBody = false)
    suspend fun deleteImageRef(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("index") index: Int,
    ): Response<ResponseBody>

    @GET("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/{index}/file")
    suspend fun imageRefFile(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("index") index: Int,
    ): Response<ResponseBody>

    /** The portrait a look uses: its own or the base one (Р10). */
    @GET("/api/v1/book/{bookId}/heroes/{heroId}/looks/{lookId}/image")
    suspend fun lookImage(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("lookId") lookId: String,
    ): Response<ResponseBody>

    /** Both references of a look — portrait and A — and the marks; 404 on a server before stage 2. */
    @GET("/api/v1/book/{bookId}/heroes/{heroId}/looks/{lookId}/image-refs")
    suspend fun lookImageRefs(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("lookId") lookId: String,
    ): Response<ResponseBody>

    /** The pinned look reference A. */
    @GET("/api/v1/book/{bookId}/heroes/{heroId}/looks/{lookId}/outfit")
    suspend fun lookOutfit(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("lookId") lookId: String,
        @Query("variant") variant: String,
    ): Response<ResponseBody>

    /** Ready frames of the hero look that are out of date (a READ). */
    @GET("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/affected")
    suspend fun imageRefsAffected(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Query("look") look: String,
    ): Response<ResponseBody>

    // ── Portrait candidates of a look (IMAGE_REFERENCES.md §6.4) ──────

    @GET("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/candidates")
    suspend fun listImageCandidates(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Query("look") look: String,
    ): Response<ResponseBody>

    /** A manual series — a generation command, client_action is required. */
    @POST("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/candidates")
    suspend fun createImageCandidates(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @Multipart
    @POST("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/candidates/upload")
    suspend fun uploadImageCandidate(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Part file: MultipartBody.Part,
        @Part look: MultipartBody.Part,
    ): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}/image-refs/candidates/{name}", hasBody = false)
    suspend fun deleteImageCandidate(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("name") name: String,
    ): Response<ResponseBody>

    @POST("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/reference")
    suspend fun pinImageReference(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "/api/v1/book/{bookId}/heroes/{heroId}/image-refs/reference", hasBody = false)
    suspend fun clearImageReference(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Query("look") look: String,
        @Query("kind") kind: String?,
    ): Response<ResponseBody>

    @POST("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/auto-reset")
    suspend fun resetImageReference(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @GET("/api/v1/book/{bookId}/heroes/{heroId}/image-refs/file/{name}")
    suspend fun imageCandidateFile(
        @Path("bookId") bookId: String,
        @Path("heroId") heroId: String,
        @Path("name") name: String,
    ): Response<ResponseBody>

    @GET("/api/v1/book/{bookId}/heroes/{heroId}/voice/file/{name}")
    suspend fun voiceFile(@Path("bookId") bookId: String, @Path("heroId") heroId: String, @Path("name") name: String): Response<ResponseBody>
}

/** A failed hero call: [message] is shown; [error] / [code] pick a branch (rev_conflict …). */
class HeroApiError(
    val status: Int,
    message: String,
    /** `error` of the body (a machine code in VBook 4 bodies). */
    val error: String?,
    /** errorBodyCode of the web client: `code`, else `error` when `message` carries the text. */
    val code: String?,
    val body: JsonObject?,
) : Exception(message)

/** One candidate of GET …/voice/candidates (VBOOK_FORMAT_V4.md §12е). */
data class VoiceCandidate(
    /** File name `<candidate_id>.wav` — the candidate's address. */
    val name: String = "",
    val candidate_id: String? = null,
    /** pending | ready | failed */
    val status: String? = null,
    val source: String? = null,
    val file: String? = null,
    val sha256: String? = null,
    val ref_text: String? = null,
    val ref_text_source: String? = null,
    val model: String? = null,
    val seed: Long? = null,
    val verification: String? = null,
    val verification_problems: List<String>? = null,
    val duration_ms: Long? = null,
    val pinned: Boolean? = null,
    val error: String? = null,
    /** What Whisper heard (VOICE_REFERENCES.md §5.2). */
    val asr_transcript: String? = null,
    /** Character error rate after normalisation and the threshold of the policy. */
    val transcript_cer: Double? = null,
    val transcript_cer_max: Double? = null,
    val comparison_policy_version: Int? = null,
    /** Word diff of the recognised text against the phrase. */
    val transcript_diff: List<TranscriptSegment>? = null,
    /** The server accepts POST /reference {override: true} for it («Использовать всё равно»). */
    val overridable: Boolean? = null,
    /** Pinned by a person past a failed check. */
    val verification_override: Boolean? = null,
    /**
     * Verdict of policy 3 (VOICE_REFERENCES.md §5.6): approved = passed; review = may be pinned,
     * shown «проверьте: …» (verdict_warnings); retry_needed = failed. Absent on older servers.
     */
    val verdict: String? = null,
    /** Review reasons: transcript_review | head_review | tail_review | timing_unavailable. */
    val verdict_warnings: List<String>? = null,
    /** CER up to which a candidate is «review» rather than «retry_needed». */
    val transcript_cer_review_max: Double? = null,
    /** Sound before the first / after the last word of the phrase (Whisper word timestamps). */
    val head_check: VoiceEdgeCheck? = null,
    val tail_check: VoiceEdgeCheck? = null,
    /** AUTO_VOICE_REFERENCE.md: "auto" for an automatic candidate, with its series / number. */
    val origin: String? = null,
    val auto: VoiceAutoKey? = null,
)

/** One edge of a candidate: seconds of sound outside the phrase and the words heard there. */
data class VoiceEdgeCheck(
    /** ok | review | retry_needed | unavailable */
    val status: String? = null,
    val raw_sec: Double? = null,
    val excess_sec: Double? = null,
    val extra_words: List<String>? = null,
)

/** One segment of transcript_diff: op equal | insert (heard, not in the phrase) | delete (in the phrase, not heard). */
data class TranscriptSegment(val op: String? = null, val text: String? = null)

data class VoiceCandidatesResponse(
    val candidates: List<VoiceCandidate>? = null,
    /** A design / upload command is running — the card re-reads the list every 3 s. */
    val pending: Boolean? = null,
    val reference_status: String? = null,
    /** The pinned reference was made from another timbre (designed only). */
    val reference_outdated: Boolean? = null,
    /** fresh | stale | user_uploaded; reference_passport_changed (IMAGE_REFERENCES.md §7.1) */
    val reference_freshness: String? = null,
    val reference_warning: String? = null,
    /** The pinned reference was accepted by a person past a failed check. */
    val reference_verification_override: Boolean? = null,
    /** AUTO_VOICE_REFERENCE.md (2026-12-06) */
    val reference_origin: String? = null,
    val reference_verdict: String? = null,
    val reference_broken: Boolean? = null,
)

/** GET /voice/affected — scenes voiced with a previous reference of this voice. */
data class VoiceAffected(
    val count: Int = 0,
    val scenes: List<VoiceAffectedScene>? = null,
    val layers: List<String>? = null,
)

data class VoiceAffectedScene(val chapter_id: String? = null, val scene_id: String? = null, val video_ready: Boolean? = null)

/** An automatic candidate: series S, candidate N. */
data class VoiceAutoKey(val series: Int? = null, val n: Int? = null)

/** One candidate of GET …/image-refs/candidates?look= (IMAGE_REFERENCES.md §6.4). */
data class ImageCandidate(
    /** File name `<look>.<candidate>.<ext>` — the candidate's address. */
    val name: String = "",
    val candidate_id: String? = null,
    val look: String? = null,
    /** portrait | full_body (the look reference A — the hero in the clothes of the look). */
    val kind: String? = null,
    /** A only: the file of the waist crop; null — no crop, the candidate cannot be pinned. */
    val waist_name: String? = null,
    val check: ImageCandidateCheck? = null,
    /** pending | ready | failed */
    val status: String? = null,
    val source: String? = null,
    val file: String? = null,
    val sha256: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val model: String? = null,
    val seed: Long? = null,
    /** approved | review | retry_needed */
    val verdict: String? = null,
    /** Machine codes: blank | no_check | no_face | multiple_faces | face_too_small | feet_cut | waist_failed. */
    val problems: List<String>? = null,
    val warnings: List<String>? = null,
    /** A only: the soles reach the bottom edge (`feet_near_edge`) — «Проверьте ступни». */
    val check_feet: Boolean? = null,
    val score: Double? = null,
    /** The server accepts POST /reference {override: true} (retry_needed). */
    val overridable: Boolean? = null,
    val verification_override: Boolean? = null,
    val appearance_sha256: String? = null,
    val pinned: Boolean? = null,
    val origin: String? = null,
    val auto: ImageSeriesKey? = null,
    val series: ImageSeriesKey? = null,
    val error: String? = null,
    val error_class: String? = null,
)

/** What the check measured; `similarity` — likeness to the portrait, 0..1. */
data class ImageCandidateCheck(val similarity: Double? = null, val feet_in_frame: Boolean? = null)

/** A manual candidate series: series S, candidate N. */
data class ImageSeriesKey(val series: Int? = null, val n: Int? = null)

/** The daily series limit of a look: started in the last 24 h / per day. */
data class ImageSeriesState(val in_window: Int? = null, val per_day: Int? = null)

/** GET …/image-refs/candidates?look= — candidates + the pinned portrait of the look. */
data class ImageCandidatesResponse(
    val candidates: List<ImageCandidate>? = null,
    /** A series is running — the card re-reads the list every 3 s. */
    val pending: Boolean? = null,
    /** Р7 / Р9: no portrait for this hero, `reason` says why. */
    val episodic: String? = null,
    /** Р10: the look whose portrait this look uses ("base" = the base appearance). */
    val ref_look: String? = null,
    val reference: HeroImageRef? = null,
    /** ok | missing | mismatch | outdated */
    val reference_state: String? = null,
    val reference_freshness: String? = null,
    val reference_warning: String? = null,
    val reference_origin: String? = null,
    val reference_auto_verdict: String? = null,
    val reference_broken: Boolean? = null,
    /** {in_window, per_day} of the manual series limit. */
    val series: ImageSeriesState? = null,
    // The look reference A only (HERO_CARD.md §6): what it is made from.
    val clothes: String? = null,
    val clothes_empty: Boolean? = null,
    val portrait_ready: Boolean? = null,
    /** outfit_changed | portrait_changed */
    val stale_reasons: List<String>? = null,
    /** The pinned A has the soles at the bottom edge: «Проверьте ступни» and the hint. */
    val check_feet: Boolean? = null,
)

/** A mark the model may put on the wrong side (Р25); side_clear false — the text does not say whose side. */
data class AppearanceMark(val text: String? = null, val side: String? = null, val side_clear: Boolean? = null)

/** GET …/looks/:lookId/image-refs — both references of a look. */
data class LookImageRefs(
    val look: String? = null,
    val episodic: String? = null,
    val check_marks: Boolean? = null,
    val marks: List<AppearanceMark>? = null,
    val portrait: ImageCandidatesResponse? = null,
    val outfit: ImageCandidatesResponse? = null,
)

/** Ready frames that are out of date (GET …/image-refs/affected, GET …/image-profile/affected). */
data class ImagesAffected(
    /** frames + video_scenes */
    val affected_count: Int? = null,
    val frames: Int = 0,
    val video_scenes: Int? = null,
    val scenes: List<VoiceAffectedScene>? = null,
)

/** 200 of a hero / look mutation — the scenes whose image / video became stale. */
data class HeroMutationResult(
    val hero_id: String? = null,
    val look_id: String? = null,
    val rev: String? = null,
    val dirty_scenes: List<HeroDirtyScene>? = null,
)

class HeroRepository(private val api: HeroApi) {
    private val json = "application/json; charset=utf-8".toMediaType()

    companion object {
        const val KIND_PORTRAIT = "portrait"
        /** The look reference A — the hero from head to toe in the clothes of the look. */
        const val KIND_OUTFIT = "full_body"

        /** Nulls are part of the contract here (block removal, field clearing, release). */
        val heroGson: Gson = GsonBuilder().serializeNulls().create()
        private val plainGson = Gson()

        /** {error, message} → the text to show (message first, else error). */
        fun errorBodyMessage(body: JsonObject?): String {
            val message = body?.get("message")?.takeIf { it.isJsonPrimitive }?.asString
            if (!message.isNullOrBlank()) return message
            return body?.get("error")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        }

        /** The machine code of an error body: `code`, else `error` when a `message` carries the text. */
        fun errorBodyCode(body: JsonObject?): String? {
            val code = body?.get("code")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (code != null) return code
            val error = body?.get("error")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val hasMessage = body?.get("message")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isString } == true
            return if (error != null && hasMessage && Regex("^[a-z0-9_]+$").matches(error)) error else null
        }

        fun parseObject(text: String?): JsonObject? = runCatching {
            if (text.isNullOrBlank()) null else JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
        }.getOrNull()

        fun toError(status: Int, raw: String?): HeroApiError {
            val body = parseObject(raw)
            val error = body?.get("error")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val message = errorBodyMessage(body).ifEmpty { raw?.takeIf { it.isNotBlank() && body == null }?.take(200) ?: "HTTP $status" }
            return HeroApiError(status, message, error, errorBodyCode(body), body)
        }

        /** `client_action` of a generation command, from a real click. */
        fun clientActionJson(action: ClientAction): String = plainGson.toJson(action)
    }

    private fun body(value: Any): RequestBody = heroGson.toJson(value).toRequestBody(json)

    /** 2xx (incl. 201) → the parsed body; else [HeroApiError]. */
    private suspend fun call(block: suspend () -> Response<ResponseBody>): JsonObject {
        val res = block()
        if (res.isSuccessful) return parseObject(res.body()?.string()) ?: JsonObject()
        throw toError(res.code(), res.errorBody()?.string())
    }

    private fun mutation(o: JsonObject): HeroMutationResult = plainGson.fromJson(o, HeroMutationResult::class.java)

    // ── Hero ─────────────────────────────────────────────────────────────

    /** 201 `{hero_id, hero, rev}`. Body: id?, name?, role?, passport?, voice? (only what is given). */
    suspend fun createHero(bookId: String, body: Map<String, Any?>): HeroMutationResult =
        mutation(call { api.createHero(bookId, body(body)) })

    /** `ifRev` — optimistic lock: 409 rev_conflict when the hero changed elsewhere. */
    suspend fun patchHero(bookId: String, heroId: String, fields: Map<String, Any?>, ifRev: String?): HeroMutationResult {
        val payload = LinkedHashMap<String, Any?>().apply { put("fields", fields); if (!ifRev.isNullOrEmpty()) put("if_rev", ifRev) }
        return mutation(call { api.patchHero(bookId, heroId, body(payload)) })
    }

    suspend fun deleteHero(bookId: String, heroId: String, broken: Boolean = false): HeroMutationResult =
        mutation(call { api.deleteHero(bookId, heroId, if (broken) 1 else null) })

    /** A broken file whose name is not a hero id — the plain name, without "characters/" (В14). */
    suspend fun deleteBrokenHeroFile(bookId: String, file: String): JsonObject = call { api.deleteBrokenHeroFile(bookId, file) }

    // ── Rules ────────────────────────────────────────────────────────────

    /** A rule goes WITHOUT null keys (web sends only the given ones; the validator refuses null strength / unit_type). */
    suspend fun createRule(bookId: String, heroId: String, rule: HeroRule): JsonObject =
        call { api.createRule(bookId, heroId, plainGson.toJson(rule).toRequestBody(json)) }

    suspend fun patchRule(bookId: String, heroId: String, ruleId: String, fields: Map<String, Any?>): JsonObject =
        call { api.patchRule(bookId, heroId, ruleId, body(mapOf("fields" to fields))) }

    suspend fun deleteRule(bookId: String, heroId: String, ruleId: String): JsonObject = call { api.deleteRule(bookId, heroId, ruleId) }

    // ── Looks ────────────────────────────────────────────────────────────

    suspend fun createLook(bookId: String, heroId: String, id: String?, label: String, fields: LookFields, notes: String?): HeroMutationResult {
        val payload = LinkedHashMap<String, Any?>()
        if (!id.isNullOrBlank()) payload["id"] = id.trim()
        payload["label"] = label
        payload["fields"] = LinkedHashMap<String, Any>().apply {
            fields.appearance?.let { put("appearance", it) }
            fields.clothes?.let { put("clothes", it) }
            fields.video_tokens?.let { put("video_tokens", it) }
        }
        if (!notes.isNullOrBlank()) payload["notes"] = notes
        return mutation(call { api.createLook(bookId, heroId, body(payload)) })
    }

    suspend fun patchLook(bookId: String, heroId: String, lookId: String, fields: Map<String, Any?>): HeroMutationResult =
        mutation(call { api.patchLook(bookId, heroId, lookId, body(mapOf("fields" to fields))) })

    /** Deleting a look releases every chapter / scene that referenced it. */
    suspend fun deleteLook(bookId: String, heroId: String, lookId: String): HeroMutationResult =
        mutation(call { api.deleteLook(bookId, heroId, lookId) })

    /** lookId: a look id, "base" (scenes only) or null (release). */
    suspend fun assignLook(bookId: String, heroId: String, lookId: String?, places: LookAssignment): HeroMutationResult {
        val payload = linkedMapOf<String, Any?>("hero_id" to heroId, "look_id" to lookId, "chapters" to places.chapters, "scenes" to places.scenes)
        return mutation(call { api.assignLook(bookId, body(payload)) })
    }

    // ── Voice reference ──────────────────────────────────────────────────

    /** READ only — opening a card calls nothing else (HERO_CARD.md §6). no-store: PollRequests covers this path. */
    suspend fun listVoiceCandidates(bookId: String, heroId: String): VoiceCandidatesResponse =
        plainGson.fromJson(call { api.listVoiceCandidates(bookId, heroId) }, VoiceCandidatesResponse::class.java)

    /** EXPLICIT generation command: design `count` candidates from voice.timbre (a click only). */
    suspend fun designVoiceCandidates(bookId: String, heroId: String, action: ClientAction, count: Int = 3): JsonObject =
        call { api.designVoiceCandidates(bookId, heroId, body(linkedMapOf("count" to count, "client_action" to action))) }

    /**
     * EXPLICIT command too (GPU transcription): multipart `file`, `ref_text?`,
     * `client_action` as a JSON string — without it 400 no_user_action.
     */
    suspend fun uploadVoiceCandidate(bookId: String, heroId: String, fileName: String, mime: String, bytes: ByteArray, refText: String, action: ClientAction): JsonObject {
        val filePart = MultipartBody.Part.createFormData("file", fileName, bytes.toRequestBody(mime.toMediaType()))
        val textPart = refText.trim().takeIf { it.isNotEmpty() }?.let { MultipartBody.Part.createFormData("ref_text", it) }
        val actionPart = MultipartBody.Part.createFormData("client_action", clientActionJson(action))
        return call { api.uploadVoiceCandidate(bookId, heroId, filePart, textPart, actionPart) }
    }

    /** The pinned one — 409 candidate_locked, a pending one — 409 candidate_pending. */
    suspend fun deleteVoiceCandidate(bookId: String, heroId: String, name: String): JsonObject =
        call { api.deleteVoiceCandidate(bookId, heroId, name) }

    /**
     * Pin as voice.reference with locked: true; `refText` — a corrected text of an uploaded sample;
     * `override` — «Использовать всё равно» for a candidate that failed the transcript check
     * (sent only when true; without it the server answers 409 candidate_not_verified).
     */
    suspend fun pinVoiceReference(bookId: String, heroId: String, name: String, refText: String? = null, override: Boolean = false): JsonObject {
        val payload = linkedMapOf<String, Any?>("name" to name, "locked" to true)
        if (refText != null) payload["ref_text"] = refText
        if (override) payload["override"] = true
        return call { api.pinVoiceReference(bookId, heroId, body(payload)) }
    }

    suspend fun clearVoiceReference(bookId: String, heroId: String): JsonObject = call { api.clearVoiceReference(bookId, heroId) }

    /** «Создать заново» (AUTO_VOICE_REFERENCE.md В6/В8). */
    suspend fun resetAutoVoice(bookId: String, heroId: String): JsonObject =
        call { api.resetAutoVoice(bookId, heroId, body(emptyMap<String, Any>())) }

    /** READ: scenes voiced with a previous reference (В9). */
    suspend fun voiceAffected(bookId: String, heroId: String): VoiceAffected =
        plainGson.fromJson(call { api.voiceAffected(bookId, heroId) }, VoiceAffected::class.java)

    /** «Перегенерировать N сцен» — scope scenes, layers from [VoiceAffected], mode missing, one id per click. */
    suspend fun regenerateAffected(bookId: String, a: VoiceAffected, clientActionId: String): JsonObject {
        val payload = linkedMapOf<String, Any?>(
            "scope" to linkedMapOf("level" to "scenes", "scene_ids" to a.scenes.orEmpty().mapNotNull { it.scene_id }),
            "layers" to (a.layers ?: listOf("audio")),
            "mode" to "missing",
            "client_action_id" to clientActionId,
        )
        return call { api.generate(bookId, body(payload)) }
    }

    suspend fun uploadImageRef(bookId: String, heroId: String, fileName: String, mime: String, bytes: ByteArray, kind: String): JsonObject {
        val filePart = MultipartBody.Part.createFormData("file", fileName, bytes.toRequestBody(mime.toMediaType()))
        return call { api.uploadImageRef(bookId, heroId, filePart, MultipartBody.Part.createFormData("kind", kind)) }
    }

    /** PATCH /image-refs/:index {fields:{kind?, note?, locked?}} — kind portrait makes the entry THE base portrait. */
    suspend fun patchImageRef(bookId: String, heroId: String, index: Int, fields: Map<String, Any?>): JsonObject =
        call { api.patchImageRef(bookId, heroId, index, body(mapOf("fields" to fields))) }

    suspend fun deleteImageRef(bookId: String, heroId: String, index: Int): JsonObject =
        call { api.deleteImageRef(bookId, heroId, index) }

    /** The picture of an image_refs[] entry (a READ; the auth cookie goes with the shared client). */
    suspend fun imageRefFile(bookId: String, heroId: String, index: Int): ByteArray {
        val res = api.imageRefFile(bookId, heroId, index)
        if (!res.isSuccessful) throw toError(res.code(), res.errorBody()?.string())
        return res.body()?.bytes() ?: ByteArray(0)
    }

    /** The portrait a look uses: its own or the base one (Р10). */
    suspend fun lookImage(bookId: String, heroId: String, lookId: String): ByteArray {
        val res = api.lookImage(bookId, heroId, lookId)
        if (!res.isSuccessful) throw toError(res.code(), res.errorBody()?.string())
        return res.body()?.bytes() ?: ByteArray(0)
    }

    /** READ only — opening a card calls nothing else. */
    suspend fun listImageCandidates(bookId: String, heroId: String, look: String): ImageCandidatesResponse =
        plainGson.fromJson(call { api.listImageCandidates(bookId, heroId, look) }, ImageCandidatesResponse::class.java)

    /** `kind` goes only for A: without it the routes work with the portrait, as before stage 2. */
    private fun ofKind(look: String, kind: String): LinkedHashMap<String, Any?> =
        linkedMapOf<String, Any?>("look" to look).apply { if (kind != KIND_PORTRAIT) put("kind", kind) }

    /** EXPLICIT command: one manual series (m-<series>-1, then -2; A — m-a<series>-…). */
    suspend fun createImageCandidates(bookId: String, heroId: String, look: String, action: ClientAction, kind: String = KIND_PORTRAIT): JsonObject =
        call { api.createImageCandidates(bookId, heroId, body(ofKind(look, kind).apply { put("client_action", action) })) }

    /** READ: both references of a look and the marks. */
    suspend fun lookImageRefs(bookId: String, heroId: String, look: String): LookImageRefs =
        plainGson.fromJson(call { api.lookImageRefs(bookId, heroId, look) }, LookImageRefs::class.java)

    /** The pinned A of a look (READ). */
    suspend fun outfitImage(bookId: String, heroId: String, look: String): ByteArray {
        val res = api.lookOutfit(bookId, heroId, look, "full")
        if (!res.isSuccessful) throw toError(res.code(), res.errorBody()?.string())
        return res.body()?.bytes() ?: ByteArray(0)
    }

    /** READ: ready frames of this hero look that are out of date with the current references. */
    suspend fun imageRefsAffected(bookId: String, heroId: String, look: String): ImagesAffected =
        plainGson.fromJson(call { api.imageRefsAffected(bookId, heroId, look) }, ImagesAffected::class.java)

    /** EXPLICIT command: the images (only them) of the scenes with out-of-date frames. */
    suspend fun generateAffectedImages(bookId: String, a: ImagesAffected, clientActionId: String): JsonObject {
        val payload = linkedMapOf<String, Any?>(
            "scope" to linkedMapOf("level" to "scenes", "scene_ids" to a.scenes.orEmpty().mapNotNull { it.scene_id }.distinct()),
            "layers" to listOf("image"),
            "mode" to "missing",
            "client_action_id" to clientActionId,
        )
        return call { api.generate(bookId, body(payload)) }
    }

    /** An own portrait — stored without a face check (verdict review). */
    suspend fun uploadImageCandidate(bookId: String, heroId: String, fileName: String, mime: String, bytes: ByteArray, look: String): JsonObject {
        val filePart = MultipartBody.Part.createFormData("file", fileName, bytes.toRequestBody(mime.toMediaType()))
        return call { api.uploadImageCandidate(bookId, heroId, filePart, MultipartBody.Part.createFormData("look", look)) }
    }

    suspend fun deleteImageCandidate(bookId: String, heroId: String, name: String): JsonObject =
        call { api.deleteImageCandidate(bookId, heroId, name) }

    /** Pin a candidate; retry_needed only with `override` («Использовать всё равно»). */
    suspend fun pinImageReference(bookId: String, heroId: String, look: String, candidateId: String, override: Boolean = false): JsonObject {
        val payload = linkedMapOf<String, Any?>("look" to look, "candidate_id" to candidateId)
        if (override) payload["override"] = true
        return call { api.pinImageReference(bookId, heroId, body(payload)) }
    }

    suspend fun clearImageReference(bookId: String, heroId: String, look: String, kind: String = KIND_PORTRAIT): JsonObject =
        call { api.clearImageReference(bookId, heroId, look, kind.takeIf { it != KIND_PORTRAIT }) }

    /** «Создать заново»: unpin a missing / mismatch reference and reset the series count. Starts nothing. */
    suspend fun resetImageReference(bookId: String, heroId: String, look: String, kind: String = KIND_PORTRAIT): JsonObject =
        call { api.resetImageReference(bookId, heroId, body(ofKind(look, kind))) }

    /** The picture of a candidate (READ). */
    suspend fun imageCandidateFile(bookId: String, heroId: String, name: String): ByteArray {
        val res = api.imageCandidateFile(bookId, heroId, name)
        if (!res.isSuccessful) throw toError(res.code(), res.errorBody()?.string())
        return res.body()?.bytes() ?: ByteArray(0)
    }

    /** The audio of a candidate / the pinned reference (auth cookie goes with the shared client). */
    suspend fun voiceFile(bookId: String, heroId: String, name: String): ByteArray {
        val res = api.voiceFile(bookId, heroId, name)
        if (!res.isSuccessful) throw toError(res.code(), res.errorBody()?.string())
        return res.body()?.bytes() ?: ByteArray(0)
    }
}

/** File name of a reference path ("voices/yura/ref_02.wav" → "ref_02.wav"). */
fun refFileName(file: String): String = file.substringAfterLast('/')
