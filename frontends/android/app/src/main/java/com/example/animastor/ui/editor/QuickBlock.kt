package com.example.animastor.ui.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.animastor.repository.BookData
import com.example.animastor.repository.BookPage
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.example.animastor.ui.heroes.HeroPortraitView
import com.example.animastor.ui.heroes.LoadPortrait
import com.example.animastor.ui.heroes.button
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.hint
import com.example.animastor.ui.heroes.label
import com.example.animastor.ui.heroes.row
import com.example.animastor.ui.heroes.textButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.flow.combine

// ═══════════════════════════════════════════════════════════════
//  The quick block (EDITOR_LAYOUT_V2.md §4): the few most used fields of the
//  current element under the carousel. A field is a row with a preview; a tap
//  opens its editor. Values are read and written ONLY through the draft; which
//  row is open lives in EditorViewModel (a jump from the unsaved list opens it
//  too). Web twins: quick/QuickBlock.tsx, ShotPicker.tsx, FrameChips.tsx.
// ═══════════════════════════════════════════════════════════════

private val ON_SURFACE = com.google.android.material.R.attr.colorOnSurface
private val MUTED = com.google.android.material.R.attr.colorOnSurfaceVariant
private val ACCENT = com.google.android.material.R.attr.colorSecondary

private fun Context.themed(attr: Int): Int = MaterialColors.getColor(this, attr, 0xFF808080.toInt())

/** A ripple over whatever background the view has. */
internal fun View.rippled() {
    val out = android.util.TypedValue()
    context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
    foreground = androidx.core.content.ContextCompat.getDrawable(context, out.resourceId)
}

/** The dot of unsaved edits. */
internal fun unsavedDot(ctx: Context, size: Int = 8): View = View(ctx).apply {
    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ctx.themed(ACCENT)) }
    layoutParams = LinearLayout.LayoutParams(ctx.dp(size), ctx.dp(size)).also { it.marginStart = ctx.dp(6) }
}

@SuppressLint("ViewConstructor")
private class QuickRow(
    ctx: Context, private val editor: EditorViewModel, private val target: String, private val field: String,
    private val limit: Int?,
    /** The text of the closed row; "" — no value. */
    private val preview: (String) -> String,
    /** A small note in the closed row («+ негатив»); null — nothing to note. */
    private val mark: () -> String? = { null },
    /** A tablet in landscape: the field is always there, the row only names it (§7.3). */
    private val expanded: Boolean = false,
    private val body: () -> View,
) : LinearLayout(ctx) {
    private val name = draftLabels(ctx).fieldLabel(target, field)
    private val text = PreviewText(ctx, EditorLayout.previewLines(target, field)).apply { textSize = 14f; layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f) }
    private val counter = hint(ctx, "").apply { setPadding(ctx.dp(6), 0, 0, 0) }
    private val note = hint(ctx, "").apply { setPadding(ctx.dp(6), 0, 0, 0) }
    private val dot = unsavedDot(ctx)
    private val title = label(ctx, name, 12f, colorAttr = ACCENT).apply { maxLines = 2; layoutParams = LayoutParams(ctx.dp(if (expanded) 200 else 84), LayoutParams.WRAP_CONTENT).also { it.marginEnd = ctx.dp(8) } }
    private val head = row(ctx).apply { minimumHeight = ctx.dp(if (expanded) 32 else 44); setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4)) }
    private val place = FrameLayout(ctx).apply { setPadding(ctx.dp(8), 0, ctx.dp(8), ctx.dp(4)) }
    private val done = button(ctx, ctx.heroStr("quick_done")) { close() }.apply {
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).also { it.gravity = Gravity.END; it.setMargins(0, 0, ctx.dp(10), ctx.dp(4)) }
    }
    private var open = false

    /** «Готово» or the name of the row: the field is left (and saved), the keyboard goes away. */
    private fun close() {
        leaveFieldAndKeyboard()
        editor.quickField.value = null
    }

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also { it.bottomMargin = ctx.dp(6) }
        background = GradientDrawable().apply {
            cornerRadius = ctx.dp(10).toFloat()
            setColor(ctx.themed(com.google.android.material.R.attr.colorSurfaceVariant))
        }
        listOf(title, text, note, counter, dot).forEach(head::addView)
        if (!expanded) {
            head.rippled()
            head.setOnClickListener {
                if (open) close() else editor.quickField.value = field
            }
        }
        addView(head); addView(place); addView(done)
        sync()
        val s = editor.store
        whileAttached { combine(s.state, s.book, editor.quickField, editor.saver.report) { _, _, _, _ -> }.collect { sync() } }
    }

    private fun sync() {
        val store = editor.store
        if (store.book.value == null) return
        val value = store.fieldValue(target, field)
        val shown = preview(value)
        val now = expanded || editor.quickField.value == field
        val noted = mark()
        // Open: the input under it shows the text, its counter and the negative.
        val parts = EditorLayout.rowParts(now, marked = noted != null, limited = limit != null, expanded = expanded)
        text.isVisible = EditorLayout.RowPart.PREVIEW in parts
        text.full = shown.ifEmpty { context.heroStr("quick_empty") }
        text.setTextColor(context.themed(if (shown.isEmpty()) MUTED else ON_SURFACE))
        counter.isVisible = EditorLayout.RowPart.COUNTER in parts
        if (limit != null) counter.text = "${value.length}/$limit"
        note.text = noted.orEmpty()
        note.isVisible = EditorLayout.RowPart.MARK in parts
        done.isVisible = EditorLayout.RowPart.DONE in parts
        val unsaved = store.entryOf(target, field) != null
        dot.isVisible = unsaved
        title.setTextColor(context.themed(if (editor.issueOf(target, field) != null) com.google.android.material.R.attr.colorError else ACCENT))
        head.contentDescription = listOfNotNull(name, text.full.takeUnless { now }, noted.takeUnless { now }, if (unsaved) context.heroStr("quick_unsaved_field") else null).joinToString(", ")
        if (now == open) return
        open = now
        if (now) place.addView(body()) else place.removeAllViews()
    }
}

internal object QuickBlock {
    /** The text for the closed row, without empty lines. */
    private fun lines(text: String): String = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    private fun fieldRow(
        ctx: Context, editor: EditorViewModel, target: String, field: String,
        multiline: Boolean = false, limit: Int? = null, inputType: Int? = null, expanded: Boolean = false,
    ): View = QuickRow(ctx, editor, target, field, limit, ::lines, expanded = expanded) {
        draftCard(ctx, editor, target, field, multiline = multiline, maxLength = limit, named = false, inputType = inputType)
    }

    /** [notice] — the notice about the voice text, right under the text of the unit; [expanded] — every field is open. */
    fun unit(ctx: Context, editor: EditorViewModel, target: String, notice: View?, expanded: Boolean = false): View = column(ctx).apply {
        for (field in EditorLayout.quickUnitRows()) when (field) {
            "text" -> {
                addView(fieldRow(ctx, editor, target, field, multiline = true, expanded = expanded))
                notice?.let(::addView)
            }
            "image.prompt" -> addView(promptRow(ctx, editor, target, expanded))
            "image.shot" -> addView(QuickRow(ctx, editor, target, field, null, { shotLabel(ctx, it) }, expanded = expanded) { shotPicker(ctx, editor, target) })
            else -> addView(fieldRow(ctx, editor, target, field, multiline = true, limit = editor.store.promptLimit, expanded = expanded))
        }
    }

    /** The prompt with the negative as the second field of the opened row. */
    private fun promptRow(ctx: Context, editor: EditorViewModel, target: String, expanded: Boolean): View {
        val limit = editor.store.promptLimit
        return QuickRow(ctx, editor, target, "image.prompt", limit, ::lines, mark = {
            if (EditorLayout.hasNegativeMark(editor.store.fieldValue(target, "image.negative"))) ctx.heroStr("quick_negative_mark") else null
        }, expanded = expanded) {
            column(ctx).apply {
                addView(draftCard(ctx, editor, target, "image.prompt", multiline = true, maxLength = limit, named = false))
                addView(draftCard(ctx, editor, target, "image.negative", label = ctx.heroStr("quick_negative")))
            }
        }
    }

    /** [commands] — the actions of the page under its «Ещё»; [expanded] — every field is open and «Ещё» is in the inspector. */
    fun page(
        ctx: Context, editor: EditorViewModel, target: String, expanded: Boolean = false,
        page: BookPage? = null, onTextLayerPatch: PageTextLayerRequest? = null,
        commands: () -> View?,
    ): View = column(ctx).apply {
        val off = hint(ctx, ctx.heroStr("quick_audio_off")).apply { setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(10), ctx.dp(10)) }
        val audio = fieldRow(ctx, editor, target, "audioText", multiline = true, expanded = expanded)
        addView(fieldRow(ctx, editor, target, "text", multiline = true, expanded = expanded))
        addView(off); addView(audio)
        addView(fieldRow(ctx, editor, target, "style", expanded = expanded))
        if (page != null && onTextLayerPatch != null) pageTextLayerPanel(ctx, page, onTextLayerPatch)?.let(::addView)
        fun syncAudio() {
            val silent = editor.store.fieldValue(target, "noAudio") == "1"
            off.isVisible = silent
            audio.isVisible = !silent
        }
        syncAudio()
        whileAttached { combine(editor.store.state, editor.store.book) { _, _ -> }.collect { syncAudio() } }
        if (expanded) return@apply

        val more = FrameLayout(ctx)
        val toggle = textButton(ctx, "") { if (editor.quickMore.value) more.leaveField(); editor.quickMore.value = !editor.quickMore.value }
        addView(toggle.wrapped()); addView(more)
        fun syncMore(open: Boolean) {
            toggle.text = ctx.heroStr("quick_more") + if (open) " ▴" else " ▾"
            more.removeAllViews()
            if (open) more.addView(pageMore(ctx, editor, target, commands = commands))
        }
        syncMore(editor.quickMore.value)
        var drawn = editor.quickMore.value
        whileAttached { editor.quickMore.collect { if (it != drawn) { drawn = it; syncMore(it) } } }
    }

    /** «Ещё» of a page: under its quick block, or in the inspector ([expanded]). */
    fun pageMore(ctx: Context, editor: EditorViewModel, target: String, expanded: Boolean = false, commands: () -> View?): View = column(ctx).apply {
        val voice = fieldRow(ctx, editor, target, "voice", expanded = expanded)
        addView(voice)
        addView(CheckBox(ctx).apply {
            text = ctx.heroStr("page_no_audio")
            bindDraftFlag(editor.store, target, "noAudio") { voice.isVisible = !it }
        })
        addView(ConflictNote(ctx, editor, target, "noAudio", inForm = true))
        addView(fieldRow(ctx, editor, target, "prompt", multiline = true, limit = editor.store.promptLimit, expanded = expanded))
        addView(fieldRow(ctx, editor, target, "hold", inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL, expanded = expanded))
        addView(hint(ctx, ctx.heroStr("page_hold_hint")))
        commands()?.let(::addView)
    }

    fun noUnits(ctx: Context, onAdd: () -> Unit): View = column(ctx).apply {
        addView(label(ctx, ctx.heroStr("quick_no_units")).apply { setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8)) })
        addView(button(ctx, ctx.heroStr("structure_add_unit")) { onAdd() })
    }

    // ── «План» (§4.1) ────────────────────────────────────────────────────

    private fun shotLabel(ctx: Context, value: String): String = when (value) {
        "" -> ctx.heroStr("shot_unset")
        in EditorLayout.SHOT_CODES -> ctx.heroStr("shot_$value")
        else -> value
    }

    private fun shotPicker(ctx: Context, editor: EditorViewModel, target: String): View = column(ctx).apply {
        val store = editor.store
        val group = ChipGroup(ctx).apply { tag = DraftStore.placeOf(target, "image.shot"); contentDescription = ctx.heroStr("field_shot") }
        var drawn: String? = null
        fun sync() {
            if (store.book.value == null) return
            val value = store.fieldValue(target, "image.shot")
            if (value == drawn) return
            drawn = value
            group.removeAllViews()
            for (option in EditorLayout.shotOptions(value)) group.addView(pill(ctx, shotLabel(ctx, option), on = option == value) {
                store.setField(target, "image.shot", option)
                editor.saver.autosave() // a choice is complete at once: a button never holds the focus here
            })
        }
        sync()
        whileAttached { combine(store.state, store.book) { _, _ -> }.collect { sync() } }
        addView(group)
        addView(ConflictNote(ctx, editor, target, "image.shot", inForm = true))
    }

    private fun pill(ctx: Context, text: String, on: Boolean, onClick: () -> Unit): View = TextView(ctx).apply {
        this.text = (if (on) "✓ " else "") + text
        textSize = 14f
        gravity = Gravity.CENTER
        isSelected = on
        minHeight = ctx.dp(40)
        setPadding(ctx.dp(14), ctx.dp(6), ctx.dp(14), ctx.dp(6))
        setTextColor(ctx.themed(if (on) com.google.android.material.R.attr.colorOnSecondaryContainer else ON_SURFACE))
        background = GradientDrawable().apply {
            cornerRadius = ctx.dp(20).toFloat()
            setColor(ctx.themed(if (on) com.google.android.material.R.attr.colorSecondaryContainer else com.google.android.material.R.attr.colorSurface))
            setStroke(ctx.dp(1), ctx.themed(if (on) ACCENT else com.google.android.material.R.attr.colorOutline))
        }
        rippled()
        setOnClickListener { onClick() }
    }

    // ── The chips of the frame (§4.2) ────────────────────────────────────

    /** Heroes, then the location, in one scrolled line; they only open cards. [onProblem] — something is not in the book. */
    fun chips(ctx: Context, book: BookData, scene: Scene, unit: SceneUnit?, portrait: LoadPortrait, onHero: (String) -> Unit, onLocation: (String) -> Unit, onProblem: () -> Unit): View? {
        val place = scene.location?.id?.takeIf { it.isNotEmpty() }
        val heroes = book.heroList()
        val ids = EditorLayout.chipHeroIds(unit, scene, heroes)
        if (ids.isEmpty() && place == null) return null
        val line = row(ctx)
        for (id in ids) {
            val hero = HeroModel.findHero(heroes, id)
            val face = hero?.let { HeroPortraitView(ctx, it, 28, portrait) } ?: mark(ctx, "!", warning = true)
            line.addView(chip(ctx, face, hero?.name?.trim()?.ifEmpty { null } ?: id, if (hero == null) ctx.heroStr("quick_missing_hero", id) else null) {
                if (hero == null) onProblem() else onHero(id)
            })
        }
        if (place != null) {
            val location = DraftFields.bookLocations(book)[place]
            line.addView(chip(ctx, if (location == null) mark(ctx, "!", warning = true) else mark(ctx, "◎"), location?.name?.trim()?.ifEmpty { null } ?: place, if (location == null) ctx.heroStr("quick_missing_location", place) else null) {
                if (location == null) onProblem() else onLocation(place)
            })
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            contentDescription = ctx.heroStr("quick_heroes")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(line)
        }
    }

    private fun mark(ctx: Context, text: String, warning: Boolean = false): View =
        label(ctx, text, 12f, bold = true, colorAttr = if (warning) com.google.android.material.R.attr.colorError else ACCENT)

    private fun chip(ctx: Context, face: View, name: String, warning: String?, onClick: () -> Unit): View = row(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = ctx.dp(8) }
        minimumHeight = ctx.dp(40)
        setPadding(ctx.dp(if (face is HeroPortraitView) 5 else 10), ctx.dp(4), ctx.dp(12), ctx.dp(4))
        val line = if (warning != null) com.google.android.material.R.attr.colorError else com.google.android.material.R.attr.colorOutline
        background = GradientDrawable().apply {
            cornerRadius = ctx.dp(20).toFloat()
            setColor(ctx.themed(com.google.android.material.R.attr.colorSurfaceVariant))
            setStroke(ctx.dp(1), ctx.themed(line))
        }
        addView(face)
        addView(label(ctx, name, 14f).apply { setPadding(ctx.dp(6), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ctx.dp(180) })
        contentDescription = warning ?: name
        rippled()
        setOnClickListener { onClick() }
    }
}
