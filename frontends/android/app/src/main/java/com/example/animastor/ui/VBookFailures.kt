package com.example.animastor.ui

import com.example.animastor.repository.AgentStatusResponse

/**
 * Pure mapping of a FAILED VBook window (backend agent session `failed`).
 *
 * Web parity: `failedVBookProgress` / `isFailedVBookProgressDismissed` in
 * `packages/animastor-web-generator/src/vbookProgress.ts`. A failed session is
 * a TERMINAL window outcome — NOT “inactive → Done”: the reason comes from
 * `progress_msg` (agent-status carries no machine code today; the SSE error
 * event carries `error_code`), and only the user (✕ / the next command)
 * removes the row.
 */
object VBookFailures {

    /** Build the FAILED progress of [status], keeping the last known window
     *  counters of [prev] (a failed session usually has no window_data). */
    fun failedProgress(prev: VBookProgress?, status: AgentStatusResponse): VBookProgress {
        val reason = status.progress_msg?.takeIf { it.isNotBlank() }
        return VBookProgress(
            stage = VBookStage.FAILED,
            sceneIndex = prev?.sceneIndex ?: -1,
            scenesInWindow = (prev?.scenesInWindow ?: 0).coerceAtLeast(1),
            totalScenes = prev?.totalScenes,
            windowIndex = status.window_index ?: prev?.windowIndex ?: 0,
            message = null,
            stepType = "error",
            errorMessage = reason,
            errorCode = null,
            sessionId = status.session_id ?: prev?.sessionId
        )
    }

    /** The FAILED row of this session was removed with ✕ — do not resurrect it
     *  on the next poll (null ids match: an old backend reports no session id). */
    fun isFailedAndDismissed(progress: VBookProgress?, dismissedSessionId: String?): Boolean =
        progress?.stage == VBookStage.FAILED && progress.sessionId == dismissedSessionId
}
