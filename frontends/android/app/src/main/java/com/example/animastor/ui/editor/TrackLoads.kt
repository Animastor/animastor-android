package com.example.animastor.ui.editor

import com.example.animastor.repository.Scene

/**
 * When the audio track of the editor is read: once per scene or page. A move to
 * another unit of the same scene reads nothing and leaves the sound alone.
 * Web twin: timelineKey / timelineEpoch in hooks/useTimeline.ts.
 */
internal class TrackLoads {
    private var at: String? = null
    private var last = 0

    /** The number of the read to start; null — the track of [key] is on screen or on its way. */
    fun begin(key: String): Int? {
        if (key == at) return null
        at = key
        return ++last
    }

    /** false — another read has started since: its answer must not land on the new place. */
    fun isCurrent(load: Int): Boolean = load == last

    fun holds(key: String?): Boolean = key != null && key == at

    /** The read failed (a 404 is an answer, not a failure): the next unit tries again. */
    fun failed(load: Int) { if (isCurrent(load)) at = null }

    /** The narration may have changed: the next [begin] reads it again. */
    fun stale() { at = null }

    /** The screen or the book is gone: no answer is awaited. */
    fun reset() { at = null; last++ }

    companion object {
        /** What the track shows: the scene with its units, or the page and whether it has a narration. */
        fun keyOf(bookId: String, buildId: String, chapterId: String, sceneId: String, scene: Scene?, pageAudio: Boolean): String =
            listOf(bookId, buildId, chapterId, sceneId, scene?.units.orEmpty().joinToString(",") { it.id.orEmpty() }, pageAudio).joinToString("|")
    }
}
