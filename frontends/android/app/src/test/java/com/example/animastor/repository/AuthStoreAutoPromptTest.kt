package com.example.animastor.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// reports/2026-12-18/android-auth-dialog-loop.md: «Отмена» = «не сейчас».
class AuthStoreAutoPromptTest {

    @Before
    fun reset() {
        AuthStore.noteUserAction()
        while (AuthStore.claimLoginPrompt()) { /* drain */ }
    }

    @Test
    fun cancelSuppressesAutomaticPrompts() {
        AuthStore.requestLogin()
        assertTrue(AuthStore.claimLoginPrompt())

        AuthStore.dismissedWithoutLogin()
        assertTrue(AuthStore.autoPromptSuppressed)
        val before = AuthStore.loginPrompt.value
        repeat(20) { AuthStore.requestLogin() } // a burst of 401
        assertEquals(before, AuthStore.loginPrompt.value)
        assertFalse(AuthStore.claimLoginPrompt())
    }

    @Test
    fun explicitActionEndsSuppression() {
        AuthStore.dismissedWithoutLogin()
        AuthStore.noteUserAction() // generation / import / export / account button / screen change
        assertFalse(AuthStore.autoPromptSuppressed)
        val before = AuthStore.loginPrompt.value
        AuthStore.requestLogin()
        assertEquals(before + 1, AuthStore.loginPrompt.value)
        assertTrue(AuthStore.claimLoginPrompt())
    }
}
