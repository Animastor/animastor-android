package com.example.animastor.ui.heroes

import android.content.Context
import android.view.ViewGroup
import kotlin.math.roundToInt

/**
 * The grid of «Герои» (HERO_CARD.md §2): equal columns, as many as fit; the tiles
 * of a row are as high as the highest one. Web twin: `.hero-grid` —
 * `repeat(auto-fill, minmax(140px, 1fr))`.
 */
internal class HeroGrid(ctx: Context) : ViewGroup(ctx) {
    private val density = resources.displayMetrics.density
    private val gap = (GAP * density).roundToInt()
    private var columns = 1
    private var rowHeights = emptyList<Int>()

    private fun tileWidth(width: Int) = (width - gap * (columns - 1)) / columns

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        columns = columnsOf(width / density)
        val tile = MeasureSpec.makeMeasureSpec(tileWidth(width), MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        rowHeights = (0 until childCount).map(::getChildAt).chunked(columns).map { row ->
            row.forEach { it.measure(tile, free) }
            val height = row.maxOf { it.measuredHeight }
            row.forEach { it.measure(tile, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)) }
            height
        }
        setMeasuredDimension(width, rowHeights.sum() + gap * (rowHeights.size - 1).coerceAtLeast(0))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val tile = tileWidth(r - l)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var top = 0
        rowHeights.forEachIndexed { row, height ->
            for (col in 0 until columns) {
                val child = getChildAt(row * columns + col) ?: break
                val left = (if (rtl) columns - 1 - col else col) * (tile + gap)
                child.layout(left, top, left + tile, top + height)
            }
            top += height + gap
        }
    }

    companion object {
        private const val MIN_TILE = 140
        private const val GAP = 10

        /** [width] in dp. */
        fun columnsOf(width: Float): Int = ((width + GAP) / (MIN_TILE + GAP)).toInt().coerceAtLeast(1)
    }
}
