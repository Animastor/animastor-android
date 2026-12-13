package com.example.animastor.ui.editor

import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.widget.NestedScrollView
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.label

/**
 * The inspector of a tablet in landscape (EDITOR_LAYOUT_V2.md §7.2, §7.3): always
 * open at the right, with the fields the sheet of the same button has; on a page —
 * its «Ещё». Web twin: `.edit-inspector` in pages/EditPage.tsx.
 */
@SuppressLint("ViewConstructor")
internal class InspectorPanel(ctx: Context, private val fill: (EditorPlace, ViewGroup) -> Unit) : LinearLayout(ctx) {
    private val title = label(ctx, "", 18f, bold = true).apply { setPadding(ctx.dp(16), ctx.dp(4), ctx.dp(16), ctx.dp(4)) }
    private val body = FrameLayout(ctx)
    private val scroll = NestedScrollView(ctx).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(12))
        clipToPadding = false
        addView(body)
    }
    private val redraw = LazyRedraw(body) { draw() }
    private var place: EditorPlace? = null
    private var element = ""

    init {
        orientation = VERTICAL
        addView(title)
        addView(scroll)
    }

    /** [element] — what the fields belong to; the same one is not drawn again. */
    fun show(place: EditorPlace, element: String) {
        if (this.place == place && this.element == element) return
        this.place = place
        this.element = element
        title.text = if (place == EditorPlace.MORE) context.heroStr("quick_more") else EditorRail.labelOf(context, place)
        redraw.now()
        scroll.scrollTo(0, 0)
    }

    /** Show the fresh book; a field being typed into is not touched. */
    fun refresh() { redraw.request() }

    private fun draw() {
        val now = place ?: return
        val at = scroll.scrollY
        keepFocus(body) { body.removeAllViews(); fill(now, body) }
        scroll.post { if (place == now) scroll.scrollTo(0, at) }
    }

    fun focus(key: String): Boolean = focusPlace(body, key)

    fun clear() {
        place = null
        element = ""
        body.removeAllViews()
    }
}
