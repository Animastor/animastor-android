package com.example.animastor.ui.heroes

import com.example.animastor.repository.ClientAction
import com.example.animastor.repository.Hero
import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.HeroDraft
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.HeroMutationResult
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.HeroRule
import com.example.animastor.repository.LookAssignment
import com.example.animastor.repository.LookFields
import com.example.animastor.repository.RuleThen
import com.example.animastor.repository.RuleWhen
import com.example.animastor.repository.VoiceCandidate
import com.example.animastor.repository.VoiceAffected
import com.example.animastor.ui.GeneratorCommands

// ======================================================
// Hero card — logic without views (HERO_CARD.md §3–§7, §10)
// ======================================================
// Web twin: features/heroes/HeroCard.tsx (isUnavailable, errorText,
// dirtyNotice, CANDIDATES_POLL_MS, VoiceReferenceBlock rules). The dialog
// (HeroCardDialog) only binds views to [HeroCardController]; every request of
// the card goes through it, so the rule «generation and writes only by an
// explicit action» is a JVM test (HeroCardControllerTest).

/** A text for the user: a string resource name + args, or the server's own message. */
sealed class UiText {
    data class Key(val name: String, val args: List<Any> = emptyList()) : UiText()
    data class Raw(val text: String) : UiText()
}

object HeroCardLogic {
    /** The candidate list is re-read this often while a command runs (HERO_CARD.md §6). */
    const val CANDIDATES_POLL_MS = 3000L

    /** Sources of client_action of the card's commands (web: hero_card.voice_* / image_*). */
    const val SOURCE_DESIGN = "hero_card.voice_design"
    const val SOURCE_UPLOAD = "hero_card.voice_upload"
    const val SOURCE_IMAGE_DESIGN = "hero_card.image_design"

    /**
     * The square face crop of a portrait: (x, y, side). A generated portrait is 3:4 with the face
     * filling the frame — a crop from the very top cuts the chin off, so the square sits slightly
     * above the middle (web: `object-position: center 45%`).
     */
    fun squareFaceCrop(width: Int, height: Int): Triple<Int, Int, Int> {
        val side = minOf(width, height)
        return Triple((width - side) / 2, ((height - side) * 0.45f).toInt(), side)
    }

    /**
     * Not deployed (404/405/501) or no references possible for this book (409
     * book_without_build / book_not_v2, 503 orch_v2_disabled) — the block says
     * «unavailable», never a red error on a plain card open.
     */
    fun isUnavailable(e: Throwable): Boolean {
        if (e !is HeroApiError) return false
        if (e.status == 404 || e.status == 405 || e.status == 501) return true
        val code = e.error ?: e.code
        return code == "book_without_build" || code == "book_not_v2" || code == "orch_v2_disabled"
    }

    /** VBook 4 errors are {error: <code>, message}: the message is shown, the code picks a clearer text. */
    fun errorText(e: Throwable): UiText {
        if (e is HeroApiError) {
            val code = e.error ?: e.code
            if (e.status == 409 && code == "rev_conflict") return UiText.Key("hero_rev_conflict")
            if (e.status == 400 && code == "invalid_character" && (e.message ?: "").contains("look", ignoreCase = true)) {
                return UiText.Key("hero_err_passport_has_looks")
            }
            // Portrait references (IMAGE_REFERENCES.md §6.4): machine 409 codes become human lines.
            if (e.status == 409) when (code) {
                "image_reference_episodic" -> {
                    val reason = e.body?.get("reason")?.takeIf { it.isJsonPrimitive }?.asString
                    return UiText.Key(HeroModel.episodicKey(reason))
                }
                "image_reference_uses_base" -> return UiText.Key("hero_err_image_uses_base")
                "reference_locked" -> return UiText.Key("hero_err_image_locked")
                "image_reference_pending" -> return UiText.Key("hero_err_image_pending")
                "image_reference_series_exhausted" -> {
                    val perDay = e.body?.get("series_per_day")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 2
                    return UiText.Key("hero_err_image_series_exhausted", listOf(perDay))
                }
                "candidate_not_verified" -> return UiText.Key("hero_err_image_not_verified")
            }
            // The app-wide LoginRequiredInterceptor already opens the sign-in window on 401.
            if (e.status == 401 && code == "login_required") return UiText.Key("auth_login_required_write")
            return UiText.Raw(e.message?.takeIf { it.isNotEmpty() } ?: e.status.toString())
        }
        return UiText.Raw(e.message?.takeIf { it.isNotEmpty() } ?: "unknown")
    }

    /** «N scenes will be redrawn (image, video)» after a mutation — or null. */
    fun dirtyNotice(result: HeroMutationResult?): UiText? {
        val sum = HeroModel.dirtySummary(result?.dirty_scenes)
        if (sum.scenes == 0) return null
        return UiText.Key("hero_dirty_scenes", listOf(sum.scenes, sum.layers.joinToString(", ").ifEmpty { "—" }))
    }

    /** What the voice reference block shows (web VoiceReferenceBlock). */
    data class VoiceBlock(
        val status: HeroModel.ReferenceStatus,
        val pinned: Boolean,
        val outdated: Boolean,
        /** Candidates other than the pinned one. */
        val others: List<VoiceCandidate>,
        /** «Create candidates» / «Upload your own»: hidden by a pinned reference (409 reference_locked), not by a stale one. */
        val showCommands: Boolean,
        val designEnabled: Boolean,
        val uploadEnabled: Boolean,
        /** hero_ref_need_timbre / hero_ref_save_first / hero_ref_pinned_hint — or null. */
        val hint: String?,
        val showNoCandidates: Boolean,
        /** «Референса пока нет. Прослушайте кандидатов и нажмите «Сделать референсом»…» (web showChooseHint). */
        val chooseHint: Boolean = false,
        /** The pinned reference was accepted by a person past a failed check — «подтверждён вручную». */
        val overridden: Boolean = false,
        /** AUTO_VOICE_REFERENCE.md: «создан автоматически» + «Заменить» instead of «Открепить». */
        val auto: Boolean = false,
        /** auto pin without an approved candidate — «прослушайте» (В5). */
        val listen: Boolean = false,
        /** broken pinned reference — «Создать заново» (В6). */
        val broken: Boolean = false,
        /** A pinned reference in use: the candidates cannot be pinned over it. A stale one locks nothing. */
        val locked: Boolean = pinned,
        /** An uploaded sample, the voice text changed since — only a warning. */
        val passportChanged: Boolean = false,
    ) {
        val designKey: String get() = if (outdated) "hero_stale_regenerate" else "hero_ref_design"
    }

    fun voiceBlock(
        hero: Hero,
        candidates: List<VoiceCandidate>?,
        pending: Boolean,
        listOutdated: Boolean,
        busy: Boolean,
        timbreDirty: Boolean,
        listOverride: Boolean = false,
        listOrigin: String? = null,
        listVerdict: String? = null,
        listBroken: Boolean = false,
        listPassportChanged: Boolean = false,
    ): VoiceBlock {
        val status = HeroModel.referenceStatus(hero.voice)
        val pinned = status == HeroModel.ReferenceStatus.PINNED
        val hasTimbre = (hero.voice?.timbre ?: "").isNotBlank()
        val others = (candidates ?: emptyList()).filter { it.pinned != true }
        val outdated = hero.voice?.reference_outdated == true || (pinned && listOutdated)
        val locked = pinned && !outdated
        return VoiceBlock(
            status = status,
            pinned = pinned,
            outdated = outdated,
            locked = locked,
            passportChanged = hero.voice?.reference != null &&
                (listPassportChanged || HeroModel.passportChangedNote(hero.voice.reference_freshness, hero.voice.reference_warning)),
            others = others,
            showCommands = !locked,
            designEnabled = !locked && !busy && !pending && hasTimbre && !timbreDirty,
            uploadEnabled = !locked && !busy && !pending,
            hint = when {
                locked -> "hero_ref_pinned_hint"
                !hasTimbre -> "hero_ref_need_timbre"
                timbreDirty -> "hero_ref_save_first"
                else -> null
            },
            showNoCandidates = candidates != null && others.isEmpty() && !pending,
            chooseHint = HeroModel.showChooseHint(status, candidates),
            overridden = pinned && (hero.voice?.reference?.verification_override == true || listOverride),
            auto = autoNow(hero, listOrigin),
            listen = autoNow(hero, listOrigin) && (hero.voice?.reference?.verdict == "review" || listVerdict == "review"),
            broken = hero.voice?.reference != null && (listBroken || status == HeroModel.ReferenceStatus.MISSING || status == HeroModel.ReferenceStatus.MISMATCH),
        )
    }

    /** «Использовать всё равно» is offered only without a pinned reference and where the server allows it. */
    fun canOverride(c: VoiceCandidate, pinnedRef: Boolean): Boolean =
        !pinnedRef && HeroModel.canOverrideCandidate(c.status, c.verification, c.pinned, c.overridable)

    /** Should the recognised text be shown (a ready designed candidate that did not pass, or a review on the text)? */
    fun showHeard(c: VoiceCandidate): Boolean =
        c.status == "ready" && c.source != "uploaded" &&
            (c.verification != "passed" || (c.verdict_warnings ?: emptyList()).contains("transcript_review")) &&
            (HeroModel.transcriptSegments(c.transcript_diff).isNotEmpty() || !c.asr_transcript.isNullOrEmpty())

    /**
     * The verdict line of a candidate (web VerdictNotes): review → yellow «Проверьте: …»
     * (`review = true`), retry_needed on head / tail → the seconds; null when there is nothing to say.
     * `str` resolves a key with args (Context.heroStr in the dialog).
     */
    data class VerdictLine(val text: String, val review: Boolean)

    fun verdictLine(c: VoiceCandidate, str: (String, List<String>) -> String): VerdictLine? {
        if (c.status != "ready" || c.source == "uploaded") return null
        val notes = HeroModel.verdictNotes(c)
        if (notes.isEmpty()) return null
        val text = notes.joinToString("; ") { str(it.key, it.args) }
        return if (HeroModel.isReviewCandidate(c.status, c.verification, c.verdict)) VerdictLine(str("hero_ref_review", listOf(text)), true)
        else VerdictLine(text, false)
    }

    /** A marked range of the recognised text: op insert (highlighted) | delete (struck out). */
    data class Mark(val op: String, val start: Int, val end: Int)
    data class Heard(val text: String, val marks: List<Mark>)

    /**
     * The recognised line «<label> <segments joined by spaces>» with the ranges to mark
     * (web HeardText); plain recognised text when there is no diff.
     */
    fun heardText(label: String, c: VoiceCandidate): Heard {
        val sb = StringBuilder(label).append(' ')
        val marks = mutableListOf<Mark>()
        val segs = HeroModel.transcriptSegments(c.transcript_diff)
        if (segs.isEmpty()) return Heard(sb.append(c.asr_transcript ?: "").toString(), emptyList())
        segs.forEachIndexed { i, sg ->
            if (i > 0) sb.append(' ')
            val start = sb.length
            sb.append(sg.text)
            if (sg.op != "equal") marks += Mark(sg.op, start, sb.length)
        }
        return Heard(sb.toString(), marks)
    }

    fun canPin(c: VoiceCandidate, pinnedRef: Boolean): Boolean = !pinnedRef && HeroModel.canPinCandidate(c.status, c.verification, c.pinned)
    fun canDelete(c: VoiceCandidate): Boolean = HeroModel.canDeleteCandidate(c.status, c.pinned)

    /** The rule of a new habit (web RulesBlock.add): probability clamped to 0..1, default 0.35. */
    fun newRule(hero: Hero, heroes: List<Hero>, globals: com.example.animastor.repository.BehaviourGlobals?, action: String, emotions: List<String>, probability: String): HeroRule {
        val p = probability.replace(',', '.').toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 0.35
        return HeroRule(
            id = HeroModel.newRuleId(hero.id, action, HeroModel.allRuleIds(heroes, globals)),
            whenCond = RuleWhen(emotion = emotions),
            thenDo = RuleThen(action = action.trim()),
            probability = p,
            enabled = true,
        )
    }

    /** client_action of a card command — built ONLY inside a click listener. */
    private fun autoNow(hero: Hero, listOrigin: String?): Boolean =
        hero.voice?.reference != null && (hero.voice.reference.origin == "auto" || listOrigin == "auto")

    /** The grid mark of an automatic voice (В10): "auto" | "review" | null (web autoVoiceMark). */
    fun autoVoiceMark(hero: Hero): String? {
        val ref = hero.voice?.reference ?: return null
        if (ref.origin != "auto") return null
        return if (ref.verdict == "review") "review" else "auto"
    }

    /** «авто · серия S, кандидат N» or null (web hero_ref_cand_auto). */
    fun autoCandidateKey(c: VoiceCandidate): Pair<Int, Int>? {
        val a = c.auto ?: return null
        return (a.series ?: return null) to (a.n ?: return null)
    }

    fun clickAction(source: String): ClientAction {
        val a = GeneratorCommands.userAction(source)
        return ClientAction(kind = "user_click", source = a.source, action_id = a.actionId, trusted = a.trusted)
    }
}

/**
 * Every request of one opened hero card. Opening = [loadCandidates] (a READ);
 * nothing else runs until the user acts. After a successful action the
 * caller re-reads GET /book ([onChanged]) — the backend is the source of truth.
 */
class HeroCardController(
    private val repo: HeroRepository,
    private val bookId: String,
    hero: Hero,
    private val onChanged: suspend () -> Unit,
) {
    var hero: Hero = hero
        private set
    var draft: HeroDraft = HeroModel.draftFromHero(hero)
    var busy = false
        private set
    var error: UiText? = null
    var notice: UiText? = null
    var candidates: List<VoiceCandidate>? = null
        private set
    var pending = false
        private set
    var listOutdated = false
        private set
    /** An uploaded sample whose voice text changed since (reference_passport_changed). */
    var listPassportChanged = false
        private set
    var listOverride = false
        private set
    var listOrigin: String? = null
        private set
    var listVerdict: String? = null
        private set
    var listBroken = false
        private set
    /** «Перегенерировать N сцен» (В9) — read when the card opens with a pinned reference. */
    var affected: VoiceAffected? = null
        private set
    /** «Голос будет создан при следующей генерации аудио» after «Создать заново». */
    var resetDone = false
        private set
    var unavailable = false
        private set

    val fields: Map<String, Any?> get() = HeroModel.diffDraft(hero, draft)
    val dirty: Boolean get() = fields.isNotEmpty()
    val draftErrors: List<String> get() = HeroModel.validateDraft(hero, draft)

    /** Fresh server data: the draft follows it unless the user has pending edits of the same hero. */
    fun updateHero(fresh: Hero) {
        val sameHero = fresh.id == hero.id
        val keepDraft = sameHero && dirty
        hero = fresh
        if (!keepDraft) draft = HeroModel.draftFromHero(fresh)
    }

    /** Opening the card READS the list — never a command (HERO_CARD.md §6). */
    suspend fun loadCandidates() {
        if (hero.voice == null) return
        try {
            val res = repo.listVoiceCandidates(bookId, hero.id)
            candidates = res.candidates ?: emptyList()
            pending = res.pending == true
            listOutdated = res.reference_outdated == true
            listPassportChanged = HeroModel.passportChangedNote(res.reference_freshness, res.reference_warning)
            listOverride = res.reference_verification_override == true
            listOrigin = res.reference_origin
            listVerdict = res.reference_verdict
            listBroken = res.reference_broken == true
            unavailable = false
        } catch (e: Exception) {
            if (HeroCardLogic.isUnavailable(e)) { unavailable = true; candidates = emptyList() } else error = HeroCardLogic.errorText(e)
        }
    }

    /** Run an immediate action, then re-read the book. */
    suspend fun act(fn: suspend () -> Any?): Boolean {
        busy = true; error = null; notice = null
        return try {
            val r = fn()
            notice = HeroCardLogic.dirtyNotice(r as? HeroMutationResult)
            onChanged()
            true
        } catch (e: Exception) {
            error = HeroCardLogic.errorText(e)
            false
        } finally {
            busy = false
        }
    }

    /** ONE PATCH with only the changed fields + if_rev. */
    suspend fun save(): Boolean {
        if (!dirty || draftErrors.isNotEmpty()) return false
        val sent = fields
        return act { repo.patchHero(bookId, hero.id, sent, hero.rev) }.also { ok ->
            // The draft equals what was sent — let the fresh hero replace it.
            if (ok) draft = HeroModel.draftFromHero(hero)
        }
    }

    suspend fun deleteHero(): Boolean = act { repo.deleteHero(bookId, hero.id) }

    // ── Voice reference — commands come with a click proof only ──────────

    suspend fun design(action: ClientAction): Boolean =
        act { repo.designVoiceCandidates(bookId, hero.id, action) }.also { if (it) loadCandidates() }

    suspend fun upload(fileName: String, mime: String, bytes: ByteArray, refText: String, action: ClientAction): Boolean =
        act { repo.uploadVoiceCandidate(bookId, hero.id, fileName, mime, bytes, refText, action) }.also { if (it) loadCandidates() }

    suspend fun pin(c: VoiceCandidate, editedRefText: String?): Boolean =
        act { repo.pinVoiceReference(bookId, hero.id, c.name, if (c.source == "uploaded") editedRefText else null) }

    /** «Использовать всё равно» — only after the confirmation of the dialog; the explicit override flag. */
    suspend fun pinOverride(c: VoiceCandidate): Boolean =
        act { repo.pinVoiceReference(bookId, hero.id, c.name, null, override = true) }

    suspend fun unpin(): Boolean = act { repo.clearVoiceReference(bookId, hero.id) }

    /** READ — only for a pinned reference; failures are silent (the line simply does not show). */
    suspend fun loadAffected() {
        affected = if (hero.voice?.reference?.locked == true) {
            runCatching { repo.voiceAffected(bookId, hero.id) }.getOrNull()?.takeIf { it.count > 0 }
        } else null
    }

    /** «Создать заново» (В6 / В8). */
    suspend fun resetAuto(): Boolean = act { repo.resetAutoVoice(bookId, hero.id) }.also { if (it) { resetDone = true; loadCandidates() } }

    /** «Перегенерировать N сцен» — a click only; one client_action_id per click. */
    suspend fun regenerateAffected(action: ClientAction): Boolean {
        val a = affected ?: return false
        return act { repo.regenerateAffected(bookId, a, action.action_id) }.also { if (it) affected = null }
    }

    suspend fun deleteCandidate(c: VoiceCandidate): Boolean =
        act { repo.deleteVoiceCandidate(bookId, hero.id, c.name) }.also { if (it) loadCandidates() }

    /** The audio of a candidate for «Listen» (a read). */
    suspend fun voiceBytes(name: String): ByteArray = repo.voiceFile(bookId, hero.id, name)

    /** Image reference upload — 404 until backend step 7: the block turns «unavailable», not an error. */
    var imagesUnavailable = false
        private set

    /** The candidates of the selected look (a READ); null until loaded / unavailable. */
    var imageCandidates: com.example.animastor.repository.ImageCandidatesResponse? = null
        private set
    var imageLook: String? = null
        private set

    /** Opening a look READS its candidates; 404/409 book states turn the block «unavailable». */
    suspend fun loadImageCandidates(look: String) {
        // Another look: the previous list must never be shown (or pinned) under it.
        if (imageLook != look) imageCandidates = null
        imageLook = look
        try {
            val res = repo.listImageCandidates(bookId, hero.id, look)
            if (imageLook != look) return // a late answer of a look that is no longer selected
            imageCandidates = res
            imagesUnavailable = false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (imageLook != look) return
            if (HeroCardLogic.isUnavailable(e)) { imagesUnavailable = true; imageCandidates = null } else error = HeroCardLogic.errorText(e)
        }
    }

    /** After an action: re-read its look unless the user has already selected another one. */
    private suspend fun reloadImages(look: String) {
        if (imageLook == null || imageLook == look) loadImageCandidates(look)
    }

    /** EXPLICIT command: one manual portrait series — the action is built inside the click. */
    suspend fun createPortraits(look: String, action: ClientAction): Boolean =
        act { repo.createImageCandidates(bookId, hero.id, look, action) }.also { if (it) reloadImages(look) }

    suspend fun uploadPortrait(look: String, fileName: String, mime: String, bytes: ByteArray): Boolean =
        act { repo.uploadImageCandidate(bookId, hero.id, fileName, mime, bytes, look) }.also { if (it) reloadImages(look) }

    suspend fun pinPortrait(look: String, c: com.example.animastor.repository.ImageCandidate): Boolean =
        act { repo.pinImageReference(bookId, hero.id, look, c.candidate_id ?: "") }.also { if (it) reloadImages(look) }

    /** «Использовать всё равно» — only after the confirmation of the dialog. */
    suspend fun pinPortraitOverride(look: String, c: com.example.animastor.repository.ImageCandidate): Boolean =
        act { repo.pinImageReference(bookId, hero.id, look, c.candidate_id ?: "", override = true) }.also { if (it) reloadImages(look) }

    suspend fun unpinPortrait(look: String): Boolean =
        act { repo.clearImageReference(bookId, hero.id, look) }.also { if (it) reloadImages(look) }

    /** «Создать заново» for a missing / mismatch portrait. */
    suspend fun resetPortrait(look: String): Boolean =
        act { repo.resetImageReference(bookId, hero.id, look) }.also { if (it) reloadImages(look) }

    suspend fun deletePortrait(look: String, c: com.example.animastor.repository.ImageCandidate): Boolean =
        act { repo.deleteImageCandidate(bookId, hero.id, c.name) }.also { if (it) reloadImages(look) }

    /** A portrait picture of a look / a candidate (READ). */
    suspend fun portraitBytes(look: String): ByteArray = repo.lookImage(bookId, hero.id, look)

    suspend fun imageRefBytes(index: Int): ByteArray = repo.imageRefFile(bookId, hero.id, index)

    /** «Сделать портретом» — kind portrait moves the entry to the front. */
    suspend fun makeImagePortrait(index: Int): Boolean = act { repo.patchImageRef(bookId, hero.id, index, mapOf("kind" to "portrait")) }

    suspend fun deleteImageRef(index: Int): Boolean = act { repo.deleteImageRef(bookId, hero.id, index) }

    suspend fun candidateBytes(name: String): ByteArray = repo.imageCandidateFile(bookId, hero.id, name)

    suspend fun uploadImage(fileName: String, mime: String, bytes: ByteArray): Boolean {
        var missing = false
        val kind = if ((hero.image_refs ?: emptyList()).isEmpty()) "portrait" else "other"
        val ok = act {
            try { repo.uploadImageRef(bookId, hero.id, fileName, mime, bytes, kind) } catch (e: HeroApiError) {
                if (HeroCardLogic.isUnavailable(e)) { missing = true; null } else throw e
            }
        }
        if (ok && missing) { imagesUnavailable = true; error = null }
        return ok && !missing
    }

    // ── Rules ────────────────────────────────────────────────────────────

    suspend fun setRuleEnabled(rule: HeroRule, enabled: Boolean): Boolean =
        act { repo.patchRule(bookId, hero.id, rule.id, mapOf("enabled" to enabled)) }

    suspend fun addRule(rule: HeroRule): Boolean = act { repo.createRule(bookId, hero.id, rule) }

    suspend fun deleteRule(rule: HeroRule): Boolean = act { repo.deleteRule(bookId, hero.id, rule.id) }

    // ── Looks ────────────────────────────────────────────────────────────

    suspend fun createLook(id: String?, label: String, fields: LookFields, notes: String?): Boolean =
        act { repo.createLook(bookId, hero.id, id, label, fields, notes) }

    suspend fun patchLook(lookId: String, fields: Map<String, Any?>): Boolean = act { repo.patchLook(bookId, hero.id, lookId, fields) }

    suspend fun deleteLook(lookId: String): Boolean = act { repo.deleteLook(bookId, hero.id, lookId) }

    /** The assign dialog: release first, then assign (two calls of POST /looks/assign). */
    suspend fun applyAssignment(lookId: String, assign: LookAssignment, release: LookAssignment): Boolean = act {
        var last: HeroMutationResult? = null
        if (!HeroModel.isEmptyAssignment(release)) last = repo.assignLook(bookId, hero.id, null, release)
        if (!HeroModel.isEmptyAssignment(assign)) last = repo.assignLook(bookId, hero.id, lookId, assign)
        last
    }
}
