package com.example.animastor.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Sign-in required (web parity: frontends/app api/client.ts setLoginRequiredHandler).
 *
 * The server answers 401 on book data, import and export for callers that are
 * not signed in. Any such 401 outside /api/v1/auth/ notifies [onLoginRequired]
 * (AuthStore.requestLogin → MainActivity opens the login dialog once). The
 * response itself is passed through unchanged.
 *
 * Only a request the user asked for opens the window. The reads the app makes
 * by itself — the editor following the book, the Generator polling progress
 * and status, the 5 s assets/layer-config refresh — are [BACKGROUND]: their
 * 401 is handled where they are polled (the Generator pauses and shows
 * «sign in»), it never opens a window (reports/2026-12-18/android-auth-dialog-loop.md:
 * each poll 401 used to open one more window).
 */
class LoginRequiredInterceptor(private val onLoginRequired: () -> Unit) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val request = chain.request()
        if (isLoginRequired(request.url.encodedPath, response.code, request.method)) {
            try { onLoginRequired() } catch (_: Exception) { /* UI hook must never break a request */ }
        }
        return response
    }

    companion object {
        /** Pure — exported for tests. */
        fun isLoginRequired(path: String, code: Int, method: String = "GET"): Boolean =
            code == 401 && !path.startsWith("/api/v1/auth/") && !isBackground(method, path)

        /** A read nobody asked for: its 401 must not open the sign-in window. */
        fun isBackground(method: String, path: String): Boolean =
            method.equals("GET", ignoreCase = true) && BACKGROUND_GET.any { it.matches(path) }

        private val BACKGROUND_GET = listOf(
            // The editor follows the book by itself ([BookEvents], ImageStates).
            Regex("/api/v1/book/[^/]+/(?:events|version|image-states)"),
            // Generator polls: progress aggregate + SSE, VBook agent-status, lazy
            // book status, assets-state and layer-config (MainActivity 5 s loop,
            // GenerateFragment 1.5 s loop, hero series poll, restore on open).
            Regex("/api/v1/book/[^/]*/generate/(?:progress|stream)"),
            Regex("/api/v1/book/[^/]*/(?:progress-stream|agent-status|status|assets-state|layer-config)"),
        )
    }
}
