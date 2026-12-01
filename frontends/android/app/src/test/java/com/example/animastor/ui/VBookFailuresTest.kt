package com.example.animastor.ui

import com.example.animastor.repository.AgentStatusResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Failed VBook window — same fixtures as the web package tests
 * `@animastor/web-generator` `test/vbookProgress.test.ts` (FAILED block).
 */
class VBookFailuresTest {

    private fun status(
        sessionId: String? = "s1",
        progressMsg: String? = "Ошибка: The model exhausted its token limit on reasoning. Provider: personal.",
        windowIndex: Int? = null,
    ) = AgentStatusResponse(
        active = false,
        session_id = sessionId,
        session_status = "failed",
        progress_msg = progressMsg,
        window_index = windowIndex,
    )

    @Test
    fun `failed session maps to FAILED with the human reason and the session id`() {
        val p = VBookFailures.failedProgress(null, status())
        assertEquals(VBookStage.FAILED, p.stage)
        assertEquals("Ошибка: The model exhausted its token limit on reasoning. Provider: personal.", p.errorMessage)
        // agent-status carries no machine code — the row falls back to the text
        assertNull(p.errorCode)
        assertEquals("s1", p.sessionId)
        // the progress message is empty: FAILED has its own reason field
        assertNull(p.message)
        assertEquals("error", p.stepType)
        // no scene-level progress reported → no scene
        assertEquals(-1, p.sceneIndex)
        assertEquals(1, p.scenesInWindow)
    }

    @Test
    fun `failed merge keeps the last known window counters`() {
        val prev = VBookProgress(
            stage = VBookStage.CREATING_SCENES,
            sceneIndex = 1,
            scenesInWindow = 3,
            totalScenes = 9,
            windowIndex = 2,
            sessionId = "old",
        )
        val p = VBookFailures.failedProgress(prev, status(sessionId = null, windowIndex = null))
        assertEquals(1, p.sceneIndex)
        assertEquals(3, p.scenesInWindow)
        assertEquals(9, p.totalScenes)
        assertEquals(2, p.windowIndex)
        // a status without a session id keeps the previous one
        assertEquals("old", p.sessionId)
    }

    @Test
    fun `a whitespace-only reason maps to null`() {
        val p = VBookFailures.failedProgress(null, status(progressMsg = "   "))
        assertEquals(VBookStage.FAILED, p.stage)
        assertNull(p.errorMessage)
    }

    @Test
    fun `dismissed matches only the FAILED row of the same session`() {
        val failed = VBookProgress(stage = VBookStage.FAILED, sessionId = "s1")
        assertTrue(VBookFailures.isFailedAndDismissed(failed, "s1"))
        assertFalse(VBookFailures.isFailedAndDismissed(failed, "s2"))
        assertFalse(VBookFailures.isFailedAndDismissed(VBookProgress(stage = VBookStage.ANALYZING), null))
        // an old backend without a session id: null matches null
        assertTrue(VBookFailures.isFailedAndDismissed(VBookProgress(stage = VBookStage.FAILED, sessionId = null), null))
    }
}
