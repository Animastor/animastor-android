package com.example.animastor.ui

import com.example.animastor.repository.LoginRequiredException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import retrofit2.HttpException

/**
 * The Generator's own polls (GET /generate/progress, /agent-status, /status,
 * /assets-state, /layer-config) against a server that answers 401: not a
 * network error, so no retry loop — the polls pause and the screen says
 * «sign in» where the progress would be (reports/2026-12-18/android-auth-dialog-loop.md).
 * They resume on sign-in ([resume], GenerateViewModel follows AuthStore.state).
 * Pure JVM — PollLoginPauseTest.
 */
class PollLoginPause {

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    /** Records a failed poll; true when it was a 401 and the polls are now paused. */
    fun onFailure(e: Throwable): Boolean {
        if (!isLoginRequired(e)) return false
        _paused.value = true
        return true
    }

    fun resume() {
        _paused.value = false
    }

    companion object {
        fun isLoginRequired(e: Throwable): Boolean =
            e is LoginRequiredException || (e is HttpException && e.code() == 401)
    }
}
