@file:Suppress("UNUSED_PARAMETER")

package com.example.animastor.ui

import com.example.animastor.ui.heroes.heroStr
import android.animation.ObjectAnimator
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.CompoundButton
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.animastor.R
import com.example.animastor.databinding.DialogGenerateScopeBinding
import com.example.animastor.repository.GenerateApiV2
import com.example.animastor.repository.GenImageRefsText
import com.example.animastor.databinding.FragmentGenerateBinding
import com.example.animastor.databinding.ItemAnalysisOverallRowBinding
import com.example.animastor.databinding.ItemAnalysisTaskRowBinding
import com.example.animastor.databinding.ItemWorkerProgressBinding
import com.example.animastor.databinding.ViewAnalysisPanelBinding
import com.example.animastor.network.RetrofitClient
import com.example.animastor.repository.BookData
import com.example.animastor.repository.ResilientReloader
import com.example.animastor.repository.ResourceInvalidations
import com.example.animastor.repository.PAGES_CHAPTER
import com.example.animastor.repository.formatPositionLabel
import com.example.animastor.repository.pageChapterId
import com.example.animastor.repository.positionLabels
import com.example.animastor.repository.unitIndex
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import com.example.animastor.network.PollRequests
import kotlinx.coroutines.launch

private const val TAG = "GenerateFragment"

class GenerateFragment : Fragment(R.layout.fragment_generate) {

    private var binding: FragmentGenerateBinding? = null
    private val viewModel: GenerateViewModel by activityViewModels {
        GenerateViewModel.factory
    }

    // Pulse animation trackers per section
    private val pulseAnimators = mutableMapOf<Int, ObjectAnimator>() // viewId -> animator

    private var bookData: BookData? = null

    // ── Parallel AI Analysis panel (web parity f661a922) ──
    // Timer refs captured while rendering the panel; the 500ms tick updates
    // only these TextViews (SSE events drive status transitions — same split
    // as the web AnalysisProgressPanel's local nowMs tick).
    private class AnalysisRowRef(
        val timer: TextView,
        val startedAt: Long?,
        val finishedAt: Long?,
    )
    private class AnalysisOverallRef(
        val timer: TextView,
        val phaseStartedAt: Long?,
        val phaseFinishedAt: Long?,
    )
    private var analysisRowRefs: List<AnalysisRowRef> = emptyList()
    private var analysisOverallRef: AnalysisOverallRef? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = FragmentGenerateBinding.bind(view)
        val b = binding ?: return

        // ── Position bar ──
        observePosition()
        loadBook()

        // ── Invalidation pipeline (view layer): the book JSON changed
        // externally (AI Assistant patch) — refresh the cached book snapshot
        // so the position bar reflects the new titles. ──
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ResourceInvalidations.events.collect { event ->
                    val currentBook = viewModel.bookId
                    if (event.kind != ResourceInvalidations.Kind.EXTERNAL) return@collect
                    if (currentBook.isBlank() || event.resource != ResourceInvalidations.Keys.book(currentBook)) return@collect
                    loadBook()
                }
            }
        }

        // ── Toggle chips ──
        // ── Toggle chips — save listener refs for later state restoration ──
        val vbookToggleListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            viewModel.setVBookEnabled(checked)
            updateHeaderPanelStyle(b.vbookHeaderRow, b.vbookAccentBar, b.vbookLabel, checked)
            updateToggleText(b.vbookToggle, checked)
        }
        val audioToggleListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            viewModel.setAudioEnabled(checked)
            updateHeaderPanelStyle(b.audioHeaderRow, b.audioAccentBar, b.audioLabel, checked)
            updateToggleText(b.audioToggle, checked)
        }
        val imageToggleListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            viewModel.setImageEnabled(checked)
            updateHeaderPanelStyle(b.imageHeaderRow, b.imageAccentBar, b.imageLabel, checked)
            updateToggleText(b.imageToggle, checked)
        }
        val videoToggleListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            viewModel.setVideoEnabled(checked)
            updateHeaderPanelStyle(b.videoHeaderRow, b.videoAccentBar, b.videoLabel, checked)
            updateToggleText(b.videoToggle, checked)
        }

        b.vbookToggle.setOnCheckedChangeListener(vbookToggleListener)
        b.audioToggle.setOnCheckedChangeListener(audioToggleListener)
        b.imageToggle.setOnCheckedChangeListener(imageToggleListener)
        b.videoToggle.setOnCheckedChangeListener(videoToggleListener)

        // ── Init chip text immediately (avoid blank chips until first toggle) ──
        updateToggleText(b.vbookToggle, b.vbookToggle.isChecked)
        updateToggleText(b.audioToggle, b.audioToggle.isChecked)
        updateToggleText(b.imageToggle, b.imageToggle.isChecked)
        updateToggleText(b.videoToggle, b.videoToggle.isChecked)

        // ── Initial header panel styling (always needed, not gated on layerConfigLoaded) ──
        // Without this, when no book is loaded the header row backgrounds are never styled
        // because loadLayerConfig() (which triggers layerConfigLoadedFlow → updateHeaderPanelStyle)
        // is only called from MainActivity when bookId is non-blank.
        updateHeaderPanelStyle(b.vbookHeaderRow, b.vbookAccentBar, b.vbookLabel, b.vbookToggle.isChecked)
        updateHeaderPanelStyle(b.audioHeaderRow, b.audioAccentBar, b.audioLabel, b.audioToggle.isChecked)
        updateHeaderPanelStyle(b.imageHeaderRow, b.imageAccentBar, b.imageLabel, b.imageToggle.isChecked)
        updateHeaderPanelStyle(b.videoHeaderRow, b.videoAccentBar, b.videoLabel, b.videoToggle.isChecked)

        // ── Header rows (tap to toggle) ──
        b.vbookHeaderRow.setOnClickListener { b.vbookToggle.performClick() }
        b.audioHeaderRow.setOnClickListener { b.audioToggle.performClick() }
        b.imageHeaderRow.setOnClickListener { b.imageToggle.performClick() }
        b.videoHeaderRow.setOnClickListener { b.videoToggle.performClick() }

        // ── Generate buttons ──
        b.generateAllButton.setOnClickListener { onGenerateAllClicked() }
        b.stopAllButton.setOnClickListener { onStopAllClicked() }

        b.generateVBookButton.setOnClickListener { onGenerateVBookClicked() }
        b.stopVBookButton.setOnClickListener { onStopClicked("vbook") }

        b.generateAudioButton.setOnClickListener { onGenerateAudioClicked() }
        b.stopAudioButton.setOnClickListener { onStopClicked("audio") }

        b.generateImageButton.setOnClickListener { onGenerateImageClicked() }
        b.stopImageButton.setOnClickListener { onStopClicked("image") }

        b.generateVideoButton.setOnClickListener { onGenerateVideoClicked() }
        b.stopVideoButton.setOnClickListener { onStopClicked("video") }

        // ── Worker settings buttons (gear icons) ──
        b.vbookSettingsButton.setOnClickListener {
            openVBookSettings()
        }
        b.audioSettingsButton.setOnClickListener {
            openWorkerSettings("audio")
        }
        b.imageSettingsButton.setOnClickListener {
            openWorkerSettings("image")
        }
        b.videoSettingsButton.setOnClickListener {
            openWorkerSettings("video")
        }

        // ── Observe layer config (toggle states) ──
        lifecycleScope.launch {
            viewModel.layerConfigLoadedFlow.collect { loaded ->
                if (loaded) {
                    setToggleChecked(b.vbookToggle, viewModel.vbookEnabled(), vbookToggleListener)
                    updateHeaderPanelStyle(b.vbookHeaderRow, b.vbookAccentBar, b.vbookLabel, viewModel.vbookEnabled())

                    setToggleChecked(b.audioToggle, viewModel.audioEnabled(), audioToggleListener)
                    updateHeaderPanelStyle(b.audioHeaderRow, b.audioAccentBar, b.audioLabel, viewModel.audioEnabled())

                    setToggleChecked(b.imageToggle, viewModel.imageEnabled, imageToggleListener)
                    updateHeaderPanelStyle(b.imageHeaderRow, b.imageAccentBar, b.imageLabel, viewModel.imageEnabled)

                    setToggleChecked(b.videoToggle, viewModel.videoEnabled(), videoToggleListener)
                    updateHeaderPanelStyle(b.videoHeaderRow, b.videoAccentBar, b.videoLabel, viewModel.videoEnabled())
                }
            }
        }

        // ── Book image path (IMAGE_REFERENCES.md §2, §8.1) ──
        lifecycleScope.launch {
            viewModel.imagePathFlow.collect { path ->
                val line = imagePathLine(path)
                b.genImagePath.text = line ?: ""
                b.genImagePath.visibility = if (line != null) View.VISIBLE else View.GONE
            }
        }

        // ── Layer-config PUT in flight (E2E 02.11) ──
        // The chip is blocked until the server confirms the new flags: a
        // second click during the PUT used to race a stale snapshot
        // (image=true for 0.36 s after the user switched it off).
        lifecycleScope.launch {
            viewModel.layerConfigSavingFlow.collect { saving ->
                val alpha = if (saving) 0.5f else 1f
                listOf(b.vbookToggle, b.audioToggle, b.imageToggle, b.videoToggle).forEach {
                    it.isEnabled = !saving
                    it.alpha = alpha
                }
            }
        }

        // ── 409 book_not_registered of PUT /layer-config (VBOOK_V5_API.md §2) ──
        lifecycleScope.launch {
            viewModel.layerConfigErrorFlow.collect { key ->
                if (key == null) return@collect
                Toast.makeText(requireContext(), R.string.layer_config_not_registered, Toast.LENGTH_LONG).show()
                viewModel.consumeLayerConfigError()
            }
        }

        // ── Auto-detect active generation tasks from previous sessions ──
        // При входе на экран Generator проверяем WorkerCounts: если есть
        // активные воркеры (восстановленные backend'ом после restart'а),
        // восстанавливаем UI-состояние: прогресс-бары, таймер, пульсацию.
        lifecycleScope.launch {
            // Небольшая задержка, чтобы backend успел завершить startup recovery
            delay(2_500)
            viewModel.checkAndRestoreGenerationState()
        }

        // ── Init labels with zero counts immediately (avoid flicker) ──
        // Labels start empty in XML; set initial "Audio (0)" values now,
        // before the first API poll completes, to prevent sudden "pop-in"
        // when data arrives.
        b.vbookLabel.text = getString(R.string.generate_section_vbook, 0)
        b.audioLabel.text = getString(R.string.generate_section_audio, 0)
        b.imageLabel.text = getString(R.string.generate_section_image, 0)
        b.videoLabel.text = getString(R.string.generate_section_video, 0)

        // ── Observe worker counts ──
        lifecycleScope.launch {
            val normalColor = requireContext().getColor(R.color.cinema_text_disabled)
            val activeColor = requireContext().getColor(R.color.cinema_accent)
            val errorColor = requireContext().getColor(R.color.cinema_error)

            while (true) {
                try {
                    val counts = withTimeout(PollRequests.POLL_REQUEST_TIMEOUT_MS) {
                        RetrofitClient.api.getWorkerCounts()
                    }
                    val uiState = viewModel.uiState.value
                    val phase = uiState.phase
                    val mode = uiState.mode
                    val isGenerating = phase == PlayerPhase.GENERATING || phase == PlayerPhase.LOADING_BOOK || viewModel.isRegenerating.value

                    updateSectionHeader(
                        icon = b.vbookIcon,
                        label = b.vbookLabel,
                        iconActiveRes = R.drawable.ic_library,
                        iconInactiveRes = R.drawable.ic_library,
                        total = counts.vbook,
                        active = counts.active_vbook,
                        sectionId = R.id.vbookIcon,
                        labelFormat = R.string.generate_section_vbook,
                        isGenerating = isGenerating,
                        isNeeded = true,
                        isEnabled = b.vbookToggle.isChecked,
                        normalColor = normalColor,
                        activeColor = activeColor,
                        errorColor = errorColor
                    )

                    updateSectionHeader(
                        icon = b.audioIcon,
                        label = b.audioLabel,
                        iconActiveRes = R.drawable.ic_volume_up,
                        iconInactiveRes = R.drawable.ic_volume_off,
                        // What THIS user can use, in PHYSICAL units (web parity
                        // 57b1e26c): the backend reports a deduplicated union
                        // (system pool ∪ own private workers, each worker counted
                        // once) as available_*. Falling back to the raw sum would
                        // double-count an own worker with an active public share
                        // policy (D3 lists it in BOTH capacity buckets).
                        total = counts.available_audio ?: (counts.audio + counts.private_audio),
                        active = counts.available_active_audio ?: (counts.active_audio + counts.private_active_audio),
                        sectionId = R.id.audioIcon,
                        labelFormat = R.string.generate_section_audio,
                        isGenerating = isGenerating,
                        isNeeded = mode == "storyboard" || mode == "full" || mode == "image_only",
                        isEnabled = b.audioToggle.isChecked,
                        normalColor = normalColor,
                        activeColor = activeColor,
                        errorColor = errorColor
                    )

                    updateSectionHeader(
                        icon = b.imageIcon,
                        label = b.imageLabel,
                        iconActiveRes = R.drawable.ic_image,
                        iconInactiveRes = R.drawable.ic_image_off,
                        total = counts.available_image ?: (counts.image + counts.private_image),
                        active = counts.available_active_image ?: (counts.active_image + counts.private_active_image),
                        sectionId = R.id.imageIcon,
                        labelFormat = R.string.generate_section_image,
                        isGenerating = isGenerating,
                        isNeeded = mode == "storyboard" || mode == "full" || mode == "image_only",
                        isEnabled = b.imageToggle.isChecked,
                        normalColor = normalColor,
                        activeColor = activeColor,
                        errorColor = errorColor
                    )

                    updateSectionHeader(
                        icon = b.videoIcon,
                        label = b.videoLabel,
                        iconActiveRes = R.drawable.ic_videocam,
                        iconInactiveRes = R.drawable.ic_videocam_off,
                        total = counts.available_video ?: (counts.video + counts.private_video),
                        active = counts.available_active_video ?: (counts.active_video + counts.private_active_video),
                        sectionId = R.id.videoIcon,
                        labelFormat = R.string.generate_section_video,
                        isGenerating = isGenerating,
                        isNeeded = mode == "full",
                        isEnabled = b.videoToggle.isChecked,
                        normalColor = normalColor,
                        activeColor = activeColor,
                        errorColor = errorColor
                    )

                } catch (_: Exception) {
                    // Connection error — stop any stale pulse and leave chips as-is
                    pulseAnimators.values.forEach { it.cancel() }
                    pulseAnimators.clear()
                }
                delay(5_000)
            }
        }

        // ── Polls paused by 401: «sign in» in the summary line (no new screen) ──
        lifecycleScope.launch {
            viewModel.pollsNeedLogin.collect { needLogin ->
                if (needLogin) {
                    binding?.assetsSummary?.apply {
                        text = getString(R.string.gen_login_required)
                        visibility = View.VISIBLE
                    }
                } else {
                    refreshAssetsSummary()
                }
            }
        }

        // ── Reload book data when generation completes (new scenes) ──
        lifecycleScope.launch {
            viewModel.playbackPrepared.collect {
                loadBook()
            }
        }

        // ── Observe progress (poll /generate/progress every 1.5s) ──
        lifecycleScope.launch {
            while (true) {
                // 401 is not a network blip: no polling until sign-in (PollLoginPause).
                if (viewModel.pollsNeedLogin.value) {
                    viewModel.pollsNeedLogin.first { !it }
                    continue
                }
                refreshProgressUi()
                // О1: interruptible — SSE generation_complete / v2 progress and
                // onResume re-poll at once (GenerateViewModel.requestPanelRefresh).
                viewModel.awaitNextPanelPoll(1_500)
            }
        }

        // ── Timer refresh loop (500ms) — updates elapsed time smoothly ──
        lifecycleScope.launch {
            while (true) {
                refreshTimerDisplay()
                delay(500)
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  SECTION HEADER UPDATE
    // ═══════════════════════════════════════════════════════════════

    private fun updateSectionHeader(
        icon: ImageView,
        label: TextView,
        iconActiveRes: Int,
        iconInactiveRes: Int,
        total: Int,
        active: Int,
        sectionId: Int,
        labelFormat: Int,
        isGenerating: Boolean,
        isNeeded: Boolean,
        isEnabled: Boolean = true,
        normalColor: Int,
        activeColor: Int,
        errorColor: Int
    ) {
        label.text = getString(labelFormat, total)

        pulseAnimators[sectionId]?.cancel()
        pulseAnimators.remove(sectionId)

        val tint: Int
        // Error state: generating, needed, but no workers at all
        if (isGenerating && active == 0 && isNeeded && total == 0) {
            tint = errorColor
            icon.alpha = 1f
            icon.setImageResource(iconInactiveRes)
        } else if (active > 0) {
            // Active workers — show normal icon + golden pulsing
            tint = activeColor
            icon.alpha = 1f
            icon.setImageResource(iconActiveRes)
            val pulse = ObjectAnimator.ofFloat(icon, "alpha", 1f, 0.4f, 1f)
            pulse.duration = 1600
            pulse.repeatCount = ObjectAnimator.INFINITE
            pulse.start()
            pulseAnimators[sectionId] = pulse
        } else if (total > 0 && isEnabled) {
            // Worker exists and is enabled — show normal (non-crossed-out) icon, no pulse
            tint = normalColor
            icon.alpha = 1f
            icon.setImageResource(iconActiveRes)
        } else {
            // Worker absent (0) or disabled — show crossed-out icon
            tint = normalColor
            icon.alpha = 1f
            icon.setImageResource(iconInactiveRes)
        }
        icon.imageTintList = android.content.res.ColorStateList.valueOf(tint)
        // The label is a stable text element: it always keeps the panel-state
        // color (workerLabelColor — ON readable, OFF muted) and never pulses or
        // highlights during generation. Only the icon shows error/active (gold
        // pulse) states — matching the mobile web behavior (icon = activity).
        label.setTextColor(workerLabelColor(isEnabled))
    }

    // ═══════════════════════════════════════════════════════════════
    //  PROGRESS RENDERING
    // ═══════════════════════════════════════════════════════════════

    private suspend fun refreshProgressUi() {
        if (binding == null) return
        // No book open: nothing to poll (GET /book//generate/progress was a 401 for an anonymous caller).
        if (viewModel.bookId.isBlank()) return
        val labels = TaskLabels(
            // VBook 5 §5: scenes and pages apart, from by_layer[layer].items.
            itemsCountText = { items ->
                val parts = buildList {
                    if (items != null && items.scenes.total > 0) {
                        add(getString(R.string.progress_items_scenes, items.scenes.done, items.scenes.total))
                    }
                    if (items != null && items.pages.total > 0) {
                        add(getString(R.string.progress_items_pages, items.pages.done, items.pages.total))
                    }
                }
                parts.joinToString(" · ").ifEmpty { null }
            },
            audio = getString(R.string.progress_label_audio),
            image = getString(R.string.progress_label_image),
            video = getString(R.string.progress_label_video),
            generationDone = getString(R.string.generation_done),
            vbookLabel = "VBook, scenes",
            vbookAnalyzing = getString(R.string.progress_vbook_analyzing),
            vbookScenesFormat = { ready, total -> getString(R.string.progress_vbook_scenes, ready, total) },
            vbookStageLabel = { stepType, sceneIndex -> resolveVBookStageLabel(stepType, sceneIndex) },
            reasoningBudget = { provider -> requireContext().heroStr(ReasoningSettings.budgetTextKey(provider)) }
        )

        val uiState = viewModel.uiState.value
        val vbookProg = uiState.vbookProgress
        val hasVBook = vbookProg != null && vbookProg.stage != VBookStage.IDLE

        // О1: one hung request must not stop the 1.5 s loop (the OkHttp read
        // timeout is 15 min for the long bootstrap calls) — 10 s per poll.
        val panel = runCatching {
            withTimeout(PollRequests.POLL_REQUEST_TIMEOUT_MS) {
                // generate API v2: GET /generate/progress (ADR §9 aggregate) → panel rows
                viewModel.repository.getGenerateProgressPanel(viewModel.bookId)
            }
        }.getOrElse { e ->
            viewModel.pollLoginPause.onFailure(e) // 401 → the loop pauses, «sign in» is shown
            return
        }
        val vbookToShow = if (hasVBook) {
            val updated = viewModel.checkVBookAgentStatus()
            if (updated.stage != VBookStage.IDLE) updated else vbookProg
        } else null
        // Window finished (green 100% row displayed): refresh the button label so
        // it offers "Next" (start the next window) during the COMPLETED display
        // instead of "Generate VBook".
        if (vbookToShow?.stage == VBookStage.COMPLETED) {
            updateVBookButtonText()
        }
        val panelState = viewModel.computeProgressRows(panel, vbookToShow, labels)

        when (panelState) {
            is ProgressPanelState.Rows -> renderTaskRowsToSections(panelState.rows)
            is ProgressPanelState.DoneRow -> showSingleDoneRow(getString(R.string.generation_done))
            is ProgressPanelState.Hidden -> clearAllProgressLists()
        }
    }

    /**
     * Show a single "Done" row across all section containers.
     * Clears all previous rows and shows one green done message.
     */
    private fun showSingleDoneRow(label: String) {
        val b = binding ?: return
        val containers = listOf(b.vbookProgressList, b.audioProgressList, b.imageProgressList, b.videoProgressList)
        val greenColor = requireContext().getColor(R.color.cinema_success)
        val globalSec = when {
            viewModel.timerStartedAt > 0L -> (System.currentTimeMillis() - viewModel.timerStartedAt) / 1000L
            viewModel.timerStartedAt == -1L -> viewModel.finalElapsedSeconds
            else -> 0L
        }

        for (container in containers) {
            container.removeAllViews()
            val doneRow = ItemWorkerProgressBinding.inflate(layoutInflater, container, false)
            doneRow.workerName.text = label
            doneRow.workerName.setTextColor(greenColor)
            doneRow.workerCount.visibility = View.GONE
            doneRow.workerPercent.text = "100%"
            doneRow.workerPercent.setTextColor(greenColor)
            doneRow.workerPercent.visibility = View.VISIBLE
            doneRow.workerTimer.text = formatTimerText(globalSec)
            doneRow.workerTimer.visibility = View.VISIBLE
            doneRow.workerProgressBar.isIndeterminate = false
            doneRow.workerProgressBar.setProgressCompat(100, true)
            doneRow.workerProgressBar.setIndicatorColor(greenColor)
            doneRow.workerProgressBar.visibility = View.VISIBLE
            doneRow.workerStopButton.visibility = View.GONE
            container.addView(doneRow.root)
        }
        // Parallel AI Analysis panel stays visible below the Done row while
        // the analysis phase is active (web WorkerSection children parity).
        renderAnalysisPanel()
    }

    /**
     * Refresh timer display on all currently visible worker rows.
     * Called every 500ms from a dedicated coroutine.
     *
     * Rows are tagged with their TaskRow: a done row shows its frozen
     * elapsedSeconds, any other row the live (now - timerStartedAt) value.
     * The retry-pause countdown (GPU retry policy) ticks here too — by the
     * CLIENT clock; the next progress poll re-renders the row.
     */
    private fun refreshTimerDisplay() {
        val b = binding ?: return
        val containers = listOf(b.vbookProgressList, b.audioProgressList, b.imageProgressList, b.videoProgressList)
        val now = System.currentTimeMillis()
        val liveSec = if (viewModel.timerStartedAt > 0L) (now - viewModel.timerStartedAt) / 1000L
            else viewModel.finalElapsedSeconds
        for (container in containers) {
            for (i in 0 until container.childCount) {
                val row = container.getChildAt(i)
                val tag = row.tag as? TaskRow
                // Задача K: a stopped row shows its status in the timer slot.
                if (tag != null && TaskStatusHelpers.isStopped(tag.state)) continue
                row.findViewById<TextView>(R.id.workerTimer)?.let { tv ->
                    tv.text = formatTimerText(if (tag != null && tag.done) tag.elapsedSeconds else liveSec)
                }
                if (tag != null && tag.retrying) {
                    row.findViewById<TextView>(R.id.workerRetryNote)?.let { tv ->
                        val note = retryNoteText(tag, now)
                        tv.text = note ?: ""
                        tv.visibility = if (note != null) View.VISIBLE else View.GONE
                    }
                }
            }
        }
        refreshAnalysisTimers(now)
    }

    /** Localized template for a [TaskStatusHelpers.failureText] key (same key names as web i18n.ts). */
    private fun failureTemplate(key: String): String = getString(when (key) {
        "task_failed_comfy_nodes" -> R.string.task_failed_comfy_nodes
        "task_failed_comfy_model" -> R.string.task_failed_comfy_model
        "task_failed_comfy_rejected" -> R.string.task_failed_comfy_rejected
        "task_failed_transient" -> R.string.task_failed_transient
        "task_failed_oom" -> R.string.task_failed_oom
        else -> R.string.task_failed_unknown
    })

    /** Classified failure reason of a row (terminal for failed, last error while retrying). */
    private fun failureReason(taskRow: TaskRow): String {
        val f = TaskStatusHelpers.failureText(taskRow.errorClass, taskRow.errorCode, taskRow.errorMessage, taskRow.type)
        return TaskStatusHelpers.formatFailureText(failureTemplate(f.key), f.arg)
    }

    /** «Повтор 1/2 через 00:27» / «Повтор…», or null when the row is not retrying. */
    private fun retryNoteText(taskRow: TaskRow, now: Long): String? {
        val retry = TaskStatusHelpers.retryLine(taskRow.retrying, taskRow.retryNo, taskRow.retryMax, taskRow.retryAt, now)
            ?: return null
        return if (retry.key == "task_retrying") {
            getString(R.string.task_retrying, retry.args[0], retry.args[1], retry.args[2])
        } else getString(R.string.task_retrying_now)
    }

    /**
     * GPU retry policy §ТЗ фронтам п.5: an ACTIVE row waiting out a server-side
     * retry pause keeps its spinner/timer; below it — the countdown line and
     * (optionally) the reason of the last error. The client performs no action.
     */
    /** IMAGE_REFERENCES.md §2, §8.1: «Путь книги: по референсам» / «… по тексту: нет ноды с Edit-2511». */
    private fun imagePathLine(p: ImageProfile?): String? {
        if (p == null) return null
        val reason = when {
            p.isReference -> R.string.image_path_reference
            p.isTextNoWorker -> R.string.image_path_text_no_worker
            else -> R.string.image_path_text
        }
        return getString(reason)
    }

    /** IMAGE_REFERENCES.md §5.4: «По тексту: Светлана — одежда не описана». */
    private fun imageRefsTextLine(items: List<GenImageRefsText>): String? =
        GenerateApiV2.imageRefsTextLine(items) { key, args ->
            val res = when (key) {
                "image_ref_text_clothes_empty" -> R.string.image_ref_text_clothes_empty
                "image_ref_text_auto_failed" -> R.string.image_ref_text_auto_failed
                "image_ref_text_auto_exhausted" -> R.string.image_ref_text_auto_exhausted
                "image_ref_text_reference_broken" -> R.string.image_ref_text_reference_broken
                "gen_image_refs_text" -> R.string.gen_image_refs_text
                else -> R.string.image_ref_text_unknown
            }
            if (args.isEmpty()) getString(res) else getString(res, *args.toTypedArray())
        }

    /** AUTO_VOICE_REFERENCE.md: «Готовим голоса: диктор, Иван» / «Пропущено сцен: N — …» (web parity). */
    private fun voiceNoteText(taskRow: TaskRow): String? {
        val parts = mutableListOf<String>()
        taskRow.voicesPreparing?.takeIf { it.isNotEmpty() }?.let { v ->
            val names = v.joinToString(", ") { if (it == "narrator") getString(R.string.voice_narrator_lc) else it }
            parts.add(getString(R.string.gen_voices_preparing, names))
        }
        if (taskRow.voiceSkipped > 0) parts.add(getString(R.string.gen_voice_skipped, taskRow.voiceSkipped))
        // IMAGE_REFERENCES.md §5: the images row — «Готовим референсы: Юра, Анна»
        taskRow.imageRefsPreparing?.let { parts.add(getString(R.string.gen_image_refs_preparing, it)) }
        imageRefsTextLine(taskRow.imageRefsText)?.let { parts.add(it) }
        if (taskRow.imageRefSkipped > 0) parts.add(getString(R.string.gen_image_ref_skipped, taskRow.imageRefSkipped.toString()))
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun bindRetryNotes(rowBinding: ItemWorkerProgressBinding, taskRow: TaskRow) {
        val note = retryNoteText(taskRow, System.currentTimeMillis()) ?: voiceNoteText(taskRow)
        rowBinding.workerRetryNote.text = note ?: ""
        rowBinding.workerRetryNote.visibility = if (note != null) View.VISIBLE else View.GONE
        val hasError = taskRow.errorClass != null || taskRow.errorCode != null || taskRow.errorMessage != null
        if (note != null && hasError) {
            rowBinding.workerCaption.text = failureReason(taskRow)
            rowBinding.workerCaption.visibility = View.VISIBLE
        } else {
            rowBinding.workerCaption.visibility = View.GONE
        }
    }

    private fun renderTaskRowsToSections(rows: List<TaskRow>) {
        val b = binding ?: return
        val vbookContainer = b.vbookProgressList
        val audioContainer = b.audioProgressList
        val imageContainer = b.imageProgressList
        val videoContainer = b.videoProgressList

        vbookContainer.removeAllViews()
        audioContainer.removeAllViews()
        imageContainer.removeAllViews()
        videoContainer.removeAllViews()

        val greenColor = requireContext().getColor(R.color.cinema_success)
        val accentColor = requireContext().getColor(R.color.cinema_accent)
        val textColor = requireContext().getColor(R.color.cinema_text_secondary)
        val mutedColor = requireContext().getColor(R.color.cinema_text_disabled)
        val errorColor = requireContext().getColor(R.color.cinema_error)

        // Задача K: rows removed with «■ Снять» never come back (the backend
        // keeps the cancelled task ~30 s); stopped-row guard bookkeeping.
        lastRenderedRows = rows
        val now = System.currentTimeMillis()
        val stoppedKeys = mutableSetOf<String>()
        val dismissed = viewModel.dismissedTaskIds
        for (taskRow in rows) {
            if (taskRow.taskId != null && taskRow.taskId in dismissed) continue
            val container = when (taskRow.type) {
                "vbook" -> vbookContainer
                "audio" -> audioContainer
                "image" -> imageContainer
                "video" -> videoContainer
                else -> null
            } ?: continue

            val rowBinding = ItemWorkerProgressBinding.inflate(layoutInflater, container, false)
            val row = rowBinding.root

            if (taskRow.state == TaskRowState.CANCELLED || taskRow.cancelled) {
                // Stage 155: a cancelled command — «Отменено», no buttons.
                rowBinding.workerName.text = getString(R.string.task_cancelled) + " — " + scopedTaskLabel(taskRow)
                rowBinding.workerName.setTextColor(errorColor)
                rowBinding.workerCount.visibility = View.GONE
                rowBinding.workerPercent.visibility = View.GONE
                rowBinding.workerTimer.visibility = View.GONE
                rowBinding.workerProgressBar.visibility = View.GONE
                rowBinding.workerStopButton.visibility = View.GONE
            } else if (taskRow.type == "vbook" && taskRow.state == TaskRowState.FAILED) {
                // Failed VBook window (backend agent session `failed`, web parity
                // GeneratePage.VBookFailedRow): the ordinary section status row,
                // red, with the human reason in place of the timer, ↻ repeat this
                // window (the same call as «Генерировать далее», only on tap) and
                // ✕ remove the row. Never disappears / restarts by itself.
                val reason = taskRow.errorMessage
                val status = if (ReasoningSettings.isReasoningBudgetError(reason)) {
                    requireContext().heroStr(ReasoningSettings.budgetTextKey(ReasoningSettings.budgetProvider(reason)))
                } else reason?.takeIf { it.isNotBlank() } ?: getString(R.string.vbook_failed_generic)
                rowBinding.workerName.text = getString(R.string.vbook_failed_row)
                rowBinding.workerName.setTextColor(errorColor)
                rowBinding.workerCount.visibility = View.GONE
                rowBinding.workerPercent.visibility = View.GONE
                rowBinding.workerTimer.text = getString(R.string.task_status_failed, status)
                rowBinding.workerTimer.setTextColor(errorColor)
                rowBinding.workerTimer.ellipsize = android.text.TextUtils.TruncateAt.END
                rowBinding.workerTimer.maxWidth = (resources.displayMetrics.widthPixels * 0.45f).toInt()
                rowBinding.workerTimer.visibility = View.VISIBLE
                rowBinding.workerProgressBar.visibility = View.GONE
                rowBinding.workerCaption.visibility = View.GONE
                bindVBookFailedRowButtons(rowBinding)
                // Tag for refreshTimerDisplay: static row (status, not a timer)
                row.tag = taskRow
                stoppedKeys += GeneratorCommands.stoppedRowKey(taskRow.taskId, taskRow.type, taskRow.chapterId, taskRow.sceneId, taskRow.state)
            } else if (taskRow.state == TaskRowState.FAILED) {
                // Задача K (2026-11-05) — a stopped command (failed) looks like an
                // ordinary progress row: name, ready/total, percent, the bar at its
                // current fill; a short status in place of the timer and two small
                // square icon buttons ▶ «Продолжить» / ■ «Снять». Nothing restarts
                // by itself. (2026-11-28, ORCHESTRATION_V2 этап 4: the blocked /
                // interrupted rows were states of the legacy task registry —
                // orchestration v2 never produces them. Web parity: GeneratePage.)
                val status = getString(R.string.task_status_failed, failureReason(taskRow))
                val pct = taskRow.percent.coerceIn(0, 100)
                rowBinding.workerName.text = scopedTaskLabel(taskRow)
                rowBinding.workerName.setTextColor(textColor)
                rowBinding.workerCount.text = taskRow.countText ?: "${taskRow.ready}/${taskRow.total}"
                rowBinding.workerCount.setTextColor(mutedColor)
                rowBinding.workerCount.visibility = View.VISIBLE
                rowBinding.workerPercent.text = "$pct%"
                rowBinding.workerPercent.setTextColor(textColor)
                rowBinding.workerPercent.visibility = View.VISIBLE
                rowBinding.workerTimer.text = status
                rowBinding.workerTimer.setTextColor(if (taskRow.state == TaskRowState.FAILED) errorColor else textColor)
                rowBinding.workerTimer.ellipsize = android.text.TextUtils.TruncateAt.END
                rowBinding.workerTimer.maxWidth = (resources.displayMetrics.widthPixels * 0.45f).toInt()
                rowBinding.workerTimer.visibility = View.VISIBLE
                rowBinding.workerProgressBar.visibility = View.VISIBLE
                rowBinding.workerProgressBar.isIndeterminate = false
                rowBinding.workerProgressBar.setProgressCompat(pct, false)
                rowBinding.workerProgressBar.setIndicatorColor(mutedColor)
                bindStoppedRowButtons(rowBinding, taskRow, now)
                // Tag: refreshTimerDisplay skips stopped rows (status, not a timer)
                row.tag = taskRow
                stoppedKeys += GeneratorCommands.stoppedRowKey(taskRow.taskId, taskRow.type, taskRow.chapterId, taskRow.sceneId, taskRow.state)
                // §ТЗ фронтам п.4: the scene the command died on, from the
                // already loaded book (not repeated for a single-scene scope).
                val caption = if (taskRow.state == TaskRowState.FAILED && taskRow.scope != "current_scene")
                    TaskStatusHelpers.failedSceneCaption(bookData, taskRow.failedScene) else null
                rowBinding.workerCaption.text = caption ?: ""
                rowBinding.workerCaption.visibility = if (caption != null) View.VISIBLE else View.GONE
            } else if (taskRow.indeterminate) {
                rowBinding.workerName.text = scopedTaskLabel(taskRow)
                rowBinding.workerName.setTextColor(textColor)
                rowBinding.workerCount.visibility = View.GONE
                rowBinding.workerPercent.visibility = View.GONE
                rowBinding.workerTimer.text = formatTimerText(taskRow.elapsedSeconds)
                rowBinding.workerTimer.visibility = View.VISIBLE
                rowBinding.workerProgressBar.visibility = View.VISIBLE
                rowBinding.workerProgressBar.isIndeterminate = true
                rowBinding.workerProgressBar.setIndicatorColor(accentColor)
                rowBinding.workerStopButton.visibility = View.VISIBLE
                setupTaskStopButton(rowBinding.workerStopButton, row, taskRow)
                // Tag for refreshTimerDisplay: TaskRow = live, compute from timerStartedAt
                row.tag = taskRow
                bindRetryNotes(rowBinding, taskRow)
            } else if (taskRow.done) {
                rowBinding.workerName.text = getString(R.string.generation_done) + " — " + scopedTaskLabel(taskRow)
                rowBinding.workerName.setTextColor(greenColor)
                rowBinding.workerCount.text = taskRow.countText ?: "${taskRow.ready}/${taskRow.total}"
                rowBinding.workerCount.setTextColor(greenColor)
                rowBinding.workerCount.visibility = View.VISIBLE
                rowBinding.workerPercent.text = "100%"
                rowBinding.workerPercent.setTextColor(greenColor)
                rowBinding.workerPercent.visibility = View.VISIBLE
                rowBinding.workerTimer.text = formatTimerText(taskRow.elapsedSeconds)
                rowBinding.workerTimer.visibility = View.VISIBLE
                rowBinding.workerProgressBar.visibility = View.VISIBLE
                rowBinding.workerProgressBar.isIndeterminate = false
                rowBinding.workerProgressBar.setProgressCompat(100, true)
                rowBinding.workerProgressBar.setIndicatorColor(greenColor)
                rowBinding.workerStopButton.visibility = View.GONE
                // Tag for refreshTimerDisplay: done → frozen elapsedSeconds
                row.tag = taskRow
            } else {
                rowBinding.workerName.text = scopedTaskLabel(taskRow)
                rowBinding.workerName.setTextColor(textColor)
                rowBinding.workerCount.text = taskRow.countText ?: "${taskRow.ready}/${taskRow.total}"
                rowBinding.workerCount.setTextColor(mutedColor)
                rowBinding.workerCount.visibility = View.VISIBLE
                rowBinding.workerPercent.text = "${taskRow.percent}%"
                rowBinding.workerPercent.setTextColor(accentColor)
                rowBinding.workerPercent.visibility = View.VISIBLE
                rowBinding.workerTimer.text = formatTimerText(taskRow.elapsedSeconds)
                rowBinding.workerTimer.visibility = View.VISIBLE
                rowBinding.workerProgressBar.visibility = View.VISIBLE
                rowBinding.workerProgressBar.isIndeterminate = false
                rowBinding.workerProgressBar.setProgressCompat(taskRow.percent, true)
                rowBinding.workerProgressBar.setIndicatorColor(accentColor)
                rowBinding.workerStopButton.visibility = View.VISIBLE
                setupTaskStopButton(rowBinding.workerStopButton, row, taskRow)
                // Tag for refreshTimerDisplay: TaskRow = live, compute from timerStartedAt
                row.tag = taskRow
                bindRetryNotes(rowBinding, taskRow)
            }

            container.addView(row)
        }
        stoppedRowGuard.retain(stoppedKeys)

        // Parallel AI Analysis per-task panel (web parity f661a922) — renders
        // below the regular rows; nothing attached in sequential mode.
        renderAnalysisPanel()
    }

    private fun clearAllProgressLists() {
        val b = binding ?: return
        b.vbookProgressList.removeAllViews()
        b.audioProgressList.removeAllViews()
        b.imageProgressList.removeAllViews()
        b.videoProgressList.removeAllViews()
        renderAnalysisPanel()
    }

    // ═══════════════════════════════════════════════════════════════
    //  PARALLEL AI ANALYSIS PANEL (Milestone #2, web parity f661a922)
    // ═══════════════════════════════════════════════════════════════

    private val ANALYSIS_PANEL_TAG = "analysisPanel"

    /**
     * Render the per-task analysis panel into the VBook section's progress
     * list, below the regular worker rows. Native re-implementation of the
     * web AnalysisProgressPanel — NOT a literal copy of the CSS layout.
     *
     * Sequential compatibility: renders NOTHING when analysisMode is
     * "sequential" or when no analysis phase has been observed — the legacy
     * single indeterminate VBook row UI stays untouched.
     */
    private fun renderAnalysisPanel() {
        val b = binding ?: return
        val container = b.vbookProgressList

        // Remove the previous panel first — the caller paths clear the
        // containers each 1.5s pass, but each pass re-attaches a fresh panel.
        container.findViewWithTag<View>(ANALYSIS_PANEL_TAG)?.let { container.removeView(it) }

        val ap = viewModel.uiState.value.analysisProgress
        if (viewModel.analysisMode != "parallel" || ap == null || !ap.active) {
            analysisRowRefs = emptyList()
            analysisOverallRef = null
            return
        }

        val accentColor = requireContext().getColor(R.color.cinema_accent)
        val greenColor = requireContext().getColor(R.color.cinema_success)
        val errorColor = requireContext().getColor(R.color.cinema_error)
        val textColor = requireContext().getColor(R.color.cinema_text_secondary)
        val mutedColor = requireContext().getColor(R.color.cinema_text_disabled)

        val panel = ViewAnalysisPanelBinding.inflate(layoutInflater, container, false)
        panel.root.tag = ANALYSIS_PANEL_TAG
        panel.analysisPanelTitle.text = getString(R.string.progress_analysis_section_title)

        val refs = mutableListOf<AnalysisRowRef>()
        for (id in AnalysisTaskId.entries) {
            val row = ap.tasks[id] ?: continue
            val rowBinding = ItemAnalysisTaskRowBinding.inflate(
                layoutInflater, panel.analysisPanelRows, false
            )

            val (glyph, glyphColor, statusLabel, statusColor) = when (row.status) {
                AnalysisStatus.COMPLETED -> Quadruple("✓", greenColor, getString(R.string.progress_analysis_status_completed), greenColor)
                AnalysisStatus.FAILED -> Quadruple("✗", errorColor, getString(R.string.progress_analysis_status_failed), errorColor)
                AnalysisStatus.CANCELLED -> Quadruple("✗", mutedColor, getString(R.string.progress_analysis_status_cancelled), mutedColor)
                AnalysisStatus.RUNNING -> Quadruple("●", accentColor, getString(R.string.progress_analysis_status_running), accentColor)
                AnalysisStatus.PENDING -> Quadruple("○", mutedColor, getString(R.string.progress_analysis_status_pending), mutedColor)
            }
            rowBinding.analysisStatusIcon.text = glyph
            rowBinding.analysisStatusIcon.setTextColor(glyphColor)
            rowBinding.analysisName.text = analysisTaskLabel(id)
            rowBinding.analysisStatus.text = statusLabel
            rowBinding.analysisStatus.setTextColor(statusColor)

            when (row.status) {
                AnalysisStatus.RUNNING -> {
                    // No granular progress for LLM calls — indeterminate bar,
                    // no % text (web parity).
                    rowBinding.analysisPercent.visibility = View.GONE
                    rowBinding.analysisBar.isIndeterminate = true
                    rowBinding.analysisBar.setIndicatorColor(accentColor)
                    rowBinding.analysisBar.visibility = View.VISIBLE
                }
                AnalysisStatus.COMPLETED -> {
                    rowBinding.analysisPercent.text = "100%"
                    rowBinding.analysisPercent.setTextColor(greenColor)
                    rowBinding.analysisBar.isIndeterminate = false
                    rowBinding.analysisBar.setProgressCompat(100, true)
                    rowBinding.analysisBar.setIndicatorColor(greenColor)
                }
                AnalysisStatus.FAILED, AnalysisStatus.CANCELLED -> {
                    // Bar shows full but with error/cancel tint — the row
                    // stopped moving while the failure stays visible.
                    rowBinding.analysisPercent.text = "100%"
                    rowBinding.analysisPercent.setTextColor(if (row.status == AnalysisStatus.FAILED) errorColor else mutedColor)
                    rowBinding.analysisBar.isIndeterminate = false
                    rowBinding.analysisBar.setProgressCompat(100, true)
                    rowBinding.analysisBar.setIndicatorColor(if (row.status == AnalysisStatus.FAILED) errorColor else mutedColor)
                }
                AnalysisStatus.PENDING -> {
                    rowBinding.analysisPercent.text = "0%"
                    rowBinding.analysisPercent.setTextColor(mutedColor)
                    rowBinding.analysisBar.isIndeterminate = false
                    rowBinding.analysisBar.setProgressCompat(0, false)
                    rowBinding.analysisBar.setIndicatorColor(mutedColor)
                }
            }

            if (row.status == AnalysisStatus.FAILED && !row.error.isNullOrBlank()) {
                // reasoning_budget_exhausted — plain words; who can fix it follows the
                // provider (owner, step 6): personal → a tap opens the provider settings,
                // system → «ask the administrator» (web ReasoningBudgetNotice).
                if (ReasoningSettings.isReasoningBudgetError(row.error)) {
                    val provider = ReasoningSettings.budgetProvider(row.error)
                    val ctx = requireContext()
                    val text = ctx.heroStr(ReasoningSettings.budgetTextKey(provider))
                    if (ReasoningSettings.linksToSettings(provider)) {
                        rowBinding.analysisError.text = "$text ${ctx.heroStr("reasoning_budget_link")} ›"
                        rowBinding.analysisError.setOnClickListener { openAiProviderSettings() }
                    } else {
                        rowBinding.analysisError.text = text
                        rowBinding.analysisError.setOnClickListener(null)
                    }
                } else {
                    rowBinding.analysisError.text = getString(R.string.progress_analysis_failed_detail, row.error)
                    rowBinding.analysisError.setOnClickListener(null)
                }
                rowBinding.analysisError.setTextColor(errorColor)
                rowBinding.analysisError.visibility = View.VISIBLE
            } else {
                rowBinding.analysisError.visibility = View.GONE
            }

            rowBinding.analysisTimer.text = formatTimerText(analysisElapsedSeconds(row.startedAt, row.finishedAt, System.currentTimeMillis()))
            panel.analysisPanelRows.addView(rowBinding.root)
            refs.add(AnalysisRowRef(rowBinding.analysisTimer, row.startedAt, row.finishedAt))
        }
        analysisRowRefs = refs

        // ── Overall row (web OverallRow parity) ──
        val overall = ItemAnalysisOverallRowBinding.inflate(
            layoutInflater, panel.analysisOverallContainer, false
        )
        overall.analysisOverallLabel.text = getString(R.string.progress_analysis_overall)

        val pct = analysisOverallPercent(ap)
        val allTerminal = ap.allTerminal
        val hasFailure = ap.failedTasks > 0
        val overallColor = when {
            hasFailure && allTerminal -> errorColor
            allTerminal -> greenColor
            else -> accentColor
        }
        overall.analysisOverallPercent.text = "$pct%"
        overall.analysisOverallPercent.setTextColor(overallColor)
        overall.analysisOverallBar.isIndeterminate = false
        overall.analysisOverallBar.setProgressCompat(pct, true)
        overall.analysisOverallBar.setIndicatorColor(overallColor)

        val phaseSec = analysisElapsedSeconds(ap.phaseStartedAt, ap.phaseFinishedAt, System.currentTimeMillis())
        overall.analysisOverallTimer.text = formatTimerText(phaseSec)

        // "Total analysis time" caption — only once every task is terminal.
        if (allTerminal) {
            overall.analysisOverallTotal.text = getString(R.string.progress_analysis_total_time, formatTimerText(phaseSec))
            overall.analysisOverallTotal.setTextColor(if (hasFailure) errorColor else textColor)
            overall.analysisOverallTotal.visibility = View.VISIBLE
        } else {
            overall.analysisOverallTotal.visibility = View.GONE
        }
        panel.analysisOverallContainer.addView(overall.root)
        analysisOverallRef = AnalysisOverallRef(overall.analysisOverallTimer, ap.phaseStartedAt, ap.phaseFinishedAt)

        container.addView(panel.root)
    }

    /** Live/frozen elapsed seconds for one analysis row (web elapsedSeconds parity). */
    private fun analysisElapsedSeconds(startedAt: Long?, finishedAt: Long?, nowMs: Long): Long {
        if (startedAt == null) return 0
        val end = finishedAt ?: nowMs
        return (end - startedAt).coerceAtLeast(0) / 1000
    }

    /** Update the panel's timers without rebuilding rows — called every 500ms. */
    private fun refreshAnalysisTimers(nowMs: Long) {
        for (ref in analysisRowRefs) {
            ref.timer.text = formatTimerText(analysisElapsedSeconds(ref.startedAt, ref.finishedAt, nowMs))
        }
        analysisOverallRef?.let { ref ->
            ref.timer.text = formatTimerText(analysisElapsedSeconds(ref.phaseStartedAt, ref.phaseFinishedAt, nowMs))
        }
    }

    /** Localized task name for a parallel-analysis task id (backend wire id). */
    private fun analysisTaskLabel(id: AnalysisTaskId): String = when (id) {
        AnalysisTaskId.CHARACTERS -> getString(R.string.progress_analysis_task_characters)
        AnalysisTaskId.LOCATIONS -> getString(R.string.progress_analysis_task_locations)
        AnalysisTaskId.VOICES -> getString(R.string.progress_analysis_task_voices)
    }

    /** Minimal 4-tuple for the status style table above. */
    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private var _highlightColor: Int = 0
    private var _highlightedRow: View? = null

    private fun setupTaskStopButton(
        stopButton: ImageButton,
        row: View,
        rowData: TaskRow
    ) {
        stopButton.setOnClickListener { view ->
            if (_highlightColor == 0) {
                val errColor = requireContext().getColor(R.color.cinema_error)
                _highlightColor = (errColor and 0x00FFFFFF) or (0x1F shl 24)
            }
            _highlightedRow?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            _highlightedRow = row
            row.setBackgroundColor(_highlightColor)

            val popup = PopupMenu(requireContext(), view, android.view.Gravity.END)
            popup.menu.add(0, 1, 0, getString(R.string.worker_stop_menu_cancel))
            popup.setOnDismissListener {
                _highlightedRow?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                _highlightedRow = null
            }
            popup.setOnMenuItemClickListener { _ ->
                _highlightedRow?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                _highlightedRow = null
                viewModel.cancelTask(rowData.type, rowData.taskId)
                Log.i(TAG, "Task cancelled via popup: type=${rowData.type} task=${rowData.taskId}")
                true
            }
            popup.show()
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  VBOOK STAGE STATUS LOCALIZATION
    // ═══════════════════════════════════════════════════════════════

    /**
     * Map a machine VBook stage id (SSE `stage` / agent-status `step_type`) to a
     * localized status string. Returns null for unknown ids so the caller falls
     * back to the backend progress message / generic label. Keep the wire-id
     * table in sync with mobile web i18n.ts (VBOOK_STAGE_KEYS).
     */
    private fun resolveVBookStageLabel(stepType: String?, sceneIndex: Int): String? {
        val sceneNum = (sceneIndex + 1).coerceAtLeast(1)
        return when (stepType) {
            "analyze_structure", "analyzing", "analyzing_structure" ->
                getString(R.string.progress_vbook_stage_analyzing_structure)
            "analyze_characters", "extracting_chars" ->
                getString(R.string.progress_vbook_stage_extracting_chars)
            "analyze_locations", "extracting_locs" ->
                getString(R.string.progress_vbook_stage_extracting_locs)
            "create_scenes", "creating_scenes" ->
                getString(R.string.progress_vbook_stage_creating_scenes)
            "create_units", "creating_units" ->
                getString(R.string.progress_vbook_stage_creating_units, sceneNum)
            "create_visual_prompts", "creating_visuals" ->
                getString(R.string.progress_vbook_stage_creating_visuals, sceneNum)
            "generate_voices", "voice_generation" ->
                getString(R.string.progress_vbook_stage_voice_generation)
            "reconcile_passports", "passport_reconciliation" ->
                getString(R.string.progress_vbook_stage_passport_reconciliation)
            "reconcile_video_actions", "video_action_reconciliation" ->
                getString(R.string.progress_vbook_stage_video_action_reconciliation)
            "polish_storyboard", "polishing_storyboard" ->
                getString(R.string.progress_vbook_stage_polishing_storyboard)
            "polish_video_actions", "video_action_polish" ->
                getString(R.string.progress_vbook_stage_video_action_polish)
            "repair_fantasy_snakes", "fantasy_snake_repair" ->
                getString(R.string.progress_vbook_stage_fantasy_snake_repair)
            "cancelled" ->
                getString(R.string.progress_vbook_stage_cancelled)
            else -> null
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  ACTIONS
    // ═══════════════════════════════════════════════════════════════

    private fun onGenerateAllClicked() {
        val bookId = viewModel.bookId
        if (bookId.isBlank()) {
            Toast.makeText(requireContext(), R.string.file_status_opening, Toast.LENGTH_SHORT).show()
            return
        }
        // Build list of actually enabled layers based on toggle switches
        val enabledLayers = buildList {
            if (viewModel.vbookEnabled()) add(getString(R.string.worker_vbook))
            if (viewModel.audioEnabled()) add(getString(R.string.progress_label_audio))
            if (viewModel.imageEnabled) add(getString(R.string.progress_label_image))
            if (viewModel.videoEnabled()) add(getString(R.string.progress_label_video))
        }
        val layersText = enabledLayers.joinToString(" → ")

        // Show scope dialog — applies to the GPU stages after VBook completes
        showScopeDialog(twoModes = false) { scope, _, _, _ ->
            onGenerateVBookClicked()
            val scopeLabel = when (scope) {
                "current_scene" -> getString(R.string.scope_current_scene)
                "current_chapter" -> getString(R.string.scope_current_chapter)
                "from_current_scene" -> getString(R.string.scope_from_current_scene)
                else -> getString(R.string.scope_whole_book)
            }
            Toast.makeText(requireContext(), getString(R.string.generate_all_started, layersText, scopeLabel), Toast.LENGTH_SHORT).show()
        }
    }

    private fun onStopAllClicked() {
        Log.i(TAG, "Stop All clicked — stopping all generation")
        viewModel.cancelGeneration()
    }

    private fun onGenerateVBookClicked() {
        val bookId = viewModel.bookId
        if (bookId.isBlank()) {
            Toast.makeText(requireContext(), R.string.file_status_opening, Toast.LENGTH_SHORT).show()
            return
        }
        viewModel.startVBookGeneration()
        updateVBookButtonText()
        Toast.makeText(requireContext(), getString(R.string.generate_started_vbook), Toast.LENGTH_SHORT).show()
    }

    private fun updateVBookButtonText() {
        val b = binding ?: return
        // Show "Next" if the book already has scenes/content, regardless of local click flag
        val hasExistingContent = bookData?.chapters?.orEmpty()?.any { ch ->
            ch.scenes?.orEmpty()?.isNotEmpty() == true
        } == true
        // Manual per-window mode: while a window's green COMPLETED row is shown
        // the session is still regenerating (isRegenerating stays true until the
        // row's 10s display window finalises it) — the button must still offer
        // "Next" (start the next window, fresh timer) during that display.
        val vbookWindowDone = viewModel.uiState.value.vbookProgress?.stage == VBookStage.COMPLETED
        if (hasExistingContent && (!viewModel.isRegenerating.value || vbookWindowDone)) {
            b.generateVBookButton.text = getString(R.string.generate_vbook_next)
        } else {
            b.generateVBookButton.text = getString(R.string.generate_vbook)
        }
    }

    private fun onGenerateAudioClicked() {
        val bookId = viewModel.bookId
        if (bookId.isBlank()) {
            Toast.makeText(requireContext(), R.string.file_status_opening, Toast.LENGTH_SHORT).show()
            return
        }
        if (!viewModel.audioEnabled()) {
            Toast.makeText(requireContext(), R.string.generate_audio_disabled, Toast.LENGTH_SHORT).show()
            return
        }
        showScopeDialog(twoModes = true) { scope, chId, scId, mode ->
            viewModel.startGeneration(
                GenerateViewModel.GenerationRequest(workerTypes = listOf("audio"), scope = scope, chapterId = chId, sceneId = scId, pageChapterId = currentPageChapterId(), mode = mode),
                GeneratorCommands.userAction(GeneratorCommands.SOURCE_SCOPE_DIALOG)
            ) { result -> showGenerationResult(result, R.string.progress_label_audio) }
        }
    }

    private fun onGenerateImageClicked() {
        val bookId = viewModel.bookId
        if (bookId.isBlank()) {
            Toast.makeText(requireContext(), R.string.file_status_opening, Toast.LENGTH_SHORT).show()
            return
        }
        if (!viewModel.imageEnabled) {
            Toast.makeText(requireContext(), R.string.generate_image_disabled, Toast.LENGTH_SHORT).show()
            return
        }
        showScopeDialog(twoModes = true) { scope, chId, scId, mode ->
            viewModel.startGeneration(
                GenerateViewModel.GenerationRequest(workerTypes = listOf("image"), scope = scope, chapterId = chId, sceneId = scId, pageChapterId = currentPageChapterId(), mode = mode),
                GeneratorCommands.userAction(GeneratorCommands.SOURCE_SCOPE_DIALOG)
            ) { result -> showGenerationResult(result, R.string.progress_label_image) }
        }
    }

    private fun onGenerateVideoClicked() {
        val bookId = viewModel.bookId
        if (bookId.isBlank()) {
            Toast.makeText(requireContext(), R.string.file_status_opening, Toast.LENGTH_SHORT).show()
            return
        }
        if (!viewModel.videoEnabled()) {
            Toast.makeText(requireContext(), R.string.generate_video_disabled, Toast.LENGTH_SHORT).show()
            return
        }
        showScopeDialog(twoModes = true) { scope, chId, scId, mode ->
            viewModel.startGeneration(
                GenerateViewModel.GenerationRequest(workerTypes = listOf("video"), scope = scope, chapterId = chId, sceneId = scId, pageChapterId = currentPageChapterId(), mode = mode),
                GeneratorCommands.userAction(GeneratorCommands.SOURCE_SCOPE_DIALOG)
            ) { result -> showGenerationResult(result, R.string.progress_label_video) }
        }
    }

    /** Toast for a POST /generate outcome. Stage 155: 409 layer_disabled says
     *  which layer to switch on instead of a generic failure. */
    private fun showGenerationResult(result: GenerateViewModel.GenerationResult, layerLabelRes: Int) {
        val ctx = context ?: return
        when (result) {
            is GenerateViewModel.GenerationResult.Started ->
                if (!result.existing && result.jobsCreated == 0 && result.skippedReady > 0) {
                    // mode missing and everything in scope is ready — say so instead of «started»
                    Toast.makeText(ctx, getString(R.string.generate_nothing_missing, result.skippedReady), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(ctx, getString(R.string.generate_started_layer, getString(layerLabelRes)), Toast.LENGTH_SHORT).show()
                }
            is GenerateViewModel.GenerationResult.Failed ->
                Toast.makeText(ctx, getString(R.string.generate_start_failed, result.message), Toast.LENGTH_LONG).show()
            is GenerateViewModel.GenerationResult.LayerDisabled -> {
                val labels = result.workerTypes.joinToString("», «") { getString(layerLabelResFor(it)) }
                Toast.makeText(ctx, getString(R.string.generate_layer_disabled, labels), Toast.LENGTH_LONG).show()
            }
            // 2026-11-24: 422 book_has_no_text — our own text by code, never "HTTP 422".
            is GenerateViewModel.GenerationResult.BookHasNoText ->
                Toast.makeText(ctx, getString(R.string.generate_book_has_no_text), Toast.LENGTH_LONG).show()
            // AUTO_VOICE_REFERENCE.md: our own text (was the English server message)
            is GenerateViewModel.GenerationResult.VoiceRequired -> {
                val who = result.characterIds.joinToString(", ") { if (it == "narrator") getString(R.string.voice_narrator_lc) else it }
                val res = if (result.autoExhausted) R.string.voice_auto_exhausted else R.string.voice_ref_required
                Toast.makeText(ctx, getString(res, who), Toast.LENGTH_LONG).show()
            }
            is GenerateViewModel.GenerationResult.ImageRefRequired -> {
                val res = if (result.autoExhausted) R.string.image_ref_exhausted else R.string.image_ref_required
                Toast.makeText(ctx, getString(res, result.characterIds.joinToString(", ")), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun layerLabelResFor(type: String): Int = when (type) {
        "audio" -> R.string.progress_label_audio
        "video" -> R.string.progress_label_video
        else -> R.string.progress_label_image
    }

    /** Stage 155 — «Повторить» / «Продолжить»: a NEW explicit command (same type + scope). */
    private fun onRetryRow(taskRow: TaskRow, onDone: () -> Unit = {}) {
        val type = TaskStatusHelpers.commandWorkerType(taskRow.type) ?: return onDone()
        val sent = viewModel.retryStoppedTask(taskRow, GeneratorCommands.userAction(GeneratorCommands.SOURCE_RETRY_ROW)) { result ->
            onDone()
            showGenerationResult(result, layerLabelResFor(type))
        }
        if (!sent) onDone()
    }

    /** Задача K — double-tap guard state of the stopped rows (re-inflated every poll). */
    private val stoppedRowGuard = GeneratorCommands.StoppedRowGuard()
    private var lastRenderedRows: List<TaskRow> = emptyList()

    /** ↻ «Повторить это окно» / ✕ «Снять» of the failed VBook row (same 400 ms
     *  guard as the stopped rows; the row is re-inflated every poll). */
    private fun bindVBookFailedRowButtons(rowBinding: ItemWorkerProgressBinding) {
        val key = "vbook:failed"
        stoppedRowGuard.onRendered(key, System.currentTimeMillis())
        rowBinding.workerContinueButton.visibility = View.VISIBLE
        rowBinding.workerContinueButton.contentDescription = getString(R.string.vbook_failed_retry)
        rowBinding.workerContinueButton.setOnClickListener {
            if (!stoppedRowGuard.accept(key, System.currentTimeMillis())) return@setOnClickListener
            stoppedRowGuard.begin(key)
            viewModel.startVBookGeneration()
            stoppedRowGuard.end(key)
        }
        rowBinding.workerStopButton.visibility = View.VISIBLE
        rowBinding.workerStopButton.contentDescription = getString(R.string.task_dismiss)
        rowBinding.workerStopButton.setOnClickListener {
            if (!stoppedRowGuard.accept(key, System.currentTimeMillis())) return@setOnClickListener
            viewModel.dismissVBookFailure()
            renderTaskRowsToSections(lastRenderedRows)
        }
    }

    /** ▶ «Продолжить» / ■ «Снять» of a stopped row (same size/style as the active ■). */
    private fun bindStoppedRowButtons(rowBinding: ItemWorkerProgressBinding, taskRow: TaskRow, now: Long) {
        val key = GeneratorCommands.stoppedRowKey(taskRow.taskId, taskRow.type, taskRow.chapterId, taskRow.sceneId, taskRow.state)
        stoppedRowGuard.onRendered(key, now)
        rowBinding.workerContinueButton.visibility = View.VISIBLE
        rowBinding.workerContinueButton.contentDescription = getString(R.string.task_continue)
        rowBinding.workerContinueButton.setOnClickListener { onContinueStoppedRow(key, taskRow) }
        rowBinding.workerStopButton.visibility = View.VISIBLE
        rowBinding.workerStopButton.contentDescription = getString(R.string.task_dismiss)
        rowBinding.workerStopButton.setOnClickListener { onDismissStoppedRow(key, taskRow) }
    }

    /** ▶ — exactly one POST /generate through onRetryRow (guarded: 400 ms / in flight). */
    private fun onContinueStoppedRow(key: String, taskRow: TaskRow) {
        if (!stoppedRowGuard.accept(key, System.currentTimeMillis())) {
            Log.i(TAG, "stopped row: ▶ ignored (double tap / in flight) task=${taskRow.taskId}")
            return
        }
        stoppedRowGuard.begin(key)
        onRetryRow(taskRow) { stoppedRowGuard.end(key) }
    }

    /** ■ — the existing task cancel (cancel-worker by task_id); on success the row disappears. */
    private fun onDismissStoppedRow(key: String, taskRow: TaskRow) {
        if (!stoppedRowGuard.accept(key, System.currentTimeMillis())) {
            Log.i(TAG, "stopped row: ■ ignored (double tap / in flight) task=${taskRow.taskId}")
            return
        }
        stoppedRowGuard.begin(key)
        viewModel.dismissStoppedTask(taskRow) { ok ->
            stoppedRowGuard.end(key)
            if (binding == null) return@dismissStoppedTask
            if (ok) renderTaskRowsToSections(lastRenderedRows)
            else Toast.makeText(requireContext(), getString(R.string.task_dismiss_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun onStopClicked(type: String) {
        Log.i(TAG, "Stop clicked for type=$type")
        viewModel.cancelTask(type)
    }

    private fun openVBookSettings() {
        val fragment = VBookSettingsFragment()
        parentFragmentManager.beginTransaction()
            .add(R.id.nav_host_container, fragment, "VBookSettingsFragment")
            .addToBackStack(null)
            .commit()
    }

    private fun openWorkerSettings(workerType: String) {
        val fragment = WorkerSettingsFragment.newInstance(workerType)
        parentFragmentManager.beginTransaction()
            .add(R.id.nav_host_container, fragment, "WorkerSettingsFragment")
            .addToBackStack(null)
            .commit()
    }

    /** The chapter of the current page (null for the cover) — VBook 5 §7: a page scope
     *  starts at its chapter; the server maps a page pair to `_pages`/`page_id`. */
    private fun currentPageChapterId(): String? {
        val pos = SharedPositionManager.current.value
        if (pos.chapterId != PAGES_CHAPTER) return null
        return bookData?.pageChapterId(pos.sceneId)
    }

    private fun scopedTaskLabel(taskRow: TaskRow): String {
        val target = when (taskRow.scope) {
            "current_scene" -> taskRow.sceneLabel
            "current_chapter" -> taskRow.chapterLabel
            "from_current_scene" -> {
                val start = taskRow.sceneLabel
                val end = taskRow.endSceneLabel
                if (start != null && end != null && start != end) {
                    "$start — $end"
                } else if (start != null) {
                    "$start+"
                } else {
                    null
                }
            }
            else -> null
        }
        return if (target.isNullOrBlank()) taskRow.label else "${taskRow.label} · $target"
    }

    /** Theme detection (mirrors the old inline check): the app uses setTheme()
     *  (not system uiMode), so inspect the resolved colorSurface brightness:
     *  dark → #1B1816, light → #FAF7F0. */
    private fun isDarkTheme(): Boolean {
        val surfaceColor = MaterialColors.getColor(requireContext(), com.google.android.material.R.attr.colorSurface, 0)
        val brightness = android.graphics.Color.red(surfaceColor) +
            android.graphics.Color.green(surfaceColor) +
            android.graphics.Color.blue(surfaceColor)
        return brightness < 384 // threshold between dark (~73) and light (~737)
    }

    /** Base label color for the worker panel header — same principle in both
     *  themes (shared secondary tone when enabled, muted when disabled):
     *  dark ON #B8AFA3 / OFF #989084, light ON #6B6258 / OFF #8E867A.
     *  Applied always, including during generation: the label stays a stable
     *  text element — only the icon carries error/active (gold pulse) states. */
    private fun workerLabelColor(isEnabled: Boolean): Int {
        val ctx = requireContext()
        return if (!isDarkTheme()) {
            ctx.getColor(if (isEnabled) R.color.cinema_light_worker_label_on else R.color.cinema_light_worker_label_off)
        } else {
            ctx.getColor(if (isEnabled) R.color.cinema_worker_label_on else R.color.cinema_worker_label_off)
        }
    }

    /**
     * Style a worker section header row as a unified interactive panel.
     *
     * When [isEnabled]:
     *   - Accent bar turns gold (cinema_accent) — clear active indicator
     *   - Background gets a slightly darker shade than the inactive panel
     *   - Label takes the readable secondary tone (workerLabelColor)
     * When disabled:
     *   - Accent bar dims to outline variant — subtle, unobtrusive
     *   - Background stays at the default neutral shade
     *   - Label becomes muted
     *
     * Gold is reserved for accent elements (bar, label, icon) and no longer
     * used for the panel background, so the gold accents remain visually distinct.
     */
    private fun updateHeaderPanelStyle(headerRow: View, accentBar: View, label: TextView, isEnabled: Boolean) {
        val ctx = requireContext()
        val isDark = isDarkTheme()

        val accentColor = if (isEnabled) {
            ctx.getColor(R.color.cinema_accent)
        } else {
            ctx.getColor(if (isDark) R.color.cinema_outline_variant else R.color.cinema_light_outline_variant)
        }
        val bgColor = if (isEnabled) {
            ctx.getColor(if (isDark) R.color.cinema_worker_panel_on else R.color.cinema_light_worker_panel_on)
        } else {
            ctx.getColor(if (isDark) R.color.cinema_worker_panel_off else R.color.cinema_light_worker_panel_off)
        }

        accentBar.setBackgroundColor(accentColor)
        label.setTextColor(workerLabelColor(isEnabled))

        // Rounded corner background — 12dp matches ShapeAppearance.Small,
        // creating a nested rounded look inside the 18dp card.
        val radius = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_DIP, 12f,
            ctx.resources.displayMetrics
        )
        val bg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(bgColor)
        }
        headerRow.background = bg
    }

    /**
     * Update the toggle chip text and alignment based on checked state.
     * Uses localized strings: On/Off (EN) or Вкл./Выкл. (RU).
     * Text alignment: On/Вкл → right (end), Off/Выкл → left (start).
     *
     * Uses [View.setTextAlignment] rather than [View.setGravity] because
     * Chip's internal layout (icon + text + close icon) doesn't respect
     * gravity on the Chip view itself. textAlignment targets the text view.
     */
    private fun updateToggleText(toggle: Chip, isChecked: Boolean) {
        toggle.text = if (isChecked) {
            getString(R.string.toggle_on)
        } else {
            getString(R.string.toggle_off)
        }
        toggle.textAlignment = if (isChecked) {
            android.view.View.TEXT_ALIGNMENT_VIEW_END
        } else {
            android.view.View.TEXT_ALIGNMENT_VIEW_START
        }
    }

    /**
     * Set chip checked state and update its text without triggering the listener.
     * Used when restoring state from ViewModel to avoid infinite loops.
     */
    private fun setToggleChecked(
        toggle: Chip,
        checked: Boolean,
        listener: CompoundButton.OnCheckedChangeListener?
    ) {
        toggle.setOnCheckedChangeListener(null)
        toggle.isChecked = checked
        updateToggleText(toggle, checked)
        toggle.setOnCheckedChangeListener(listener)
    }

    // ═══════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════
    //  SCOPE DIALOG
    // ═══════════════════════════════════════════════════════════════

    /**
     * Show the scope selection dialog before starting generation.
     * Calls [onStart] with (scope, chapterId, sceneId) when the user confirms.
     */
    /**
     * Scope dialog. [twoModes] (layer generation — audio / image / video): two
     * buttons, «Перегенерировать» (mode all; confirmed when the scope is wider
     * than one scene) and «Сгенерировать недостающее» (mode missing) — ADR
     * ORCHESTRATION_V2 §11.2, web parity ScopeDialog. VBook «Сгенерировать всё»:
     * one «Запустить» button (mode is not used).
     */
    private fun showScopeDialog(
        twoModes: Boolean,
        onStart: (scope: String, chapterId: String?, sceneId: String?, mode: String) -> Unit,
    ) {
        val binding = DialogGenerateScopeBinding.inflate(layoutInflater)

        val pos = SharedPositionManager.current.value
        val hasPosition = pos.chapterId != null

        // Disable scope options that require a position if no position is set
        if (!hasPosition) {
            binding.scopeCurrentScene.isEnabled = false
            binding.scopeCurrentScene.alpha = 0.4f
            binding.scopeCurrentChapter.isEnabled = false
            binding.scopeCurrentChapter.alpha = 0.4f
            binding.scopeFromCurrentScene.isEnabled = false
            binding.scopeFromCurrentScene.alpha = 0.4f
        }

        // Default selection: whole_book
        binding.scopeWholeBook.isChecked = true

        // reports/2026-11-04/regenerate-sweep-fix.md: the tap that opened the
        // dialog (or a double tap) never also confirms it — the buttons are armed
        // GeneratorCommands.SCOPE_DIALOG_ARM_MS after the dialog appeared.
        val openedAt = android.os.SystemClock.uptimeMillis()

        fun selectedScope(): String = when (binding.scopeGroup.checkedRadioButtonId) {
            R.id.scopeCurrentScene -> "current_scene"
            R.id.scopeCurrentChapter -> "current_chapter"
            R.id.scopeFromCurrentScene -> "from_current_scene"
            else -> "whole_book"
        }
        fun armedNow(): Boolean {
            if (GeneratorCommands.armed(openedAt, android.os.SystemClock.uptimeMillis())) return true
            Log.i(TAG, "scope dialog: tap ignored (within ${GeneratorCommands.SCOPE_DIALOG_ARM_MS} ms of opening)")
            return false
        }
        fun launch(dlg: androidx.appcompat.app.AlertDialog, mode: String) {
            val scope = selectedScope()
            val (chId, scId) = GeneratorCommands.scopeTargets(scope, pos.chapterId, pos.sceneId)
            dlg.dismiss()
            onStart(scope, chId, scId, mode)
        }

        AppDialogs.action(
            ctx = requireContext(),
            title = getString(R.string.generate_dialog_title),
            content = binding.root,
            cancelText = getString(R.string.dialog_cancel),
            actionText = getString(if (twoModes) R.string.generate_mode_missing else R.string.dialog_start),
            secondaryText = if (twoModes) getString(R.string.generate_mode_all) else null,
            onSecondary = if (!twoModes) null else { dlg ->
                if (armedNow()) {
                    if (GenerateApiV2.regenerateNeedsConfirm(selectedScope())) {
                        AppDialogs.action(
                            ctx = requireContext(),
                            title = getString(R.string.generate_mode_all),
                            content = android.widget.TextView(requireContext()).apply { text = getString(R.string.generate_regenerate_confirm) },
                            cancelText = getString(R.string.dialog_cancel),
                            actionText = getString(R.string.generate_mode_all),
                        ) { confirm ->
                            confirm.dismiss()
                            launch(dlg, GenerateApiV2.MODE_ALL)
                        }.show()
                    } else {
                        launch(dlg, GenerateApiV2.MODE_ALL)
                    }
                }
            },
        ) { dlg ->
            if (armedNow()) launch(dlg, GenerateApiV2.MODE_MISSING)
        }.show()
    }

    // ═══════════════════════════════════════════════════════════════
    //  POSITION BAR (reactive, matches NavigateFragment/EditFragment)
    // ═══════════════════════════════════════════════════════════════

    private fun observePosition() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SharedPositionManager.current.collect { pos ->
                    updatePositionBar(pos)
                }
            }
        }
    }

    private fun loadBook() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        lifecycleScope.launch {
            // Reload recovery layer: bounded backoff + connectivity fast path;
            // stale bookData is kept when the reload finally fails.
            val result = viewModel.resilientReloader.reload {
                viewModel.repository.getBook(bookId)
            }
            if (result is ResilientReloader.Result.Success) {
                bookData = result.value
                updatePositionBar(SharedPositionManager.current.value)
                updateVBookButtonText()
                refreshAssetsSummary()
            }
        }
    }

    private fun updatePositionBar(pos: ActivePosition) {
        val b = binding ?: return
        val label = b.positionBar.positionLabel
        val unitCount = b.positionBar.unitCount

        if (pos.chapterId != null) {
            // Server labels only (VBook 5) — see positionLabels().
            val bd = bookData
            val ch = bd?.chapters?.firstOrNull { it.chapter_id == pos.chapterId }
            val sc = ch?.scenes?.firstOrNull { it.scene_id == pos.sceneId }
            val allUnits = sc?.units ?: emptyList()
            val uIdx = bd?.unitIndex(pos.chapterId, pos.sceneId, pos.unitIndex) ?: 0
            val unitLabel = if (uIdx > 0) "${getString(R.string.navigate_unit)} $uIdx" else null
            val fullLabel = bd?.positionLabels(pos.chapterId, pos.sceneId)
                ?.let { formatPositionLabel(it, unitLabel) }
                .orEmpty()
                .ifBlank { getString(R.string.navigate_no_position) }
            label.text = fullLabel

            unitCount.text = getString(R.string.navigate_units_count, allUnits.size)
            unitCount.visibility = if (allUnits.isNotEmpty()) View.VISIBLE else View.GONE
        } else {
            label.text = getString(R.string.navigate_no_position)
            unitCount.visibility = View.GONE
        }

        b.positionBar.root.setOnClickListener {
            (requireActivity() as? MainActivity)?.switchToNavigateTab()
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  HELPERS
    // ═══════════════════════════════════════════════════════════════

    /**
     * Format elapsed seconds into HH:MM:SS display string.
     * @param elapsedSeconds Number of seconds elapsed (frozen for done workers,
     *                       live for active workers). Can be -1 if timer hasn't
     *                       started (falls back to 0).
     */
    private fun formatTimerText(elapsedSeconds: Long): String {
        val sec = elapsedSeconds.coerceAtLeast(0L)
        val hh = (sec / 3600).toInt()
        val mm = ((sec % 3600) / 60).toInt()
        val ss = (sec % 60).toInt()
        return String.format("%02d:%02d:%02d", hh, mm, ss)
    }



    override fun onResume() {
        super.onResume()
        // О1 (web: visibilitychange → visible / pageshow): back on screen →
        // re-poll the progress panel immediately, not on the next tick.
        viewModel.requestPanelRefresh()
        refreshAssetsSummary()
    }

    /** VBook 5 §4.5 — the generator's «what is ready» line: the server counters only. */
    private fun refreshAssetsSummary() {
        val b = binding ?: return
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() }
        if (bookId == null) {
            b.assetsSummary.visibility = View.GONE
            return
        }
        if (viewModel.pollsNeedLogin.value) return // the line says «sign in»
        lifecycleScope.launch {
            val state = runCatching { viewModel.repository.getAssetsState(bookId) }
                .onFailure { viewModel.pollLoginPause.onFailure(it) }.getOrNull()
            if (viewModel.pollsNeedLogin.value) return@launch // 401: the line says «sign in»
            if (binding == null || viewModel.bookId != bookId) return@launch
            val text = assetsSummary(
                state,
                { total, audio, image -> getString(R.string.gen_assets_scenes, total, audio, image) },
                { total, audio, audioTotal, image -> getString(R.string.gen_assets_pages, total, audio, audioTotal, image) },
                { n -> getString(R.string.gen_assets_placeholder, n) }
            )
            b.assetsSummary.text = text ?: ""
            b.assetsSummary.visibility = if (text != null) View.VISIBLE else View.GONE
        }
    }

    /** The personal AI provider settings (reasoning_budget_exhausted of a personal provider). */
    private fun openAiProviderSettings() {
        activity?.supportFragmentManager?.beginTransaction()
            ?.add(R.id.nav_host_container, AiProviderSettingsFragment(), "AiProviderSettingsFragment")
            ?.addToBackStack(null)
            ?.commit()
    }

    override fun onDestroyView() {
        pulseAnimators.values.forEach { it.cancel() }
        pulseAnimators.clear()
        binding = null
        super.onDestroyView()
    }
}
