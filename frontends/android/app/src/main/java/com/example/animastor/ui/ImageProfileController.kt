package com.example.animastor.ui

import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.ImagesAffected
import com.example.animastor.repository.LayerConfigResponse
import com.example.animastor.repository.Repository
import com.example.animastor.ui.heroes.UiText
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException

/** How the frames of a book are drawn (IMAGE_REFERENCES.md §2): the path is automatic, quality | draft is the setting. */
data class ImageProfile(val profile: String, val mode: String, val pathReason: String? = null) {
    val isReference: Boolean get() = profile == REFERENCE

    /** The reason of the text path to show: no_reference_worker | null. */
    val isTextNoWorker: Boolean get() = !isReference && pathReason == NO_REFERENCE_WORKER

    /** The string key of the path line's second part. */
    val pathReasonKey: String get() = when {
        isReference -> "image_path_reference"
        isTextNoWorker -> "image_path_text_no_worker"
        else -> "image_path_text"
    }

    companion object {
        const val PASSPORT = "passport"
        const val REFERENCE = "reference"
        const val QUALITY = "quality"
        const val DRAFT = "draft"
        const val NO_REFERENCE_WORKER = "no_reference_worker"

        /** null — a server before stage 2: it has no such setting and the card is not shown. */
        fun of(cfg: LayerConfigResponse?): ImageProfile? = when (cfg?.image_profile) {
            PASSPORT, REFERENCE -> ImageProfile(
                cfg.image_profile,
                if (cfg.image_reference_mode == DRAFT) DRAFT else QUALITY,
                cfg.image_path_reason,
            )
            else -> null
        }
    }
}

/**
 * «Картинки этой книги» in the layer settings (web ImageProfileCard.tsx): only the mode is
 * chosen and saved after the dialog told how many ready images go out of date. Nothing is generated.
 */
class ImageProfileController(private val repo: Repository, private val bookId: String, var current: ImageProfile) {
    /** The mode being confirmed; null — no dialog. */
    var ask: String? = null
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

    /** READ: the count for this mode; nothing is written. */
    suspend fun pick(nextMode: String) {
        if (nextMode == current.mode || saving) return
        ask = nextMode; affected = null; error = null; saved = null
        try {
            val found = repo.imageProfileAffected(bookId, nextMode)
            if (ask == nextMode) affected = found // the count of a cancelled or replaced choice is ignored
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (ask == nextMode) error = errorText(e)
        }
    }

    fun cancel() { if (!saving) ask = null }

    /** «Сменить» — only with the count on screen. */
    suspend fun apply(): Boolean {
        val nextMode = ask ?: return false
        val count = affected
        if (count == null || saving) return false
        saving = true; error = null
        return try {
            val res = repo.putImageProfile(bookId, nextMode)
            current = ImageProfile.of(res) ?: current.copy(mode = nextMode)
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
        val nextMode = ask ?: return emptyList()
        val title = UiText.Key(if (nextMode == ImageProfile.DRAFT) "image_mode_draft" else "image_mode_quality")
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
