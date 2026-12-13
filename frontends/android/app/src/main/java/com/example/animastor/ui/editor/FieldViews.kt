package com.example.animastor.ui.editor

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.label
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

// The inputs of every place of the editor. Web twin: fields/InputCard.tsx, parts.tsx.

internal fun sectionLabel(ctx: Context, text: String): View =
    label(ctx, text, 14f, bold = true, colorAttr = com.google.android.material.R.attr.colorSecondary).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(4)) }

private fun inputCard(ctx: Context, til: View): View = MaterialCardView(ctx).apply {
    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, 0, 0, ctx.dp(6)) }
    radius = ctx.dp(8).toFloat()
    cardElevation = 0f
    addView(til)
}

private fun outlined(ctx: Context, label: String?): TextInputLayout = TextInputLayout(ctx).apply {
    isHintEnabled = label != null
    if (label != null) hint = label
    boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
}

/** A system field: shown, can be copied, never edited. */
internal fun readOnlyCard(ctx: Context, label: String, value: String): View = inputCard(ctx, outlined(ctx, label).apply {
    addView(TextInputEditText(ctx).apply {
        setText(value)
        textSize = 14f
        setTextIsSelectable(true)
        isLongClickable = true
        showSoftInputOnFocus = false
    })
})

/**
 * The input of one draft field with its conflict / mistake. The text lives in
 * the draft only: the input follows it and writes to it ([bindDraft]).
 */
internal fun draftCard(
    ctx: Context, editor: EditorViewModel, target: String, field: String,
    multiline: Boolean = false, boldValue: Boolean = false, maxLength: Int? = null,
    /** false — the row above already names the field. */
    named: Boolean = true,
    inputType: Int? = null,
    /** Another name of the field in this place. */
    label: String? = null,
): View = column(ctx).apply {
    val name = label ?: draftLabels(ctx).fieldLabel(target, field)
    val til = outlined(ctx, name.takeIf { named })
    // Backend-served frame-prompt limit: typing stops at it (the server rejects over-limit saves).
    if (maxLength != null) { til.isCounterEnabled = true; til.counterMaxLength = maxLength }
    til.addView(TextInputEditText(ctx).apply {
        textSize = 14f
        if (multiline || editor.store.fieldValue(target, field).length > 80) {
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }
        if (boldValue) setTypeface(null, Typeface.BOLD)
        if (!named) contentDescription = name
        if (inputType != null) this.inputType = inputType
        bindDraft(editor.store, target, field, maxLength)
    })
    addView(inputCard(ctx, til))
    addView(ConflictNote(ctx, editor, target, field, inForm = true))
}

internal fun View.wrapped(): View = apply {
    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
