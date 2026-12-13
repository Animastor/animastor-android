package com.example.animastor.ui.editor

import android.annotation.SuppressLint
import android.content.Context
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.example.animastor.repository.HeroApiError
import com.example.animastor.ui.AppDialogs
import com.example.animastor.ui.heroes.HeroCardLogic
import com.example.animastor.ui.heroes.banner
import com.example.animastor.ui.heroes.button
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.hint
import com.example.animastor.ui.heroes.label
import com.example.animastor.ui.heroes.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * «Текст озвучки правился вручную…» (EDITOR_LAYOUT_V2.md §6.6): the server keeps
 * a manual audio.full_text when the units change; here it says that the texts
 * differ and offers to rebuild — only by this command. Shown by the caller when
 * `scene.full_text_in_sync == false`. Web twin: FullTextNotice.tsx.
 */
@SuppressLint("ViewConstructor")
internal class FullTextNotice(
    ctx: Context, private val editor: EditorViewModel, chapterId: String, sceneId: String,
    private val scope: CoroutineScope,
    private val rebuild: suspend () -> Unit,
    /** The voice text was rebuilt: read the book again. */
    private val onChanged: () -> Unit,
) : LinearLayout(ctx) {
    init {
        orientation = VERTICAL
        addView(banner(ctx, ctx.heroStr("full_text_manual"), "warn"))
        val action = button(ctx, ctx.heroStr("full_text_rebuild")) { ask() }
        val wait = hint(ctx, ctx.heroStr("full_text_save_first"))
        addView(action); addView(wait)
        whileAttached {
            combine(editor.store.state, editor.saver.saving) { s, busy -> DraftFields.hasUnsavedVoiceText(s.entries, chapterId, sceneId) to busy }.collect { (unsaved, busy) ->
                action.isEnabled = !unsaved && !busy
                wait.isVisible = unsaved
            }
        }
    }

    private fun ask() {
        val body = column(context)
        body.addView(label(context, context.heroStr("full_text_rebuild_confirm")))
        val error = label(context, "", 13f, colorAttr = com.google.android.material.R.attr.colorError).apply { isVisible = false }
        body.addView(error)
        var busy = false
        AppDialogs.action(
            ctx = context, title = context.heroStr("full_text_rebuild"), content = body,
            cancelText = context.heroStr("dialog_cancel"), actionText = context.heroStr("full_text_rebuild"),
        ) { dialog ->
            if (busy) return@action
            busy = true
            scope.launch {
                try {
                    rebuild()
                    editor.store.markBookStale() // the re-read may fail: the next save reads the book first
                    dialog.dismiss()
                    onChanged()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error.text = if ((e as? HeroApiError)?.let { it.code ?: it.error } == "no_unit_text") context.heroStr("full_text_no_unit_text") else context.uiText(HeroCardLogic.errorText(e))
                    error.isVisible = true
                } finally { busy = false }
            }
        }.show()
    }
}
