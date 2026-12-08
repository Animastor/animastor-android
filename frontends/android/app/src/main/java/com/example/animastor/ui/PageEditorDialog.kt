package com.example.animastor.ui

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.example.animastor.R
import com.example.animastor.repository.BookPage
import com.example.animastor.repository.PatchPageResponse
import com.example.animastor.repository.Repository
import kotlinx.coroutines.launch

/**
 * The page panel (VBOOK_V5_API.md §3, web `PageEditor.tsx`): the text on the
 * picture, the narration text / voice, the style, the image prompt and the
 * duration of a page without narration. Saves PATCH /book/:id/pages/:pageId
 * with only the changed fields and reports how many elements became stale.
 */
object PageEditorDialog {

    fun show(
        context: Context,
        lifecycleOwner: androidx.lifecycle.LifecycleOwner,
        repository: Repository,
        bookId: String,
        page: BookPage,
        onSaved: (PatchPageResponse) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val scroll = ScrollView(context)
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(8), px(20), px(8))
        }
        scroll.addView(form)

        fun field(label: String, value: String, multiline: Boolean = false, numeric: Boolean = false): EditText {
            form.addView(TextView(context).apply {
                text = label
                setPadding(0, px(10), 0, px(2))
                textSize = 12f
                setTextColor(context.getColor(com.google.android.material.R.color.material_on_surface_emphasis_medium))
            })
            val et = EditText(context).apply {
                setText(value)
                textSize = 14f
                if (multiline) {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    minLines = 3
                    maxLines = 8
                } else if (numeric) {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                }
            }
            form.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return et
        }

        val textEt = field(context.getString(R.string.page_field_text), page.text ?: "", multiline = true)
        val audioTextEt = field(context.getString(R.string.page_field_audio_text), page.audio?.text ?: "", multiline = true)
        val voiceEt = field(context.getString(R.string.page_field_voice), page.audio?.voice ?: "")
        val styleEt = field(context.getString(R.string.page_field_style), page.style ?: "")
        val promptEt = field(context.getString(R.string.page_field_prompt), page.image?.prompt ?: "", multiline = true)
        val holdEt = field(context.getString(R.string.page_field_hold), page.hold_seconds?.toString() ?: "", numeric = true)
        form.addView(TextView(context).apply {
            text = context.getString(R.string.page_hold_hint)
            textSize = 11f
            setPadding(0, px(2), 0, 0)
        })
        val noAudioCb = CheckBox(context).apply {
            text = context.getString(R.string.page_no_audio)
            isChecked = page.audio == null
        }
        form.addView(noAudioCb)

        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.page_editor_title)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.edit_save, null)
            .create()
        dialog.show()
        // Save is manual: validation errors keep the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val formValues = PageForm(
                text = textEt.text?.toString() ?: "",
                audioText = audioTextEt.text?.toString() ?: "",
                voice = voiceEt.text?.toString() ?: "",
                style = styleEt.text?.toString() ?: "",
                prompt = promptEt.text?.toString() ?: "",
                holdSeconds = holdEt.text?.toString() ?: "",
                noAudio = noAudioCb.isChecked
            )
            when (val res = buildPageFields(formValues, page)) {
                is PageFieldsResult.Invalid -> {
                    val e = res.errors.first()
                    val msg = if (e.messageKey == "page_hold_invalid") context.getString(R.string.page_hold_invalid)
                    else context.getString(R.string.page_invalid_field, e.field, e.messageKey)
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
                is PageFieldsResult.Ok -> {
                    if (res.fields.isEmpty()) {
                        dialog.dismiss()
                        return@setOnClickListener
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    lifecycleOwner.lifecycleScope.launch {
                        try {
                            val response = repository.patchPage(bookId, page.page_id, res.fields)
                            Toast.makeText(
                                context,
                                if (response.dirty_scenes > 0) context.getString(R.string.page_saved_dirty, response.dirty_scenes)
                                else context.getString(R.string.edit_saved),
                                Toast.LENGTH_LONG
                            ).show()
                            dialog.dismiss()
                            onSaved(response)
                        } catch (e: Exception) {
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                            Toast.makeText(context, e.message ?: e.javaClass.simpleName, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }
}
