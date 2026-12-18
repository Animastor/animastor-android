package com.example.animastor.ui

import com.example.animastor.repository.queuePlaysDifferently
import com.example.animastor.repository.queueRefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * reports/2026-12-19/voice-pin-not-applied.md: a scene regenerated (new voice
 * reference pinned) while the player did not get the generation-finished event
 * kept its old versioned audio URL. The Play tab shown again re-reads the queue
 * and soft-refreshes only when it plays differently (web
 * playbackStore.refreshQueueIfChanged parity).
 */
class PlayerQueueRefreshTest {

    @Test fun `the same queue read again plays the same — no refresh`() {
        assertFalse(queuePlaysDifferently(queueRefs(VBookV5Fixtures.queue()), queueRefs(VBookV5Fixtures.queue())))
    }

    @Test fun `a regenerated scene (new audio and storyboard version) plays differently`() {
        val old = queueRefs(VBookV5Fixtures.queue())
        val regenerated = old.map {
            if (it.sceneId == "sc-aa8c6366") it.copy(
                audioUrl = it.audioUrl!!.replace(Regex("v=[^&]+"), "v=new"),
                storyboardUrl = it.storyboardUrl?.replace(Regex("v=[^&]+"), "v=new")
            ) else it
        }
        assertTrue(queuePlaysDifferently(old, regenerated))
    }

    @Test fun `a label change alone does not refresh, a new element or another order does`() {
        val old = queueRefs(VBookV5Fixtures.queue())
        assertFalse(queuePlaysDifferently(old, old.map { it.copy(label = "${it.label} *") }))
        assertTrue(queuePlaysDifferently(old, old.dropLast(1)))
        assertTrue(queuePlaysDifferently(old, old.reversed()))
    }
}
