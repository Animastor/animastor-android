package com.example.animastor.ui

import com.example.animastor.repository.BookPage

// ═══════════════════════════════════════════════════════════════
//  Page editor body (VBOOK_V5_API.md §3) — pure, JVM-tested
// ═══════════════════════════════════════════════════════════════
//  PATCH /book/:bookId/pages/:pageId takes `{ fields: { … } }`:
//    text, style, "image.prompt", "audio.text", "audio.voice", audio: null,
//    hold_seconds.
//  Only changed fields are sent (a manual title page edit is preserved
//  unless the user asks for a rebuild). Web twin:
//  frontends/app/src/features/pages/pageFields.ts.
// ═══════════════════════════════════════════════════════════════

/** The page editor form as typed by the user. */
data class PageForm(
    val text: String = "",
    val audioText: String = "",
    val voice: String = "",
    val style: String = "",
    val prompt: String = "",
    /** Empty — the server default (5 s). */
    val holdSeconds: String = "",
    /** «Без озвучки» → `audio: null`. */
    val noAudio: Boolean = false
)

/** «8», not «8.0»: the same text the person types and the web shows. */
private fun holdText(v: Double?): String =
    if (v == null) "" else if (v == Math.floor(v) && Math.abs(v) < 1e9) v.toLong().toString() else v.toString()

/** The form of a page as it came from GET /book. */
fun pageFormOf(page: BookPage): PageForm = PageForm(
    text = page.text.orEmpty(),
    audioText = page.audio?.text.orEmpty(),
    voice = page.audio?.voice.orEmpty(),
    style = page.style.orEmpty(),
    prompt = page.image?.prompt.orEmpty(),
    holdSeconds = holdText(page.hold_seconds),
    noAudio = page.audio == null
)

sealed interface PageFieldsResult {
    data class Ok(val fields: Map<String, Any?>) : PageFieldsResult
    data class Invalid(val errors: List<PageFieldError>) : PageFieldsResult
}

/** `field` is the contract field name (`hold_seconds`), `messageKey` an i18n suffix. */
data class PageFieldError(val field: String, val messageKey: String)

/** The largest allowed hold of a page without narration (contract §3). */
const val PAGE_HOLD_MAX_SECONDS = 600.0

/**
 * Typed form → the `fields` object of PATCH /pages/:pageId. `original` is the
 * page as it came from GET /book; unchanged values are not sent, so a save
 * never makes elements stale for nothing.
 */
fun buildPageFields(form: PageForm, original: BookPage): PageFieldsResult {
    val errors = mutableListOf<PageFieldError>()
    val fields = linkedMapOf<String, Any?>()

    if (form.text != (original.text ?: "")) fields["text"] = form.text
    if (form.style != (original.style ?: "")) fields["style"] = form.style
    if (form.prompt != (original.image?.prompt ?: "")) fields["image.prompt"] = form.prompt

    if (form.noAudio) {
        if (original.audio != null) fields["audio"] = null
    } else {
        val audioText = form.audioText
        // «Без озвучки» switched off: the narration text brings the audio back.
        if (original.audio == null || audioText != (original.audio.text ?: "")) fields["audio.text"] = audioText
        if (form.voice != (original.audio?.voice ?: "")) fields["audio.voice"] = form.voice
    }

    val hold = form.holdSeconds.trim()
    val originalHold = original.hold_seconds
    if (hold.isEmpty()) {
        if (originalHold != null) fields["hold_seconds"] = null
    } else {
        val value = hold.replace(',', '.').toDoubleOrNull()
        if (value == null || value <= 0.0 || value > PAGE_HOLD_MAX_SECONDS) {
            errors += PageFieldError("hold_seconds", "page_hold_invalid")
        } else if (originalHold == null || value != originalHold) {
            fields["hold_seconds"] = value
        }
    }

    return if (errors.isNotEmpty()) PageFieldsResult.Invalid(errors) else PageFieldsResult.Ok(fields)
}

/** A page is editable only if the server actually sent it in GET /book. */
fun pageEditorAvailable(page: BookPage?): Boolean = page != null && page.page_id.isNotBlank()

/** `title` is required by POST /cover (400 title_required). */
fun coverTitleMissing(title: String): Boolean = title.trim().isEmpty()
