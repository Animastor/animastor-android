package com.example.animastor.ui.editor

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.SceneLooks
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.hint
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.flow.combine

// Scene tab — «passport in this scene» blocks (VBOOK_FORMAT_V4.md §4a.4).
// Every field is a draft key `look_patch.<hero>.<field>`; besides the draft
// there is only the order of the blocks and the hero id being typed. While the
// id is not valid the values stand under a `?n` id: they stay in the draft, and
// Save asks for the hero. Web twin: features/editor/SceneLookPatch.tsx.

data class LookRow(val id: String, val text: String)

/** The blocks of one scene — pure, JVM-tested. [rows] survives the screen (EditorViewModel.lookRows). */
class LookPatchRows(private val store: DraftStore, private val target: String, private val rows: MutableMap<String, List<LookRow>>) {
    private fun rowOf(id: String) = LookRow(id, if (id.startsWith(SceneLooks.NO_HERO_PREFIX)) "" else id)

    fun valueOf(id: String, field: String): String = store.fieldValue(target, DraftFields.lookPatchKey(id, field))

    private fun put(id: String, field: String, value: String) = store.setField(target, DraftFields.lookPatchKey(id, field), value)

    private fun filled(id: String) = SceneLooks.LOOK_PATCH_FIELDS.any { valueOf(id, it).isNotBlank() }
    private fun used(r: LookRow) = !r.id.startsWith(SceneLooks.NO_HERO_PREFIX) && filled(r.id)

    /** How many heroes take part in the scene (null — unknown). */
    fun limit(): Int? = store.fieldValue(target, "participants").split(",").count { it.isNotBlank() }.takeIf { it > 0 }

    private fun freeId(shown: List<LookRow>): String =
        generateSequence(1) { it + 1 }.map { "${SceneLooks.NO_HERO_PREFIX}$it" }.first { id -> shown.none { it.id == id } }

    /** The blocks on screen: the known ones and one free block while there are heroes left for it. */
    fun shown(): List<LookRow> {
        val kept = rows[target].orEmpty()
        val known = linkedSetOf<String>()
        store.book.value?.let { DraftFields.serverFields(it, target) }.orEmpty().keys.mapNotNullTo(known) { DraftFields.parseLookPatchKey(it)?.heroId }
        store.entries[target].orEmpty().keys.mapNotNullTo(known) { DraftFields.parseLookPatchKey(it)?.heroId }
        val out = (kept + known.filter { id -> kept.none { it.id == id } && filled(id) }.map(::rowOf)).toMutableList()
        val last = out.lastOrNull()
        val limit = limit()
        if (last == null || (used(last) && (limit == null || out.count(::used) < limit))) out += rowOf(freeId(out))
        return out
    }

    fun setValue(index: Int, field: String, value: String) {
        val now = shown()
        rows[target] = now
        put(now[index].id, field, value)
    }

    /** The hero id of a block was typed: a valid free id takes the values of the block along. */
    fun rename(index: Int, text: String) {
        val now = shown()
        val was = now[index].id
        val id = text.trim()
        val valid = HeroModel.HERO_ID_RE.matches(id) && now.withIndex().none { (j, r) -> j != index && r.id == id }
        val next = if (valid) id else if (was.startsWith(SceneLooks.NO_HERO_PREFIX)) was else freeId(now)
        // Before the values move: every change of the draft redraws the blocks.
        rows[target] = now.mapIndexed { j, r -> if (j == index) LookRow(next, text) else r }
        if (next != was) for (f in SceneLooks.LOOK_PATCH_FIELDS) {
            val v = valueOf(was, f)
            put(was, f, "")
            put(next, f, v)
        }
    }
}

internal class SceneLookPatchView(ctx: Context, private val editor: EditorViewModel, private val target: String) : LinearLayout(ctx) {
    private val rows = LookPatchRows(editor.store, target, editor.lookRows)
    private val limitHint = hint(ctx, "")
    private val blocks = mutableListOf<Block>()

    private inner class Block(private val index: Int) {
        private var boundId: String? = null
        private val inputs = mutableMapOf<String, TextInputEditText>()
        private val notes = mutableMapOf<String, FrameLayout>()
        val card = MaterialCardView(context).apply {
            layoutParams = MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also { it.setMargins(0, 0, 0, 6) }
            radius = 12f
            cardElevation = 1f
            setContentPadding(12, 8, 12, 8)
        }

        init {
            val body = column(context)
            body.addView(input(context.heroStr("field_character_id"), multiline = false).also { (_, et) ->
                et.tag = "look-id|$target|$index"
                et.bindText(editor.store, { rows.shown().getOrNull(index)?.text.orEmpty() }, { rows.rename(index, it) })
            }.first)
            val labels = draftLabels(context)
            for (f in SceneLooks.LOOK_PATCH_FIELDS) {
                val name = labels.fieldLabel(target, DraftFields.lookPatchKey(SceneLooks.NO_HERO_PREFIX, f))
                val (view, et) = input(name, multiline = true)
                et.bindText(editor.store, { rows.shown().getOrNull(index)?.let { rows.valueOf(it.id, f) }.orEmpty() }, { rows.setValue(index, f, it) })
                inputs[f] = et
                body.addView(view)
                notes[f] = FrameLayout(context).also { body.addView(it) }
            }
            card.addView(body)
        }

        /** The inputs follow the row by themselves; the place and the conflict belong to the hero id. */
        fun bind(id: String) {
            if (id == boundId) return
            boundId = id
            for (f in SceneLooks.LOOK_PATCH_FIELDS) {
                val key = DraftFields.lookPatchKey(id, f)
                inputs[f]?.tag = DraftStore.placeOf(target, key)
                notes[f]?.let { it.removeAllViews(); it.addView(ConflictNote(context, editor, target, key, inForm = true)) }
            }
        }
    }

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(limitHint)
        sync()
        whileAttached { combine(editor.store.state, editor.store.book) { _, _ -> }.collect { sync() } }
    }

    private fun sync() {
        if (editor.store.book.value == null) return
        val limit = rows.limit()
        limitHint.visibility = if (limit == null) GONE else VISIBLE
        if (limit != null) limitHint.text = context.heroStr("overrides_limit_hint", limit)
        val shown = rows.shown()
        while (blocks.size > shown.size) removeView(blocks.removeAt(blocks.size - 1).card)
        while (blocks.size < shown.size) Block(blocks.size).also { blocks += it; addView(it.card) }
        shown.forEachIndexed { i, r -> blocks[i].bind(r.id) }
    }

    private fun input(name: String, multiline: Boolean): Pair<TextInputLayout, TextInputEditText> {
        val til = TextInputLayout(context).apply {
            hint = name
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also { it.bottomMargin = context.dp(6) }
        }
        val et = TextInputEditText(context).apply {
            textSize = 14f
            if (multiline) { minLines = 2; gravity = Gravity.TOP or Gravity.START } else isSingleLine = true
            setPadding(12, 10, 12, 10)
        }
        til.addView(et)
        return til to et
    }
}
