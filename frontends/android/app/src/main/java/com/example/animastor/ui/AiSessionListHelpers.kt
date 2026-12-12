package com.example.animastor.ui

import com.example.animastor.repository.ChatSessionApi

/**
 * Result of one chat-session list load.
 *
 * A network failure must NOT look like an empty list: before 2026-12-12 the
 * fragment turned any list error into `emptyList()` and then created a new
 * empty session, so the real history looked lost
 * (reports/2026-12-12/assistant-chat-history-fix.md §5).
 */
sealed class SessionsLoad {
    data class Loaded(val sessions: List<ChatSessionApi>) : SessionsLoad()
    data class Failed(val message: String) : SessionsLoad()
}

/** Pure helpers of the AI assistant session list — JVM-tested. */
object AiSessionListHelpers {

    fun toLoad(result: Result<List<ChatSessionApi>>): SessionsLoad = result.fold(
        onSuccess = { SessionsLoad.Loaded(it) },
        onFailure = { SessionsLoad.Failed(it.message ?: it.javaClass.simpleName) }
    )

    /**
     * One row of the history dialog: change time plus the first user message.
     * The mode label is only a fallback — it used to be the same "Conversation"
     * text on every row.
     */
    fun rowLabel(dateText: String, session: ChatSessionApi, modeLabel: (String) -> String): String {
        val preview = session.preview.trim()
        return if (preview.isNotEmpty()) "$dateText · $preview" else "$dateText · ${modeLabel(session.mode)}"
    }
}
