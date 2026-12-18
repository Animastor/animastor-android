package com.example.animastor.ui

import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.ImagesAffected
import com.example.animastor.repository.LayerConfigResponse
import com.example.animastor.repository.Repository
import com.example.animastor.ui.heroes.UiText
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException

/** How the frames of a book are drawn (IMAGE_REFERENCES.md §2): passport | reference, and quality | draft of the latter. */
data class ImageProfile(val profile: String, val mode: String) {
    val isReference: Boolean get() = profile == REFERENCE

    companion object {
        const val PASSPORT = "passport"
        const val REFERENCE = "reference"
        const val QUALITY = "quality"
        const val DRAFT = "draft"

        /** null — a server before stage 2: it has no such setting and the card is not shown. */
        fun of(cfg: LayerConfigResponse?): ImageProfile? = when (cfg?.image_profile) {
            PASSPORT, REFERENCE -> ImageProfile(cfg.image_profile, if (cfg.image_reference_mode == DRAFT) DRAFT else QUALITY)
            else -> null
        }
    }
}

/**
 * «Картинки этой книги» in the layer settings (web ImageProfileCard.tsx): a choice is saved only
 * after the dialog told how many ready images go out of date. Nothing is generated.
 */
class ImageProfileController(private val repo: Repository, private val bookId: String, var current: ImageProfile) {
    /** The choice being confirmed; null — no dialog. */
    var ask: ImageProfile? = null
        private set
    var affected: ImagesAffected? = null
        private set
    var error: UiText? = null
        private set
    var saving = false
        private set
    /** Images out of date after the last save; null — nothing was saved here. */
    var saved: Int? = null
        private set

    val canApply: Boolean get() = ask != null && affected != null && !saving

    /** READ: the count for this choice; nothing is written. */
    suspend fun pick(next: ImageProfile) {
        if (next == current || saving) return
        ask = next; affected = null; error = null; saved = null
        try {
            val found = repo.imageProfileAffected(bookId, next.profile, next.mode)
            if (ask === next) affected = found // the count of a cancelled or replaced choice is ignored
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (ask === next) error = errorText(e)
        }
    }

    fun cancel() { if (!saving) ask = null }

    /** «Сменить» — only with the count on screen. */
    suspend fun apply(): Boolean {
        val next = ask ?: return false
        val count = affected
        if (count == null || saving) return false
        saving = true; error = null
        return try {
            repo.putImageProfile(bookId, next.profile, next.mode)
            current = next
            saved = count.frames
            ask = null
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = errorText(e)
            false
        } finally {
            saving = false
        }
    }

    /** The lines of the confirmation. */
    fun dialogLines(): List<UiText> {
        val next = ask ?: return emptyList()
        val name = UiText.Key(if (next.isReference) "image_profile_reference" else "image_profile_passport")
        val title = if (next.isReference) UiText.Joined(listOf(name, UiText.Key(if (next.mode == ImageProfile.DRAFT) "image_mode_draft" else "image_mode_quality")), " · ") else name
        val a = affected
        return listOfNotNull(
            title,
            if (a == null && error == null) UiText.Key("image_profile_counting") else null,
            a?.let { if (it.frames > 0) UiText.Key("image_profile_will_stale", listOf(it.frames)) else UiText.Key("image_profile_none_stale") },
            a?.video_scenes?.takeIf { it > 0 }?.let { UiText.Key("image_profile_will_stale_video", listOf(it)) },
            a?.let { UiText.Key("image_profile_no_start") },
            error,
        )
    }

    companion object {
        fun errorText(e: Throwable): UiText {
            val http = e as? HttpException ?: return UiText.Raw(e.message ?: e.toString())
            val err = HeroRepository.toError(http.code(), runCatching { http.response()?.errorBody()?.string() }.getOrNull())
            return when (err.error ?: err.code) {
                "image_profile_busy" -> UiText.Key("image_profile_busy")
                "book_not_registered" -> UiText.Key("layer_config_not_registered")
                else -> if (err.code == "book_not_registered") UiText.Key("layer_config_not_registered") else UiText.Raw(err.message ?: "HTTP ${err.status}")
            }
        }
    }
}
