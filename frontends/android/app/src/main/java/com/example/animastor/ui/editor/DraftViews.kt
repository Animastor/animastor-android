package com.example.animastor.ui.editor

import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import com.example.animastor.R
import com.example.animastor.ui.AppDialogs
import com.example.animastor.ui.heroes.UiText
import com.example.animastor.ui.heroes.banner
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.hint
import com.example.animastor.ui.heroes.label
import com.example.animastor.ui.heroes.row
import com.example.animastor.ui.heroes.textButton
import com.example.animastor.ui.heroes.uiText
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// ═══════════════════════════════════════════════════════════════
//  What the person sees of the editor draft (EDITOR_LAYOUT_V2.md §6.3–§6.5)
// ═══════════════════════════════════════════════════════════════
//   - bindDraft — an input that shows and edits one field of the draft;
//   - DraftStatusView — the sign of the state: saved / unsaved edits / saving /
//     error, each of its own shape; a tap opens the list target → field with a
//     jump (П4), and «Повторить» after an error;
//   - ConflictNote — «на сервере другое значение» with the choice, or why the
//     field was held back, at the field;
//   - SaveResultView — what was not saved and why;
//   - LeaveBookDialog — the question before another book opens.
//  Every view follows the draft by itself while it is on screen, so nobody
//  copies values. Web twin: features/editor/DraftControls.tsx.
// ═══════════════════════════════════════════════════════════════

enum class DraftSign { SAVED, DIRTY, BUSY, ERROR }

internal fun draftSign(count: Int, saving: Boolean, report: SaveReport?): DraftSign = when {
    saving -> DraftSign.BUSY
    count == 0 -> DraftSign.SAVED
    report != null && !report.isClean -> DraftSign.ERROR
    else -> DraftSign.DIRTY
}

typealias OpenPlace = (key: String, field: String) -> Unit

/** Run [block] while the view is attached to a window. */
internal fun View.whileAttached(block: suspend CoroutineScope.() -> Unit) {
    var job: Job? = null
    fun start() { job?.cancel(); job = CoroutineScope(Dispatchers.Main.immediate).launch(block = block) }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = start()
        override fun onViewDetachedFromWindow(v: View) { job?.cancel(); job = null }
    })
    if (isAttachedToWindow) start()
}

/** An input of one draft field: it shows the draft (or the server value under it) and writes only there. */
internal fun EditText.bindDraft(store: DraftStore, key: String, field: String, maxLength: Int? = null) {
    tag = DraftStore.placeOf(key, field)
    bindText(store, { store.fieldValue(key, field) }, { store.setField(key, field, it) }, maxLength)
}

/** [shown] follows the draft; [edit] gets only what the person typed. */
internal fun EditText.bindText(store: DraftStore, shown: () -> String, edit: (String) -> Unit, maxLength: Int? = null) {
    var applying = false
    fun sync() {
        if (store.book.value == null) return // the book is being switched
        val value = shown()
        if (text?.toString() == value) return
        applying = true
        val at = selectionStart
        setText(value)
        setSelection(at.coerceIn(0, length()))
        applying = false
    }
    if (maxLength != null) {
        // A stored text over the limit is shown whole; only typing is limited.
        val limit = InputFilter.LengthFilter(maxLength)
        filters = arrayOf(InputFilter { s, a, b, d, c, e -> if (applying) null else limit.filter(s, a, b, d, c, e) })
    }
    sync()
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { if (!applying && store.book.value != null) edit(s?.toString().orEmpty()) }
    })
    setOnFocusChangeListener { v, on -> if (on) store.fieldEntered(v) { v.tag as? String } else store.fieldLeft(v) }
    // A view that goes away with its window does not always report the focus.
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}
        override fun onViewDetachedFromWindow(v: View) = store.fieldLeft(v)
    })
    whileAttached { combine(store.state, store.book) { _, _ -> }.collect { sync() } }
}

/** A switch of one draft flag; [onShown] — on every state it shows. */
internal fun CompoundButton.bindDraftFlag(store: DraftStore, key: String, field: String, onShown: (Boolean) -> Unit) {
    tag = DraftStore.placeOf(key, field)
    fun sync() {
        if (store.book.value == null) return
        val on = store.fieldValue(key, field) == "1"
        if (isChecked != on) isChecked = on
        onShown(on)
    }
    sync()
    setOnCheckedChangeListener { _, on ->
        if (store.book.value == null || on == (store.fieldValue(key, field) == "1")) return@setOnCheckedChangeListener
        store.setField(key, field, DraftFields.flag(on))
        store.onFieldLeft() // a switch is complete at once
    }
    whileAttached { combine(store.state, store.book) { _, _ -> }.collect { sync() } }
}

/** Focus the input of a draft place inside [root] and bring it on screen; false — it is not there. */
internal fun focusPlace(root: View, place: String): Boolean {
    val view = root.findViewWithTag<View>(place) ?: return false
    view.post {
        view.requestFocus()
        (view as? EditText)?.let { it.setSelection(it.length()) }
        view.requestRectangleOnScreen(android.graphics.Rect(0, 0, view.width, view.height), false)
    }
    return true
}

/** Rebuild the content of [root] without taking the cursor away from the person. */
internal fun keepFocus(root: View, rebuild: () -> Unit) {
    val focused = root.findFocus() as? EditText
    val place = focused?.tag as? String
    val from = focused?.selectionStart ?: 0
    val to = focused?.selectionEnd ?: 0
    rebuild()
    if (place == null) return
    val next = root.findViewWithTag<View>(place) as? EditText ?: return
    next.requestFocus()
    next.setSelection(from.coerceIn(0, next.length()), to.coerceIn(0, next.length()))
}

/** Why the field was held back by the last save — null while there is nothing to fix. */
internal fun EditorViewModel.issueOf(key: String, field: String): DraftIssue? =
    if (store.entryOf(key, field) == null) null else saver.report.value?.issues?.firstOrNull { it.key == key && it.field == field }

internal fun draftLabels(ctx: Context): DraftLabels = DraftLabels { ctx.heroStr(it) }

/**
 * The choice of §6.3 for one field, or for a target changed elsewhere ([field] == null).
 * [inForm] — at a field of a form without a note of its own for the target: the first
 * edited field asks about the whole target ([DraftStore.asksForTarget]).
 */
internal class ConflictNote(
    ctx: Context, private val editor: EditorViewModel, private val key: String, private val field: String? = null, private val inForm: Boolean = false,
) : LinearLayout(ctx) {
    private data class Shown(val conflict: Boolean, val whole: Boolean, val server: String?, val issue: UiText?)

    private fun now(): Shown {
        val server = field?.let { editor.store.entryOf(key, it)?.server }
        val whole = if (field == null) key in editor.store.revConflicts else inForm && editor.store.asksForTarget(key, field)
        val conflict = whole || server != null
        return Shown(conflict, whole, server, field?.let { editor.issueOf(key, it) }?.takeIf { !conflict && !it.whole }?.message)
    }

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        render(now())
        whileAttached { combine(editor.store.state, editor.saver.report) { _, _ -> now() }.distinctUntilChanged().collect { render(it) } }
    }

    private fun render(s: Shown) {
        removeAllViews()
        isVisible = s.conflict || s.issue != null
        s.issue?.let { addView(banner(context, context.uiText(it), "error")) }
        if (!s.conflict) return
        val text = context.heroStr(if (s.whole) DraftFields.revConflictText(key) else "draft_conflict")
        val shown = when {
            s.server == null || field in DraftFields.FLAG_FIELDS -> ""
            s.server.isBlank() -> " " + context.heroStr("draft_conflict_empty")
            else -> " «" + (if (s.server.length > 200) s.server.take(200) + "…" else s.server) + "»"
        }
        addView(banner(context, text + shown, "warn"))
        val asked = field.takeUnless { s.whole }
        val actions = row(context)
        actions.addView(textButton(context, context.heroStr("draft_take_server")) { editor.store.takeServer(key, asked); editor.saver.autosave() })
        actions.addView(textButton(context, context.heroStr("draft_keep_mine")) {
            editor.store.keepMine(key, asked)
            // «Повтор со свежим if_rev» — the refused request is sent again at once.
            if (asked == null) editor.saver.start(key) else editor.saver.autosave()
        })
        addView(actions)
    }
}

/** The state of the draft (§6.4); a tap on unsaved edits opens their list. */
internal class DraftStatusView(ctx: Context, private val editor: EditorViewModel, private val onOpen: OpenPlace) : FrameLayout(ctx) {
    private val sign = ImageButton(ctx).apply {
        layoutParams = LayoutParams(ctx.dp(44), ctx.dp(44))
        setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(0)
        rippled()
        setOnClickListener { openList() }
    }
    private var list: AlertDialog? = null

    init {
        layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        addView(sign)
        render()
        val (store, saver) = editor.store to editor.saver
        whileAttached {
            try {
                combine(store.state, saver.saving, saver.report) { _, _, _ -> }.collect { render() }
            } finally {
                list?.dismiss()
            }
        }
    }

    private fun render() {
        val count = editor.store.count
        val unsaved = context.heroStr("draft_unsaved", count)
        val muted = com.google.android.material.R.attr.colorOnSurfaceVariant
        val (icon, text, color) = when (draftSign(count, editor.saver.saving.value, editor.saver.report.value)) {
            DraftSign.BUSY -> Triple(R.drawable.ic_draft_busy, context.heroStr("edit_saving"), muted)
            DraftSign.SAVED -> Triple(R.drawable.ic_draft_saved, context.heroStr("edit_saved"), muted)
            DraftSign.ERROR -> Triple(R.drawable.ic_draft_error, "${context.heroStr("draft_state_error")} · $unsaved", com.google.android.material.R.attr.colorError)
            DraftSign.DIRTY -> Triple(R.drawable.ic_edit, unsaved, com.google.android.material.R.attr.colorSecondary)
        }
        sign.setImageResource(icon)
        sign.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(context, color, 0xFF808080.toInt()))
        sign.contentDescription = text
        TooltipCompat.setTooltipText(sign, text)
        sign.isEnabled = count > 0
        if (count == 0) list?.dismiss()
    }

    private fun openList() {
        if (list != null || editor.store.count == 0) return
        val body = column(context).apply { setPadding(context.dp(20), context.dp(4), context.dp(20), context.dp(4)) }
        val dialog = AlertDialog.Builder(context)
            .setTitle(context.heroStr("draft_unsaved", editor.store.count))
            .setView(ScrollView(context).apply { addView(body) })
            .setNegativeButton(context.heroStr("edit_close"), null)
            .setPositiveButton(context.heroStr("task_retry"), null)
            .create()
        fun syncRetry() {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                isVisible = editor.saver.report.value?.isClean == false
                isEnabled = !editor.saver.saving.value
            }
        }
        fun fill() {
            dialog.setTitle(context.heroStr("draft_unsaved", editor.store.count))
            body.removeAllViews()
            body.addView(SaveResultView(context, editor))
            val labels = draftLabels(context)
            val book = editor.store.book.value
            for ((key, fields) in editor.store.entries) {
                val gone = editor.store.isGone(key)
                body.addView(label(context, labels.targetLabel(book, key), 14f, bold = true).apply { setPadding(0, context.dp(10), 0, 0) })
                if (gone) {
                    body.addView(banner(context, context.heroStr("draft_gone"), "warn"))
                    body.addView(textButton(context, context.heroStr("draft_drop"), danger = true) { editor.store.takeServer(key); editor.saver.autosave() }.wrapped())
                }
                body.addView(ConflictNote(context, editor, key))
                for (field in fields.keys) {
                    body.addView(textButton(context, labels.fieldLabel(key, field)) { dialog.dismiss(); onOpen(key, field) }.wrapped().apply { isEnabled = !gone })
                    body.addView(ConflictNote(context, editor, key, field))
                }
            }
        }
        fill()
        body.whileAttached { combine(editor.store.state, editor.store.book) { s, b -> s.entries.mapValues { it.value.keys } to b }.distinctUntilChanged().collect { fill() } }
        dialog.setOnDismissListener { if (list === dialog) list = null }
        list = dialog
        dialog.show()
        // Not through the builder: the list stays open while it is saved again.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { editor.saver.start() }
        syncRetry()
        body.whileAttached { combine(editor.saver.saving, editor.saver.report) { _, _ -> }.collect { syncRetry() } }
    }
}

/** The last save: what has to be fixed, what was refused, what became stale. */
internal class SaveResultView(ctx: Context, private val editor: EditorViewModel, private val onOpen: OpenPlace? = null) : LinearLayout(ctx) {
    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        whileAttached { combine(editor.saver.report, editor.store.state, editor.store.book) { r, s, b -> Triple(r, s.count > 0, b) }.distinctUntilChanged().collect { render() } }
        render()
    }

    private fun headline(r: SaveReport): String = when {
        r.network -> context.heroStr("draft_network", r.saved, r.total)
        r.failures.isNotEmpty() -> context.heroStr("draft_partial", r.saved, r.total)
        else -> context.heroStr("draft_fix_first")
    }

    private fun render() {
        removeAllViews()
        val r = editor.saver.report.value
        val bad = r != null && !r.isClean && editor.store.count > 0
        isVisible = r != null && (bad || r.notices.isNotEmpty())
        if (r == null || !isVisible) return
        val labels = draftLabels(context)
        val book = editor.store.book.value
        if (bad) {
            addView(banner(context, headline(r), "error"))
            r.issues.forEach { i ->
                addView(hint(context, "• ${labels.targetLabel(book, i.key)} · ${labels.fieldLabel(i.key, i.field)}: ${context.uiText(i.message)}").apply {
                    if (onOpen != null) {
                        setPadding(0, context.dp(6), 0, context.dp(6))
                        setOnClickListener { onOpen.invoke(i.key, i.field) }
                    }
                })
            }
            r.failures.forEach { addView(hint(context, "• ${labels.targetLabel(book, it.key)}: ${context.uiText(it.message)}")) }
        }
        r.notices.distinct().forEach { addView(banner(context, context.uiText(it), "info")) }
    }
}

/** [SaveResultView] over the fields of a screen: a long list scrolls instead of pushing them out. */
internal fun saveResultPanel(ctx: Context, editor: EditorViewModel, onOpen: OpenPlace): View = object : ScrollView(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val quarter = resources.displayMetrics.heightPixels / 4
        val room = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) quarter else minOf(quarter, MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST))
    }
}.apply { addView(SaveResultView(ctx, editor, onOpen)) }

/** «Сохранить / Не сохранять / Отмена» before another book opens (§6.5). */
internal object LeaveBookDialog {
    /** Shows the question until it is answered or the caller is cancelled (a rotation: the next activity asks again). */
    suspend fun ask(ctx: Context, editor: EditorViewModel) {
        val body = column(ctx)
        val message = label(ctx, ctx.heroStr("draft_leave_text", editor.store.count), 14f)
        body.addView(message)
        body.addView(SaveResultView(ctx, editor))
        val dialog = AppDialogs.action(
            ctx = ctx,
            title = ctx.heroStr("draft_leave_title"),
            content = body,
            cancelText = ctx.heroStr("dialog_cancel"),
            actionText = ctx.heroStr("edit_save"),
            secondaryText = ctx.heroStr("draft_discard"),
            onSecondary = { editor.discardAndLeave() },
        ) { editor.saveAndLeave() }
        var closing = false
        dialog.setOnDismissListener { if (!closing) editor.answerLeave(false) }
        try {
            dialog.show()
            val buttons = listOf(R.id.dialogCancelButton, R.id.dialogSecondaryButton, R.id.dialogActionButton).mapNotNull { dialog.findViewById<MaterialButton>(it) }
            val save = dialog.findViewById<MaterialButton>(R.id.dialogActionButton)
            combine(editor.saver.saving, editor.store.state) { busy, s -> busy to s.count }.collect { (busy, count) ->
                dialog.setCancelable(!busy)
                buttons.forEach { it.isEnabled = !busy }
                save?.text = ctx.heroStr(if (busy) "edit_saving" else "edit_save")
                // The save of the field that was just left has ended: nothing to ask about.
                if (count > 0) message.text = ctx.heroStr("draft_leave_text", count) else if (!busy) editor.answerLeave(true)
            }
        } finally {
            closing = true
            dialog.dismiss()
        }
    }
}
