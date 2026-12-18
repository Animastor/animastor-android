package com.example.animastor.ui.heroes

import android.app.Dialog
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import com.example.animastor.R
import com.example.animastor.repository.BehaviourGlobals
import com.example.animastor.repository.Hero
import com.example.animastor.repository.HeroDraft
import com.example.animastor.repository.HeroIssue
import com.example.animastor.repository.HeroLook
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.ImageCandidate
import com.example.animastor.repository.ImageCandidatesResponse
import com.example.animastor.repository.LookChapter
import com.example.animastor.repository.VoiceCandidate
import com.example.animastor.repository.refFileName
import com.example.animastor.repository.toLookChapter
import com.example.animastor.repository.toLookScene
import com.example.animastor.ui.editor.ConflictNote
import com.example.animastor.ui.editor.DraftFields
import com.example.animastor.ui.editor.DraftStatusView
import com.example.animastor.ui.editor.DraftStore
import com.example.animastor.ui.editor.EditorViewModel
import com.example.animastor.ui.editor.OpenPlace
import com.example.animastor.ui.editor.Targets
import com.example.animastor.ui.editor.bindDraft
import com.example.animastor.ui.editor.LazyRedraw
import com.example.animastor.ui.editor.OpenScreen
import com.example.animastor.ui.editor.followKeyboard
import com.example.animastor.ui.editor.focusPlace
import com.example.animastor.ui.editor.keepFocus
import com.example.animastor.ui.editor.saveResultPanel
import com.example.animastor.ui.editor.whileAttached
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ======================================================
// Hero card — the RPG-style sheet of one hero (HERO_CARD.md §3–§6)
// ======================================================
// Web twin: features/heroes/HeroCard.tsx + HeroLooks.tsx. Full-screen dialog
// over the editor:
//   identity (name, role, aliases, notes) · appearance · looks · voice
//   (timbre, manner, reference + candidates) · habits (profile + rules)
//   · reference images · delete.
// Text fields edit the one draft of the editor (EDITOR_LAYOUT_V2.md §6): the
// card has no save of its own, it is saved with the editor's draft (решение П3).
// Rule switches, pins, uploads, looks are immediate actions. The only
// generation commands are «Create candidates» and «Upload your own», and
// their client_action is built inside the click listener.

class HeroCardDialog(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val controller: HeroCardController,
    private val editor: EditorViewModel,
    /** A field of the «Не сохранено» list. */
    private val onOpenPlace: OpenPlace,
    private val data: () -> Data,
    private val onNavigate: (chapterId: String, sceneId: String?) -> Unit,
    /** A portrait/outfit series was created: its orchestration command_id (nav-icon pulse). */
    private val onSeriesStarted: (String) -> Unit = {},
    /** Ask the host fragment for a file; the callback gets (uri, name, mime) or nothing. */
    private val pickFile: (mime: String, cb: (Uri) -> Unit) -> Unit,
    private val readUri: (Uri) -> Triple<String, String, ByteArray>?,
    private val onClosed: () -> Unit,
) : OpenScreen {
    /** The current book data the card needs (re-read after every action). */
    data class Data(
        val heroes: List<Hero>,
        val issues: List<HeroIssue>,
        val chapters: List<LookChapter>,
        val globals: BehaviourGlobals?,
    )

    private val dialog = Dialog(ctx, android.R.style.Theme_DeviceDefault_DayNight)
    private val content = column(ctx)
    private val messages = column(ctx)
    private val voiceBox = column(ctx)
    private val target = Targets.hero(controller.hero.id)
    /** What [render] has drawn of the draft besides the texts: the open blocks. */
    private var drawnBlocks: Any? = null
    private var drawnTimbreDirty = false
    private var pollJob: Job? = null
    private var imagePollJob: Job? = null
    private var player: MediaPlayer? = null
    private var zoomDialog: Dialog? = null
    /** The look whose portrait / candidates are shown (IMAGE_REFERENCES.md, stage 4). */
    private var selectedLook = HeroModel.BASE_LOOK
    private val imageBox = column(ctx)
    /** «Проверьте приметы» and «Одежда» (HERO_CARD.md §6 «Реф облика A»). */
    private val marksBox = column(ctx)
    private val outfitBox = column(ctx)
    private var stripScroll = 0
    private val refTexts = mutableMapOf<String, String>()
    private var uploadText = ""
    private var showInstruct = false

    val heroId: String get() = controller.hero.id

    fun show() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = column(ctx).apply {
            setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurface, 0))
            setPadding(ctx.dp(12), 0, ctx.dp(12), 0)
            followKeyboard()
        }
        val bar = row(ctx)
        bar.addView(textButton(ctx, "‹ " + ctx.heroStr("back")) { dismiss() })
        bar.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        bar.addView(DraftStatusView(ctx, editor, onOpenPlace))
        root.addView(bar)
        root.addView(saveResultPanel(ctx, editor, onOpenPlace))
        root.addView(ConflictNote(ctx, editor, target))
        root.addView(ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(column(ctx).apply { addView(messages); addView(content) })
        })
        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) { dismiss(); true } else false
        }
        dialog.setOnDismissListener { stopPolling(); releasePlayer(); onClosed() }
        render()
        root.whileAttached { editor.store.state.collect { followDraft() } }
        dialog.show()
        // Opening the card only READS the candidate list (HERO_CARD.md §6).
        scope.launch {
            controller.loadCandidates(); controller.loadAffected(); controller.loadImageCandidates(selectedLook)
            renderVoice(); renderImages(); renderMessages(); maybePoll()
            controller.loadOutfit(selectedLook); renderOutfit()
        }
    }

    override fun dismiss() { zoomDialog?.dismiss(); if (dialog.isShowing) dialog.dismiss() }

    /** Full-size picture over the card: X, a tap outside, Esc and Android Back close it. */
    private fun showHeroZoom(load: suspend () -> ByteArray, label: String) {
        val d = Dialog(ctx, android.R.style.Theme_DeviceDefault_DayNight)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setContentView(R.layout.dialog_edit_zoom)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val img = d.findViewById<ImageView>(R.id.zoomImage)
        val fallback = d.findViewById<View>(R.id.zoomFallback)
        d.findViewById<TextView>(R.id.zoomLabel)?.text = label
        d.findViewById<View>(R.id.zoomBackdrop)?.setOnClickListener { d.dismiss() }
        d.findViewById<View>(R.id.zoomClose)?.setOnClickListener { d.dismiss() }
        img?.setOnClickListener { /* consume — a tap on the picture does not close it */ }
        d.setOnKeyListener { _, keyCode, event ->
            if ((keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) && event.action == KeyEvent.ACTION_UP) {
                d.dismiss(); true
            } else false
        }
        d.setOnDismissListener { if (zoomDialog === d) zoomDialog = null }
        zoomDialog?.dismiss()
        zoomDialog = d
        d.show()
        scope.launch {
            try {
                val bytes = load()
                val bmp = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                if (!d.isShowing) return@launch
                if (bmp != null) {
                    img?.setImageBitmap(bmp)
                    img?.visibility = View.VISIBLE
                    fallback?.visibility = View.GONE
                } else {
                    img?.visibility = View.GONE
                    fallback?.visibility = View.VISIBLE
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                if (d.isShowing) { img?.visibility = View.GONE; fallback?.visibility = View.VISIBLE }
            }
        }
    }

    /** Bring a draft field of this hero on screen. */
    override fun focusField(key: String, field: String): Boolean = focusPlace(content, DraftStore.placeOf(key, field))

    /** Fresh GET /book data arrived: the hero is re-read (the draft is not here). */
    override fun refresh() {
        val fresh = HeroModel.findHero(data().heroes, heroId)
        if (fresh == null) { dismiss(); return }
        val revChanged = fresh.rev != controller.hero.rev
        controller.updateHero(fresh)
        redraw.request()
        if (revChanged) scope.launch {
            controller.loadCandidates(); controller.loadAffected(); controller.loadImageCandidates(selectedLook)
            renderVoice(); renderImages(); maybePoll()
            controller.loadOutfit(selectedLook); renderOutfit()
        }
    }

    // ── Rendering ────────────────────────────────────────────────────────

    /** The hero as the form shows it: the server fields with the edits on top. */
    private fun draft(): HeroDraft = DraftFields.fieldsToHero(editor.store.formOf(target, DraftFields.heroToFields(controller.hero)))

    private fun timbreDirty(d: HeroDraft): Boolean = d.timbre != (controller.hero.voice?.timbre ?: "")

    /** The texts follow the draft by themselves; the messages and the blocks are redrawn here (the focus stays). */
    private fun followDraft() {
        val d = draft()
        if (d.hasPassport to d.hasVoice != drawnBlocks) { render(); return }
        renderMessages()
        if (timbreDirty(d) != drawnTimbreDirty) renderVoice()
    }

    /** An input of one field of the hero, with its conflict note. */
    private fun draftField(labelKey: String, name: String, multiline: Boolean = false, hintKey: String? = null): View = column(ctx).apply {
        addView(field(ctx, ctx.heroStr(labelKey), "", multiline, hintKey?.let { ctx.heroStr(it) }, bind = { bindDraft(editor.store, target, name) }))
        addView(ConflictNote(ctx, editor, target, name))
    }

    /** «Добавить / Убрать блок» — a flag of the draft. */
    private fun blockToggle(name: String, on: Boolean, addKey: String): View =
        textButton(ctx, ctx.heroStr(if (on) "hero_block_remove" else addKey), danger = on) { editor.store.setField(target, name, DraftFields.flag(!on)) }
            .apply { tag = DraftStore.placeOf(target, name) }

    private val redraw = LazyRedraw(content) { render() }

    private fun render() = keepFocus(content) { build() }

    private fun build() {
        content.removeAllViews()
        renderMessages()
        val hero = controller.hero
        val d = draft()
        drawnBlocks = d.hasPassport to d.hasVoice
        val narrator = HeroModel.isNarrator(hero)
        val kind = HeroModel.heroKind(hero)

        // Identity
        val title = d.name.trim().ifEmpty { if (narrator) ctx.heroStr("hero_kind_narrator") else hero.id }
        content.addView(label(ctx, title, 20f, bold = true))
        val chips = row(ctx).apply { setPadding(0, ctx.dp(2), 0, ctx.dp(8)) }
        chips.addView(chip(ctx, ctx.heroStr(kind.key), on = true))
        if (d.role.isNotBlank() && !narrator) chips.addView(chip(ctx, d.role.trim()))
        chips.addView(chip(ctx, hero.id))
        content.addView(chips)
        content.addView(draftField("hero_field_name", "name"))
        if (!narrator) {
            content.addView(draftField("hero_field_role", "role"))
            content.addView(draftField("hero_field_aliases", "aliases", multiline = true, hintKey = "hero_field_aliases_hint"))
        }
        content.addView(draftField("hero_field_notes", "notes", multiline = true, hintKey = "hero_field_notes_hint"))

        // Appearance
        if (!narrator) {
            val toggle = blockToggle("hasPassport", d.hasPassport, "hero_passport_add")
            val (sec, body) = section(ctx, ctx.heroStr("hero_section_passport"), toggle)
            if (d.hasPassport) {
                body.addView(draftField("field_appearance", "appearance", multiline = true))
                body.addView(draftField("field_clothes", "clothes", multiline = true))
                body.addView(draftField("field_video_tokens", "videoTokens", hintKey = "hero_field_tokens_hint"))
            } else body.addView(hint(ctx, ctx.heroStr("hero_passport_empty")))
            content.addView(sec)
        }

        // Looks
        if (!narrator && hero.passport != null) content.addView(looksSection(hero))

        // Voice
        val voiceToggle = if (narrator) null else blockToggle("hasVoice", d.hasVoice, "hero_voice_add")
        val (vsec, vbody) = section(ctx, ctx.heroStr("hero_section_voice"), voiceToggle)
        if (d.hasVoice) {
            vbody.addView(draftField("hero_field_timbre", "timbre", multiline = true, hintKey = "hero_field_timbre_hint"))
            val mannerHint = if (HeroModel.referenceStatus(hero.voice) == HeroModel.ReferenceStatus.PINNED) "hero_field_manner_pinned_hint" else "hero_field_manner_hint"
            vbody.addView(draftField("hero_field_manner", "manner", multiline = true, hintKey = mannerHint))
            vbody.addView(textButton(ctx, ctx.heroStr("hero_voice_instruct_preview")) { showInstruct = !showInstruct; render() })
            if (showInstruct) vbody.addView(hint(ctx, HeroModel.voiceInstruct(com.example.animastor.repository.HeroVoice(timbre = d.timbre, manner = d.manner)).ifEmpty { "—" }))
            if (hero.voice != null) vbody.addView(voiceBox.also { (it.parent as? ViewGroup)?.removeView(it) })
            else vbody.addView(hint(ctx, ctx.heroStr("hero_ref_save_first")))
        } else vbody.addView(hint(ctx, ctx.heroStr("hero_voice_empty")))
        content.addView(vsec)
        renderVoice()

        // Habits
        if (!narrator) content.addView(habitsSection(hero))

        // Reference images
        if (!narrator) content.addView(imagesSection(hero))

        // Delete
        if (!narrator) content.addView(button(ctx, ctx.heroStr("hero_delete")) { confirmDelete(title) }.apply {
            setTextColor(com.google.android.material.color.MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorError, 0xFFB00020.toInt()))
        })
    }

    private fun renderMessages() {
        messages.removeAllViews()
        controller.error?.let { messages.addView(banner(ctx, ctx.uiText(it), "error")) }
        if (editor.store.countTargets { it == target } > 0) HeroModel.validateDraft(controller.hero, draft()).forEach { messages.addView(banner(ctx, ctx.heroStr(it, HeroModel.VIDEO_TOKENS_MAX, HeroModel.ALIASES_MAX), "error")) }
        val issues = data().issues
        HeroModel.heroWarnings(issues, controller.hero.id).forEach { messages.addView(banner(ctx, it.message ?: it.code, "warn")) }
        HeroModel.duplicateWarnings(issues, controller.hero.id).forEach { dup ->
            val other = HeroModel.findHero(data().heroes, dup.of)
            val evidence = if (dup.evidence.isEmpty()) "" else " " + dup.evidence.joinToString(" · ") { "«$it»" }
            messages.addView(banner(ctx, ctx.heroStr("hero_possible_duplicate", (other?.name ?: "").trim().ifEmpty { dup.of }) + evidence, "warn"))
        }
        controller.notice?.let { messages.addView(banner(ctx, ctx.uiText(it), "info")) }
    }

    // ── Voice reference block ────────────────────────────────────────────

    private fun renderVoice() {
        voiceBox.removeAllViews()
        val hero = controller.hero
        if (hero.voice == null) return
        val timbreDirty = timbreDirty(draft()).also { drawnTimbreDirty = it }
        val vb = HeroCardLogic.voiceBlock(hero, controller.candidates, controller.pending, controller.listOutdated, controller.busy, timbreDirty, controller.listOverride,
            controller.listOrigin, controller.listVerdict, controller.listBroken, controller.listPassportChanged)
        val head = row(ctx).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(4)) }
        head.addView(label(ctx, ctx.heroStr("hero_section_reference"), 14f, bold = true).apply { setPadding(0, 0, ctx.dp(8), 0) })
        head.addView(chip(ctx, ctx.heroStr(vb.status.key), on = vb.pinned))
        hero.voice.reference?.verification?.let { head.addView(chip(ctx, ctx.heroStr("hero_ref_verification", it))) }
        if (vb.overridden) head.addView(chip(ctx, ctx.heroStr("hero_ref_override_done")).apply { tag = "hero-ref-override-badge" })
        if (vb.outdated) head.addView(chip(ctx, ctx.heroStr("hero_ref_outdated"), on = true).apply { tag = "hero-ref-outdated" })
        if (vb.auto) head.addView(chip(ctx, ctx.heroStr("hero_ref_auto")).apply { tag = "hero-ref-auto" })
        if (vb.listen) head.addView(chip(ctx, ctx.heroStr("hero_ref_listen"), on = true).apply { tag = "hero-ref-listen" })
        voiceBox.addView(head)
        if (vb.listen) voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_listen_hint")))
        // AUTO_VOICE_REFERENCE.md: «Создать заново» — a broken reference (В6), or no reference (reset after auto_exhausted, В8)
        if (vb.broken || hero.voice.reference == null) {
            voiceBox.addView(textButton(ctx, ctx.heroStr("hero_ref_recreate"), danger = vb.broken) { launchAction { controller.resetAuto() } }
                .apply { isEnabled = !controller.busy; tag = "hero-ref-recreate" })
        }
        if (controller.resetDone) voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_recreate_done")).apply { tag = "hero-ref-reset-done" })
        controller.affected?.let { a ->
            voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_affected", a.count)))
            voiceBox.addView(button(ctx, ctx.heroStr("hero_ref_regenerate", a.count)) {
                val action = HeroCardLogic.clickAction("hero_card.voice_regenerate")
                launchAction { controller.regenerateAffected(action) }
            }.apply { isEnabled = !controller.busy; tag = "hero-ref-regenerate" })
        }
        if (vb.outdated) voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_outdated_hint")))
        if (vb.passportChanged) voiceBox.addView(banner(ctx, ctx.heroStr("hero_ref_passport_changed"), "warn").apply { tag = "hero-ref-passport-changed" })
        if (!controller.unavailable && vb.chooseHint) voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_choose_hint")).apply { tag = "hero-ref-choose-hint" })

        hero.voice.reference?.let { ref ->
            if (vb.status == HeroModel.ReferenceStatus.MISSING || vb.status == HeroModel.ReferenceStatus.MISMATCH) {
                voiceBox.addView(banner(ctx, ctx.heroStr(if (vb.status == HeroModel.ReferenceStatus.MISSING) "hero_ref_missing_hint" else "hero_ref_mismatch_hint"), "warn"))
            } else ref.file?.let { f -> voiceBox.addView(textButton(ctx, "▶ " + ctx.heroStr("hero_voice_play")) { play(refFileName(f)) }.muted(vb.outdated)) }
            ref.ref_text?.let { voiceBox.addView(label(ctx, "«$it»", 13f).muted(vb.outdated)) }
            voiceBox.addView(hint(ctx, listOfNotNull(ref.source, ref.model, ref.seed?.let { "seed $it" }, ref.file?.let(::refFileName)).joinToString(" · ")))
            voiceBox.addView(textButton(ctx, ctx.heroStr(if (vb.auto) "hero_ref_replace" else "hero_ref_unpin"), danger = true) { launchAction { controller.unpin() } }.apply { isEnabled = !controller.busy })
        }

        if (controller.unavailable) { voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_unavailable"))); return }

        vb.others.forEach { c -> voiceBox.addView(candidateRow(c, vb.locked)) }
        if (vb.showNoCandidates) voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_no_candidates")))
        if (controller.pending) voiceBox.addView(hint(ctx, ctx.heroStr("hero_ref_pending")).apply { tag = "hero-ref-pending" })

        if (vb.showCommands) {
            val actions = row(ctx).apply { setPadding(0, ctx.dp(4), 0, 0) }
            // The ONLY generation command of the card — fired by this click, nowhere else.
            actions.addView(button(ctx, "✨ " + ctx.heroStr(vb.designKey)) {
                val action = HeroCardLogic.clickAction(HeroCardLogic.SOURCE_DESIGN)
                launchAction { controller.design(action) }
            }.apply { isEnabled = vb.designEnabled; tag = "hero-ref-design" })
            actions.addView(button(ctx, "+ " + ctx.heroStr("hero_ref_upload")) {
                // Uploading is a command too (GPU transcription): the proof comes from THIS click.
                val action = HeroCardLogic.clickAction(HeroCardLogic.SOURCE_UPLOAD)
                pickFile("audio/*") { uri ->
                    val file = readUri(uri) ?: return@pickFile
                    val text = uploadText
                    launchAction { controller.upload(file.first, file.second, file.third, text, action).also { if (it) uploadText = "" } }
                }
            }.apply { isEnabled = vb.uploadEnabled })
            voiceBox.addView(actions)
            vb.hint?.let { voiceBox.addView(hint(ctx, ctx.heroStr(it))) }
            voiceBox.addView(field(ctx, ctx.heroStr("hero_ref_upload_text"), uploadText) { uploadText = it })
        } else vb.hint?.let { voiceBox.addView(hint(ctx, ctx.heroStr(it))) }
    }

    private fun candidateRow(c: VoiceCandidate, pinnedRef: Boolean): View {
        val box = column(ctx).apply { setPadding(0, ctx.dp(6), 0, ctx.dp(6)); tag = "candidate:${c.name}" }
        val line = HeroModel.candidateLine(c.status, c.verification, c.verification_problems, c.error, c.verdict)
        val state = ctx.heroStr(line.key) + if (line.detail.isNotEmpty()) ": ${line.detail}" else ""
        val duration = c.duration_ms?.let { String.format(java.util.Locale.ROOT, "%.1f s", it / 1000.0) }
        val src = HeroCardLogic.autoCandidateKey(c)?.let { (s, n) -> ctx.heroStr("hero_ref_cand_auto", s, n) } ?: c.source
        box.addView(hint(ctx, listOfNotNull(c.name, src, state, duration).joinToString(" · ")))
        val uploaded = c.source == "uploaded"
        if (!c.ref_text.isNullOrEmpty() && !uploaded) box.addView(label(ctx, "«${c.ref_text}»", 13f))
        HeroCardLogic.verdictLine(c) { key, args -> ctx.heroStr(key, *args.toTypedArray()) }?.let { v ->
            box.addView(if (v.review) banner(ctx, v.text, "warn").apply { tag = "hero-ref-review" }
            else hint(ctx, v.text).apply { tag = "hero-ref-verdict-notes" })
        }
        if (HeroCardLogic.showHeard(c)) heardViews(c).forEach { box.addView(it) }
        if (uploaded && c.status == "ready") {
            box.addView(field(ctx, ctx.heroStr("hero_ref_text"), refTexts[c.name] ?: c.ref_text ?: "") { refTexts[c.name] = it })
        }
        val actions = row(ctx)
        if (c.status == "ready") actions.addView(textButton(ctx, "▶ " + ctx.heroStr("hero_voice_play")) { play(c.name) })
        if (HeroCardLogic.canPin(c, pinnedRef)) actions.addView(button(ctx, "✓ " + ctx.heroStr("hero_ref_pin")) {
            launchAction { controller.pin(c, refTexts[c.name]) }
        }.apply { isEnabled = !controller.busy })
        if (HeroCardLogic.canOverride(c, pinnedRef)) actions.addView(button(ctx, ctx.heroStr("hero_ref_override")) {
            confirmOverride(c)
        }.apply { isEnabled = !controller.busy; tag = "hero-ref-override" })
        if (HeroCardLogic.canDelete(c)) actions.addView(textButton(ctx, ctx.heroStr("hero_ref_delete_candidate"), danger = true) {
            launchAction { controller.deleteCandidate(c) }
        }.apply { isEnabled = !controller.busy })
        box.addView(actions)
        return box
    }

    /**
     * What Whisper heard with the differences marked (web HeardText): an extra word highlighted,
     * a missing one struck out, plus the CER against the threshold.
     */
    private fun heardViews(c: VoiceCandidate): List<View> {
        val heard = HeroCardLogic.heardText(ctx.heroStr("hero_ref_heard"), c)
        val span = android.text.SpannableString(heard.text)
        val typed = android.util.TypedValue()
        ctx.theme.resolveAttribute(com.google.android.material.R.attr.colorErrorContainer, typed, true)
        val markBg = typed.data
        ctx.theme.resolveAttribute(com.google.android.material.R.attr.colorOnErrorContainer, typed, true)
        val markFg = typed.data
        for (m in heard.marks) {
            if (m.op == "insert") {
                span.setSpan(android.text.style.BackgroundColorSpan(markBg), m.start, m.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                span.setSpan(android.text.style.ForegroundColorSpan(markFg), m.start, m.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                span.setSpan(android.text.style.StrikethroughSpan(), m.start, m.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val views = mutableListOf<View>(label(ctx, "", 13f).apply { text = span; tag = "hero-ref-heard" })
        val cer = HeroModel.cerPercent(c.transcript_cer)
        val max = HeroModel.cerPercent(c.transcript_cer_max)
        if (cer != null && max != null) views += hint(ctx, ctx.heroStr("hero_ref_cer", cer, max))
        return views
    }

    /** «Использовать всё равно» → a confirmation; only «Использовать всё равно» in it pins with override. */
    private fun confirmOverride(c: VoiceCandidate) {
        val heard = HeroCardLogic.heardText(ctx.heroStr("hero_ref_heard"), c).text
        AlertDialog.Builder(ctx)
            .setTitle(ctx.heroStr("hero_ref_override_title"))
            .setMessage(ctx.heroStr("hero_ref_override_confirm") + "\n\n" + heard)
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(ctx.heroStr("hero_ref_override")) { _, _ -> launchAction { controller.pinOverride(c) } }
            .show()
    }

    /** While a design / upload command runs, re-read the list every 3 s (only the list — nothing is started). */
    private fun maybePoll() {
        if (!controller.pending || pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive && controller.pending && dialog.isShowing) {
                delay(HeroCardLogic.CANDIDATES_POLL_MS)
                controller.loadCandidates()
                renderVoice()
            }
        }
    }

    /** While a portrait series runs, re-read the candidates every 3 s (only the list). */
    private fun maybePollImages() {
        if (imagePollJob?.isActive == true) return
        imagePollJob = scope.launch {
            while (isActive && dialog.isShowing && (portraitPending() || outfitPending())) {
                delay(HeroCardLogic.CANDIDATES_POLL_MS)
                val portrait = portraitPending()
                if (portrait) { controller.loadImageCandidates(selectedLook); renderImages() }
                // A finished portrait changes what «Одежда» may do: re-read it together.
                if (portrait || outfitPending()) { controller.loadOutfit(selectedLook); renderOutfit() }
            }
        }
    }

    private fun portraitPending() = controller.imageLook == selectedLook && controller.imageCandidates?.pending == true
    private fun outfitPending() = controller.outfitLook == selectedLook && controller.outfitPending

    private fun stopPolling() { pollJob?.cancel(); pollJob = null; imagePollJob?.cancel(); imagePollJob = null }

    private fun play(name: String) {
        scope.launch {
            try {
                val bytes = controller.voiceBytes(name)
                val f = File(ctx.cacheDir, "hero_voice_play.wav").apply { writeBytes(bytes) }
                releasePlayer()
                player = MediaPlayer().apply { setDataSource(f.absolutePath); prepare(); start() }
            } catch (e: Exception) {
                controller.error = HeroCardLogic.errorText(e)
                renderMessages()
            }
        }
    }

    private fun releasePlayer() { runCatching { player?.release() }; player = null }

    // ── Looks ────────────────────────────────────────────────────────────

    private fun looksSection(hero: Hero): View {
        val (sec, body) = section(ctx, ctx.heroStr("hero_section_looks"), textButton(ctx, "+ " + ctx.heroStr("look_add")) { lookDialog(hero, null) })
        val usage = HeroModel.lookUsage(data().chapters, hero.id)
        // Портреты: базовый + каждый облик (Р10 — базовый с подписью «как базовый»).
        body.addView(portraitStrip(hero))
        // The selected look was deleted → back to the base.
        if (selectedLook != HeroModel.BASE_LOOK && hero.looks?.none { it.id == selectedLook } != false) {
            selectedLook = HeroModel.BASE_LOOK
            scope.launch { controller.loadImageCandidates(HeroModel.BASE_LOOK); renderImages(); controller.loadOutfit(HeroModel.BASE_LOOK); renderOutfit() }
        }
        val selected = if (selectedLook == HeroModel.BASE_LOOK) null else (hero.looks ?: emptyList()).firstOrNull { it.id == selectedLook }
        if (selected != null) {
            val places = usage[selected.id] ?: emptyList()
            val preview = HeroModel.previewLook(hero, selected.id)
            val box = column(ctx).apply { setPadding(0, ctx.dp(8), 0, 0) }
            box.addView(label(ctx, selected.label?.ifBlank { null } ?: selected.id, 14f, bold = true))
            val changed = preview?.changed?.joinToString(", ") { ctx.heroStr("field_$it") } ?: ""
            box.addView(hint(ctx, listOf(
                if (changed.isNotEmpty()) "${ctx.heroStr("look_changed")}: $changed" else null,
                if (places.isEmpty()) ctx.heroStr("look_slot_unused") else ctx.heroStr("look_slot_places", places.size),
            ).filterNotNull().joinToString(" · ")))
            places.forEach { p ->
                // Server labels only: the chapter caption and the scene caption.
                val text = p.chapterLabel + if (p.sceneId != null) " · ${p.sceneLabel}" else ""
                box.addView(textButton(ctx, "→ $text") { dismiss(); onNavigate(p.chapterId, p.sceneId) }.apply { contentDescription = ctx.heroStr("look_place_go") })
            }
            val actions = row(ctx)
            actions.addView(textButton(ctx, ctx.heroStr("hero_look_edit")) { lookDialog(hero, selected) })
            actions.addView(textButton(ctx, ctx.heroStr("look_assign")) { assignDialog(hero, selected, places) })
            actions.addView(textButton(ctx, ctx.heroStr("look_delete"), danger = true) {
                confirm(ctx.heroStr("look_delete_title"), ctx.heroStr("look_delete_confirm", selected.label ?: selected.id, places.size)) { launchAction { controller.deleteLook(selected.id) } }
            })
            box.addView(actions)
            body.addView(box)
        } else {
            body.addView(hint(ctx, ctx.heroStr("look_base_meta") + " · " + ctx.heroStr("look_places_base")))
        }
        listOf(marksBox, imageBox, outfitBox).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        body.addView(marksBox)
        if (ctx.resources.configuration.screenWidthDp >= WIDE_DP) {
            // «Одежда» stands next to the portrait; on a phone — under it.
            body.addView(row(ctx).apply {
                gravity = android.view.Gravity.TOP
                listOf(imageBox, outfitBox).forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { p -> p.marginEnd = ctx.dp(8) }) }
            })
        } else listOf(imageBox, outfitBox).forEach { body.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        renderImages(); renderOutfit()
        return sec
    }

    private fun selectLook(lookId: String) {
        selectedLook = lookId
        render()
        // A READ: the candidates of this look.
        scope.launch { controller.loadImageCandidates(lookId); renderImages(); renderMessages(); controller.loadOutfit(lookId); renderOutfit() }
    }

    /** A square portrait frame; [load] is a READ, failures leave the placeholder; [sha] null — nothing to load. */
    private fun portraitView(sha: String?, size: Int, load: suspend () -> ByteArray, onZoom: (() -> Unit)? = null): ImageView =
        ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(ctx.attrColor(com.google.android.material.R.attr.colorSurfaceVariant, this))
            layoutParams = LinearLayout.LayoutParams(ctx.dp(size), ctx.dp(size))
            if (onZoom != null) { isClickable = true; setOnClickListener { onZoom() } }
            if (sha == null) return@apply
            faceThumbs.get(sha)?.let { setImageBitmap(it); return@apply }
            scope.launch {
                try {
                    val bytes = load()
                    val bmp = withContext(Dispatchers.Default) { faceThumb(ctx, bytes) }
                    faceThumbs.put(sha, bmp)
                    setImageBitmap(bmp)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* the placeholder stays */ }
            }
        }

    /** A stale reference is shown muted (IMAGE_REFERENCES.md §7.1); the file itself stays. */
    private fun <T : View> T.muted(stale: Boolean): T = apply { if (stale) { if (this is ImageView) mute() else alpha = 0.45f } }

    /** The portrait strip: base + every look, square crops, state and «как базовый» (Р10). */
    private fun portraitStrip(hero: Hero): View {
        val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ctx.dp(2), 0, ctx.dp(4)) }
        val baseRef = HeroModel.portraitRef(hero, HeroModel.BASE_LOOK)
        val items = mutableListOf(Triple(HeroModel.BASE_LOOK, ctx.heroStr("look_base"), baseRef))
        (hero.looks ?: emptyList()).forEach { l ->
            val asBase = HeroModel.lookUsesBaseAppearance(hero, l.id)
            items += Triple(l.id, l.label?.ifBlank { null } ?: l.id, l.image_ref ?: if (asBase) baseRef else null)
        }
        items.forEach { (lookId, labelText, ref) ->
            val asBase = lookId != HeroModel.BASE_LOOK && HeroModel.lookUsesBaseAppearance(hero, lookId)
            val state = ref?.state
            val card = column(ctx).apply {
                setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
                setOnClickListener { selectLook(lookId) }
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(ctx.dp(104), ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, 0, ctx.dp(8), 0) }
            }
            card.background = GradientDrawable().apply {
                cornerRadius = ctx.dp(8).toFloat()
                setStroke(ctx.dp(1), ctx.attrColor(if (selectedLook == lookId) com.google.android.material.R.attr.colorPrimary else com.google.android.material.R.attr.colorOutline, card))
            }
            val shownSha = HeroCardLogic.shownSha(ref, state)
            card.addView(portraitView(shownSha, 96, { controller.portraitBytes(lookId) },
                if (shownSha != null) ({ showHeroZoom({ controller.portraitBytes(lookId) }, labelText) }) else null).muted(state == "outdated"))
            card.addView(label(ctx, labelText, 12f, bold = true))
            card.addView(hint(ctx, if (ref == null) ctx.heroStr("hero_img_state_none") else ctx.heroStr(HeroModel.imageStateKey(state))))
            if (asBase && ref != null && ref === baseRef) card.addView(chip(ctx, ctx.heroStr("hero_img_as_base")))
            strip.addView(card)
        }
        // The card is rebuilt on every selection: keep the strip where the user scrolled it.
        return HorizontalScrollView(ctx).apply {
            addView(strip)
            val x = stripScroll
            post { scrollTo(x, 0) }
            viewTreeObserver.addOnScrollChangedListener { if (isShown) stripScroll = scrollX }
        }
    }

    /** Candidates of the selected look: verdicts, pin / override / delete, create / upload. */
    private fun renderImages() {
        imageBox.removeAllViews()
        val hero = controller.hero
        val lookId = selectedLook
        val data = controller.imageCandidates?.takeIf { controller.imageLook == lookId }
        // Р10 — by the hero, or by the server's own comparison (ref_look).
        val asBase = lookId != HeroModel.BASE_LOOK &&
            (HeroModel.lookUsesBaseAppearance(hero, lookId) || data?.ref_look == HeroModel.BASE_LOOK)
        val head = row(ctx).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(2)) }
        head.addView(label(ctx, ctx.heroStr("hero_img_candidates_title"), 14f, bold = true).apply { setPadding(0, 0, ctx.dp(8), 0) })
        data?.reference_state?.let { head.addView(chip(ctx, ctx.heroStr(HeroModel.imageStateKey(it)), on = it == "ok")) }
        if (asBase) head.addView(chip(ctx, ctx.heroStr("hero_img_as_base")))
        imageBox.addView(head)
        if (controller.imagesUnavailable) { imageBox.addView(hint(ctx, ctx.heroStr("hero_img_unavailable"))); return }
        if (data == null) return
        data.episodic?.let { imageBox.addView(hint(ctx, ctx.heroStr(HeroModel.episodicKey(it)))); return }

        val ref = data.reference
        val state = data.reference_state
        val broken = state == "missing" || state == "mismatch"
        // reference_locked (409) is only for a usable portrait pinned by a person: an outdated one and
        // one pinned by code (origin auto) may be replaced at once.
        val locked = HeroModel.imageReferenceLocked(data)
        // Р10: a look with the base appearance uses the base portrait — the server refuses its own series (409).
        val readOnly = locked || asBase
        // «Снять» / «Создать заново» act on the look's OWN portrait, never on the base one it borrows.
        val ownRef = !asBase || HeroModel.portraitRef(hero, lookId) != null
        val pinned = data.candidates?.firstOrNull { it.pinned == true }
        if (ref != null && data.reference_origin == "auto") head.addView(chip(ctx, ctx.heroStr("hero_ref_auto")))
        if (pinned?.verification_override == true) head.addView(chip(ctx, ctx.heroStr("hero_ref_override_done")))
        ref?.let {
            val rowRef = row(ctx)
            val pinnedSha = HeroCardLogic.shownSha(it, state)
            rowRef.addView(portraitView(pinnedSha, 72, { controller.portraitBytes(lookId) },
                if (pinnedSha != null) ({ showHeroZoom({ controller.portraitBytes(lookId) }, ctx.heroStr("hero_img_ref")) }) else null).muted(state == "outdated"))
            val meta = column(ctx).apply { setPadding(ctx.dp(8), 0, 0, 0) }
            pinned?.let { c ->
                meta.addView(label(ctx, listOfNotNull(c.candidate_id, candidateText(c)).joinToString(" · "), 13f).apply { tag = "image-pinned-verdict" })
                if (c.source == "uploaded") meta.addView(chip(ctx, ctx.heroStr("hero_img_uploaded")))
            }
            meta.addView(hint(ctx, listOfNotNull(it.source, it.model, it.seed?.let { s -> "seed $s" }, it.file?.let(::refFileName)).joinToString(" · ")))
            HeroModel.imageStateHintKey(state)?.let { key -> meta.addView(banner(ctx, ctx.heroStr(key), "warn")) }
            if (HeroModel.passportChangedNote(data.reference_freshness, data.reference_warning)) {
                meta.addView(banner(ctx, ctx.heroStr("hero_img_passport_changed"), "warn").apply { tag = "hero-img-passport-changed" })
            }
            val actions = row(ctx)
            if (ownRef) actions.addView(textButton(ctx, ctx.heroStr("hero_img_unpin"), danger = true) { launchAction { controller.unpinPortrait(lookId) } })
            if (ownRef && broken) actions.addView(button(ctx, ctx.heroStr("hero_img_recreate")) { launchAction { controller.resetPortrait(lookId) } })
            meta.addView(actions)
            rowRef.addView(meta)
            imageBox.addView(rowRef)
        }
        if (asBase) imageBox.addView(hint(ctx, ctx.heroStr("hero_err_image_uses_base")))
        else if (locked) imageBox.addView(hint(ctx, ctx.heroStr("hero_img_locked_hint")))

        val others = (data.candidates ?: emptyList()).filter { it.pinned != true }
        others.forEach { c -> imageBox.addView(candidateImageRow(lookId, c, readOnly)) }
        if (ref == null && others.isEmpty() && data.pending != true) imageBox.addView(hint(ctx, ctx.heroStr("hero_img_no_candidates")))
        if (data.pending == true) { imageBox.addView(hint(ctx, ctx.heroStr("hero_img_pending"))); maybePollImages() }

        if (!readOnly) {
            val actions = row(ctx)
            actions.addView(button(ctx, "✨ " + ctx.heroStr(if (ref != null && !broken) "hero_stale_regenerate" else "hero_img_create")) {
                val action = HeroCardLogic.clickAction(HeroCardLogic.SOURCE_IMAGE_DESIGN)
                launchSeries { controller.createPortraits(lookId, action) }
            }.apply { isEnabled = !controller.busy && data.pending != true; tag = "hero-img-create" })
            actions.addView(button(ctx, "+ " + ctx.heroStr("hero_img_upload_own")) {
                pickFile("image/*") { uri ->
                    val f = readUri(uri) ?: return@pickFile
                    launchAction { controller.uploadPortrait(lookId, f.first, f.second, f.third) }
                }
            }.apply { isEnabled = !controller.busy && data.pending != true })
            imageBox.addView(actions)
            // The day limit is spent: reset the count (a broken portrait has this button above).
            if (HeroModel.seriesExhausted(data) && !broken) {
                imageBox.addView(button(ctx, ctx.heroStr("hero_img_recreate")) { launchAction { controller.resetPortrait(lookId) } }
                    .apply { isEnabled = !controller.busy && data.pending != true; tag = "hero-img-reset" })
            }
        }
        data.series?.let { imageBox.addView(hint(ctx, ctx.heroStr("hero_img_series", it.in_window ?: 0, it.per_day ?: 2))) }
    }

    private val str: (String, List<Any>) -> String = { key, args -> ctx.heroStr(key, *args.toTypedArray()) }

    private fun candidateText(c: ImageCandidate): String = HeroCardLogic.imageCandidateText(c, str)

    // ── «Одежда» — the look reference A ──────────────────────────────────

    private fun renderOutfit() {
        marksBox.removeAllViews()
        outfitBox.removeAllViews()
        val lookId = selectedLook
        if (controller.outfitLook != lookId) return
        // «Проверьте приметы» (Р25): the model mixes up the sides — a person compares.
        HeroModel.marksText(controller.lookRefs)?.let { m ->
            val text = listOfNotNull(
                ctx.heroStr("hero_marks_title"), ctx.heroStr("hero_marks_text", m.all),
                if (m.unclear.isNotEmpty()) ctx.heroStr("hero_marks_unclear", m.unclear) else null,
            ).joinToString("\n")
            marksBox.addView(banner(ctx, text, "warn").apply { tag = "hero-marks" })
        }
        val data = controller.lookRefs?.outfit
        if (data == null) {
            controller.outfitError?.let { outfitBox.addView(banner(ctx, ctx.uiText(it), "error")) }
            return // a server without the route: no block
        }
        val b = HeroOutfitLogic.block(data, controller.busy)
        val head = row(ctx).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(2)) }
        head.addView(label(ctx, ctx.heroStr("hero_outfit_title"), 14f, bold = true).apply { setPadding(0, 0, ctx.dp(8), 0) })
        head.addView(chip(ctx, ctx.heroStr(b.stateKey), on = b.hasRef && !b.broken && !b.stale))
        if (b.auto) head.addView(chip(ctx, ctx.heroStr("hero_ref_auto")))
        if (b.pinned?.verification_override == true) head.addView(chip(ctx, ctx.heroStr("hero_ref_override_done")))
        outfitBox.addView(head)
        outfitBox.addView(hint(ctx, ctx.heroStr("hero_outfit_intro")))
        controller.outfitError?.let { outfitBox.addView(banner(ctx, ctx.uiText(it), "error")) }
        b.episodicKey?.let { outfitBox.addView(hint(ctx, ctx.heroStr(it))); return }

        if (b.clothesEmpty) outfitBox.addView(banner(ctx, ctx.heroStr("hero_outfit_clothes_empty"), "warn").apply { tag = "outfit-clothes-empty" })
        else b.clothes?.let { outfitBox.addView(hint(ctx, ctx.heroStr("hero_outfit_clothes", it))) }

        data.reference?.let { ref ->
            if (!b.broken) outfitBox.addView(outfitPicture(ref.sha256, 144, { controller.outfitBytes(lookId) },
                { showHeroZoom({ controller.outfitBytes(lookId) }, ctx.heroStr("hero_outfit_title")) }).muted(b.stale).apply { contentDescription = ctx.heroStr("hero_outfit_title") })
            b.pinned?.let { outfitBox.addView(label(ctx, HeroOutfitLogic.candidateLine(it, str), 13f)) }
            if (b.checkFeet) outfitBox.addView(banner(ctx, listOf(ctx.heroStr("hero_feet_note"), ctx.heroStr("hero_outfit_feet_hint")).joinToString("\n"), "warn").apply { tag = "outfit-feet" })
            outfitBox.addView(hint(ctx, listOfNotNull(ref.model, ref.file?.let(::refFileName)).joinToString(" · ")))
            b.hintKey?.let { outfitBox.addView(banner(ctx, ctx.heroStr(it), "warn")) }
            if (b.autoReview) outfitBox.addView(banner(ctx, ctx.heroStr("hero_outfit_auto_review"), "warn"))
            outfitBox.addView(textButton(ctx, ctx.heroStr("hero_img_unpin"), danger = true) { launchAction { controller.unpinOutfit(lookId) } }.apply { isEnabled = !controller.busy })
        }

        // Replacing the picture starts nothing: the number and an ordinary images command.
        controller.outfitAffected?.takeIf { !controller.outfitStarted }?.let { a ->
            outfitBox.addView(label(ctx, ctx.heroStr("hero_img_affected", a.frames), 13f, bold = true).apply { tag = "outfit-affected" })
            if ((a.video_scenes ?: 0) > 0) outfitBox.addView(hint(ctx, ctx.heroStr("hero_img_affected_video", a.video_scenes ?: 0)))
            outfitBox.addView(button(ctx, ctx.heroStr("hero_img_affected_go")) {
                val action = HeroCardLogic.clickAction(HeroOutfitLogic.SOURCE_REGENERATE)
                launchAction { controller.generateOutfitAffected(action) }
            }.apply { isEnabled = !controller.busy; tag = "outfit-affected-go" })
        }
        if (controller.outfitStarted) outfitBox.addView(hint(ctx, ctx.heroStr("hero_img_affected_started")))

        b.options.chunked(2).forEach { pair ->
            val line = row(ctx).apply { gravity = android.view.Gravity.TOP; setPadding(0, ctx.dp(4), 0, ctx.dp(4)) }
            pair.forEach { line.addView(outfitOption(lookId, it), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { p -> p.marginEnd = ctx.dp(8) }) }
            if (pair.size == 1) line.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            outfitBox.addView(line)
        }
        if (b.empty) outfitBox.addView(hint(ctx, ctx.heroStr("hero_outfit_empty")))
        if (b.pending) outfitBox.addView(hint(ctx, ctx.heroStr("hero_outfit_pending")))
        if (b.locked) outfitBox.addView(hint(ctx, ctx.heroStr("hero_outfit_locked_hint")))
        if (b.needPortrait) outfitBox.addView(hint(ctx, ctx.heroStr("hero_outfit_need_portrait")))

        // The only series command of the block — fired by this click (or by the click of the dialog below).
        b.createKey?.let { key ->
            outfitBox.addView(button(ctx, "✨ " + ctx.heroStr(key)) { if (b.clothesEmpty) confirmNoClothes(lookId) else createOutfit(lookId) }
                .apply { isEnabled = b.createEnabled; tag = "outfit-create" })
        }
        if (b.showRecreate) outfitBox.addView(button(ctx, ctx.heroStr("hero_img_recreate")) { launchAction { controller.resetOutfit(lookId) } }
            .apply { isEnabled = !controller.busy && !b.pending; tag = "outfit-recreate" })
        if (controller.outfitReset) outfitBox.addView(hint(ctx, ctx.heroStr("hero_img_reset_done")))
        data.series?.let { outfitBox.addView(hint(ctx, ctx.heroStr("hero_img_series", it.in_window ?: 0, it.per_day ?: 2))) }
        if (outfitPending()) maybePollImages()
    }

    private fun createOutfit(lookId: String) {
        val action = HeroCardLogic.clickAction(HeroOutfitLogic.SOURCE_DESIGN)
        launchSeries { controller.createOutfit(lookId, action) }
    }

    /** clothes_empty: the clothes will be random — asked before the series, not after. */
    private fun confirmNoClothes(lookId: String) {
        AlertDialog.Builder(ctx)
            .setTitle(ctx.heroStr("hero_outfit_clothes_confirm_title"))
            .setMessage(ctx.heroStr("hero_outfit_clothes_confirm"))
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(ctx.heroStr("hero_outfit_clothes_confirm_go")) { _, _ -> createOutfit(lookId) }
            .show()
    }

    private fun outfitOption(lookId: String, o: HeroOutfitLogic.Option): View {
        val box = column(ctx).apply { tag = "outfit-candidate:${o.c.name}" }
        if (o.c.status == "pending") {
            box.addView(HeroCreatingDots.create(ctx, matchWidth = true))
        } else {
            val sha = o.c.sha256?.takeIf { o.c.status == "ready" }
            box.addView(outfitPicture(sha, null, { controller.candidateBytes(o.c.name) },
                if (sha != null) ({ showHeroZoom({ controller.candidateBytes(o.c.name) }, o.c.candidate_id ?: ctx.heroStr("hero_outfit_title")) }) else null))
        }
        val line = HeroOutfitLogic.candidateLine(o.c, str)
        if (o.c.check_feet == true) box.addView(banner(ctx, line, "warn").apply { tag = "outfit-candidate-feet" })
        else box.addView(hint(ctx, line))
        if (o.noWaist) box.addView(hint(ctx, ctx.heroStr("hero_outfit_no_waist")))
        if (o.canPin) box.addView(button(ctx, "✓ " + ctx.heroStr("hero_img_pin")) { launchAction { controller.pinOutfit(lookId, o.c) } }.apply { isEnabled = !controller.busy })
        if (o.canOverride) box.addView(button(ctx, ctx.heroStr("hero_ref_override")) {
            AlertDialog.Builder(ctx)
                .setTitle(ctx.heroStr("hero_outfit_override_title"))
                .setMessage(ctx.heroStr("hero_outfit_override_confirm"))
                .setNegativeButton(ctx.heroStr("hero_cancel"), null)
                .setPositiveButton(ctx.heroStr("hero_ref_override")) { _, _ -> launchAction { controller.pinOutfit(lookId, o.c, override = true) } }
                .show()
        }.apply { isEnabled = !controller.busy })
        if (o.canDelete) box.addView(textButton(ctx, ctx.heroStr("hero_img_delete_candidate"), danger = true) { launchAction { controller.deleteOutfit(lookId, o.c) } }.apply { isEnabled = !controller.busy })
        return box
    }

    /** The whole figure 3:4, not cropped to the face; [widthDp] null — the width of the parent. */
    private fun outfitPicture(sha: String?, widthDp: Int?, load: suspend () -> ByteArray, onZoom: (() -> Unit)? = null): ImageView =
        object : androidx.appcompat.widget.AppCompatImageView(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = MeasureSpec.getSize(widthMeasureSpec)
                setMeasuredDimension(w, w * 4 / 3)
            }
        }.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(ctx.attrColor(com.google.android.material.R.attr.colorSurfaceVariant, this))
            layoutParams = LinearLayout.LayoutParams(widthDp?.let { ctx.dp(it) } ?: ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (onZoom != null) { isClickable = true; setOnClickListener { onZoom() } }
            if (sha == null) return@apply
            outfitPictures.get(sha)?.let { setImageBitmap(it); return@apply }
            scope.launch {
                try {
                    val bytes = load()
                    val bmp = withContext(Dispatchers.Default) { outfitPicture(ctx, bytes) }
                    outfitPictures.put(sha, bmp)
                    setImageBitmap(bmp)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* the placeholder stays */ }
            }
        }

    private fun candidateImageRow(lookId: String, c: ImageCandidate, locked: Boolean): View {
        val box = row(ctx).apply { setPadding(0, ctx.dp(4), 0, ctx.dp(4)); tag = "image-candidate:${c.name}" }
        if (c.status == "pending") {
            box.addView(HeroCreatingDots.create(ctx, squareDp = 64))
        } else {
            val sha = c.sha256?.takeIf { c.status == "ready" }
            box.addView(portraitView(sha, 64, { controller.candidateBytes(c.name) },
                if (sha != null) ({ showHeroZoom({ controller.candidateBytes(c.name) }, c.candidate_id ?: ctx.heroStr("hero_img_candidates_title")) }) else null))
        }
        val main = column(ctx).apply { setPadding(ctx.dp(8), 0, 0, 0) }
        main.addView(hint(ctx, listOfNotNull(c.candidate_id, candidateText(c)).joinToString(" · ")))
        if (c.source == "uploaded") main.addView(chip(ctx, ctx.heroStr("hero_img_uploaded")))
        val actions = row(ctx)
        if (!locked && HeroModel.canPinImageCandidate(c.status, c.verdict, c.pinned)) {
            actions.addView(button(ctx, "✓ " + ctx.heroStr("hero_img_pin")) { launchAction { controller.pinPortrait(lookId, c) } }.apply { isEnabled = !controller.busy })
        }
        if (!locked && HeroModel.canOverrideImageCandidate(c.status, c.verdict, c.pinned, c.overridable)) {
            actions.addView(button(ctx, ctx.heroStr("hero_ref_override")) { confirmImageOverride(lookId, c) }.apply { isEnabled = !controller.busy; tag = "hero-img-override" })
        }
        if (HeroModel.canDeleteImageCandidate(c.status, c.pinned)) {
            actions.addView(textButton(ctx, ctx.heroStr("hero_img_delete_candidate"), danger = true) { launchAction { controller.deletePortrait(lookId, c) } }.apply { isEnabled = !controller.busy })
        }
        main.addView(actions)
        box.addView(main)
        return box
    }

    /** «Использовать всё равно» → a confirmation; only its positive button pins with override. */
    private fun confirmImageOverride(lookId: String, c: ImageCandidate) {
        AlertDialog.Builder(ctx)
            .setTitle(ctx.heroStr("hero_err_image_override"))
            .setMessage(ctx.heroStr("hero_err_image_override_confirm"))
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(ctx.heroStr("hero_ref_override")) { _, _ -> launchAction { controller.pinPortraitOverride(lookId, c) } }
            .show()
    }

    /** New look (look == null) or edit: label, notes, the three passport fields. */
    private fun lookDialog(hero: Hero, look: HeroLook?) {
        var draft = HeroModel.draftFromLook(look)
        var newId = ""
        val form = column(ctx).apply { setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), 0) }
        val errors = column(ctx)
        fun refreshErrors() {
            errors.removeAllViews()
            val list = HeroModel.validateLookDraft(draft) + listOfNotNull(if (look == null) HeroModel.validateNewLookId(newId, hero) else null)
            list.forEach { errors.addView(hint(ctx, ctx.heroStr(it, HeroModel.VIDEO_TOKENS_MAX))) }
        }
        form.addView(errors)
        if (look == null) form.addView(field(ctx, ctx.heroStr("hero_field_id"), "", hintText = ctx.heroStr("look_add_id_hint")) { newId = it; refreshErrors() })
        form.addView(field(ctx, ctx.heroStr("look_field_label"), draft.label) { draft = draft.copy(label = it); refreshErrors() })
        form.addView(hint(ctx, ctx.heroStr("look_fields_hint")))
        val base = HeroModel.previewLook(hero, HeroModel.BASE_LOOK)
        form.addView(field(ctx, ctx.heroStr("field_appearance"), draft.appearance, multiline = true, hintText = base?.appearance?.takeIf { it.isNotEmpty() }?.let { ctx.heroStr("look_base_value", it) }) { draft = draft.copy(appearance = it); refreshErrors() })
        form.addView(field(ctx, ctx.heroStr("field_clothes"), draft.clothes, multiline = true, hintText = base?.clothes?.takeIf { it.isNotEmpty() }?.let { ctx.heroStr("look_base_value", it) }) { draft = draft.copy(clothes = it); refreshErrors() })
        form.addView(field(ctx, ctx.heroStr("field_video_tokens"), draft.videoTokens, hintText = ctx.heroStr("hero_field_tokens_hint")) { draft = draft.copy(videoTokens = it); refreshErrors() })
        form.addView(field(ctx, ctx.heroStr("hero_field_notes"), draft.notes, multiline = true) { draft = draft.copy(notes = it) })
        refreshErrors()
        AlertDialog.Builder(ctx)
            .setTitle(if (look == null) ctx.heroStr("look_add_title") else (look.label ?: look.id))
            .setView(ScrollView(ctx).apply { addView(form) })
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(ctx.heroStr("look_save")) { _, _ ->
                val problems = HeroModel.validateLookDraft(draft) + listOfNotNull(if (look == null) HeroModel.validateNewLookId(newId, hero) else null)
                if (problems.isNotEmpty()) { controller.error = UiText.Key(problems.first(), listOf(HeroModel.VIDEO_TOKENS_MAX)); renderMessages(); return@setPositiveButton }
                if (look == null) launchAction { controller.createLook(newId.trim().ifEmpty { null }, draft.label.trim(), HeroModel.lookFieldsFromDraft(draft), draft.notes.ifBlank { null }) }
                else {
                    val fields = HeroModel.diffLook(look, draft)
                    if (fields.isNotEmpty()) launchAction { controller.patchLook(look.id, fields) }
                }
            }
            .show()
    }

    /** Where the look is in effect: chapters and scenes as checkboxes → release + assign. */
    private fun assignDialog(hero: Hero, look: HeroLook, current: List<com.example.animastor.repository.LookPlace>) {
        val checked = current.map { HeroModel.lookPlaceKey(it.chapterId, it.sceneId) }.toMutableSet()
        val list = column(ctx).apply { setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), 0) }
        list.addView(hint(ctx, ctx.heroStr("look_assign_hint")))
        data().chapters.forEach { ch ->
            val chId = ch.chapter_id ?: return@forEach
            fun box(key: String, text: String, indent: Int) = CheckBox(ctx).apply {
                this.text = text
                isChecked = key in checked
                setPadding(ctx.dp(indent), 0, 0, 0)
                setOnCheckedChangeListener { _, on -> if (on) checked += key else checked -= key }
            }
            val chText = HeroModel.lookChapterLabel(ch)
            list.addView(box(HeroModel.lookPlaceKey(chId, null), chText, 0))
            (ch.scenes ?: emptyList()).forEach { sc ->
                val scId = sc.scene_id ?: return@forEach
                if (hero.id !in (sc.participants ?: emptyList()) && HeroModel.lookPlaceKey(chId, scId) !in checked) return@forEach
                val scText = HeroModel.lookSceneLabel(sc)
                list.addView(box(HeroModel.lookPlaceKey(chId, scId), scText, 24))
            }
        }
        AlertDialog.Builder(ctx)
            .setTitle(ctx.heroStr("look_assign_title", look.label ?: look.id))
            .setView(ScrollView(ctx).apply { addView(list) })
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(ctx.heroStr("look_assign_apply")) { _, _ ->
                val diff = HeroModel.diffAssignment(current, checked)
                if (!HeroModel.isEmptyAssignment(diff.assign) || !HeroModel.isEmptyAssignment(diff.release)) {
                    launchAction { controller.applyAssignment(look.id, diff.assign, diff.release) }
                }
            }
            .show()
    }

    // ── Habits ───────────────────────────────────────────────────────────

    private fun habitsSection(hero: Hero): View {
        val (sec, body) = section(ctx, ctx.heroStr("hero_section_behaviour"))
        body.addView(draftField("field_baseline", "baseline", multiline = true))
        body.addView(draftField("field_quirks", "quirks", multiline = true))
        body.addView(draftField("field_reactions", "reactions", multiline = true))
        val head = row(ctx)
        head.addView(label(ctx, ctx.heroStr("hero_rules_title"), 14f, bold = true).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        head.addView(textButton(ctx, ctx.heroStr("hero_rule_add")) { ruleDialog(hero) })
        body.addView(head)
        val rules = hero.behaviour?.rules ?: emptyList()
        if (rules.isEmpty()) body.addView(hint(ctx, ctx.heroStr("hero_rules_empty")))
        rules.forEach { r ->
            val line = row(ctx)
            line.addView(SwitchCompat(ctx).apply {
                isChecked = r.enabled != false
                contentDescription = ctx.heroStr("hero_rule_on")
                isEnabled = !controller.busy
                setOnCheckedChangeListener { _, on -> launchAction { controller.setRuleEnabled(r, on) } }
            })
            val main = column(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            main.addView(label(ctx, r.thenDo?.action?.ifBlank { null } ?: r.id, 14f))
            val meta = (r.whenCond?.emotion ?: emptyList()).joinToString(", ") + (r.probability?.let { " · ${Math.round(it * 100)}%" } ?: "")
            main.addView(hint(ctx, meta))
            line.addView(main)
            line.addView(textButton(ctx, "✕", danger = true) { launchAction { controller.deleteRule(r) } }.apply { contentDescription = ctx.heroStr("hero_rule_delete"); isEnabled = !controller.busy })
            body.addView(line)
        }
        return sec
    }

    private fun ruleDialog(hero: Hero) {
        var action = ""
        var probability = "0.35"
        val emotions = HeroModel.BEHAVIOUR_EMOTIONS
        val on = BooleanArray(emotions.size)
        val form = column(ctx).apply { setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), 0) }
        form.addView(field(ctx, ctx.heroStr("hero_rule_action"), "", hintText = ctx.heroStr("hero_rule_action_hint")) { action = it })
        form.addView(label(ctx, ctx.heroStr("hero_rule_emotions"), 13f))
        emotions.forEachIndexed { i, e -> form.addView(CheckBox(ctx).apply { text = e; setOnCheckedChangeListener { _, v -> on[i] = v } }) }
        form.addView(field(ctx, ctx.heroStr("hero_rule_probability"), probability) { probability = it })
        AlertDialog.Builder(ctx)
            .setTitle(ctx.heroStr("hero_rule_add"))
            .setView(ScrollView(ctx).apply { addView(form) })
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(ctx.heroStr("hero_rule_add")) { _, _ ->
                val picked = emotions.filterIndexed { i, _ -> on[i] }
                if (action.isBlank() || picked.isEmpty()) return@setPositiveButton
                val d = data()
                launchAction { controller.addRule(HeroCardLogic.newRule(hero, d.heroes, d.globals, action, picked, probability)) }
            }
            .show()
    }

    // ── Reference images (backend step 7 — until then the block degrades) ─

    private fun imagesSection(hero: Hero): View {
        val upload = if (controller.imagesUnavailable) null else textButton(ctx, ctx.heroStr("hero_img_upload")) {
            pickFile("image/*") { uri -> readUri(uri)?.let { f -> launchAction { controller.uploadImage(f.first, f.second, f.third) } } }
        }
        val (sec, body) = section(ctx, ctx.heroStr("hero_section_images"), upload)
        val refs = hero.image_refs ?: emptyList()
        if (controller.imagesUnavailable) body.addView(hint(ctx, ctx.heroStr("hero_img_unavailable")))
        else if (refs.isEmpty()) body.addView(hint(ctx, ctx.heroStr("hero_img_empty")))
        val portrait = HeroModel.portraitIndex(hero)
        refs.forEachIndexed { i, r ->
            val line = row(ctx).apply { setPadding(0, ctx.dp(4), 0, ctx.dp(4)) }
            val refSha = HeroCardLogic.shownSha(r, r.state)
            line.addView(portraitView(refSha, 64, { controller.imageRefBytes(i) },
                if (refSha != null) ({ showHeroZoom({ controller.imageRefBytes(i) }, ctx.heroStr(if (i == portrait) "hero_img_portrait" else "hero_img_ref")) }) else null).muted(r.state == "outdated"))
            val main = column(ctx).apply { setPadding(ctx.dp(8), 0, 0, 0) }
            val state = if (r.state == null || r.state == "ok") null else ctx.heroStr(HeroModel.imageStateKey(r.state))
            main.addView(hint(ctx, listOfNotNull(r.file?.let(::refFileName), if (i == portrait) ctx.heroStr("hero_img_portrait") else r.kind, state).joinToString(" · ")))
            if (HeroModel.passportChangedNote(r.freshness, r.warning)) main.addView(hint(ctx, ctx.heroStr("hero_img_passport_changed")))
            val actions = row(ctx)
            if (i != portrait) actions.addView(textButton(ctx, ctx.heroStr("hero_img_make_portrait")) { launchAction { controller.makeImagePortrait(i) } }.apply { isEnabled = !controller.busy })
            actions.addView(textButton(ctx, ctx.heroStr("hero_img_delete"), danger = true) { launchAction { controller.deleteImageRef(i) } }.apply { isEnabled = !controller.busy })
            main.addView(actions)
            line.addView(main)
            body.addView(line)
        }
        return sec
    }

    // ── Actions ──────────────────────────────────────────────────────────

    /** Run a card action: busy state, then the fresh data re-renders the card. */
    private fun launchAction(block: suspend () -> Boolean) {
        if (controller.busy) return // a double tap must not send the command twice
        scope.launch {
            renderVoice()
            block()
            render()
            maybePoll()
        }
    }

    /** Like [launchAction], and tells the host the command_id of a started series (nav pulse). */
    private fun launchSeries(block: suspend () -> Boolean) {
        if (controller.busy) return
        scope.launch {
            renderVoice()
            controller.lastSeriesCommandId = null
            val ok = block()
            val cid = controller.lastSeriesCommandId
            controller.lastSeriesCommandId = null
            render()
            maybePoll()
            if (ok && !cid.isNullOrBlank()) onSeriesStarted(cid)
        }
    }

    private fun confirmDelete(title: String) {
        val unsaved = editor.store.countTargets { it == target }
        val lost = if (unsaved > 0) " " + ctx.heroStr("draft_delete_warning", unsaved) else ""
        confirm(ctx.heroStr("hero_delete_title"), ctx.heroStr("hero_delete_confirm", title) + lost) {
            scope.launch { if (controller.deleteHero { editor.store.dropTargets { it == target } }) dismiss() else renderMessages() }
        }
    }

    private fun confirm(title: String, message: String, onYes: () -> Unit) {
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(ctx.heroStr("entity_delete")) { _, _ -> onYes() }
            .show()
    }

    private companion object {
        /** From this width «Одежда» stands next to the portrait. */
        const val WIDE_DP = 840
    }
}
