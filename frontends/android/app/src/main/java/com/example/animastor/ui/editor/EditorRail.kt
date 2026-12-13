package com.example.animastor.ui.editor

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import com.example.animastor.R
import com.example.animastor.ui.TapeItem
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.label
import com.google.android.material.color.MaterialColors

/**
 * The buttons of the editor (EDITOR_LAYOUT_V2.md §3): «кадр» opens a sheet,
 * «книга» — a full screen. All of them fit without scrolling; narrower than
 * 420dp — icons only. [vertical] — at the side of a tablet in landscape, the
 * button of the inspector is marked (§7.3). Web twins: EditorRail.tsx, ui/ActionRail.tsx.
 */
@SuppressLint("ViewConstructor")
internal class EditorRail(ctx: Context, private val editor: EditorViewModel, private val vertical: Boolean = false, private val onOpen: (EditorPlace) -> Unit) : LinearLayout(ctx) {
    private var item: TapeItem? = null
    private var drawn: List<EditorPlace>? = null
    private val dots = mutableMapOf<EditorPlace, Pair<View, View>>()

    init {
        orientation = if (vertical) VERTICAL else HORIZONTAL
        gravity = if (vertical) Gravity.TOP else Gravity.CENTER_VERTICAL
        contentDescription = ctx.heroStr("rail_label")
        setBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceVariant, 0))
        whileAttached { editor.store.state.collect { syncDots() } }
    }

    /** [active] — the button whose fields are in the inspector. */
    fun show(item: TapeItem?, active: EditorPlace? = null) {
        this.item = item
        val buttons = EditorLayout.buttonsOf(item)
        if (buttons != drawn) {
            drawn = buttons
            removeAllViews()
            dots.clear()
            buttons.forEachIndexed { i, b ->
                if (i > 0 && buttons[i - 1].group != b.group) addView(divider())
                addView(buttonOf(b))
            }
        }
        for ((place, views) in dots) views.second.apply {
            isSelected = place == active
            background = if (isSelected) GradientDrawable().apply {
                cornerRadius = context.dp(10).toFloat()
                setColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondaryContainer, 0))
            } else null
        }
        syncDots()
    }

    private fun divider() = View(context).apply {
        setBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, 0))
        layoutParams = if (vertical) LayoutParams(context.dp(40), context.dp(1)).also { it.gravity = Gravity.CENTER_HORIZONTAL; it.setMargins(0, context.dp(6), 0, context.dp(6)) }
        else LayoutParams(context.dp(1), context.dp(28))
    }

    private fun buttonOf(place: EditorPlace): View {
        val color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondary, 0)
        val icon = ImageView(context).apply { setImageResource(iconOf(place)); imageTintList = ColorStateList.valueOf(color) }
        val dot = unsavedDot(context)
        val picture = FrameLayout(context).apply {
            layoutParams = LayoutParams(context.dp(36), context.dp(26))
            addView(icon, FrameLayout.LayoutParams(context.dp(24), context.dp(24), Gravity.CENTER))
            addView(dot, FrameLayout.LayoutParams(context.dp(8), context.dp(8), Gravity.TOP or Gravity.END))
        }
        return column(context).apply {
            gravity = Gravity.CENTER
            layoutParams = if (vertical) LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also { it.setMargins(context.dp(4), context.dp(2), context.dp(4), context.dp(2)) }
            else LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            minimumHeight = context.dp(48)
            setPadding(0, context.dp(4), 0, context.dp(4))
            addView(picture)
            if (vertical || resources.configuration.screenWidthDp >= NAMES_FROM_DP) {
                addView(label(context, labelOf(context, place), 11f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, 0, 0, 0) }.wrapped())
            }
            TooltipCompat.setTooltipText(this, labelOf(context, place))
            rippled()
            setOnClickListener { onOpen(place) }
            dots[place] = dot to this
        }
    }

    private fun syncDots() {
        val unsaved = EditorLayout.unsavedPlaces(editor.store.entries, item)
        for ((place, views) in dots) {
            val on = place in unsaved
            views.first.isVisible = on
            views.second.contentDescription = labelOf(context, place) + if (on) ", " + context.heroStr("rail_unsaved") else ""
        }
    }

    companion object {
        const val NAMES_FROM_DP = 420

        fun labelOf(ctx: Context, place: EditorPlace): String = ctx.heroStr(when (place) {
            EditorPlace.UNIT -> "edit_units_tab"
            EditorPlace.SCENE -> "edit_scene"
            EditorPlace.AUDIO -> "edit_audio"
            EditorPlace.CHAPTER -> "edit_chapter_tab"
            EditorPlace.HEROES -> "edit_heroes_tab"
            EditorPlace.LOCATIONS -> "edit_locations_tab"
            else -> "edit_tabs_global_book"
        })

        private fun iconOf(place: EditorPlace): Int = when (place) {
            EditorPlace.UNIT -> R.drawable.ic_image
            EditorPlace.SCENE -> R.drawable.ic_scene
            EditorPlace.AUDIO -> R.drawable.ic_volume_up
            EditorPlace.CHAPTER -> R.drawable.ic_chapter
            EditorPlace.HEROES -> R.drawable.ic_people
            EditorPlace.LOCATIONS -> R.drawable.ic_place
            else -> R.drawable.ic_library
        }
    }
}
