package com.example.animastor.ui.editor

import com.example.animastor.repository.BookData
import com.example.animastor.repository.BookPage
import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.HeroMutationResult
import com.example.animastor.repository.PatchPageResponse
import com.example.animastor.repository.SceneLooks
import com.example.animastor.repository.findPage
import com.example.animastor.ui.PageFieldsResult
import com.example.animastor.ui.SceneSave
import com.example.animastor.ui.buildPageFields
import com.example.animastor.ui.heroes.HeroCardLogic
import com.example.animastor.ui.heroes.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

// ═══════════════════════════════════════════════════════════════
//  Saving the editor draft (EDITOR_LAYOUT_V2.md §6.2, §6.5) — pure, JVM-tested
// ═══════════════════════════════════════════════════════════════
//  Check the fields, then one request per target with the changed fields only,
//  in a fixed order, then ONE re-read of the book. A field with a conflict or a
//  mistake is held back, the rest goes. The result stays in [DraftSaver.report].
//
//  There is no «Сохранить» button: [DraftSaver.autosave] — the triggers of §6.5;
//  [DraftSaver.save] — «Повторить», the app goes to the background, the question
//  before another book. Never two at once: a call during a save waits for its
//  end, and any number of such calls is ONE more save. Twin: draftSave.ts.
// ═══════════════════════════════════════════════════════════════

/** The requests of a save. A refusal of the server is [HeroApiError]; anything else — no answer. */
interface DraftApi {
    suspend fun book(bookId: String): BookData
    /** null clears a field. */
    suspend fun patchMetadata(bookId: String, fields: Map<String, String?>)
    /** [body] — with `if_rev` when there is one to check. → the new rev; null — an older backend. */
    suspend fun patchScene(bookId: String, chapterId: String, sceneId: String, body: Map<String, Any?>): Int?
    suspend fun patchPage(bookId: String, pageId: String, fields: Map<String, Any?>, ifRev: Int?): SavedPage
    /** The same PATCH with the full answer (the normalised page and its new rev) — the «Надпись» panel. */
    suspend fun patchPageFull(bookId: String, pageId: String, fields: Map<String, Any?>, ifRev: Int?): PatchPageResponse
    suspend fun patchLocation(bookId: String, locationId: String, fields: Map<String, String>, ifRev: Int?): Int?
    suspend fun patchHero(bookId: String, heroId: String, fields: Map<String, Any?>, ifRev: String?): HeroMutationResult
}

/** [dirty] — the number of elements the change made stale. */
data class SavedPage(val rev: Int?, val dirty: Int)

data class DraftIssue(
    val key: String, val field: String, val message: UiText,
    /** The whole target is held back, not only this field. */
    val whole: Boolean = false,
)
data class SaveFailure(val key: String, val message: UiText)

data class SaveReport(
    /** Targets saved / targets with something to send. */
    val saved: Int = 0,
    val total: Int = 0,
    /** Found before sending: these were held back. */
    val issues: List<DraftIssue> = emptyList(),
    val failures: List<SaveFailure> = emptyList(),
    /** The network failed: the rest was not sent. */
    val network: Boolean = false,
    /** What became stale («Изменение затронуло сцен: N»). */
    val notices: List<UiText> = emptyList(),
) {
    val isClean: Boolean get() = !network && issues.isEmpty() && failures.isEmpty()
}

class DraftSaver(
    private val store: DraftStore,
    private val api: DraftApi,
    /** Outlives a screen: a rotation does not cut a save. */
    private val scope: CoroutineScope,
    /** This client changed the book on the server. */
    private val onSaved: (bookId: String) -> Unit = {},
) {
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    private val _report = MutableStateFlow<SaveReport?>(null)

    /** The last result worth showing; null — nothing to say. */
    val report: StateFlow<SaveReport?> = _report.asStateFlow()

    /** PATCHes applied so far: a GET /book started before one of them is old. */
    var writes = 0
        private set

    private var running: Deferred<SaveReport>? = null

    /** The one save waiting for the end of the running one. */
    private class Queued(val result: Deferred<SaveReport>, var all: Boolean)
    private var queued: Queued? = null
    private var triggered = false

    fun dropReport() { _report.value = null }

    private fun launchSave(only: String?, skip: String?): Deferred<SaveReport> {
        _saving.value = true
        val job = scope.async(start = CoroutineStart.LAZY) {
            try {
                run(only, skip).also { r -> _report.value = r.takeUnless { it.isClean && it.notices.isEmpty() } }
            } finally {
                _saving.value = false
                running = null
            }
        }
        running = job
        job.start()
        return job
    }

    private fun request(all: Boolean, only: String? = null): Deferred<SaveReport> {
        val now = running ?: return launchSave(only, if (all) null else store.typingPlace())
        queued?.let { if (all) it.all = true; return it.result }
        val bookId = store.bookId
        val job = scope.async(start = CoroutineStart.LAZY) {
            val last = now.await()
            val skip = if (queued?.all == true) null else store.typingPlace()
            queued = null
            // Saved by the running one, or another book was opened meanwhile.
            if (store.bookId != bookId || !hasUnsaved(skip)) last else (running ?: launchSave(null, skip)).await()
        }
        queued = Queued(job, all)
        job.start()
        return job
    }

    /** «Надпись»: one page field at once (VBOOK_V5_API.md §3), not through the draft. The server's answer is authoritative. */
    suspend fun saveTextLayerNow(bookId: String, pageId: String, fields: Map<String, Any?>, ifRev: Int?): PatchPageResponse {
        val res = api.patchPageFull(bookId, pageId, fields, ifRev)
        writes += 1
        store.learnRev(bookId, Targets.page(pageId), res.rev)
        onSaved(bookId)
        return res
    }

    /** Save the whole draft with the field being typed into; [only] — one target («Оставить моё» after a refusal). */
    fun start(only: String? = null): Deferred<SaveReport> = request(all = true, only)

    suspend fun save(only: String? = null): SaveReport = start(only).await()

    /**
     * A trigger of §6.5: everything but the field that still has the focus. Not
     * at once: the focus may be on its way to the next field, or a screen is
     * just being rebuilt.
     */
    fun autosave() {
        if (triggered) return
        triggered = true
        scope.launch {
            try { yield() } finally { triggered = false }
            if (running != null || hasUnsaved(store.typingPlace())) request(all = false)
        }
    }

    private fun hasUnsaved(skip: String?): Boolean = store.entries.any { (key, fields) -> fields.keys.any { DraftStore.placeOf(key, it) != skip } }

    // ── Checks ───────────────────────────────────────────────────────────

    /** §6.2 п.3 order; inside one kind — as the edits were made. */
    private fun orderedKeys(only: String?): List<String> = store.entries.keys
        .filter { only == null || it == only }
        .sortedBy { DraftFields.parseTarget(it).kind?.ordinal ?: Int.MAX_VALUE }

    /** [skip] — the place that is being typed into. */
    private fun changesOf(key: String, skip: String?): Map<String, String> =
        store.entries[key].orEmpty().filterKeys { DraftStore.placeOf(key, it) != skip }.mapValues { it.value.value }

    /** The form of a page / hero: the server fields with the edits on top. */
    private fun formOf(book: BookData, key: String, changes: Map<String, String>): Map<String, String> =
        DraftFields.serverFields(book, key).orEmpty() + changes

    private fun pageDiff(page: BookPage, book: BookData, key: String, changes: Map<String, String>): PageFieldsResult =
        buildPageFields(DraftFields.fieldsToPage(formOf(book, key, changes)), page)

    /** Everything that must be settled before it is sent (§6.2 п.1, §6.3). */
    private fun findIssues(book: BookData, keys: List<String>, skip: String?): List<DraftIssue> {
        val out = mutableListOf<DraftIssue>()
        val limit = store.promptLimit
        for (key in keys) {
            val changes = changesOf(key, skip)
            fun add(field: String, name: String, vararg args: Any, whole: Boolean = false) { out += DraftIssue(key, field, UiText.Key(name, args.toList()), whole) }
            fun checkLength(field: String) {
                val length = changes[field]?.length ?: 0
                if (limit != null && length > limit) add(field, "draft_prompt_too_long", length, limit)
            }
            if (store.isGone(key)) { add(changes.keys.first(), "draft_gone", whole = true); continue }
            if (key in store.revConflicts) { add(changes.keys.first(), DraftFields.revConflictText(key), whole = true); continue }
            changes.keys.filter { store.hasConflict(key, it) }.forEach { add(it, "draft_conflict_choose") }

            val p = DraftFields.parseTarget(key)
            when (p.kind) {
                TargetKind.CHAPTER -> if (changes["title"]?.isBlank() == true) add("title", "draft_chapter_title_required")
                TargetKind.UNIT -> { checkLength("image.prompt"); checkLength("video.action") }
                TargetKind.SCENE -> for ((f, v) in changes) {
                    val look = DraftFields.parseLookPatchKey(f) ?: continue
                    if (look.heroId.startsWith(SceneLooks.NO_HERO_PREFIX) && v.isNotBlank()) add(f, "draft_look_patch_no_hero")
                }
                TargetKind.PAGE -> {
                    val page = book.findPage(p.id)
                    if (page != null && pageDiff(page, book, key, changes) is PageFieldsResult.Invalid) add("hold", "page_hold_invalid", whole = "hold" !in changes)
                    checkLength("prompt")
                }
                TargetKind.HERO -> DraftFields.findHero(book, p.id)?.let { hero ->
                    HeroModel.validateDraft(hero, DraftFields.fieldsToHero(formOf(book, key, changes))).forEach {
                        add(HERO_PROBLEM_FIELD[it] ?: "name", it, HeroModel.VIDEO_TOKENS_MAX, HeroModel.ALIASES_MAX, whole = true) // the rules tie the fields of a card together
                    }
                }
                else -> {}
            }
        }
        return out
    }

    // ── Requests ─────────────────────────────────────────────────────────

    /** The one request of a target, answering a notice; null — the edits mean the same to the server. */
    private fun requestOf(bookId: String, book: BookData, key: String, changes: Map<String, String>): (suspend () -> UiText?)? {
        val p = DraftFields.parseTarget(key)
        return when (p.kind) {
            TargetKind.BOOK -> {
                val body = changes.mapValues { (_, v) -> v.takeIf { it.isNotBlank() } }
                suspend { api.patchMetadata(bookId, body); null }
            }
            TargetKind.CHAPTER, TargetKind.SCENE, TargetKind.UNIT -> {
                val kind = when (p.kind) {
                    TargetKind.CHAPTER -> SceneSave.Kind.CHAPTER
                    TargetKind.SCENE -> SceneSave.Kind.SCENE
                    else -> SceneSave.Kind.UNIT
                }
                val body = SceneSave.buildScenePatch(kind, changes, p.unitId.ifEmpty { null }) ?: return null
                // The route of a chapter name goes through any of its scenes.
                val sceneId = if (p.kind == TargetKind.CHAPTER) {
                    DraftFields.findChapter(book, p.chapterId)?.scenes?.firstNotNullOfOrNull { s -> s.scene_id?.takeIf { it.isNotEmpty() } }
                } else p.sceneId
                suspend {
                    if (sceneId == null) throw NoSceneError()
                    val guard = store.ifRev(key)?.let { mapOf("if_rev" to it) }.orEmpty()
                    store.learnRev(bookId, key, api.patchScene(bookId, p.chapterId, sceneId, body + guard))
                    null
                }
            }
            TargetKind.LOCATION -> suspend { store.learnRev(bookId, key, api.patchLocation(bookId, p.id, changes, store.ifRev(key))); null }
            TargetKind.PAGE -> {
                val diff = book.findPage(p.id)?.let { pageDiff(it, book, key, changes) } as? PageFieldsResult.Ok
                if (diff == null || diff.fields.isEmpty()) return null
                suspend {
                    val res = api.patchPage(bookId, p.id, diff.fields, store.ifRev(key))
                    store.learnRev(bookId, key, res.rev)
                    if (res.dirty > 0) UiText.Key("page_saved_dirty", listOf(res.dirty)) else null
                }
            }
            TargetKind.HERO -> {
                val hero = DraftFields.findHero(book, p.id) ?: return null
                val fields = HeroModel.diffDraft(hero, DraftFields.fieldsToHero(formOf(book, key, changes)))
                if (fields.isEmpty()) return null
                suspend { HeroCardLogic.dirtyNotice(api.patchHero(bookId, p.id, fields, hero.rev)) }
            }
            null -> null
        }
    }

    private class NoSceneError : Exception()

    private fun isNetworkError(e: Exception): Boolean = e !is NoSceneError && (e !is HeroApiError || e.status == 408)

    private fun isRevConflict(e: Exception): Boolean =
        e is HeroApiError && e.status == 409 && (e.error ?: e.code) == "rev_conflict"

    private fun messageOf(key: String, e: Exception): UiText {
        if (e is NoSceneError) return UiText.Key("draft_chapter_no_scene")
        if (isRevConflict(e)) return UiText.Key(DraftFields.revConflictText(key))
        if (e is HeroApiError && DraftFields.parseTarget(key).kind == TargetKind.PAGE && (e.code ?: e.error) == "invalid_page_field") {
            val field = e.body?.get("field")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            return UiText.Key("page_invalid_field", listOf(field, e.message.orEmpty()))
        }
        // The hero texts only translate codes of hero routes and the sign-in answer.
        return HeroCardLogic.errorText(e)
    }

    // ── Save ─────────────────────────────────────────────────────────────

    private suspend fun run(only: String?, skip: String?): SaveReport {
        val bookId = store.bookId
        fun waiting() = orderedKeys(only).filter { changesOf(it, skip).isNotEmpty() }
        if (bookId.isEmpty() || waiting().isEmpty()) return SaveReport()

        if (store.needsBook) {
            try {
                val fresh = api.book(bookId)
                if (store.bookId != bookId) return SaveReport()
                store.reconcile(fresh)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return if (isNetworkError(e)) SaveReport(total = waiting().size, network = true)
                else SaveReport(failures = listOf(SaveFailure(Targets.BOOK, HeroCardLogic.errorText(e))))
            }
        }
        val book = store.book.value ?: return SaveReport()
        val keys = waiting()
        val issues = findIssues(book, keys, skip)
        val heldTargets = issues.filter { it.whole }.mapTo(hashSetOf()) { it.key }
        val heldFields = issues.mapTo(hashSetOf()) { DraftStore.placeOf(it.key, it.field) }

        // The snapshot of this save: what is typed from here on waits for the next one.
        val plan = keys.filter { it !in heldTargets }.mapNotNull { key ->
            val sent = changesOf(key, skip).filterKeys { DraftStore.placeOf(key, it) !in heldFields }
            if (sent.isEmpty()) null else Triple(key, sent, requestOf(bookId, book, key, sent))
        }
        val own = mutableSetOf<String>()
        val failures = mutableListOf<SaveFailure>()
        val notices = mutableListOf<UiText>()
        var saved = 0
        var network = false
        var reread = false
        for ((key, sent, send) in plan) {
            if (send == null) { store.commitSend(bookId, key, sent); continue }
            store.beginSend(key, sent)
            try {
                val notice = send()
                writes += 1
                store.commitSend(bookId, key, sent)
                sent.keys.forEach { own += DraftStore.placeOf(key, it) }
                saved += 1
                reread = true
                if (notice != null) notices += notice
            } catch (e: CancellationException) {
                store.failSend(key)
                throw e
            } catch (e: Exception) {
                store.failSend(key)
                if (isNetworkError(e)) { network = true; break }
                if (isRevConflict(e)) {
                    val rev = (e as HeroApiError).body?.get("rev")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                    store.learnRev(bookId, key, rev?.asInt)
                    store.markRevConflict(key)
                    reread = true
                }
                failures += SaveFailure(key, messageOf(key, e))
            }
        }

        if (network) {
            // The server may have applied the request that got no answer: the next
            // save starts with a re-read, and what is there already leaves the draft.
            store.markBookStale()
        } else if (reread) {
            // The edits are saved whatever this read answers.
            store.markBookStale()
            val fresh = try { api.book(bookId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (fresh != null && store.bookId == bookId) store.reconcile(fresh, own)
        }
        if (saved > 0) onSaved(bookId)
        return SaveReport(saved, plan.count { it.third != null }, issues, failures, network, notices)
    }

    private companion object {
        val HERO_PROBLEM_FIELD = mapOf(
            "hero_err_name_required" to "name",
            "hero_err_tokens_max" to "videoTokens",
            "hero_err_aliases_max" to "aliases",
            "hero_err_alias_is_name" to "aliases",
            "hero_err_passport_has_looks" to "hasPassport",
        )
    }
}
