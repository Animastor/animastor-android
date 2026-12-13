package com.example.animastor.ui.editor

import android.view.View
import android.view.ViewTreeObserver
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Take the focus away from the text field inside this place: its text is saved (§6.5). */
internal fun View.leaveField() {
    if (findFocus() !is EditText) return
    isFocusableInTouchMode = true // somewhere for the focus to go, else it returns to the first field
    requestFocus()
}

/** [leaveField], and the keyboard goes away with it. */
internal fun View.leaveFieldAndKeyboard() {
    if (findFocus() !is EditText) return
    context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    leaveField()
}

/**
 * The root of a place with fields: it stays above the keyboard and inside the
 * system bars, whether the window is resized or not (edge-to-edge of Android
 * 15). The keyboard went away → the field is left. [onKeyboard] — it opened /
 * closed. For a view with no padding of its own.
 */
internal fun View.followKeyboard(onKeyboard: (Boolean) -> Unit = {}) {
    isFocusableInTouchMode = true
    var open = false
    val at = IntArray(2)
    fun sync() {
        val insets = ViewCompat.getRootWindowInsets(this) ?: return
        if (height == 0) return
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        getLocationInWindow(at)
        // A sheet that slides in is partly under the screen: not a place to fill.
        val below = (rootView.height - at[1] - height).coerceAtLeast(0)
        val top = (bars.top - at[1]).coerceAtLeast(0)
        val bottom = (maxOf(keyboard, bars.bottom) - below).coerceAtLeast(0)
        if (top != paddingTop || bottom != paddingBottom) post { setPadding(paddingLeft, top, paddingRight, bottom) }
        val now = insets.isVisible(WindowInsetsCompat.Type.ime())
        if (now == open) return
        open = now
        post { if (!now) leaveField(); onKeyboard(now) }
    }
    ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> post { sync() }; insets }
    val layout = ViewTreeObserver.OnGlobalLayoutListener { sync() }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnGlobalLayoutListener(layout) }
        override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnGlobalLayoutListener(layout) }
    })
    if (isAttachedToWindow) viewTreeObserver.addOnGlobalLayoutListener(layout)
}

/**
 * Draws [view] again after a save or a fresh book — but not under the person's
 * fingers: while a text field in it has the focus the drawing waits for the
 * field to be left (the inputs follow the draft by themselves meanwhile).
 */
internal class LazyRedraw(private val view: View, private val draw: () -> Unit) {
    private var waiting = false
    private val focus = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> if (waiting) view.post { if (waiting) request() } }

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnGlobalFocusChangeListener(focus) }
            override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnGlobalFocusChangeListener(focus) }
        })
        if (view.isAttachedToWindow) view.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
    }

    fun request() {
        waiting = view.findFocus() is EditText
        if (!waiting) draw()
    }

    /** Another place is shown: at once. */
    fun now() { waiting = false; draw() }
}
