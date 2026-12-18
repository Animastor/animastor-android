package com.example.animastor.ui

import com.example.animastor.repository.LoginRequiredException
import com.example.animastor.repository.ResilientReloader
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

// reports/2026-12-18/android-auth-dialog-loop.md: a 401 pauses the Generator polls, it is not retried.
class PollLoginPauseTest {

    private fun http(code: Int) = HttpException(Response.error<Any>(code, "{}".toResponseBody(null)))

    @Test
    fun only401Pauses() {
        val p = PollLoginPause()
        assertFalse(p.onFailure(IOException("timeout")))
        assertFalse(p.onFailure(http(500)))
        assertFalse(p.onFailure(http(404)))
        assertFalse(p.paused.value)
        assertTrue(p.onFailure(http(401)))
        assertTrue(p.paused.value)
        p.resume()
        assertFalse(p.paused.value)
        assertTrue(p.onFailure(LoginRequiredException("Sign in required")))
        assertTrue(p.paused.value)
    }

    @Test
    fun loginRequiredIsNotTransientForTheReloader() {
        assertFalse(ResilientReloader.isTransient(LoginRequiredException("Sign in required")))
        assertTrue(ResilientReloader.isTransient(IOException("reset")))
    }
}
