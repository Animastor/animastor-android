package com.example.animastor.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// reports/2026-12-18/android-auth-dialog-loop.md: one sign-in window for the app.
class SingleWindowTest {

    private class FakeWindow { var showing = true }

    @Test
    fun secondOpenWhileShowingCreatesNothing() {
        val gate = SingleWindow<FakeWindow> { it.showing }
        var created = 0
        val first = FakeWindow()
        assertTrue(gate.tryOpen { created++; first })
        repeat(10) { assertFalse(gate.tryOpen { created++; FakeWindow() }) }
        assertEquals(1, created)
        assertSame(first, gate.showing())
    }

    @Test
    fun dismissAllowsTheNextWindow() {
        val gate = SingleWindow<FakeWindow> { it.showing }
        val first = FakeWindow()
        gate.tryOpen { first }
        first.showing = false
        gate.closed(first)
        assertNull(gate.showing())
        val second = FakeWindow()
        assertTrue(gate.tryOpen { second })
        assertSame(second, gate.showing())
    }

    @Test
    fun windowNoLongerShowingDoesNotBlock() {
        // Activity destroyed without a dismiss callback: isOpen says false.
        val gate = SingleWindow<FakeWindow> { it.showing }
        val first = FakeWindow()
        gate.tryOpen { first }
        first.showing = false
        assertTrue(gate.tryOpen { FakeWindow() })
    }

    @Test
    fun lateDismissOfOldWindowKeepsTheNewOne() {
        val gate = SingleWindow<FakeWindow> { it.showing }
        val first = FakeWindow()
        gate.tryOpen { first }
        first.showing = false
        val second = FakeWindow()
        gate.tryOpen { second }
        gate.closed(first)
        assertSame(second, gate.showing())
    }
}
