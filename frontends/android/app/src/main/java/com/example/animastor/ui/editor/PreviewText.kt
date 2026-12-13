package com.example.animastor.ui.editor

import android.annotation.SuppressLint
import android.content.Context
import android.text.Layout
import android.text.StaticLayout
import android.view.View
import androidx.appcompat.widget.AppCompatTextView

/**
 * The preview of a closed row in at most [lines] lines, cut by the room it has:
 * the ellipsis of TextView comes after the punctuation («Никого.…»).
 * Web twin: Preview in quick/QuickBlock.tsx.
 */
@SuppressLint("ViewConstructor")
internal class PreviewText(ctx: Context, private val lines: Int) : AppCompatTextView(ctx) {
    private var drawnWidth = -1

    /** The whole text; [getText] is what fits. */
    var full: String = ""
        set(value) {
            if (field == value) return
            field = value
            drawnWidth = -1
            text = value
        }

    init { maxLines = lines }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = View.MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
        if (View.MeasureSpec.getMode(widthMeasureSpec) != View.MeasureSpec.UNSPECIFIED && width > 0 && width != drawnWidth) {
            drawnWidth = width
            val shown = EditorLayout.cutPreview(full) { linesOf(it, width) <= lines }
            if (shown != text.toString()) text = shown
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun linesOf(value: String, width: Int): Int {
        val b = StaticLayout.Builder.obtain(value, 0, value.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
            .setIncludePad(includeFontPadding)
            .setBreakStrategy(breakStrategy)
            .setHyphenationFrequency(hyphenationFrequency)
        return b.build().lineCount
    }
}
