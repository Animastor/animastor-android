package com.example.animastor.ui

import java.lang.ref.WeakReference

/**
 * One window of a kind for the whole app (reports/2026-12-18/android-auth-dialog-loop.md):
 * a second [tryOpen] while the first window is still on screen creates
 * nothing. The window is held weakly — a window of a destroyed activity
 * never blocks the next one. Pure JVM (no Android imports): [isOpen] says
 * whether a held window is still on screen (AuthDialog: `isShowing` and its
 * activity alive), so the gate is unit-tested with fakes (SingleWindowTest).
 */
class SingleWindow<T : Any>(private val isOpen: (T) -> Boolean) {

    private var current: WeakReference<T>? = null

    /** The window on screen now, or null. */
    fun showing(): T? = synchronized(this) {
        val w = current?.get() ?: return null
        if (isOpen(w)) w else { current = null; null }
    }

    /** Creates a window with [create] unless one is on screen; true when a new one was created. */
    fun tryOpen(create: () -> T): Boolean = synchronized(this) {
        if (showing() != null) return false
        current = WeakReference(create())
        true
    }

    /** The window [w] was dismissed (setOnDismissListener); a newer window is kept. */
    fun closed(w: T) = synchronized(this) {
        if (current?.get() === w) current = null
    }
}
