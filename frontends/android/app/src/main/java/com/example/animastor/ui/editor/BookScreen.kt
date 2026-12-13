package com.example.animastor.ui.editor

// ═══════════════════════════════════════════════════════════════
//  The full-screen views of the whole book (EDITOR_LAYOUT_V2.md §3, §8) — pure
// ═══════════════════════════════════════════════════════════════
//  «Назад»: card → its list → editor; a card opened from a chip → editor at
//  once. Web twin: features/editor/bookScreen.ts.
// ═══════════════════════════════════════════════════════════════

sealed interface BookScreen {
    data object Book : BookScreen
    data object Heroes : BookScreen
    data object Locations : BookScreen
    data class Hero(val id: String) : BookScreen
    data class Location(val id: String) : BookScreen

    /** The list a card belongs to. */
    val list: BookScreen? get() = when (this) {
        is Hero -> Heroes
        is Location -> Locations
        else -> null
    }

    companion object {
        /** A card lies over its own list; anything else replaces what is open. */
        fun open(stack: List<BookScreen>, screen: BookScreen): List<BookScreen> {
            val at = screen.list?.let { stack.indexOf(it) } ?: -1
            return stack.take(at + 1) + screen
        }

        /** [screen] was closed, with everything over it. */
        fun close(stack: List<BookScreen>, screen: BookScreen): List<BookScreen> = stack.takeWhile { it != screen }
    }
}
