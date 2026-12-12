package com.example.animastor.ui

import com.example.animastor.repository.ChatSessionApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chat history fix (reports/2026-12-12/assistant-chat-history-fix.md §5, §6).
 */
class AiSessionListHelpersTest {

    private fun session(preview: String = "", mode: String = "conversation", id: String = "s1") =
        ChatSessionApi(sessionId = id, mode = mode, preview = preview, updatedAt = 1_000L)

    @Test
    fun networkError_isNotAnEmptyList() {
        val load = AiSessionListHelpers.toLoad(Result.failure(RuntimeException("timeout")))
        assertTrue(load is SessionsLoad.Failed)
        assertEquals("timeout", (load as SessionsLoad.Failed).message)
    }

    @Test
    fun emptyResponse_isAnEmptyList() {
        val load = AiSessionListHelpers.toLoad(Result.success(emptyList()))
        assertEquals(SessionsLoad.Loaded(emptyList()), load)
    }

    @Test
    fun row_showsDateAndFirstUserMessage() {
        val label = AiSessionListHelpers.rowLabel("12.12 13:05", session(preview = "Переименуй героя и поправь")) { "?" }
        assertEquals("12.12 13:05 · Переименуй героя и поправь", label)
    }

    @Test
    fun row_fallsBackToModeLabel_whenPreviewIsEmpty() {
        val label = AiSessionListHelpers.rowLabel("12.12 13:05", session(preview = "  ", mode = "edit")) { m ->
            if (m == "edit") "Edit" else "?"
        }
        assertEquals("12.12 13:05 · Edit", label)
    }
}
