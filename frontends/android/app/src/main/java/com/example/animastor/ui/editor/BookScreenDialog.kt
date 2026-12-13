package com.example.animastor.ui.editor

import android.app.Dialog
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.widget.NestedScrollView
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.label
import com.example.animastor.ui.heroes.row
import com.example.animastor.ui.heroes.textButton
import com.google.android.material.color.MaterialColors

/** An open full-screen view of the book; the hero card is one too. */
interface OpenScreen {
    fun dismiss()
    /** The book was read again. */
    fun refresh()
    /** Focus a draft field; false — it is not here. */
    fun focusField(key: String, field: String): Boolean
}

/**
 * «Книга», «Герои», «Локации» or the card of a location over the whole app
 * (EDITOR_LAYOUT_V2.md §3, §8): «‹ Назад», the title and the state of the draft
 * over the content. The system «Назад» closes it. Web twin: BookScreenLayer.tsx.
 */
internal class BookScreenDialog(
    private val ctx: Context,
    private val editor: EditorViewModel,
    private val title: () -> String,
    onOpenPlace: OpenPlace,
    messages: View,
    /** «+» in the header. */
    add: Pair<String, () -> Unit>? = null,
    /** Build the content; false — its element is gone. */
    private val fill: (ViewGroup) -> Boolean,
    onClosed: () -> Unit,
) : OpenScreen {
    private val dialog = Dialog(ctx, android.R.style.Theme_DeviceDefault_DayNight)
    private val heading = label(ctx, "", 18f, bold = true).apply { maxLines = 1; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
    private val body = FrameLayout(ctx)
    private val scroll = NestedScrollView(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(12))
        clipToPadding = false
        addView(body)
    }

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = column(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurface, 0))
            followKeyboard()
        }
        root.addView(row(ctx).apply {
            setPadding(0, ctx.dp(4), ctx.dp(4), ctx.dp(4))
            addView(textButton(ctx, "‹ " + ctx.heroStr("back")) { dismiss() })
            addView(heading)
            if (add != null) addView(textButton(ctx, "+") { add.second() }.apply {
                textSize = 22f
                contentDescription = add.first
                layoutParams = LinearLayout.LayoutParams(ctx.dp(48), ctx.dp(48))
            })
            addView(DraftStatusView(ctx, editor, onOpenPlace))
        })
        root.addView(scroll)
        root.addView(messages)
        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener { onClosed() }
        root.whileAttached { editor.store.state.collect { heading.text = title() } } // the name as typed
    }

    fun show() {
        dialog.show()
        refresh()
    }

    override fun dismiss() { if (dialog.isShowing) dialog.dismiss() }

    private val redraw = LazyRedraw(body) { draw() }

    override fun refresh() { redraw.request() }

    private fun draw() {
        heading.text = title()
        val at = scroll.scrollY
        var shown = true
        keepFocus(body) { body.removeAllViews(); shown = fill(body) }
        if (shown) scroll.post { scroll.scrollTo(0, at) } else dismiss()
    }

    override fun focusField(key: String, field: String): Boolean = focusPlace(body, DraftStore.placeOf(key, field))
}
