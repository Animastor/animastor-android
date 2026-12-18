package com.example.animastor.ui.editor

import com.example.animastor.repository.ImageState
import com.example.animastor.repository.ImageStatesResponse
import com.example.animastor.ui.TapeItem
import com.example.animastor.ui.unitId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Which pictures of the tape are outdated, and their versions: one request for the
 * whole book, GET /book/:id/image-states (VBOOK_V5_API.md §4.6). Read when the book
 * is opened and again after what can change it ([reread]). A step of the carousel
 * asks for nothing.
 *
 * The request failed (or an older backend has no such route) → nothing is marked;
 * the versions already known stay, so the pictures on screen are not loaded again.
 * Web twin: features/editor/hooks/useImageStates.ts.
 */
class ImageStates(private val scope: CoroutineScope, private val read: suspend (bookId: String) -> ImageStatesResponse) {
    private val _known = MutableStateFlow<Map<String, ImageState>?>(null)

    /** null — nothing is known about the open book. */
    val known: StateFlow<Map<String, ImageState>?> = _known.asStateFlow()

    private var bookId = ""
    private var settling: Job? = null
    private var reading: Job? = null
    /** Changed while the answer was on its way. */
    private var again = false

    /** null — nothing is known about this picture. */
    fun of(item: TapeItem): ImageState? {
        val unit = when (item) {
            is TapeItem.Page -> PAGE_UNIT
            is TapeItem.Unit -> item.unitId ?: return null
        }
        return _known.value?.get(keyOf(item.chapterId, item.sceneId, unit))
    }

    /** Another book is open ("" — none). */
    fun follow(id: String) {
        settling?.cancel()
        reading?.cancel()
        again = false
        bookId = id
        _known.value = null
        if (id.isNotBlank()) start()
    }

    /** Something may have changed. One event often comes with another: they make one request. */
    fun reread() {
        if (bookId.isBlank()) return
        settling?.cancel()
        settling = scope.launch {
            delay(SETTLE_MS)
            if (reading?.isActive == true) again = true else start()
        }
    }

    private fun start() {
        val id = bookId
        reading = scope.launch {
            do {
                again = false
                val fresh = try {
                    statesOf(read(id))
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                _known.value = fresh ?: _known.value?.mapValues { it.value.copy(stale = false, noReference = false) }
            } while (again)
        }
    }

    companion object {
        const val SETTLE_MS = 100L
        /** The one picture of a page. */
        private const val PAGE_UNIT = "page"

        private fun keyOf(chapterId: String, sceneId: String, unit: String) = "$chapterId\n$sceneId\n$unit"

        private fun statesOf(answer: ImageStatesResponse): Map<String, ImageState> = buildMap {
            for (item in answer.items.orEmpty()) for ((unit, picture) in item.units.orEmpty()) {
                put(keyOf(item.gen_chapter_id, item.gen_scene_id, unit), ImageState(picture.state == "stale", picture.version, picture.state == "no_reference"))
            }
        }
    }
}
