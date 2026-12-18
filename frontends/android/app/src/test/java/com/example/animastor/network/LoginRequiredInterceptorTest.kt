package com.example.animastor.network

import com.example.animastor.repository.AuthStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Web parity: frontends/app src/api/client.login-required.test.ts
class LoginRequiredInterceptorTest {

    @Test
    fun loginRequiredOnlyFor401OutsideAuth() {
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/import", 401))
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/download", 401))
        assertFalse(LoginRequiredInterceptor.isLoginRequired("/api/v1/auth/login", 401))
        assertFalse(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/image-states", 401)) // asked for by nobody
        assertFalse(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/import", 403))
        assertFalse(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/import", 400))
    }

    @Test
    fun generatorPollsAreBackground() {
        // reports/2026-12-18/android-auth-dialog-loop.md: the Generator's own GETs never open sign-in.
        for (p in listOf(
            "/api/v1/book/b1/generate/progress",
            "/api/v1/book/b1/generate/stream",
            "/api/v1/book/b1/progress-stream",
            "/api/v1/book/b1/agent-status",
            "/api/v1/book/b1/status",
            "/api/v1/book/b1/assets-state",
            "/api/v1/book/b1/layer-config",
            "/api/v1/book//generate/progress", // no book open
            "/api/v1/book/b1/events",
            "/api/v1/book/b1/version",
        )) {
            assertTrue(p, LoginRequiredInterceptor.isBackground("GET", p))
            assertFalse(p, LoginRequiredInterceptor.isLoginRequired(p, 401, "GET"))
        }
    }

    @Test
    fun userActionsStillOpenSignIn() {
        // Same paths written by the user, and the reads a user opens, do prompt.
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/generate", 401, "POST"))
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/layer-config", 401, "PUT"))
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/generate/stop", 401, "POST"))
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/bootstrap", 401, "POST"))
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1", 401, "GET"))
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/download", 401, "GET"))
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/workers", 401, "GET")) // opened by the user (My workers)
        assertTrue(LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1/statuses", 401, "GET")) // not a poll path
    }

    @Test
    fun interceptorSkipsGeneratorPollButNotItsPost() {
        val server = MockWebServer()
        repeat(3) { server.enqueue(MockResponse().setResponseCode(401).setBody("{}")) }
        server.start()
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor(LoginRequiredInterceptor { calls++ }).build()
        client.newCall(Request.Builder().url(server.url("/api/v1/book/b1/generate/progress")).build()).execute().close()
        client.newCall(Request.Builder().url(server.url("/api/v1/book/b1/agent-status")).build()).execute().close()
        assertEquals(0, calls)
        val post = Request.Builder().url(server.url("/api/v1/book/b1/generate"))
            .post("{}".toRequestBody("application/json".toMediaType())).build()
        client.newCall(post).execute().close()
        assertEquals(1, calls)
        server.shutdown()
    }

    @Test
    fun interceptorNotifiesOnceFor401AndPassesResponseThrough() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Sign in required","code":"login_required"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.start()
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor(LoginRequiredInterceptor { calls++ }).build()
        val r1 = client.newCall(Request.Builder().url(server.url("/api/v1/book/import")).build()).execute()
        assertEquals(401, r1.code); r1.close()
        client.newCall(Request.Builder().url(server.url("/api/v1/auth/me")).build()).execute().close()
        client.newCall(Request.Builder().url(server.url("/api/v1/books")).build()).execute().close()
        assertEquals(1, calls)
        server.shutdown()
    }

    @Test
    fun authStoreOneClaimPerPrompt() {
        AuthStore.noteUserAction()
        val before = AuthStore.loginPrompt.value
        AuthStore.requestLogin()
        assertEquals(before + 1, AuthStore.loginPrompt.value)
        assertTrue(AuthStore.claimLoginPrompt())
        assertFalse(AuthStore.claimLoginPrompt())
    }
}
