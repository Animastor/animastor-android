package com.example.animastor.ui.heroes

import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.ImageCandidate
import com.example.animastor.repository.ImageCandidatesResponse

// «Одежда» — the look reference A, the hero from head to toe in the clothes of the look
// (IMAGE_REFERENCES.md §3.5, HERO_CARD.md §6 «Реф облика A»). Web twin: features/heroes/HeroOutfit.tsx.
// Opening only READS; a series starts only by a click; replacing the reference starts nothing.

object HeroOutfitLogic {
    const val SOURCE_DESIGN = "hero_card.outfit_design"
    const val SOURCE_REGENERATE = "hero_card.outfit_regenerate"

    /** Not deployed (404 …) or not configured on this server: there is nothing to show. */
    fun isAbsent(e: Throwable): Boolean =
        HeroCardLogic.isUnavailable(e) || (e is HeroApiError && (e.code ?: e.error) == "image_refs_unavailable")

    /** One candidate with the actions the server would accept. */
    data class Option(
        val c: ImageCandidate,
        val canPin: Boolean,
        val canOverride: Boolean,
        val canDelete: Boolean,
        /** «Закрепить нельзя: на картинке не нашли лицо» */
        val noWaist: Boolean,
    )

    /** What the block shows; the dialog only draws it. */
    data class Block(
        /** The reason there is no reference at all (Р7, Р9) — nothing else is shown then. */
        val episodicKey: String?,
        val stateKey: String,
        val hasRef: Boolean,
        /** «создан автоматически» */
        val auto: Boolean,
        val autoReview: Boolean,
        /** The pinned A has the soles at the bottom edge: «Проверьте ступни» and the hint. */
        val checkFeet: Boolean,
        val broken: Boolean,
        val stale: Boolean,
        /** The line under a broken / stale picture. */
        val hintKey: String?,
        val clothesEmpty: Boolean,
        val clothes: String?,
        val pinned: ImageCandidate?,
        val options: List<Option>,
        val empty: Boolean,
        val pending: Boolean,
        val locked: Boolean,
        val needPortrait: Boolean,
        /** null — no create command (a person pinned a usable picture). */
        val createKey: String?,
        val createEnabled: Boolean,
        val showRecreate: Boolean,
    )

    fun block(d: ImageCandidatesResponse, busy: Boolean): Block {
        val ref = d.reference
        val state = d.reference_state
        val broken = state == "missing" || state == "mismatch"
        val stale = state == "outdated"
        val locked = HeroModel.imageReferenceLocked(d)
        val pending = d.pending == true
        val noPortrait = d.portrait_ready == false
        val others = d.candidates.orEmpty().filter { it.pinned != true }
        val reasons = d.stale_reasons.orEmpty()
        val auto = ref != null && d.reference_origin == "auto"
        return Block(
            episodicKey = d.episodic?.let(HeroModel::episodicKey),
            stateKey = when {
                ref == null -> "hero_outfit_state_none"
                state == "missing" -> "hero_img_state_missing"
                state == "mismatch" -> "hero_img_state_mismatch"
                stale -> "hero_outfit_state_outdated"
                else -> "hero_outfit_state_ok"
            },
            hasRef = ref != null,
            auto = auto,
            autoReview = auto && state == "ok" && d.reference_auto_verdict == "review",
            checkFeet = d.check_feet == true,
            broken = broken,
            stale = stale,
            hintKey = when {
                ref == null -> null
                state == "missing" -> "hero_outfit_missing_hint"
                state == "mismatch" -> "hero_outfit_mismatch_hint"
                stale && "portrait_changed" in reasons && "outfit_changed" !in reasons -> "hero_outfit_stale_portrait"
                stale -> "hero_outfit_stale_outfit"
                else -> null
            },
            clothesEmpty = d.clothes_empty == true,
            clothes = d.clothes?.ifBlank { null },
            pinned = d.candidates?.firstOrNull { it.pinned == true },
            options = others.map { c ->
                val waist = HeroModel.hasWaist(c)
                Option(
                    c,
                    canPin = !locked && waist && HeroModel.canPinImageCandidate(c.status, c.verdict, c.pinned),
                    canOverride = !locked && waist && HeroModel.canOverrideImageCandidate(c.status, c.verdict, c.pinned, c.overridable),
                    canDelete = HeroModel.canDeleteImageCandidate(c.status, c.pinned),
                    noWaist = c.status == "ready" && !waist,
                )
            },
            empty = ref == null && others.isEmpty() && !pending,
            pending = pending,
            locked = locked,
            needPortrait = !locked && noPortrait,
            createKey = if (locked) null else if (ref != null && !broken) "hero_stale_regenerate" else "hero_outfit_create",
            createEnabled = !locked && !busy && !pending && !noPortrait,
            showRecreate = broken || (!locked && HeroModel.seriesExhausted(d)),
        )
    }

    /** «m-a1-2 · не прошёл: ступни не вошли в кадр · сходство с портретом 58 %»; [str] resolves a key with args. */
    fun candidateLine(c: ImageCandidate, str: (String, List<Any>) -> String): String = listOfNotNull(
        c.candidate_id,
        HeroCardLogic.imageCandidateText(c, str),
        if (c.status == "ready") HeroModel.similarityPercent(c)?.let { str("hero_outfit_similarity", listOf(it)) } else null,
    ).joinToString(" · ")
}
