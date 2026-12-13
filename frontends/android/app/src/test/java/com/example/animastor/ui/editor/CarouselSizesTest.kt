package com.example.animastor.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of the carousel (EDITOR_LAYOUT_V2.md §7.1): fixed slots, the current card in the middle and larger,
 * 3:4 without a picture. Web twin: carousel/carouselAspect.test.tsx.
 */
class CarouselSizesTest {
    /** [row] — the width of the carousel in this window, dp. */
    private class Window(val width: Int, val height: Int, val row: Float, val part: Float) {
        val wide = EditorLayout.isWide(width, height, minOf(width, height))
        val max = height * CarouselSizes.MAX_PART
        fun of(prev: Float?, current: Float?, next: Float?) =
            CarouselSizes.of(row, max, listOf(prev, current, next), CarouselSizes.part(width, wide), CarouselSizes.gap(width))
        override fun toString() = "${width}x$height"
    }

    private val windows = listOf(
        // the column between the buttons (72) and the inspector
        Window(1280, 800, 1280f - 72 - EditorLayout.inspectorWidth(1280) - 16, 2.2f),
        Window(960, 600, 960f - 72 - EditorLayout.inspectorWidth(960) - 16, 2.2f),
        Window(800, 1280, 784f, 2.5f),
        Window(360, 740, 344f, 1.8f),
        Window(740, 360, 724f, 2.5f), // a phone on its side
    )
    private val pictures = listOf(null, 16f / 9, 2f / 3, 1f)
    private fun each(check: (Window, Float?, Float?, Float?) -> Unit) {
        for (w in windows) for (p in pictures) for (c in pictures) for (n in pictures) check(w, p, c, n)
    }

    @Test fun `three slots fill the row and do not depend on the pictures`() = each { w, p, c, n ->
        val row = w.of(p, c, n)
        assertEquals("$w", w.row - 8, 2 * row.slot + row.middle + 2 * row.gap, 0.01f)
        assertEquals("$w", w.part, row.middle / row.slot, 0.001f)
        assertEquals("$w", w.of(null, null, null).slot, row.slot, 0f)
        // the outer edges of the side slots: nothing is cut
        assertTrue("$w", row.step + row.slot / 2 <= w.row / 2)
    }

    @Test fun `a card keeps the proportions of its picture, 3 to 4 without one, and stays in its slot`() = each { w, p, c, n ->
        val row = w.of(p, c, n)
        for ((i, ratio) in listOf(p, c, n).withIndex()) {
            val card = row.cards[i]
            assertEquals("$w", ratio ?: (4f / 3), card.height / card.width, 0.001f)
            assertTrue("$w", card.width <= (if (i == 1) row.middle else row.slot) + 0.01f)
        }
        assertTrue("$w", row.cards[1].height <= w.max + 0.01f)
    }

    @Test fun `a neighbour is at most 0,8 of the width of the current card and not higher`() = each { w, p, c, n ->
        val (prev, current, next) = w.of(p, c, n).cards
        for (side in listOf(prev, next)) {
            assertTrue("$w", side.width <= current.width * 0.8f + 0.01f)
            assertTrue("$w", side.height <= current.height + 0.01f)
        }
    }

    @Test fun `the sizes of the windows`() {
        fun sizes(w: Window, prev: Float?, current: Float?) = w.of(prev, current, null).cards.take(2).map { "${Math.round(it.width)}x${Math.round(it.height)}" }
        // 1280x800 without pictures: the cover was 480x320
        assertEquals(listOf("159x211", "240x320"), sizes(windows[0], null, null))
        assertEquals(listOf("165x220", "384x512"), sizes(windows[2], null, null))
        // as on web at 360x740: 74x99 and 148x100
        assertEquals(listOf("74x99", "148x99"), sizes(windows[3], null, 2f / 3))
    }
}
