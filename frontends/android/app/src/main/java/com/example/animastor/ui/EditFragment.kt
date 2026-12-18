package com.example.animastor.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.media.MediaPlayer
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.animastor.R
import com.example.animastor.databinding.FragmentEditBinding
import com.example.animastor.repository.*
import com.example.animastor.ui.editor.BookScreen
import com.example.animastor.ui.editor.BookScreenDialog
import com.example.animastor.ui.editor.DraftFields
import com.example.animastor.ui.editor.DraftStatusView
import com.example.animastor.ui.editor.DraftStore
import com.example.animastor.ui.editor.EditorLayout
import com.example.animastor.ui.editor.EditorPlace
import com.example.animastor.ui.editor.EditorRail
import com.example.animastor.ui.editor.EditorViewModel
import com.example.animastor.ui.editor.FrameSheet
import com.example.animastor.ui.editor.FullTextNotice
import com.example.animastor.ui.editor.InspectorPanel
import com.example.animastor.ui.editor.LazyRedraw
import com.example.animastor.ui.editor.OpenScreen
import com.example.animastor.ui.editor.PageTextLayer
import com.example.animastor.ui.editor.QuickBlock
import com.example.animastor.ui.editor.SceneLookPatchView
import com.example.animastor.ui.editor.TargetKind
import com.example.animastor.ui.editor.Targets
import com.example.animastor.ui.editor.TrackLoads
import com.example.animastor.ui.editor.draftCard
import com.example.animastor.ui.editor.focusPlace
import com.example.animastor.ui.editor.followKeyboard
import com.example.animastor.ui.editor.keepFocus
import com.example.animastor.ui.editor.leaveField
import com.example.animastor.ui.editor.readOnlyCard
import com.example.animastor.ui.editor.rippled
import com.example.animastor.ui.editor.saveResultPanel
import com.example.animastor.ui.editor.sectionLabel
import com.example.animastor.ui.heroes.HeroCardController
import com.example.animastor.ui.heroes.HeroCardDialog
import com.example.animastor.ui.heroes.HeroCardLogic
import com.example.animastor.ui.heroes.HeroesPanel
import com.example.animastor.ui.heroes.button
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.hint
import com.example.animastor.ui.heroes.label
import com.example.animastor.ui.heroes.mute
import com.example.animastor.ui.heroes.uiText
import com.example.animastor.ui.heroes.unmute
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.random.Random

class EditFragment : Fragment(R.layout.fragment_edit), FrameSheet.Host {

    private var binding: FragmentEditBinding? = null
    private val viewModel: GenerateViewModel by activityViewModels()
    private val playbackViewModel: PlaybackViewModel by activityViewModels {
        PlaybackViewModel.factory
    }
    /** The one draft of the book, the open screens and rows — they outlive this view. */
    private val editor: EditorViewModel by activityViewModels { EditorViewModel.factory(requireContext()) }
    private val store: DraftStore get() = editor.store

    private var bookData: BookData? = null
        set(value) {
            field = value
            tape = buildEditorTape(value)
        }
    /** The one order of the carousel and its arrows (EditorTape.kt). */
    private var tape: List<TapeItem> = emptyList()
    private var chapters: List<Chapter> = emptyList()
    /** In-flight external-reload cycle (invalidation → retry/recovery). */
    private var externalReloadJob: Job? = null
    private var focusJob: Job? = null
    private var currentChIndex = 0
    private var currentScIndex = 0
    /** What [rebuildContent] has put on screen: the book and the place. */
    private var shownKey: String? = null
    private var errorText: TextView? = null

    private var mediaPlayer: MediaPlayer? = null
    private var audioFile: File? = null
    private var waveformData: WaveformData? = null
    private var timingData: SceneTiming? = null
    private var originalTimings: Map<String, Pair<Long, Long>>? = null
    private var audioDurationMs: Long = 0L
    private var isPlaying = false
    private var playbackJob: Job? = null
    private var timelineDirty = false
    private val tracks = TrackLoads()
    /** The header of the «Модуль» sheet — «Модуль 2/5» left, clock + duration right, live-updated. */
    private var unitHeaderLabel: TextView? = null
    private var unitHeaderDuration: TextView? = null
    /** Collapsible panels (web parity) — carousel + waveform collapse to a thin title strip. */
    private var carouselCollapsed = false
    private var timelineCollapsed = false
    /** Full-size image zoom dialog (web parity) — dismissed on fragment teardown. */
    private var zoomDialog: android.app.Dialog? = null

    // ── VBook 4 heroes (HERO_CARD.md) ──
    /** The open full-screen views by their place in [EditorViewModel.screens], re-fed after every GET /book. */
    private val openScreens = linkedMapOf<BookScreen, OpenScreen>()
    private var rail: EditorRail? = null
    /** The inspector of a tablet in landscape; null — the sheets (§7.3). */
    private var inspector: InspectorPanel? = null
    private var redraw: LazyRedraw? = null
    /** Pictures already on screen: a step of the carousel shows the neighbour at once. */
    private val pictures = android.util.LruCache<String, Bitmap>(8)
    /** GET /book answered 409 unsupported_vbook_version — the editor shows the final state only. */
    private var unsupportedBook: UnsupportedVbook? = null
    /** File picker of the hero card (voice sample / image reference). */
    private var pendingPick: ((android.net.Uri) -> Unit)? = null
    private val pickLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        val cb = pendingPick
        pendingPick = null
        if (uri != null && cb != null) cb(uri)
    }

    // ── Manual entity add/delete (characters / voices / locations tables) ──
    // One schema-driven pattern (EntityKind + EntityDef) so Add/Delete for the
    // entity types — and later Unit/Scene — never fork into near-identical
    // implementations. The id stays free-form: the server transliterates
    // non-canonical input (its own cyrToLatin util), so no client-side copy.
    // BEHAVIOR is the exception on the add path: behavior.json is keyed by an
    // EXISTING character_id, so its add dialog (showAddBehaviorDialog) picks a
    // character instead of a free-form id; delete/reuse flows are shared.
    private enum class EntityKind { LOCATION }

    private class EntityField(val key: String, val labelRes: Int, val multiline: Boolean = false)

    private class EntityDef(
        val kind: EntityKind,
        val addTitleRes: Int,
        val deleteTitleRes: Int,
        val deleteConfirmRes: Int,
        val fields: List<EntityField>
    )

    private fun entityDef(kind: EntityKind): EntityDef = when (kind) {
        EntityKind.LOCATION -> EntityDef(
            kind,
            R.string.entity_add_location,
            R.string.entity_delete_location,
            R.string.entity_delete_location_confirm,
            listOf(
                EntityField("description", R.string.field_description, multiline = true),
                EntityField("environment.time", R.string.field_time),
                EntityField("environment.season", R.string.field_season),
                EntityField("environment.lighting", R.string.field_lighting),
                EntityField("environment.weather", R.string.field_weather),
                EntityField("environment.mood", R.string.field_mood),
                EntityField("environment.atmosphere", R.string.field_atmosphere),
            )
        )
    }

    // ======================================================
    // Structure add/delete (chapters / scenes / units)
    // ======================================================
    // Same add/delete pattern as the entity tables: units and scenes in «⋮» of
    // the current card, chapters in the «Глава» sheet (П8). The id shown in the dialog is a readonly
    // preview — the server keeps it when unique, otherwise it regenerates.

    private enum class StructureKind { CHAPTER, SCENE, UNIT }

    private class StructureDef(
        val kind: StructureKind,
        val addTitleRes: Int,
        val deleteTitleRes: Int,
        val deleteConfirmRes: Int
    )

    private fun structureDef(kind: StructureKind): StructureDef = when (kind) {
        StructureKind.CHAPTER -> StructureDef(
            kind,
            R.string.structure_add_chapter,
            R.string.structure_delete_chapter,
            R.string.structure_delete_chapter_confirm
        )
        StructureKind.SCENE -> StructureDef(
            kind,
            R.string.structure_add_scene,
            R.string.structure_delete_scene,
            R.string.structure_delete_scene_confirm
        )
        StructureKind.UNIT -> StructureDef(
            kind,
            R.string.structure_add_unit,
            R.string.structure_delete_unit,
            R.string.structure_delete_unit_confirm
        )
    }

    /** Readonly hex-style id preview mirroring the server's idgen format
     *  (server-side cyrToLatin transliteration stays server-only). */
    private fun previewStructureId(kind: StructureKind): String {
        val prefix = when (kind) {
            StructureKind.CHAPTER -> "ch"
            StructureKind.SCENE -> "sc"
            StructureKind.UNIT -> "iu"
        }
        val hex = (0 until 4).joinToString("") { "%02x".format(Random.nextInt(256)) }
        return "$prefix-$hex"
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = FragmentEditBinding.bind(view)
        val b = binding ?: return
        barBinding = b.positionBar

        errorText = b.errorText

        b.draftStatus.addView(sheetStatus())
        b.saveResult.addView(sheetMessages())
        setUpShape(b)
        redraw = LazyRedraw(b.contentFrame) { rebuildContent() }
        b.editorRoot.followKeyboard { open ->
            b.railFrame.isVisible = !open && inspector == null && bookData != null
        }
        b.positionBar.root.setOnClickListener {
            (requireActivity() as? MainActivity)?.switchToNavigateTab()
        }

        // Carousel: a tap on a side card and a swipe are the same step; the
        // current card opens the full-size image zoom
        b.currentUnitCard.setOnClickListener { showImageZoom() }
        b.prevUnitCard.setOnClickListener { navigateUnit(-1) }
        b.nextUnitCard.setOnClickListener { navigateUnit(1) }

        b.carouselRow.onStep = { navigateUnit(it) }
        b.cardMenuButton.setOnClickListener { showCardMenu(it) }

        // Collapsible panels (web parity)
        b.carouselStrip.setOnClickListener { setCarouselCollapsed(false) }
        b.carouselCollapseButton.setOnClickListener { setCarouselCollapsed(true) }
        b.timelineStrip.setOnClickListener { setTimelineCollapsed(false) }
        b.timelineCollapseButton.setOnClickListener {
            // Collapsing stops playback so audio never plays without the visible waveform
            stopPlayback()
            setTimelineCollapsed(true)
        }

        b.timelinePlayButton.setOnClickListener { togglePlayback() }
        b.timelineResetButton.setOnClickListener { resetCurrentUnitTiming() }
        b.timelineWaveform.onRangeChangeListener = { startMs, endMs -> handleRangeChange(startMs, endMs) }
        b.timelineWaveform.onRangeChangeEndListener = { _, _ -> handleRangeChangeEnd() }

        shownKey = null
        shown.value = !isHidden
        observePosition()
        observeViewModel()

        // Backend-served editor limits (frame-prompt char limit). The fetch races
        // with the first loadAndSync — if it lands after the first build, rebuild
        // the block so the counter shows up (the typed text is in the draft).
        lifecycleScope.launch {
            val limit = runCatching {
                viewModel.repository.getConfig().limits?.image_prompt_max_chars
            }.getOrNull()
            if (limit != null && limit > 0 && store.promptLimit == null) {
                store.promptLimit = limit
                if (bookData != null) { redraw?.request(); inspector?.refresh() }
            }
        }
    }

    /** Autosave (§6.5): the app goes to the background. */
    override fun onStop() {
        super.onStop()
        if (store.count > 0) editor.saver.start()
    }

    /** The editor is the section on screen (STARTED alone is true for a hidden one). */
    private val shown = MutableStateFlow(true)

    /** Another section of the app covers the editor, or it is back. */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        shown.value = !hidden
        if (hidden) leavePlace() else {
            if (bookData != null) syncScreens()
            editor.images.reread() // a generation may have ended meanwhile
        }
    }

    /** The field being typed into is left; everything unsaved goes. */
    private fun leavePlace() {
        binding?.editorRoot?.leaveField()
        editor.saver.autosave()
    }

    private fun observePosition() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SharedPositionManager.current.collect { pos ->
                    if (pos.chapterId != null) {
                        loadAndSync()
                    } else if (viewModel.bookId.isNotBlank()) {
                        loadBookAndAutoPosition()
                    } else {
                        clearEditor()
                    }
                }
            }
        }
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            var seen = editor.saver.writes
            editor.saver.saving.collect {
                if (editor.saver.writes != seen) { seen = editor.saver.writes; viewModel.markUnsavedChanges() }
            }
        }
        // A finished generation may have written the narration of this very place.
        // A sound in progress is not cut: the next move reads the new track.
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.playbackPrepared.collect { prep ->
                if (prep.bookId != viewModel.bookId) return@collect
                tracks.stale()
                editor.images.reread()
                if (bookData != null && !isPlaying) launch { loadTimelineData() }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The book read by a save itself, or before a rotation: show it
                // as it is — no reload of the timeline, the sound goes on.
                launch {
                    store.book.collect { fresh ->
                        if (fresh != null && fresh !== bookData && store.bookId == viewModel.bookId) {
                            val old = bookData
                            bookData = fresh
                            showBook(old)
                        }
                    }
                }
                // Outdated pictures and new versions of them (§7.5).
                launch { editor.images.known.collect { if (bookData != null) updateCarousel() } }
                // Another book opens without the sheet and the screens of the last one.
                launch {
                    var known = store.bookId
                    store.state.collect { if (it.bookId != known) { known = it.bookId; closePlaces() } }
                }
                // Edits made on another device (§6.3): followed only while the
                // editor is on screen; the answer goes through the pipeline below.
                launch {
                    combine(shown, store.state.map { it.bookId }) { on, id -> if (on) id else "" }
                        .distinctUntilChanged()
                        .collectLatest { id ->
                            if (id.isNotBlank()) editor.events.follow(id) {
                                ResourceInvalidations.emitExternal(ResourceInvalidations.Keys.book(id))
                            }
                        }
                }
                // ── Invalidation pipeline (view layer) ──────────────────
                // The book bundle was mutated outside the editor's own save
                // flow (AI Assistant patch, another device). Re-read the
                // canonical JSON and redraw the open places so the tables and
                // fields show fresh values without any manual refresh — even
                // when the editor stayed open under the assistant overlay or
                // the user just switched back to this tab (fragments are
                // show()/hide()'d, so position changes alone do not re-trigger
                // loadAndSync).
                launch {
                    ResourceInvalidations.events.collect { event ->
                        val res = event.resource
                        val currentBook = viewModel.bookId
                        if (event.kind != ResourceInvalidations.Kind.EXTERNAL) return@collect
                        if (currentBook.isBlank() || res != ResourceInvalidations.Keys.book(currentBook)) return@collect
                        onExternalBookChange()
                    }
                }
            }
        }
    }

    /**
     * The canonical book JSON changed externally — re-fetch it and compare the
     * draft with it (§6.3): untouched fields show the fresh values, a typed text
     * stays and becomes a conflict when its start value changed. The position is
     * preserved; structural indexes are clamped in case the patch
     * added/removed chapters or scenes. LOCAL events are ignored on purpose: the
     * editor already re-fetches right after its own writes.
     *
     * Reload failure handling (reload recovery layer): the fetch goes through
     * [GenerateViewModel.resilientReloader] — bounded backoff 1s→2s→5s→10s with
     * a connectivity-restore fast path. Content already on screen is NEVER
     * replaced by an error state: a transient failure shows the unobtrusive
     * retry notice while attempts run; when attempts exhaust (including the
     * event-driven final attempt after connectivity returns), the notice is
     * hidden and the stale-but-usable editor stays until the next invalidation
     * or position change restarts the cycle.
     */
    private fun onExternalBookChange() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        // Cancel-replace: a burst of invalidation events must not stack
        // parallel reload cycles racing over bookData.
        externalReloadJob?.cancel()
        externalReloadJob = lifecycleScope.launch {
            val result = viewModel.resilientReloader.reload(
                onRetry = { _, _ -> setUpdateNotice(true) }
            ) { readAfterSave(bookId) }
            val fresh = when (result) {
                is ResilientReloader.Result.Success -> {
                    setUpdateNotice(false)
                    result.value
                }
                // Keep stale content; the notice goes away either way.
                is ResilientReloader.Result.PermanentFailure -> { setUpdateNotice(false); return@launch }
                is ResilientReloader.Result.TransientFailure -> { setUpdateNotice(false); return@launch }
            }
            // Ignore a book switch that happened while the reload was in flight.
            if (viewModel.bookId != bookId) return@launch
            acceptBook(fresh)
            if (chapters.isEmpty()) {
                clearEditor()
                return@launch
            }
            tracks.stale()
            loadTimelineData()
        }
    }

    /** GET /book; a copy that a save has overtaken meanwhile is read again. */
    private suspend fun readBook(bookId: String): BookData {
        while (true) {
            val writes = editor.saver.writes
            val book = viewModel.repository.getBook(bookId)
            if (writes == editor.saver.writes) return book
        }
    }

    /**
     * For a change made elsewhere: while our own save is on its way, its values may
     * already be on the server and not yet in the draft — wait for it to end.
     */
    private suspend fun readAfterSave(bookId: String): BookData {
        while (true) {
            editor.saver.saving.first { !it }
            val book = readBook(bookId)
            if (!editor.saver.saving.value) return book
        }
    }

    /** A fresh GET /book of the open book: the draft is compared with it, then the screen shows it. */
    private fun acceptBook(fresh: BookData) {
        val old = bookData
        bookData = fresh // first: the collector of store.book has nothing to add
        editor.openBook(viewModel.bookId)
        store.reconcile(fresh)
        showBook(old)
    }

    /** Show [bookData]; an unchanged book in the same place does not touch the fields on screen. */
    private fun showBook(old: BookData?) {
        val fresh = bookData ?: return
        unsupportedBook = null
        chapters = fresh.chapters ?: emptyList()
        syncIndexes()
        updateCarousel()
        updatePositionLabel()
        val changed = fresh != old
        if (shownKey != contentKey()) redraw?.now() else if (changed) redraw?.request()
        if (changed) {
            frameSheet()?.refresh()
            inspector?.refresh()
            openScreens.values.toList().forEach { it.refresh() }
        }
        // The screens that were open before the view was recreated.
        if (!isHidden) syncScreens()
        bringSheetBack()
        focusPending()
    }

    private fun syncIndexes() {
        val pos = SharedPositionManager.current.value
        currentChIndex = chapters.indexOfFirst { it.chapter_id == pos.chapterId }.coerceAtLeast(0)
        currentScIndex = chapters.getOrNull(currentChIndex)?.scenes.orEmpty().indexOfFirst { it.scene_id == pos.sceneId }.coerceAtLeast(0)
    }

    private fun contentKey(): String = "${viewModel.bookId}|${positionKey(SharedPositionManager.current.value)}"

    /** Unobtrusive "retrying automatically…" notice — never an error wall;
     *  content already on screen stays visible and usable underneath. */
    private fun setUpdateNotice(show: Boolean) {
        binding?.updateNotice?.apply {
            if (show) text = getString(R.string.edit_update_retrying)
            visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private var barBinding: com.example.animastor.databinding.IncludePositionBarBinding? = null

    private fun positionLabel(): TextView? = barBinding?.positionLabel

    private fun clearEditor() {
        bookData = null
        chapters = emptyList()
        currentChIndex = 0
        currentScIndex = 0
        shownKey = null
        val b = binding ?: return
        closePlaces()
        b.railFrame.visibility = View.GONE
        b.sideRail.visibility = View.GONE
        b.inspectorFrame.visibility = View.GONE
        inspector?.clear()
        b.draftStatus.visibility = View.GONE
        positionLabel()?.text = getString(R.string.navigate_no_position)
        b.errorText.visibility = View.GONE
        b.updateNotice.visibility = View.GONE
        b.emptyState.visibility = View.VISIBLE
        b.contentFrame.removeAllViews()
        b.chipsFrame.removeAllViews()
        b.cardMenuButton.visibility = View.GONE
        b.prevUnitCard.visibility = View.INVISIBLE
        b.currentUnitCard.visibility = View.INVISIBLE
        b.nextUnitCard.visibility = View.INVISIBLE
        b.prevUnitImage.setImageBitmap(null)
        b.currentUnitImage.setImageBitmap(null)
        b.nextUnitImage.setImageBitmap(null)
        b.currentIuLabel.text = ""
        b.timelinePanel.visibility = View.GONE
        b.trackMissing.visibility = View.GONE
        stopPlayback()
        tracks.reset()
        waveformData = null
        timingData = null
        originalTimings = null
        unitHeaderLabel = null
        unitHeaderDuration = null
        setCarouselCollapsed(false)
        setTimelineCollapsed(false)
    }

    /** The first read of a book: nothing to show under the notice yet. */
    private fun showLoading() {
        if (bookData != null) return
        val frame = binding?.contentFrame ?: return
        frame.removeAllViews()
        frame.addView(TextView(frame.context).apply { text = getString(R.string.edit_loading); setPadding(0, 24, 0, 0) })
    }

    /** Neither an old book on screen nor a fresh one: say so. */
    private fun showLoadFailed(result: ResilientReloader.Result<BookData>) {
        if (showUnsupportedIfAny(result)) return
        // "Data really unavailable" vs "network blip": the hard error only
        // fires when there is nothing on screen yet.
        if (bookData == null) {
            binding?.contentFrame?.removeAllViews()
            showError(getString(R.string.edit_load_failed))
        }
    }

    private fun loadBookAndAutoPosition() {
        binding?.emptyState?.visibility = View.GONE
        showLoading()
        lifecycleScope.launch {
            val bookId = viewModel.bookId
            val result = viewModel.resilientReloader.reload(
                onRetry = { _, _ -> setUpdateNotice(true) }
            ) { readBook(bookId) }
            setUpdateNotice(false)
            if (viewModel.bookId != bookId) return@launch
            val fresh = when (result) {
                is ResilientReloader.Result.Success -> result.value
                is ResilientReloader.Result.PermanentFailure,
                is ResilientReloader.Result.TransientFailure -> { showLoadFailed(result); return@launch }
            }
            acceptBook(fresh)
            // VBook 5: the editor opens on the first element of playback_order
            // (the cover page of a fresh v5 book), never on a guessed chapter.
            val first = fresh.firstElementPosition()
            if (first != null) {
                SharedPositionManager.navigateTo(
                    chapterId = first.first,
                    sceneId = first.second,
                    unitId = null,
                    chunkId = null,
                    unitIndex = 0
                )
            }
        }
    }

    private fun loadAndSync() {
        if (viewModel.bookId.isBlank()) {
            clearEditor()
            return
        }
        binding?.emptyState?.visibility = View.GONE
        showLoading()
        // The tape has moved; the typed edits stay in the draft (§6.5).
        if (bookData != null && store.book.value === bookData && shownKey != contentKey()) showBook(bookData)
        editor.saver.autosave()
        lifecycleScope.launch {
            val bookId = viewModel.bookId
            // Reload recovery layer: bounded backoff + connectivity fast path.
            // Transient failures must not replace an already-loaded editor with
            // an error wall — the notice shows while attempts run; the hard
            // error is reserved for the initial load (nothing on screen yet).
            val result = viewModel.resilientReloader.reload(
                onRetry = { _, _ -> setUpdateNotice(true) }
            ) { readBook(bookId) }
            setUpdateNotice(false)
            if (viewModel.bookId != bookId) return@launch
            when (result) {
                is ResilientReloader.Result.Success -> {
                    binding?.errorText?.visibility = View.GONE
                    acceptBook(result.value)
                    viewModel.snapshotCurrentBook()
                    loadTimelineData()
                }
                is ResilientReloader.Result.PermanentFailure,
                is ResilientReloader.Result.TransientFailure -> showLoadFailed(result)
            }
        }
    }

    private fun updatePositionLabel() {
        if (binding == null) return
        val pos = SharedPositionManager.current.value
        val sc = currentScene()
        val totalUnits = if (pos.chapterId == PAGES_CHAPTER) 0 else sc?.units?.size ?: 0
        // Server labels only (VBook 5) — web parity with positionCaption().
        val uIdx = bookData?.unitIndex(pos.chapterId, pos.sceneId, pos.unitIndex) ?: 0
        val place = bookData?.positionLabels(pos.chapterId, pos.sceneId)?.let { formatPositionLabel(it, null) }.orEmpty()
        val unit = if (uIdx > 0 && totalUnits > 0) getString(R.string.edit_unit_label, uIdx, totalUnits) else ""
        positionLabel()?.text = listOf(place, unit).filter { it.isNotBlank() }.joinToString(" · ")
            .ifEmpty { getString(R.string.navigate_no_position) }
    }

    /** Collapsed panels (web parity): thin title strip, tap to re-expand. */
    private fun setCarouselCollapsed(collapsed: Boolean) {
        carouselCollapsed = collapsed
        val b = binding ?: return
        b.carouselStrip.visibility = if (collapsed) View.VISIBLE else View.GONE
        b.carouselRow.visibility = if (collapsed) View.GONE else View.VISIBLE
        b.carouselCollapseButton.visibility = if (collapsed) View.GONE else View.VISIBLE
    }

    private fun setTimelineCollapsed(collapsed: Boolean) {
        timelineCollapsed = collapsed
        val b = binding ?: return
        b.timelineStrip.visibility = if (collapsed) View.VISIBLE else View.GONE
        b.timelineRow.visibility = if (collapsed) View.GONE else View.VISIBLE
        b.timelineCollapseButton.visibility = if (collapsed) View.GONE else View.VISIBLE
    }

    /** Full-size image zoom dialog (web parity) — opens from the current carousel card. */
    private fun showImageZoom() {
        val item = currentTapeItem() ?: return
        if (item is TapeItem.Unit && item.unit == null) return
        if (viewModel.bookId.isBlank()) return

        val dialog = android.app.Dialog(requireContext())
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_edit_zoom)
        val wnd = dialog.window
        wnd?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        // Web parity: no extra dim behind the opaque scrim backdrop
        wnd?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        wnd?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        val img = dialog.findViewById<ImageView>(R.id.zoomImage)
        val fallback = dialog.findViewById<View>(R.id.zoomFallback)
        val label = dialog.findViewById<TextView>(R.id.zoomLabel)
        label.text = pictureLabel(item)
        dialog.findViewById<View>(R.id.zoomBackdrop)?.setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.zoomClose)?.setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.zoomImage)?.setOnClickListener { /* consume — no dismiss on image tap */ }
        dialog.setOnDismissListener { if (zoomDialog === dialog) zoomDialog = null }

        zoomDialog = dialog
        dialog.show()
        lifecycleScope.launch {
            val bytes = tapeImage(item, full = true)
            if (bytes == null) {
                fallback.visibility = View.VISIBLE
                img.visibility = View.GONE
                return@launch
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp != null) {
                img.setImageBitmap(bmp)
                fallback.visibility = View.GONE
                img.visibility = View.VISIBLE
            } else {
                fallback.visibility = View.VISIBLE
                img.visibility = View.GONE
            }
        }
    }

    // ======================================================
    // Manual entity add/delete (characters / voices / locations)
    // ======================================================

    /** Existing entity ids of the given kind — for the add-dialog uniqueness check. */
    private fun existingEntityIds(kind: EntityKind): Set<String> = when (kind) {
        EntityKind.LOCATION -> (bookData?.locations ?: emptyMap()).keys.toSet()
    }

    /** Flat form values → the backend create payload (mirror of the web builder). */
    private fun buildCreateBody(kind: EntityKind, values: Map<String, String>): Map<String, Any?> {
        val body = mutableMapOf<String, Any?>()
        values["id"]?.takeIf { it.isNotBlank() }?.let { body["id"] = it }
        values["name"]?.takeIf { it.isNotBlank() }?.let { body["name"] = it }
        when (kind) {
            EntityKind.LOCATION -> {
                values["description"]?.takeIf { it.isNotBlank() }?.let { body["description"] = it }
                val env = mutableMapOf<String, String>()
                listOf("time", "season", "lighting", "weather", "mood", "atmosphere").forEach { f ->
                    values["environment.$f"]?.takeIf { it.isNotBlank() }?.let { env[f] = it }
                }
                if (env.isNotEmpty()) body["environment"] = env
            }
        }
        return body
    }

    /** Add dialog — schema-driven form (id + name + entity fields). Validation of
     *  the required name and id uniqueness happens before the API call; the id
     *  is left free-form so the server transliterates it. */
    private fun showAddEntityDialog(kind: EntityKind) {
        val ctx = requireContext()
        val def = entityDef(kind)
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val existingIds = existingEntityIds(kind)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // No own padding — AppDialogs' scroll container provides the body
            // insets (12 top / 20 sides) like the web .modal__body.
        }
        val inputs = mutableMapOf<String, TextInputEditText>()
        val errorText = TextView(ctx).apply {
            textSize = 12f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
            visibility = View.GONE
            setPadding(0, 8, 0, 0)
        }

        fun addField(label: String, key: String, multiline: Boolean, hint: String? = null) {
            val til = TextInputLayout(ctx).apply {
                this.hint = label
                isHintEnabled = true
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                if (hint != null) helperText = hint
            }
            val et = TextInputEditText(ctx).apply {
                textSize = 14f
                if (multiline) {
                    minLines = 3
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                }
                setPadding(12, 10, 12, 10)
            }
            til.addView(et)
            inputs[key] = et
            container.addView(til)
        }

        addField(getString(R.string.entity_id), "id", false, getString(R.string.entity_id_hint))
        addField("${getString(R.string.field_name)} *", "name", false)
        def.fields.forEach { f -> addField(getString(f.labelRes), f.key, f.multiline) }
        container.addView(errorText)

        AppDialogs.action(
            ctx = ctx,
            title = getString(def.addTitleRes),
            content = container,
            cancelText = getString(R.string.dialog_cancel),
            actionText = getString(R.string.edit_save),
        ) { dlg ->
            val values = inputs.mapValues { (_, et) -> et.text?.toString()?.trim() ?: "" }
            val name = values["name"] ?: ""
            if (name.isBlank()) {
                errorText.text = getString(R.string.entity_name_required)
                errorText.visibility = View.VISIBLE
                return@action
            }
            val id = values["id"] ?: ""
            if (id.isNotBlank() && id in existingIds) {
                errorText.text = getString(R.string.entity_id_exists)
                errorText.visibility = View.VISIBLE
                return@action
            }
            errorText.visibility = View.GONE
            dlg.dismiss()
            createEntity(kind, values, bookId)
        }.show()
    }

    private fun createEntity(kind: EntityKind, values: Map<String, String>, bookId: String) {
        lifecycleScope.launch {
            try {
                val body = buildCreateBody(kind, values)
                when (kind) {
                    EntityKind.LOCATION -> viewModel.repository.createLocation(bookId, body)
                }
                reloadEntityTable()
            } catch (e: Exception) {
                Log.e("EditFragment", "entity create failed", e)
                showError("${e::class.simpleName}: ${e.message ?: "unknown"}")
            }
        }
    }

    /** Delete confirmation — destructive action never fires without confirmation. */
    private fun showDeleteConfirmDialog(kind: EntityKind, id: String) {
        val def = entityDef(kind)
        val ctx = requireContext()
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val message = TextView(ctx).apply {
            text = getString(def.deleteConfirmRes) + lostEdits(feminine = true) { it == Targets.location(id) }
            textSize = 14f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setLineSpacing(0f, 1.45f)
            // Web-parity notice panel (.modal__notice): surfaceVariant block
            // with a thin dashed outline around the warning text.
            setBackgroundResource(R.drawable.bg_dialog_notice)
            val dm = resources.displayMetrics
            val pad = (12 * dm.density + 0.5f).toInt()
            val padX = (16 * dm.density + 0.5f).toInt()
            setPadding(padX, pad, padX, pad)
        }
        AppDialogs.action(
            ctx = ctx,
            title = getString(def.deleteTitleRes),
            content = message,
            cancelText = getString(R.string.dialog_cancel),
            actionText = getString(R.string.entity_delete_btn),
            destructive = true,
        ) { dlg ->
            dlg.dismiss()
            lifecycleScope.launch {
                try {
                    when (kind) {
                        EntityKind.LOCATION -> viewModel.repository.deleteLocation(bookId, id)
                    }
                    store.dropTargets { it == Targets.location(id) }
                    reloadEntityTable()
                } catch (e: Exception) {
                    Log.e("EditFragment", "entity delete failed", e)
                    showError("${e::class.simpleName}: ${e.message ?: "unknown"}")
                }
            }
        }.show()
    }

    /** « Несохранённые правки … тоже пропадут: N.» — for a delete confirmation; "" when there are none. */
    private fun lostEdits(feminine: Boolean, match: (String) -> Boolean): String {
        val n = store.countTargets(match)
        if (n == 0) return ""
        return " " + getString(if (feminine) R.string.draft_delete_warning_f else R.string.draft_delete_warning, n.toString())
    }

    /** Re-fetch the canonical book: every open place shows it. */
    private fun reloadEntityTable() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        lifecycleScope.launch {
            store.markBookStale() // the read below may fail
            val fresh = runCatching { readBook(bookId) }.getOrNull() ?: return@launch
            if (viewModel.bookId == bookId) acceptBook(fresh)
        }
    }

    // ======================================================
    // Structure add/delete (chapters / scenes / units)
    // ======================================================

    /** Chapter picker option for the scene-add dialog (Глава N — «Title»). */
    private data class StructureParentOption(val id: String, val label: String)

    private fun chapterOptions(): List<StructureParentOption> =
        chapters.map { ch ->
            StructureParentOption(
                id = ch.chapter_id ?: "",
                // The server's display_label («Глава первая — Утро») — nothing numbered here.
                label = ch.display_label?.takeIf { it.isNotBlank() }
                    ?: ch.title?.takeIf { it.isNotBlank() }
                    ?: (ch.chapter_id ?: "")
            )
        }

    private fun sceneOptions(): List<StructureParentOption> =
        chapters.flatMap { ch ->
            (ch.scenes ?: emptyList()).map { sc ->
                StructureParentOption(
                    id = sc.scene_id ?: "",
                    label = sc.scene_title?.takeIf { it.isNotBlank() } ?: (sc.scene_id ?: "")
                )
            }
        }

    private fun chapterIdForScene(sceneId: String): String? =
        chapters.firstOrNull { ch ->
            (ch.scenes ?: emptyList()).any { it.scene_id == sceneId }
        }?.chapter_id

    private fun showAddStructureDialog(kind: StructureKind) {
        val ctx = requireContext()
        val def = structureDef(kind)
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val previewId = previewStructureId(kind)

        val container = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val errorText = TextView(ctx).apply {
            textSize = 12f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
            visibility = View.GONE
            setPadding(0, 8, 0, 0)
        }

        val inputEt = mutableMapOf<String, TextInputEditText>()
        var selectedChapterId: String? = null
        var selectedSceneId: String? = null

        fun addField(label: String, key: String, multiline: Boolean = false) {
            val til = TextInputLayout(ctx).apply {
                this.hint = label
                isHintEnabled = true
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            }
            val et = TextInputEditText(ctx).apply {
                textSize = 14f
                if (multiline) {
                    minLines = 3
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                }
                setPadding(12, 10, 12, 10)
            }
            til.addView(et)
            inputEt[key] = et
            container.addView(til)
        }

        // Id — readonly preview (the server is the id authority).
        val idEt = TextInputEditText(ctx).apply {
            setText(previewId)
            isEnabled = false
            textSize = 14f
            setPadding(12, 10, 12, 10)
        }
        val tilId = TextInputLayout(ctx).apply {
            hint = getString(R.string.entity_id)
            isHintEnabled = true
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            helperText = getString(R.string.structure_id_hint)
        }
        tilId.addView(idEt)
        container.addView(tilId)

        fun addSpinner(label: String, options: List<StructureParentOption>, initial: String?, onSelected: (String?) -> Unit) {
            if (options.isEmpty()) return
            val til = TextInputLayout(ctx).apply {
                hint = label
                isHintEnabled = true
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            }
            val sp = android.widget.Spinner(ctx)
            val items = options.map { it.label }
            val adapter = android.widget.ArrayAdapter(ctx, android.R.layout.simple_spinner_item, items)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            sp.adapter = adapter
            val initIdx = options.indexOfFirst { it.id == initial }.takeIf { it >= 0 } ?: 0
            sp.setSelection(initIdx)
            onSelected(options.getOrNull(initIdx)?.id)
            sp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    onSelected(options.getOrNull(position)?.id)
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {
                    onSelected(null)
                }
            }
            til.addView(sp)
            container.addView(til)
        }

        when (kind) {
            StructureKind.CHAPTER -> addField(getString(R.string.field_chapter_title), "title")
            StructureKind.SCENE -> {
                val cur = SharedPositionManager.current.value
                addSpinner(getString(R.string.structure_parent_chapter), chapterOptions(), cur.chapterId) { selectedChapterId = it }
                addField(getString(R.string.field_scene_title), "title")
            }
            StructureKind.UNIT -> {
                val cur = SharedPositionManager.current.value
                addSpinner(getString(R.string.structure_parent_scene), sceneOptions(), cur.sceneId) { selectedSceneId = it }
            }
        }
        // Onboarding hint — explains that a child entity is created automatically.
        when (kind) {
            StructureKind.CHAPTER -> {
                val hint = TextView(ctx).apply {
                    text = getString(R.string.chapter_auto_create_hint)
                    textSize = 12f
                    setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                    setPadding(0, 8, 0, 0)
                }
                container.addView(hint)
            }
            StructureKind.SCENE -> {
                val hint = TextView(ctx).apply {
                    text = getString(R.string.scene_auto_create_hint)
                    textSize = 12f
                    setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                    setPadding(0, 8, 0, 0)
                }
                container.addView(hint)
            }
            else -> {}
        }
        container.addView(errorText)

        AppDialogs.action(
            ctx = ctx,
            title = getString(def.addTitleRes),
            content = container,
            cancelText = getString(R.string.dialog_cancel),
            actionText = getString(R.string.edit_save),
        ) { dlg ->
            val title = inputEt["title"]?.text?.toString()?.trim() ?: ""
            when (kind) {
                StructureKind.SCENE -> if (selectedChapterId == null) {
                    errorText.text = getString(R.string.structure_parent_required)
                    errorText.visibility = View.VISIBLE
                    return@action
                }
                StructureKind.UNIT -> if (selectedSceneId == null) {
                    errorText.text = getString(R.string.structure_parent_required)
                    errorText.visibility = View.VISIBLE
                    return@action
                }
                StructureKind.CHAPTER -> {}
            }
            errorText.visibility = View.GONE
            dlg.dismiss()
            createStructure(kind, selectedChapterId, selectedSceneId, title, previewId, bookId)
        }.show()
    }

    private fun createStructure(kind: StructureKind, chapterId: String?, sceneId: String?, title: String, previewId: String, bookId: String) {
        lifecycleScope.launch {
            try {
                val res: StructureCreateResponse = when (kind) {
                    StructureKind.CHAPTER -> {
                        val body = mutableMapOf<String, Any?>("id" to previewId, "title" to title)
                        SharedPositionManager.current.value.chapterId?.let { body["after_chapter_id"] = it }
                        viewModel.repository.createChapter(bookId, body)
                    }
                    StructureKind.SCENE -> {
                        val body = mutableMapOf<String, Any?>("id" to previewId, "title" to title)
                        // Right after the current scene (§5); in another chapter — at the end.
                        val here = SharedPositionManager.current.value
                        if (chapterId == here.chapterId) here.sceneId?.let { body["after_scene_id"] = it }
                        viewModel.repository.createScene(bookId, chapterId ?: "", body)
                    }
                    StructureKind.UNIT -> {
                        val body = mutableMapOf<String, Any?>("id" to previewId)
                        val here = currentTapeItem() as? TapeItem.Unit
                        if (here?.sceneId == sceneId) here?.unit?.id?.let { body["after_unit_id"] = it }
                        viewModel.repository.createUnit(bookId, chapterIdForScene(sceneId ?: "") ?: "", sceneId ?: "", body)
                    }
                }
                store.markBookStale() // the rev of the scene grew
                // Reposition to the created element — the position observer's
                // loadAndSync re-fetches the book and rebuilds the tab.
                when (kind) {
                    StructureKind.CHAPTER -> SharedPositionManager.navigateTo(
                        chapterId = res.chapter_id,
                        sceneId = res.scene_id,
                        unitId = res.unit_id,
                        chunkId = null,
                        unitIndex = 0
                    )
                    StructureKind.SCENE -> SharedPositionManager.navigateTo(
                        chapterId = chapterId,
                        sceneId = res.scene_id,
                        unitId = res.unit_id,
                        chunkId = null,
                        unitIndex = 0
                    )
                    StructureKind.UNIT -> SharedPositionManager.navigateTo(
                        chapterId = chapterIdForScene(sceneId ?: "") ?: SharedPositionManager.current.value.chapterId,
                        sceneId = sceneId,
                        unitId = res.unit_id,
                        chunkId = null,
                        unitIndex = res.unit_index
                    )
                }
            } catch (e: Exception) {
                Log.e("EditFragment", "structure create failed", e)
                showError("${e::class.simpleName}: ${e.message ?: "unknown"}")
            }
        }
    }

    /** Delete confirmation — destructive structure actions never fire without
     *  confirmation (mirror of the web DeleteConfirmDialog). */
    private fun showDeleteStructureConfirm(kind: StructureKind, chapterId: String, sceneId: String?, id: String) {
        val def = structureDef(kind)
        val ctx = requireContext()
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val targets = when (kind) {
            StructureKind.CHAPTER -> DraftFields.structureTargets(bookData, SceneSave.Kind.CHAPTER, id, null, null)
            StructureKind.SCENE -> DraftFields.structureTargets(bookData, SceneSave.Kind.SCENE, chapterId, id, null)
            StructureKind.UNIT -> DraftFields.structureTargets(bookData, SceneSave.Kind.UNIT, chapterId, sceneId, id)
        }
        val message = TextView(ctx).apply {
            text = getString(def.deleteConfirmRes) + lostEdits(feminine = kind != StructureKind.UNIT, targets)
            textSize = 14f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setLineSpacing(0f, 1.45f)
            setBackgroundResource(R.drawable.bg_dialog_notice)
            val dm = resources.displayMetrics
            val pad = (12 * dm.density + 0.5f).toInt()
            val padX = (16 * dm.density + 0.5f).toInt()
            setPadding(padX, pad, padX, pad)
        }
        AppDialogs.action(
            ctx = ctx,
            title = getString(def.deleteTitleRes),
            content = message,
            cancelText = getString(R.string.dialog_cancel),
            actionText = getString(R.string.entity_delete_btn),
            destructive = true,
        ) { dlg ->
            dlg.dismiss()
            lifecycleScope.launch {
                try {
                    // Collect scene keys of the entity being deleted BEFORE
                    // the API call so we can invalidate the player queue.
                    val deletedSceneKeys = mutableListOf<String>()
                    when (kind) {
                        StructureKind.CHAPTER -> {
                            // All scenes in this chapter
                            val ch = chapters.find { it.chapter_id == id }
                            ch?.scenes?.forEach { sc ->
                                if (sc.scene_id != null) deletedSceneKeys.add("$id:${sc.scene_id}")
                            }
                            viewModel.repository.deleteChapter(bookId, id)
                        }
                        StructureKind.SCENE -> {
                            deletedSceneKeys.add("$chapterId:$id")
                            viewModel.repository.deleteScene(bookId, chapterId, id)
                        }
                        StructureKind.UNIT -> {
                            // Unit delete invalidates parent scene's media cache
                            deletedSceneKeys.add("$chapterId:${sceneId ?: ""}")
                            viewModel.repository.deleteUnit(bookId, chapterId, sceneId ?: "", id)
                        }
                    }
                    // Local Cache Invalidation: remove deleted scenes from the
                    // player queue so they cannot be played from stale state.
                    playbackViewModel.removeDeletedScenesFromQueue(deletedSceneKeys)
                    store.dropTargets(targets)
                    reloadStructureAndReposition()
                } catch (e: Exception) {
                    Log.e("EditFragment", "structure delete failed", e)
                    showError("${e::class.simpleName}: ${e.message ?: "unknown"}")
                }
            }
        }.show()
    }

    /** After a structure delete: re-fetch, re-anchor the shared position to a
     *  still-existing neighbour, and redraw. */
    private fun reloadStructureAndReposition() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        lifecycleScope.launch {
            store.markBookStale() // the read below may fail
            val fresh = runCatching { readBook(bookId) }.getOrNull() ?: return@launch
            if (viewModel.bookId != bookId) return@launch
            val pos = SharedPositionManager.current.value
            val chs = fresh.chapters ?: emptyList()
            if (chs.isNotEmpty()) {
                // What now stands where the deleted element stood, or the last one.
                val ch = chs[EditorLayout.neighbour(chs.map { it.chapter_id }, pos.chapterId, chapters.map { it.chapter_id })]
                val oldScenes = chapters.firstOrNull { it.chapter_id == ch.chapter_id }?.scenes.orEmpty()
                val scenes = ch.scenes.orEmpty()
                val sc = scenes.getOrNull(EditorLayout.neighbour(scenes.map { it.scene_id }, pos.sceneId, oldScenes.map { it.scene_id }))
                val units = sc?.units ?: emptyList()
                val unitIndex = if (sc?.scene_id == pos.sceneId) pos.unitIndex.coerceIn(0, maxOf(0, units.size - 1)) else 0
                SharedPositionManager.navigateTo(
                    chapterId = ch.chapter_id,
                    sceneId = sc?.scene_id,
                    unitId = units.getOrNull(unitIndex)?.id,
                    chunkId = null,
                    unitIndex = unitIndex
                )
            }
            acceptBook(fresh)
        }
    }

    private fun positionKey(pos: ActivePosition): String = "${pos.chapterId}:${pos.sceneId}:${pos.unitIndex}"

    private fun currentTapeIndex(): Int {
        val pos = SharedPositionManager.current.value
        return tape.indexOfPosition(pos.chapterId, pos.sceneId, pos.unitIndex)
    }

    private fun currentTapeItem(): TapeItem? = tape.getOrNull(currentTapeIndex())

    /** The page under the position (null — a scene). */
    private fun currentPageId(): String? =
        SharedPositionManager.current.value.takeIf { it.chapterId == PAGES_CHAPTER }?.sceneId

    /** The caption of a tape element: a page — its server label, a unit — «Модуль N». */
    private fun tapeLabel(item: TapeItem): String = when (item) {
        is TapeItem.Page -> item.label
        is TapeItem.Unit -> "${getString(R.string.navigate_unit)} ${item.unitIndex + 1}"
    }

    /** The same with «устарело» when the frame changed after its picture was made (§7.5)
     *  or «без референса» when it was drawn from the text for want of a node. */
    private fun pictureLabel(item: TapeItem): String {
        val label = tapeLabel(item)
        return when {
            isStale(item) -> getString(R.string.image_stale_label, label)
            isNoReference(item) -> getString(R.string.image_no_reference_label, label)
            else -> label
        }
    }

    private fun isStale(item: TapeItem): Boolean = editor.images.of(item)?.stale == true
    private fun isNoReference(item: TapeItem): Boolean = editor.images.of(item)?.noReference == true

    /** The type badge of a page card — page_kind in words. An unknown kind still
     *  gets a word: the card is a page either way (web parity pageKindLabel). */
    private fun pageKindLabel(kind: String?): String = when (kind) {
        "cover" -> getString(R.string.page_kind_cover)
        "chapter_title" -> getString(R.string.page_kind_chapter_title)
        "part_title" -> getString(R.string.page_kind_part_title)
        "epigraph" -> getString(R.string.page_kind_epigraph)
        else -> getString(R.string.page_kind_unknown)
    }

    /** The text a card shows without a picture: a page's text, else a unit's. */
    private fun tapeText(item: TapeItem?): String? = when (item) {
        is TapeItem.Page -> item.text
        is TapeItem.Unit -> item.unit?.text
        null -> null
    }

    /** The picture of a tape element. A page has one file (the player's
     *  scene-media route); a unit has a capped preview and the original. */
    private suspend fun tapeImage(item: TapeItem, full: Boolean): ByteArray? {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return null
        val repo = viewModel.repository
        val iuId = when (item) {
            is TapeItem.Page -> return repo.getPageImage(bookId, item.sceneId, viewModel.buildId)
            is TapeItem.Unit -> item.unitId ?: return null
        }
        val state = editor.images.of(item)
        return if (full) repo.getIuImage(bookId, item.chapterId, item.sceneId, iuId, viewModel.buildId, state)
        else repo.getIuPreview(bookId, item.chapterId, item.sceneId, iuId, viewModel.buildId, state)
    }

    private fun updateCarousel() {
        val b = binding ?: return
        val at = currentTapeIndex()
        val current = tape.getOrNull(at)
        bindCard(b.prevUnitImage, b.prevUnitCard, if (at < 0) null else tape.getOrNull(at - 1))
        bindCard(b.currentUnitImage, b.currentUnitCard, current)
        bindCard(b.nextUnitImage, b.nextUnitCard, if (at < 0) null else tape.getOrNull(at + 1))
        b.carouselRow.hasPrev = at > 0
        b.carouselRow.hasNext = at >= 0 && at < tape.size - 1
        b.cardMenuButton.isVisible = current is TapeItem.Unit
    }

    /** «⋮» of the current card (§5): add and delete a unit or a scene. */
    private fun showCardMenu(anchor: View) {
        val item = currentTapeItem() as? TapeItem.Unit ?: return
        val unitId = item.unit?.id
        val scenes = chapters.firstOrNull { it.chapter_id == item.chapterId }?.scenes.orEmpty()
        val menu = androidx.appcompat.widget.PopupMenu(requireContext(), anchor)
        fun add(titleRes: Int, on: Boolean = true, act: () -> Unit) {
            menu.menu.add(titleRes).setEnabled(on).setOnMenuItemClickListener { leavePlace(); act(); true }
        }
        add(R.string.structure_add_unit) { showAddStructureDialog(StructureKind.UNIT) }
        add(R.string.structure_remove_unit, unitId != null) { showDeleteStructureConfirm(StructureKind.UNIT, item.chapterId, item.sceneId, unitId!!) }
        add(R.string.structure_add_scene) { showAddStructureDialog(StructureKind.SCENE) }
        // The only scene of a chapter: the server answers 400.
        add(R.string.structure_remove_scene, scenes.size > 1) { showDeleteStructureConfirm(StructureKind.SCENE, item.chapterId, null, item.sceneId) }
        menu.show()
    }

    private fun bindCard(imageView: ImageView, card: MaterialCardView, item: TapeItem?) {
        // A slow answer for the previous element must not land on this card.
        val same = imageView.tag == item?.key
        imageView.tag = item?.key
        val paper = cardText(card)
        val kind = cardKind(card)
        if (item == null) {
            card.visibility = View.INVISIBLE
            imageView.setImageBitmap(null)
            paper?.visibility = View.GONE
            kind?.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        // The type badge is on every page card, with or without a picture.
        val page = item as? TapeItem.Page
        if (page != null) {
            kind?.text = pageKindLabel(page.pageKind)
            kind?.visibility = View.VISIBLE
        } else {
            kind?.visibility = View.GONE
        }
        if (!same) {
            val known = pictures.get(pictureKey(item))
            if (known != null) showPicture(imageView, card, item, known) else {
                imageView.setImageBitmap(null)
                cardText(card)?.visibility = View.GONE
                setCaption(card, item, stale = false, noReference = isNoReference(item))
            }
        }
        loadPreviewImage(imageView, card, item)
    }

    /** The text-on-paper view of a card (the three carousel cards only). */
    private fun cardText(card: MaterialCardView): TextView? {
        val b = binding ?: return null
        return when (card.id) {
            R.id.currentUnitCard -> b.currentIuText
            R.id.prevUnitCard -> b.prevIuText
            R.id.nextUnitCard -> b.nextIuText
            else -> null
        }
    }

    /** The kind badge view of a card (the three carousel cards only). */
    private fun cardKind(card: MaterialCardView): TextView? {
        val b = binding ?: return null
        return when (card.id) {
            R.id.currentUnitCard -> b.currentIuKind
            R.id.prevUnitCard -> b.prevIuKind
            R.id.nextUnitCard -> b.nextIuKind
            else -> null
        }
    }

    /** The text of a card without a picture: the cover's first line is larger. */
    private fun pageTextSpannable(text: String, cover: Boolean): CharSequence {
        val out = SpannableStringBuilder(text.trim())
        if (cover && out.isNotEmpty()) {
            val nl = out.indexOf('\n')
            val end = if (nl >= 0) nl else out.length
            out.setSpan(RelativeSizeSpan(1.45f), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(StyleSpan(Typeface.BOLD), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    private fun pictureKey(item: TapeItem): String = "${viewModel.bookId}|${viewModel.buildId}|${item.key}"

    /** The card takes the proportions of its picture: nothing is cropped (§2). */
    private fun showPicture(imageView: ImageView, card: MaterialCardView, item: TapeItem, bmp: Bitmap) {
        imageView.setImageBitmap(bmp)
        imageView.visibility = View.VISIBLE
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.imageTintList = null
        cardText(card)?.visibility = View.GONE
        val stale = isStale(item)
        val noReference = isNoReference(item)
        if (stale) imageView.mute() else imageView.unmute()
        setCaption(card, item, stale, noReference = noReference)
        binding?.carouselRow?.setRatio(card, bmp.height.toFloat() / bmp.width)
    }

    private fun loadPreviewImage(imageView: ImageView, card: MaterialCardView, item: TapeItem) {
        lifecycleScope.launch {
            val bytes = tapeImage(item, full = false)
            if (binding == null || imageView.tag != item.key) return@launch
            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            if (bmp != null) {
                pictures.put(pictureKey(item), bmp)
                showPicture(imageView, card, item, bmp)
            } else {
                showPreviewMissing(imageView, card, item)
            }
        }
    }

    private fun showPreviewMissing(imageView: ImageView, card: MaterialCardView, item: TapeItem) {
        pictures.remove(pictureKey(item))
        imageView.unmute()
        binding?.carouselRow?.setRatio(card, null)
        // A page / a unit with text shows the text on paper instead of the icon;
        // anything else keeps the image-off icon (web parity CardMissing).
        val text = tapeText(item)?.takeIf { it.isNotBlank() }
        val paper = cardText(card)
        if (text != null && paper != null) {
            paper.text = pageTextSpannable(text, (item as? TapeItem.Page)?.pageKind == "cover")
            paper.visibility = View.VISIBLE
            imageView.setImageBitmap(null)
            imageView.visibility = View.INVISIBLE
        } else {
            paper?.visibility = View.GONE
            imageView.visibility = View.VISIBLE
            imageView.setImageResource(R.drawable.ic_image_off)
            imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageView.imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(imageView, com.google.android.material.R.attr.colorOnSurfaceVariant)
            )
        }
        setCaption(card, item, stale = false, missing = true)
    }

    /** The plate at the bottom of a card: the current one always has it, a neighbour — when
     *  there is something to say. An outdated picture — in the colours of a warning, with a hint;
     *  a picture drawn from the text — with «без референса», not a warning and not dimmed. */
    private fun setCaption(card: MaterialCardView, item: TapeItem, stale: Boolean, missing: Boolean = false, noReference: Boolean = false) {
        val b = binding ?: return
        val current = card.id == R.id.currentUnitCard
        val label = when (card.id) {
            R.id.currentUnitCard -> b.currentIuLabel
            R.id.prevUnitCard -> b.prevIuLabel
            R.id.nextUnitCard -> b.nextIuLabel
            else -> return
        }
        label.text = when {
            missing -> getString(R.string.iu_not_generated)
            stale && !current -> getString(R.string.image_stale)
            noReference && !current -> getString(R.string.image_no_reference)
            current -> pictureLabel(item)
            else -> ""
        }
        label.isVisible = current || stale || noReference || missing
        fun color(attr: Int) = MaterialColors.getColor(label, attr)
        label.setBackgroundColor(if (stale) color(com.google.android.material.R.attr.colorErrorContainer) else 0x66000000)
        label.setTextColor(if (stale) color(com.google.android.material.R.attr.colorOnErrorContainer) else android.graphics.Color.WHITE)
        val hint = when {
            stale -> R.string.image_stale_hint
            noReference -> R.string.image_no_reference_hint
            else -> null
        }
        androidx.appcompat.widget.TooltipCompat.setTooltipText(card, hint?.let { getString(it) })
    }

    private fun navigateUnit(delta: Int) {
        val at = currentTapeIndex()
        if (at < 0) return
        editor.pendingPlace = null
        goToTapeItem(tape.getOrNull(at + delta) ?: return)
    }

    // ======================================================
    // Places: the sheet of the «кадр» buttons, the screens of the book (§3, §7, §8)
    // ======================================================

    private fun frameSheet(): FrameSheet? = if (isAdded) FrameSheet.of(childFragmentManager) else null

    private fun openButton(place: EditorPlace) {
        when (place) {
            EditorPlace.BOOK -> openScreen(BookScreen.Book)
            EditorPlace.HEROES -> openScreen(BookScreen.Heroes)
            EditorPlace.LOCATIONS -> openScreen(BookScreen.Locations)
            else -> openFrame(place)
        }
    }

    /** A button of the «кадр» group: its sheet, or the inspector shows it. */
    private fun openFrame(place: EditorPlace) {
        leavePlace()
        if (inspector == null) FrameSheet.open(childFragmentManager, place)
        editor.frame = place
        syncInspector()
    }

    /** The shape of the window (§7.3): the buttons under the column with the sheets, or at its side with the inspector. */
    private fun setUpShape(b: FragmentEditBinding) {
        val window = resources.configuration
        val wide = EditorLayout.isWide(window.screenWidthDp, window.screenHeightDp, window.smallestScreenWidthDp)
        rail = EditorRail(requireContext(), editor, vertical = wide) { openButton(it) }
        if (!wide) { b.railFrame.addView(rail); return }
        b.sideRail.addView(rail)
        inspector = InspectorPanel(requireContext()) { place, body -> fillInspector(place, body) }.also { b.inspectorFrame.addView(it) }
        b.inspectorFrame.layoutParams.width = requireContext().dp(EditorLayout.inspectorWidth(window.screenWidthDp))
        // The sheet that was open before the rotation is the inspector now.
        FrameSheet.take(childFragmentManager)?.let { editor.frame = it }
    }

    /** The inspector and the marked button follow the element and the choice. */
    private fun syncInspector() {
        val b = binding ?: return
        val panel = inspector ?: return
        val ready = unsupportedBook == null && bookData != null
        val item = currentTapeItem()
        val place = EditorLayout.inspected(item, editor.frame).takeIf { ready }
        b.sideRail.isVisible = ready
        b.inspectorFrame.isVisible = place != null
        if (ready) rail?.show(item, place)
        if (place == null) panel.clear() else panel.show(place, contentKey())
    }

    private fun fillInspector(place: EditorPlace, body: ViewGroup) {
        if (place != EditorPlace.MORE) { fillSheet(place, body); return }
        val item = currentTapeItem() as? TapeItem.Page ?: return
        val page = editablePage(item) ?: return
        body.addView(QuickBlock.pageMore(body.context, editor, Targets.page(page.page_id), expanded = true) { pageCommands(body.context, page, item) })
    }

    /** The inspector was rotated away: what was chosen in it is a sheet now, unless the element has no such button. */
    private fun bringSheetBack() {
        val place = editor.frame ?: return
        if (inspector != null || isHidden || frameSheet() != null || editor.screens.isNotEmpty() || childFragmentManager.isStateSaved) return
        if (place in EditorLayout.buttonsOf(currentTapeItem())) FrameSheet.open(childFragmentManager, place) else editor.frame = null
    }

    private fun openScreen(screen: BookScreen) {
        leavePlace()
        editor.screens = BookScreen.open(editor.screens, screen)
        syncScreens()
    }

    private fun closeScreens() {
        editor.screens = emptyList()
        syncScreens()
    }

    private fun closePlaces() {
        closeScreens()
        frameSheet()?.dismissAllowingStateLoss()
    }

    /** Show exactly [EditorViewModel.screens]: one dialog for each, the top one last. */
    private fun syncScreens() {
        if (binding == null) return
        for (gone in openScreens.keys.filter { it !in editor.screens }) openScreens.remove(gone)?.dismiss()
        if (bookData == null) return
        for (screen in editor.screens) {
            if (screen in openScreens) continue
            if (!showScreen(screen)) editor.screens = BookScreen.close(editor.screens, screen)
        }
    }

    /** A screen was closed by the person (a recreated view opens it again: [openScreens] is empty then). */
    private fun onScreenClosed(screen: BookScreen) {
        if (openScreens.remove(screen) == null) return
        editor.screens = BookScreen.close(editor.screens, screen)
        syncScreens()
        bringSheetBack()
        editor.saver.autosave()
    }

    /** False — its element is not in the book. */
    private fun showScreen(screen: BookScreen): Boolean {
        val ctx = requireContext()
        fun dialog(title: () -> String, add: Pair<String, () -> Unit>? = null, fill: (ViewGroup) -> Boolean) {
            BookScreenDialog(ctx, editor, title, { key, field -> openPlace(key, field) }, sheetMessages(), add, fill) { onScreenClosed(screen) }
                .also { openScreens[screen] = it }.show()
        }
        when (screen) {
            is BookScreen.Hero -> {
                val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return false
                val hero = DraftFields.findHero(bookData, screen.id) ?: return false
                HeroCardDialog(
                    ctx = ctx,
                    scope = lifecycleScope,
                    controller = HeroCardController(viewModel.repository.heroes, bookId, hero) { refreshAfterHeroChange() },
                    editor = editor,
                    onOpenPlace = { key, field -> openPlace(key, field) },
                    data = { heroCardData() },
                    onNavigate = { chId, scId -> openSceneFromHero(chId, scId) },
                    onSeriesStarted = { commandId -> viewModel.noteHeroSeriesStarted(commandId) },
                    pickFile = { mime, cb -> pendingPick = cb; pickLauncher.launch(mime) },
                    readUri = { uri -> readPickedFile(uri) },
                    onClosed = { onScreenClosed(screen) },
                ).also { openScreens[screen] = it }.show()
            }
            is BookScreen.Location -> {
                if (screen.id !in DraftFields.bookLocations(bookData)) return false
                dialog({ locationTitle(screen.id) }) { buildLocationCard(it, screen.id) }
            }
            BookScreen.Locations -> dialog({ getString(R.string.edit_locations_tab) }, getString(R.string.entity_add_location) to { showAddEntityDialog(EntityKind.LOCATION) }) { buildLocationsList(it); true }
            BookScreen.Heroes -> dialog({ getString(R.string.edit_heroes_tab) }) { buildHeroesList(it); true }
            BookScreen.Book -> dialog({ getString(R.string.edit_tabs_global_book) }) { buildGlobalFields(it); true }
        }
        return true
    }

    // ── FrameSheet.Host ──

    override fun fillSheet(place: EditorPlace, body: ViewGroup): Boolean {
        // Recreated with the screen: the book is on its way.
        if (bookData == null) return unsupportedBook == null && viewModel.bookId.isNotBlank()
        syncIndexes()
        if (place !in EditorLayout.buttonsOf(currentTapeItem())) return false
        when (place) {
            EditorPlace.UNIT -> buildUnitFields(body)
            EditorPlace.SCENE -> buildSceneFields(body)
            EditorPlace.AUDIO -> buildAudioFields(body)
            else -> buildChapterFields(body)
        }
        return true
    }

    override fun sheetStatus(): View = DraftStatusView(requireContext(), editor) { key, field -> openPlace(key, field) }

    override fun sheetMessages(): View = saveResultPanel(requireContext(), editor) { key, field -> openPlace(key, field) }

    override fun onSheetReady(place: EditorPlace) { editor.frame = place; focusPending() }

    override fun onSheetClosed() {
        editor.frame = null
        unitHeaderDuration = null
        unitHeaderLabel = null
        editor.saver.autosave()
    }

    /** The place of a draft field (the «Не сохранено» list, a failed check): element → place → focus. */
    private fun openPlace(key: String, field: String) {
        val p = DraftFields.parseTarget(key)
        val place = EditorLayout.placeOf(key, field)
        if (place.group == EditorPlace.Group.BOOK) {
            frameSheet()?.dismissAllowingStateLoss()
            openScreen(when (p.kind) {
                TargetKind.HERO -> BookScreen.Hero(p.id)
                TargetKind.LOCATION -> BookScreen.Location(p.id)
                else -> BookScreen.Book
            })
        } else {
            closeScreens()
            val here = currentTapeItem()
            val target: TapeItem? = when (p.kind) {
                TargetKind.PAGE -> tape.firstOrNull { it is TapeItem.Page && it.sceneId == p.id }
                TargetKind.UNIT -> tape.firstOrNull { it is TapeItem.Unit && it.chapterId == p.chapterId && it.sceneId == p.sceneId && it.unit?.id == p.unitId }
                TargetKind.SCENE -> if (here is TapeItem.Unit && here.chapterId == p.chapterId && here.sceneId == p.sceneId) here
                    else tape.firstOrNull { it is TapeItem.Unit && it.chapterId == p.chapterId && it.sceneId == p.sceneId }
                else -> if (here is TapeItem.Unit && here.chapterId == p.chapterId) here
                    else tape.firstOrNull { it is TapeItem.Unit && it.chapterId == p.chapterId }
            }
            if (target == null) return // the element is gone: the list offers to drop its edits
            if (target.key != here?.key) goToTapeItem(target)
            if (place.group == EditorPlace.Group.FRAME) openFrame(place) else {
                frameSheet()?.dismissAllowingStateLoss()
                if (place == EditorPlace.MORE) editor.quickMore.value = true
                editor.quickField.value = EditorLayout.QUICK_ROW_OF[field] ?: field
            }
        }
        editor.pendingPlace = EditorViewModel.PendingPlace(key, field)
        focusPending()
    }

    /** Focus the field [openPlace] asked for as soon as its place has drawn it. */
    private fun focusPending() {
        if (editor.pendingPlace == null) return
        focusJob?.cancel()
        focusJob = lifecycleScope.launch {
            repeat(20) {
                val want = editor.pendingPlace ?: return@launch
                val at = DraftStore.placeOf(want.key, want.field)
                val found = openScreens.values.lastOrNull()?.focusField(want.key, want.field)
                    ?: frameSheet()?.focus(at)
                    ?: binding?.contentFrame?.let { focusPlace(it, at) || inspector?.focus(at) == true }
                if (found == true) { editor.pendingPlace = null; return@launch }
                delay(50)
            }
            editor.pendingPlace = null
        }
    }

    /** Position + seekToPosition; a page goes to the player as its media pair
     *  (_pages / page_id), like from the Navigator. */
    private fun goToTapeItem(item: TapeItem) {
        leavePlace()
        val unitId = (item as? TapeItem.Unit)?.unit?.id
        if (item is TapeItem.Unit) {
            currentChIndex = chapters.indexOfFirst { it.chapter_id == item.chapterId }.coerceAtLeast(0)
            currentScIndex = chapters.getOrNull(currentChIndex)?.scenes.orEmpty()
                .indexOfFirst { it.scene_id == item.sceneId }.coerceAtLeast(0)
        }
        SharedPositionManager.navigateTo(
            chapterId = item.chapterId,
            sceneId = item.sceneId,
            unitId = unitId,
            chunkId = null,
            unitIndex = item.unitIndex
        )
        updatePositionLabel()
        updateCarousel()
        redraw?.now()
        frameSheet()?.refresh()
        updateTimelineSelection()
        playbackViewModel.seekToPosition(item.chapterId, item.sceneId, item.unitIndex, unitId)
    }

    private fun currentScene(): Scene? {
        return chapters.getOrNull(currentChIndex)?.scenes?.getOrNull(currentScIndex)
    }

    private fun rebuildContent() {
        val b = binding ?: return
        // The same place redrawn (a save, a fresh book): the cursor and the scroll stay.
        val key = contentKey()
        val scroll = b.contentScroll.scrollY
        keepFocus(b.contentFrame) { buildContent() }
        if (key == shownKey) b.contentScroll.post { binding?.contentScroll?.scrollTo(0, scroll) }
        else if (editor.pendingPlace == null && store.typingPlace() == null) b.contentScroll.scrollTo(0, 0)
        shownKey = key
    }

    /** The face of a hero for a chip and a tile of the grid. */
    private suspend fun loadPortrait(hero: String, index: Int): ByteArray =
        viewModel.repository.heroes.imageRefFile(viewModel.bookId, hero, index)

    /** The chips of the frame right under the carousel and the quick block under the track (§2, §4); the buttons follow the element. */
    private fun buildContent() {
        val b = binding ?: return
        val frame = b.contentFrame
        frame.removeAllViews()
        b.chipsFrame.removeAllViews()
        b.chipsFrame.isVisible = false
        val ready = unsupportedBook == null && bookData != null
        b.draftStatus.isVisible = ready
        b.railFrame.isVisible = ready && inspector == null && !keyboardOpen()
        if (ready && inspector == null) rail?.show(currentTapeItem())
        syncInspector()
        // VBook 3.1 book: a final state, not an error to retry (VBOOK_FORMAT_V4.md §9).
        unsupportedBook?.let { buildUnsupportedBook(frame, it); return }
        val book = bookData ?: return
        val ctx = frame.context
        when (val item = currentTapeItem()) {
            is TapeItem.Page -> buildPage(frame, item)
            is TapeItem.Unit -> {
                val scene = currentScene() ?: return
                val unit = item.unit
                val unitId = unit?.id
                frame.addView(when {
                    unit == null -> QuickBlock.noUnits(ctx) { showAddStructureDialog(StructureKind.UNIT) }
                    // Without an id the fields would land in the scene.
                    unitId == null -> readOnlyCard(ctx, getString(R.string.field_prompt), unit.image?.prompt.orEmpty())
                    else -> QuickBlock.unit(ctx, editor, Targets.unit(item.chapterId, item.sceneId, unitId), fullTextNotice(ctx, item.chapterId, scene, compact = true), expanded = inspector != null)
                })
                QuickBlock.chips(ctx, book, scene, unit,
                    portrait = ::loadPortrait,
                    onHero = { openScreen(BookScreen.Hero(it)) },
                    onLocation = { openScreen(BookScreen.Location(it)) },
                    onProblem = { openFrame(EditorPlace.SCENE) },
                )?.let { b.chipsFrame.addView(it); b.chipsFrame.isVisible = true }
            }
            null -> {}
        }
    }

    private fun keyboardOpen(): Boolean = binding?.root?.let { androidx.core.view.ViewCompat.getRootWindowInsets(it) }
        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true

    private fun buildUnitFields(parent: ViewGroup) {
        val sc = currentScene() ?: return
        val units = sc.units ?: emptyList()
        val pos = SharedPositionManager.current.value
        if (units.isEmpty()) return
        val idx = pos.unitIndex.coerceIn(0, units.size - 1)
        val u = units.getOrNull(idx) ?: return
        val ctx = parent.context

        val ll = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 8)
        }

        // Unit metadata section — balanced header: module counter (2/5) on the
        // left, clock icon + duration (end − start from timings) on the right,
        // live-updated on timing changes (web parity).
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, ctx.dp(4), 0, ctx.dp(4))
        }
        val title = TextView(ctx).apply {
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val meta = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val dm = resources.displayMetrics
                marginStart = (4 * dm.density + 0.5f).toInt()
            }
        }
        val clock = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_clock)
            val dm = resources.displayMetrics
            val sz = (14 * dm.density + 0.5f).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondary)
            )
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val dur = TextView(ctx).apply {
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val dm = resources.displayMetrics
                marginStart = (2 * dm.density + 0.5f).toInt()
            }
        }
        meta.addView(clock)
        meta.addView(dur)
        header.addView(title)
        header.addView(meta)
        unitHeaderLabel = title
        unitHeaderDuration = dur
        ll.addView(header)
        updateUnitHeaderLabel()
        // Without an id the unit cannot be addressed: its fields would land in the scene.
        EditorLayout.unitSheetNote(u.id)?.let {
            ll.addView(hint(ctx, ctx.heroStr(it)).apply { textSize = 14f; setPadding(0, ctx.dp(8), 0, ctx.dp(8)) })
            parent.addView(ll)
            return
        }
        // id is a read-only system field (kept in JSON style);
        // type is translated (user asked: "type" → "тип"/"type")
        ll.addView(readOnlyCard(ctx, "id", u.id ?: ""))
        ll.addView(readOnlyCard(ctx, getString(R.string.field_type), u.type ?: ""))
        val chId = chapters.getOrNull(currentChIndex)?.chapter_id ?: return
        val target = Targets.unit(chId, sc.scene_id ?: return, u.id ?: return)
        // П2: the text, the prompts, the action and the shot are in the quick block only.
        ll.addView(sectionLabel(ctx, getString(R.string.edit_section_audio)))
        EditorLayout.UNIT_SHEET_FIELDS.forEach { ll.addView(draftCard(ctx, editor, target, it)) }

        parent.addView(ll)
    }

    /** «Текст озвучки правился вручную…» — only when the server says that the texts differ (§6.6). */
    private fun fullTextNotice(ctx: Context, chapterId: String, scene: Scene, compact: Boolean = false): View? {
        val sceneId = scene.scene_id ?: return null
        // true, null (a dialogue scene) and absent (an older backend) → nothing to offer
        if (scene.full_text_in_sync != false) return null
        val bookId = viewModel.bookId
        return FullTextNotice(ctx, editor, chapterId, sceneId, lifecycleScope,
            rebuild = { viewModel.repository.rebuildFullText(bookId, chapterId, sceneId) },
            onChanged = { reloadEntityTable(); viewModel.markUnsavedChanges() }, compact = compact)
    }

    /** The header of the «Модуль» sheet: «Модуль {idx}/{total} • {dur} с» — the duration is
     *  the current unit's timing (end − start) and is recomputed on every timing
     *  change (drag preview, save, reset, reload). */
    private fun updateUnitHeaderLabel() {
        val title = unitHeaderLabel ?: return
        val dur = unitHeaderDuration ?: return
        val sc = currentScene() ?: return
        val units = sc.units ?: emptyList()
        if (units.isEmpty()) return
        val pos = SharedPositionManager.current.value
        val idx = pos.unitIndex.coerceIn(0, units.size - 1)
        val timing = timingData?.units?.getOrNull(idx)
        // Match the waveform labels exactly (they truncate tenths — WaveformView
        // formatMs uses ms % 1000 / 100), so the header duration equals what the
        // user reads as end − start on the waveform. Rounding here caused a 0.1 gap.
        val durTenths = if (timing != null)
            (timing.end_ms / 100 - timing.start_ms / 100).coerceAtLeast(0) else 0L
        val durSec = String.format(Locale.US, "%.1f", durTenths / 10.0)
        title.text = getString(R.string.edit_unit_label, idx + 1, units.size)
        dur.text = getString(R.string.edit_unit_duration, durSec)
    }

    // ======================================================
    // VBook 4 heroes — «Герои», hero card, scene looks, 3.1 state
    // ======================================================
    // Web twin: pages/EditPage.tsx buildHeroesPanel / buildSceneLooks,
    // features/heroes/{HeroesPanel,HeroCard,BookProblems}.tsx. Building the list
    // calls no API; opening a card READS the candidate list only; every write
    // is an explicit action and is followed by a fresh GET /book.

    private fun heroCardData(): HeroCardDialog.Data {
        val bd = bookData
        return HeroCardDialog.Data(
            heroes = bd?.heroList() ?: emptyList(),
            issues = bd?.heroIssues() ?: emptyList(),
            chapters = bd?.lookChapters() ?: emptyList(),
            globals = bd?.behaviourGlobals(),
        )
    }

    private fun buildHeroesList(parent: ViewGroup) {
        val ctx = parent.context
        val bd = bookData ?: return
        HeroesPanel.build(
            ctx, parent, bd.heroList(), bd.heroIssues(),
            portrait = ::loadPortrait,
            onOpen = { openScreen(BookScreen.Hero(it.id)) },
            onAdd = { showAddHeroDialog() },
            onDeleteBroken = { confirmDeleteBroken(it) },
        )
    }

    /** Re-read GET /book after a hero action; the open card follows the fresh hero. */
    private suspend fun refreshAfterHeroChange() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        store.markBookStale() // the read below may fail: the next save needs the new rev
        val fresh = runCatching { readBook(bookId) }.getOrNull() ?: return
        if (viewModel.bookId != bookId) return
        acceptBook(fresh)
        viewModel.repository.notifyBookChanged(bookId)
        viewModel.markUnsavedChanges()
    }

    /** (name, mime, bytes) of a picked file — at most 20 MB (the backend upload limit). */
    private fun readPickedFile(uri: android.net.Uri): Triple<String, String, ByteArray>? = runCatching {
        val cr = requireContext().contentResolver
        var name = "upload"
        cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
        if (bytes.size > 20 * 1024 * 1024) {
            showError(getString(R.string.edit_load_failed))
            return@runCatching null
        }
        Triple(name, mime, bytes)
    }.getOrNull()

    /** «Where the look is in effect» → the scene in the editor. */
    private fun openSceneFromHero(chapterId: String, sceneId: String?) {
        editor.pendingPlace = null
        val ch = chapters.firstOrNull { it.chapter_id == chapterId } ?: return
        val sc = (ch.scenes ?: emptyList()).firstOrNull { it.scene_id == sceneId } ?: ch.scenes?.firstOrNull() ?: return
        SharedPositionManager.navigateTo(chapterId = chapterId, sceneId = sc.scene_id, unitId = sc.units?.firstOrNull()?.id, chunkId = null, unitIndex = 0)
        closeScreens()
        openFrame(EditorPlace.SCENE)
    }

    private fun showAddHeroDialog() {
        val ctx = requireContext()
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val existing = bookData?.heroList()?.map { it.id } ?: emptyList()
        var character = true
        var name = ""
        var id = ""
        val form = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val kindHint = TextView(ctx).apply { textSize = 12f }
        val group = android.widget.RadioGroup(ctx).apply { orientation = android.widget.RadioGroup.HORIZONTAL }
        val rbChar = android.widget.RadioButton(ctx).apply { text = ctx.heroStr("hero_kind_character"); this.id = View.generateViewId(); isChecked = true }
        val rbVoice = android.widget.RadioButton(ctx).apply { text = ctx.heroStr("hero_kind_voice_only"); this.id = View.generateViewId() }
        group.addView(rbChar); group.addView(rbVoice)
        fun syncKind() { kindHint.text = ctx.heroStr(if (character) "hero_add_kind_character_hint" else "hero_add_kind_voice_hint") }
        group.setOnCheckedChangeListener { _, checked -> character = checked == rbChar.id; syncKind() }
        syncKind()
        val errorView = TextView(ctx).apply {
            textSize = 12f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
        }
        fun input(label: String, helper: String?, onChange: (String) -> Unit): View {
            val til = TextInputLayout(ctx).apply { hint = label; boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE; if (helper != null) helperText = helper }
            til.addView(TextInputEditText(ctx).apply { isSingleLine = true; addTextChangedListener(simpleWatcher(onChange)) })
            return til
        }
        form.addView(group)
        form.addView(kindHint)
        form.addView(input(ctx.heroStr("hero_field_name"), null) { name = it })
        form.addView(input(ctx.heroStr("hero_field_id"), ctx.heroStr("hero_add_id_hint")) { id = it })
        form.addView(errorView)
        AppDialogs.action(
            ctx = ctx,
            title = ctx.heroStr("hero_add_title"),
            content = form,
            cancelText = ctx.heroStr("hero_cancel"),
            actionText = getString(R.string.edit_save),
        ) { dlg ->
            val idError = HeroModel.validateNewHeroId(id, existing)
            if (name.isBlank() || idError != null) {
                errorView.text = idError?.let { ctx.heroStr(it) } ?: getString(R.string.entity_name_required)
                return@action
            }
            lifecycleScope.launch {
                try {
                    // The block that defines the kind is created empty; the card fills it.
                    val body = LinkedHashMap<String, Any?>()
                    if (id.isNotBlank()) body["id"] = id.trim()
                    body["name"] = name.trim()
                    if (character) body["passport"] = emptyMap<String, Any?>() else body["voice"] = emptyMap<String, Any?>()
                    val res = viewModel.repository.heroes.createHero(bookId, body)
                    dlg.dismiss()
                    refreshAfterHeroChange()
                    val newId = res.hero_id ?: id.trim()
                    if (DraftFields.findHero(bookData, newId) != null) openScreen(BookScreen.Hero(newId))
                } catch (e: Exception) {
                    val known = (e as? HeroApiError)?.error?.let { mapOf("hero_exists" to "hero_id_taken", "reserved_id" to "hero_id_reserved")[it] }
                    errorView.text = known?.let { ctx.heroStr(it) } ?: ctx.uiText(HeroCardLogic.errorText(e))
                }
            }
        }.show()
    }

    /** A broken hero file: by hero id → DELETE /heroes/:id?broken=1; any other name → DELETE /hero-files?file= (В14). */
    private fun confirmDeleteBroken(issue: HeroIssue) {
        val ctx = requireContext()
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val target = HeroModel.brokenFileTarget(issue) ?: return
        androidx.appcompat.app.AlertDialog.Builder(ctx)
            .setTitle(ctx.heroStr("hero_broken_title"))
            .setMessage(ctx.heroStr("hero_broken_confirm", issue.file ?: issue.hero_id ?: ""))
            .setNegativeButton(ctx.heroStr("hero_cancel"), null)
            .setPositiveButton(getString(R.string.entity_delete)) { _, _ ->
                lifecycleScope.launch {
                    try {
                        when (target) {
                            is BrokenFileTarget.ByHero -> viewModel.repository.heroes.deleteHero(bookId, target.heroId, broken = true)
                            is BrokenFileTarget.ByFile -> viewModel.repository.heroes.deleteBrokenHeroFile(bookId, target.file)
                        }
                        refreshAfterHeroChange()
                    } catch (e: Exception) {
                        showError(ctx.uiText(HeroCardLogic.errorText(e)))
                    }
                }
            }
            .show()
    }

    /** Book problems in «Сцена»: unknown_participant with a link to every scene that names it. */
    private fun buildBookProblems(parent: ViewGroup) {
        val ctx = parent.context
        val unknown = HeroModel.unknownParticipants(bookData?.heroIssues() ?: emptyList())
        if (unknown.isEmpty()) return
        val card = MaterialCardView(ctx).apply {
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, 0, 0, 8) }
            radius = 12f
            cardElevation = 1f
            setContentPadding(16, 10, 16, 10)
            tag = "book-problems"
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply { text = ctx.heroStr("book_problems_title"); textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD })
        val currentCh = chapters.getOrNull(currentChIndex)?.chapter_id
        val currentSc = currentScene()?.scene_id
        unknown.forEach { u ->
            col.addView(TextView(ctx).apply { text = ctx.heroStr("book_problem_unknown_participant", u.participant); textSize = 13f })
            val links = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            u.scenes.forEach { ref ->
                val here = ref.chapter_id == currentCh && ref.scene_id == currentSc
                links.addView(com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                    text = sceneLinkLabel(ref.chapter_id, ref.scene_id) + if (here) " •" else ""
                    isAllCaps = false
                    setOnClickListener { openSceneFromHero(ref.chapter_id, ref.scene_id) }
                })
            }
            col.addView(android.widget.HorizontalScrollView(ctx).apply { addView(links) })
        }
        card.addView(col)
        parent.addView(card)
    }

    /** «Глава первая — Утро · Сцена 2» for a scene link (server labels). */
    private fun sceneLinkLabel(chapterId: String, sceneId: String): String {
        val ch = chapters.firstOrNull { it.chapter_id == chapterId } ?: return "$chapterId · $sceneId"
        val sc = ch.scenes?.firstOrNull { it.scene_id == sceneId } ?: return "$chapterId · $sceneId"
        val chapter = ch.display_label?.takeIf { it.isNotBlank() } ?: ch.title ?: chapterId
        return "$chapter · ${sc.display_label?.takeIf { it.isNotBlank() } ?: sceneId}"
    }

    /**
     * The look of every participant that has looks: «as in the chapter» / base /
     * a named look. An immediate action (POST /looks/assign), not part of the
     * scene draft (web buildSceneLooks).
     */
    private fun buildSceneLooks(parent: ViewGroup, sc: Scene) {
        val ctx = parent.context
        val ch = chapters.getOrNull(currentChIndex) ?: return
        val chId = ch.chapter_id ?: return
        val scId = sc.scene_id ?: return
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val withLooks = (bookData?.heroList() ?: emptyList()).filter { h ->
            h.id in (sc.participants ?: emptyList()) && h.passport != null && !h.looks.isNullOrEmpty()
        }
        withLooks.forEach { h ->
            val inherited = HeroModel.resolveLook(h, ch.toLookChapter(), null)
            val inheritedName = if (inherited != null && inherited.look_id != HeroModel.BASE_LOOK) {
                HeroModel.findLook(h, inherited.look_id)?.label ?: inherited.look_id
            } else ctx.heroStr("look_base")
            val values = listOf("") + HeroModel.BASE_LOOK + (h.looks ?: emptyList()).map { it.id }
            val labels = listOf(ctx.heroStr("scene_look_inherit", inheritedName), ctx.heroStr("look_base")) +
                (h.looks ?: emptyList()).map { it.label?.ifBlank { null } ?: it.id }
            val til = TextInputLayout(ctx).apply {
                hint = ctx.heroStr("scene_look_label", h.name?.ifBlank { null } ?: h.id)
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            }
            val spinner = android.widget.Spinner(ctx)
            spinner.adapter = android.widget.ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, labels)
            val current = sc.looks?.get(h.id) ?: ""
            spinner.setSelection(values.indexOf(current).coerceAtLeast(0), false)
            spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, position: Int, id: Long) {
                    val value = values.getOrNull(position) ?: return
                    if (value == current) return
                    lifecycleScope.launch {
                        try {
                            viewModel.repository.heroes.assignLook(bookId, h.id, value.ifEmpty { null }, LookAssignment(emptyList(), listOf(HeroSceneRef(chId, scId))))
                            refreshAfterHeroChange()
                        } catch (e: Exception) {
                            showError(ctx.uiText(HeroCardLogic.errorText(e)))
                        }
                    }
                }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
            }
            til.addView(spinner)
            parent.addView(MaterialCardView(ctx).apply {
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, 0, 0, 8) }
                radius = 12f
                cardElevation = 2f
                addView(til)
            })
        }
    }

    /** 409 unsupported_vbook_version of GET /book → the final «delete and import again» state. */
    private fun showUnsupportedIfAny(result: ResilientReloader.Result<*>): Boolean {
        val cause = when (result) {
            is ResilientReloader.Result.PermanentFailure -> result.cause
            is ResilientReloader.Result.TransientFailure -> result.cause
            else -> null
        }
        val http = cause as? retrofit2.HttpException ?: return false
        if (http.code() != 409) return false
        val body = HeroRepository.parseObject(runCatching { http.response()?.errorBody()?.string() }.getOrNull())
        val info = HeroModel.unsupportedVbook(body) ?: return false
        unsupportedBook = info
        bookData = null
        chapters = emptyList()
        closePlaces()
        binding?.errorText?.visibility = View.GONE
        binding?.trackMissing?.visibility = View.GONE
        updateCarousel()
        redraw?.now()
        return true
    }

    private fun buildUnsupportedBook(parent: ViewGroup, info: UnsupportedVbook) {
        val ctx = parent.context
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(8, 24, 8, 24); tag = "vbook-unsupported" }
        col.addView(TextView(ctx).apply { text = ctx.heroStr("vbook_unsupported_title"); textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD })
        col.addView(TextView(ctx).apply { text = ctx.heroStr("vbook_unsupported_body", info.version, info.supported); textSize = 14f; setPadding(0, 12, 0, 12) })
        col.addView(TextView(ctx).apply {
            text = ctx.heroStr("vbook_unsupported_action")
            textSize = 14f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
        })
        // «Мои книги»: the one action left — the same confirmation as the Library list.
        val bookId = viewModel.bookId
        if (bookId.isNotBlank()) {
            col.addView(com.google.android.material.button.MaterialButton(
                ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = getString(R.string.my_books_delete_book)
                tag = "vbook-unsupported-delete"
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = 24 }
                setOnClickListener {
                    viewLifecycleOwner.lifecycleScope.launch {
                        val title = runCatching { viewModel.repository.fetchMyBooks() }.getOrNull()
                            ?.firstOrNull { it.book_id == bookId }?.title
                        MyBookActions.confirm(requireActivity(), bookId,
                            com.example.animastor.repository.MyBooksModel.title(bookId, title),
                            com.example.animastor.repository.MyBookAction.DELETE_BOOK)
                    }
                }
            })
        }
        parent.addView(col)
    }

    /** The name as typed; without one — the id. */
    private fun locationTitle(id: String): String = store.fieldValue(Targets.location(id), "name").trim().ifEmpty { id }

    /** The list: a row opens the card of the location. Ids are the keys of locations.json — the backend addresses them so. */
    private fun buildLocationsList(parent: ViewGroup) {
        val ctx = parent.context
        val list = column(ctx)
        parent.addView(list)
        val ids = DraftFields.bookLocations(bookData).keys
        if (ids.isEmpty()) list.addView(hint(ctx, getString(R.string.edit_no_locations)).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(8)) })
        for (id in ids) list.addView(MaterialCardView(ctx).apply {
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = ctx.dp(8) }
            radius = ctx.dp(12).toFloat()
            setContentPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(10))
            addView(column(ctx).apply {
                addView(label(ctx, locationTitle(id), 16f, bold = true))
                addView(hint(ctx, id))
                val description = store.fieldValue(Targets.location(id), "description").trim()
                if (description.isNotEmpty()) addView(label(ctx, description, 13f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            })
            rippled()
            setOnClickListener { openScreen(BookScreen.Location(id)) }
        })
    }

    /** The card of one location; false — it is not in the book any more. */
    private fun buildLocationCard(parent: ViewGroup, id: String): Boolean {
        if (id !in DraftFields.bookLocations(bookData)) return false
        val ctx = parent.context
        val target = Targets.location(id)
        val card = column(ctx)
        card.addView(readOnlyCard(ctx, getString(R.string.entity_id), id))
        card.addView(draftCard(ctx, editor, target, "name", boldValue = true))
        card.addView(draftCard(ctx, editor, target, "description", multiline = true))
        card.addView(sectionLabel(ctx, getString(R.string.field_environment)))
        DraftFields.LOCATION_ENV_KEYS.forEach { card.addView(draftCard(ctx, editor, target, "environment.$it")) }
        card.addView(button(ctx, getString(R.string.entity_delete)) { showDeleteConfirmDialog(EntityKind.LOCATION, id) }.apply {
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
        })
        parent.addView(card)
        return true
    }

    private fun buildGlobalFields(parent: ViewGroup) {
        val ctx = parent.context
        val bd = bookData

        val ll = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 8)
        }

        // ── Section: Manifest (read-only info) ──
        ll.addView(sectionLabel(ctx, getString(R.string.field_book_id)))

        val manifest = bd?.manifest
        if (manifest != null) {
            ll.addView(readOnlyCard(ctx, "book_id", manifest.book_id ?: "—"))
            ll.addView(readOnlyCard(ctx, "vbook_version", manifest.vbook_version ?: "—"))
            ll.addView(readOnlyCard(ctx, "created_at", manifest.created_at ?: "—"))
        } else {
            ll.addView(readOnlyCard(ctx, "book_id", bd?.book?.book_id ?: "—"))
        }

        // ── Section: Book Metadata ──
        ll.addView(sectionLabel(ctx, getString(R.string.edit_tabs_global_book)))

        listOf("title", "author", "language").forEach { ll.addView(draftCard(ctx, editor, Targets.BOOK, it)) }

        // ── Section: World (Bible) ──
        ll.addView(sectionLabel(ctx, getString(R.string.edit_tabs_global_world)))
        listOf("country", "epoch", "render_style", "lighting_default").forEach { ll.addView(draftCard(ctx, editor, Targets.BOOK, it)) }

        // ── Section: Audio / Narration Voice ──
        ll.addView(sectionLabel(ctx, getString(R.string.edit_section_audio)))
        ll.addView(draftCard(ctx, editor, Targets.BOOK, "narration_voice"))

        // ── Section: Book cover (VBOOK_V5_API.md §3) ──
        ll.addView(sectionLabel(ctx, getString(R.string.cover_section)))
        ll.addView(coverActionsCard(ctx))

        parent.addView(ll)
    }

    /** Cover status + «Добавить / Удалить обложку» (server owns the page and its files). */
    private fun coverActionsCard(ctx: Context, showOpen: Boolean = true): View {
        val card = MaterialCardView(ctx).apply {
            radius = 12f
            cardElevation = 0f
            setCardBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceVariant, 0))
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 12)
        }
        val cover = bookData?.book?.cover
        col.addView(TextView(ctx).apply {
            text = cover?.display_label?.takeIf { it.isNotBlank() }
                ?: getString(if (cover != null) R.string.cover_open else R.string.cover_add)
            textSize = 13f
            setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0))
        })
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        if (cover != null) {
            // On the cover's own panel there is nowhere to go.
            if (showOpen) row.addView(com.google.android.material.button.MaterialButton(ctx, null).apply {
                text = getString(R.string.cover_open)
                setOnClickListener {
                    closeScreens()
                    SharedPositionManager.navigateTo(chapterId = PAGES_CHAPTER, sceneId = cover.page_id)
                }
            })
            row.addView(com.google.android.material.button.MaterialButton(ctx, null).apply {
                text = getString(R.string.cover_delete)
                setOnClickListener { confirmDeleteCover() }
            })
        } else {
            row.addView(com.google.android.material.button.MaterialButton(ctx, null).apply {
                text = getString(R.string.cover_add)
                setOnClickListener { showAddCoverDialog() }
            })
        }
        col.addView(row)
        card.addView(col)
        return card
    }

    /** A page (cover / part title / epigraph / chapter title): its fields are all in the quick block (§4.3). */
    private fun buildPage(parent: ViewGroup, item: TapeItem.Page) {
        val ctx = parent.context
        val page = editablePage(item)
        if (page == null) {
            parent.addView(readOnlyCard(ctx, "page_id", item.sceneId))
            return
        }
        parent.addView(QuickBlock.page(
            ctx, editor, Targets.page(page.page_id), expanded = inspector != null,
            page = page,
            onTextLayerPatch = { fields, ifRev, done -> applyTextLayer(page, fields, ifRev, done) },
        ) { pageCommands(ctx, page, item) })
    }

    /**
     * «Надпись»: an immediate PATCH of one text_layer field, then a fresh book and
     * image states (the page picture is revalidated by ETag). Autosave, no button.
     */
    private fun applyTextLayer(page: BookPage, fields: Map<String, Any?>, ifRev: Int?, done: (String?, Int?) -> Unit) {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() }
        val ctx = context
        if (bookId == null || ctx == null) { done(getString(R.string.edit_load_failed), null); return }
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val res = editor.saver.saveTextLayerNow(bookId, page.page_id, fields, ifRev)
                loadAndSync()
                done(null, res.rev ?: ifRev)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                done(ctx.uiText(PageTextLayer.errorText(e)), null)
            }
        }
    }

    private fun editablePage(item: TapeItem.Page): BookPage? = bookData?.findPage(item.sceneId)?.takeIf { pageEditorAvailable(it) }

    /** The actions of a page under its «Ещё». */
    private fun pageCommands(ctx: Context, page: BookPage, item: TapeItem.Page): View? = when (page.kind) {
        "cover" -> coverActionsCard(ctx, showOpen = false)
        "chapter_title" -> item.ownerChapterId?.let { rebuildTitleButton(ctx, it) }
        else -> null
    }

    private fun rebuildTitleButton(ctx: Context, chapterId: String): View =
        button(ctx, getString(R.string.title_page_rebuild)) { confirmRebuildTitlePage(chapterId) }

    private fun showAddCoverDialog() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val ctx = requireContext()
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 8, 20, 8)
        }
        val titleEt = TextInputEditText(ctx).apply {
            hint = getString(R.string.cover_field_title)
            setText(bookData?.book?.title ?: "")
        }
        val authorEt = TextInputEditText(ctx).apply {
            hint = getString(R.string.cover_field_author)
            setText(bookData?.book?.author ?: "")
        }
        col.addView(titleEt)
        col.addView(authorEt)
        val dialog = android.app.AlertDialog.Builder(ctx)
            .setTitle(R.string.cover_add)
            .setView(col)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.edit_save, null)
            .create()
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = titleEt.text?.toString()?.trim().orEmpty()
            if (coverTitleMissing(title)) {
                Toast.makeText(ctx, R.string.cover_title_required, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
            lifecycleScope.launch {
                try {
                    viewModel.repository.addCover(bookId, title, authorEt.text?.toString()?.trim())
                    dialog.dismiss()
                    Toast.makeText(ctx, R.string.edit_saved, Toast.LENGTH_SHORT).show()
                    loadAndSync()
                } catch (e: Exception) {
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = true
                    val message = if (e.message?.contains("cover_exists") == true) getString(R.string.cover_exists)
                    else e.message ?: e.javaClass.simpleName
                    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun confirmDeleteCover() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val target = bookData?.book?.cover?.page_id?.let { Targets.page(it) }
        android.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.cover_delete)
            .setMessage(getString(R.string.cover_delete_confirm) + lostEdits(feminine = true) { it == target })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.cover_delete) { _, _ ->
                lifecycleScope.launch {
                    try {
                        val res = viewModel.repository.deleteCover(bookId)
                        store.dropTargets { it == target }
                        val cleanup = res.cleanup
                        if (cleanup != null && !cleanup.complete) {
                            Toast.makeText(
                                requireContext(),
                                getString(R.string.cover_cleanup_incomplete, cleanup.failed_steps?.joinToString(", ").orEmpty()),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        SharedPositionManager.navigateTo(chapterId = null, sceneId = null)
                        loadAndSync()
                    } catch (e: Exception) {
                        Toast.makeText(requireContext(), e.message ?: e.javaClass.simpleName, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    /** «Пересобрать титул» — the only action that replaces a manual title page (§3). */
    private fun confirmRebuildTitlePage(chapterId: String) {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        android.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.title_page_rebuild)
            .setMessage(R.string.title_page_rebuild_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.title_page_rebuild) { _, _ ->
                lifecycleScope.launch {
                    try {
                        viewModel.repository.rebuildTitlePage(bookId, chapterId)
                        store.markBookStale() // the rev of the page grew
                        Toast.makeText(requireContext(), R.string.title_page_rebuilt, Toast.LENGTH_SHORT).show()
                        loadAndSync()
                    } catch (e: Exception) {
                        val message = if (e.message?.contains("no_title_page") == true) getString(R.string.title_page_none)
                        else e.message ?: e.javaClass.simpleName
                        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    /** «Глава»: its fields, the title page, adding and deleting a chapter (П8). */
    private fun buildChapterFields(parent: ViewGroup) {
        val ctx = parent.context
        val ch = chapters.getOrNull(currentChIndex) ?: return
        val chId = ch.chapter_id ?: return
        val ll = column(ctx)
        ll.addView(sectionLabel(ctx, getString(R.string.edit_section_chapter_general)))
        ll.addView(readOnlyCard(ctx, "chapter_id", chId))
        ll.addView(draftCard(ctx, editor, Targets.chapter(chId), "title"))
        ch.display_label?.takeIf { it.isNotBlank() }?.let { ll.addView(readOnlyCard(ctx, getString(R.string.page_editor_title), it)) }
        // The title page is rebuilt only by this explicit action (VBOOK_V5_API.md §3).
        if (ch.title_page != null) ll.addView(rebuildTitleButton(ctx, chId))
        ll.addView(button(ctx, getString(R.string.structure_add_chapter)) { showAddStructureDialog(StructureKind.CHAPTER) })
        ll.addView(button(ctx, getString(R.string.structure_remove_chapter)) { showDeleteStructureConfirm(StructureKind.CHAPTER, chId, null, chId) }.apply {
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
            // The last chapter of a book cannot be deleted (the server answers 400).
            isEnabled = chapters.size > 1
            alpha = if (isEnabled) 1f else 0.4f
        })
        parent.addView(ll)
    }

    private fun buildSceneFields(parent: ViewGroup) {
        val ctx = parent.context
        val sc = currentScene() ?: return
        val ll = column(ctx)
        // Scene participants that are no hero (unknown_participant)
        buildBookProblems(ll)
        ll.addView(sectionLabel(ctx, getString(R.string.edit_section_scene_general)))
        ll.addView(readOnlyCard(ctx, "scene_id", sc.scene_id ?: "—"))
        parent.addView(ll)
        val target = Targets.scene(chapters.getOrNull(currentChIndex)?.chapter_id ?: return, sc.scene_id ?: return)
        listOf("scene_title", "type", "style").forEach { ll.addView(draftCard(ctx, editor, target, it)) }

        ll.addView(sectionLabel(ctx, getString(R.string.edit_section_scene_characters)))
        ll.addView(draftCard(ctx, editor, target, "participants"))
        buildSceneLooks(ll, sc)
        // Per-scene passport overrides: they replace the GLOBAL passport for THIS scene only.
        ll.addView(SceneLookPatchView(ctx, editor, target))

        ll.addView(sectionLabel(ctx, getString(R.string.edit_section_scene_location)))
        listOf("location.id", "env.time", "env.lighting", "env.weather", "env.mood", "env.atmosphere", "env.country", "env.epoch")
            .forEach { ll.addView(draftCard(ctx, editor, target, it)) }
    }

    /** «Аудио» — the voice and the voice text of the scene. */
    private fun buildAudioFields(parent: ViewGroup) {
        val ctx = parent.context
        val chId = chapters.getOrNull(currentChIndex)?.chapter_id ?: return
        val sc = currentScene() ?: return
        val target = Targets.scene(chId, sc.scene_id ?: return)
        val ll = column(ctx)
        SceneSave.SCENE_AUDIO_KEYS.forEach { ll.addView(draftCard(ctx, editor, target, it, multiline = it == "audio.full_text")) }
        fullTextNotice(ctx, chId, sc)?.let { ll.addView(it) }
        parent.addView(ll)
    }

    private fun simpleWatcher(onChange: (String) -> Unit): android.text.TextWatcher {
        return object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                onChange(s?.toString() ?: "")
            }
        }
    }

    private fun showError(message: String) {
        binding?.errorText?.apply {
            text = message
            visibility = View.VISIBLE
        }
    }

    override fun onDestroyView() {
        // The screens come back with the view: EditorViewModel.screens is changed only by the person.
        openScreens.values.toList().also { openScreens.clear() }.forEach { it.dismiss() }
        focusJob?.cancel()
        rail = null
        inspector = null
        redraw = null
        // Nobody follows the book from here on: the next save reads it again first.
        store.markBookStale()
        tracks.reset()
        stopPlayback()
        playbackJob?.cancel()
        mediaPlayer?.release()
        mediaPlayer = null
        audioFile?.delete()
        audioFile = null
        zoomDialog?.dismiss()
        zoomDialog = null
        binding = null
        super.onDestroyView()
    }

    private fun trackKey(): String? {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return null
        val buildId = viewModel.buildId.takeIf { it.isNotBlank() } ?: return null
        val (chId, scId) = mediaPair() ?: return null
        val pageId = currentPageId()
        return TrackLoads.keyOf(bookId, buildId, chId, scId, if (pageId == null) currentScene() else null,
            pageAudio = pageId != null && bookData?.findPage(pageId)?.audio != null)
    }

    /** The track of the place. Another unit of the same scene moves the selection only:
     *  the waveform stays and the sound plays on (web parity). */
    private suspend fun loadTimelineData() {
        val b = binding ?: return
        val key = trackKey() ?: return
        val (chId, scId) = mediaPair() ?: return
        val bookId = viewModel.bookId
        val buildId = viewModel.buildId
        val pageId = currentPageId()
        val load = tracks.begin(key)
        if (load == null) {
            updateTimelineSelection()
            updateUnitHeaderLabel()
            return
        }
        b.timelineWaveform.selectionEnabled = pageId == null
        b.timelineResetButton.isVisible = pageId == null
        releaseAudio()
        waveformData = null
        timingData = null
        originalTimings = null
        if (pageId != null) {
            b.timelinePanel.isVisible = false
            b.trackMissing.isVisible = false // a page without narration is complete as it is
            if (bookData?.findPage(pageId)?.audio == null) return
        }

        var missing = false // 404 — «audio not ready»; any other failure says nothing about the narration
        val (wd, td) = coroutineScope {
            val wave = async {
                try {
                    viewModel.repository.getSceneWaveform(bookId, chId, scId, buildId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    missing = (e as? retrofit2.HttpException)?.code() == 404
                    null
                }
            }
            // A page has no units: its narration is shown whole, without the timing handles.
            val timings = async {
                if (pageId != null) null else try {
                    viewModel.repository.getSceneTimings(bookId, chId, scId, buildId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            wave.await() to timings.await()
        }
        if (binding == null || !tracks.isCurrent(load)) return

        b.trackMissing.isVisible = missing
        if (wd == null || (pageId == null && td == null)) {
            if (!missing) tracks.failed(load)
            b.timelinePanel.isVisible = false
            return
        }
        waveformData = wd
        audioDurationMs = (wd.duration_sec * 1000).toLong()
        b.timelineWaveform.setPeaks(wd.peaks)
        b.timelineWaveform.setDurationMs(audioDurationMs)
        if (td != null) {
            val computedUnits = computeInitialTimings(td, audioDurationMs)
            timingData = td.copy(units = computedUnits)
            originalTimings = computedUnits.associate { it.unit_id to (it.start_ms to it.end_ms) }
            updateTimelineSelection()
            updateUnitHeaderLabel()
        }
        b.timelinePanel.isVisible = true
        setTimelineCollapsed(timelineCollapsed) // re-apply collapsed strip state
        loadAudioFileSync()
    }

    private fun releaseAudio() {
        stopPlayback()
        mediaPlayer?.release()
        mediaPlayer = null
        audioFile?.delete()
        audioFile = null
    }

    /** The media pair of the position: a page — `_pages` / page_id. */
    private fun mediaPair(): Pair<String, String>? {
        currentPageId()?.let { return PAGES_CHAPTER to it }
        val chId = chapters.getOrNull(currentChIndex)?.chapter_id ?: return null
        return chId to (currentScene()?.scene_id ?: return null)
    }

    private fun loadAudioFileSync() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val buildId = viewModel.buildId.takeIf { it.isNotBlank() } ?: return
        val pair = mediaPair() ?: return
        val (chId, scId) = pair
        val key = trackKey()

        lifecycleScope.launch {
            try {
                val bytes = viewModel.repository.getSceneAudio(bookId, chId, scId, buildId)
                if (binding == null || mediaPair() != pair || !tracks.holds(key)) return@launch
                val file = File(requireContext().cacheDir, "scene-${bookId}-${chId}-${scId}.mp3")
                file.writeBytes(bytes)
                audioFile = file
                Log.i("EditFragment", "Audio loaded: ${file.absolutePath} (${bytes.size} bytes)")
            } catch (e: Exception) {
                audioFile = null
                Log.w("EditFragment", "Audio load failed: ${e.message}")
            }
        }
    }

    private fun computeInitialTimings(data: SceneTiming, audioDurationMs: Long): List<IuTimingBoundary> {
        return data.units.sortedBy { it.scene_order }.map { u ->
            val startMs = u.start_ms.coerceAtLeast(0)
            val endMs = u.end_ms.coerceIn(startMs, audioDurationMs)
            u.copy(start_ms = startMs, end_ms = endMs)
        }
    }

    private fun updateTimelineSelection() {
        val b = binding ?: return
        val td = timingData ?: return
        if (!tracks.holds(trackKey())) return // still the times of the place left behind
        val pos = SharedPositionManager.current.value
        val unit = td.units.getOrNull(pos.unitIndex) ?: return
        b.timelineWaveform.setSelectionRange(unit.start_ms, unit.end_ms, unit.unit_id)
    }

    private fun togglePlayback() {
        if (isPlaying) {
            stopPlayback()
        } else {
            startPlayback()
        }
    }

    private fun startPlayback() {
        val b = binding ?: return
        val pos = SharedPositionManager.current.value
        // A page plays its whole narration; a unit — its range on the scene timeline.
        val (startMs, endMs) = if (currentPageId() != null) 0L to Long.MAX_VALUE
        else timingData?.units?.getOrNull(pos.unitIndex)?.let { it.start_ms to it.end_ms } ?: return

        val file = audioFile
        if (file == null) {
            Log.w("EditFragment", "Audio file not yet loaded, retrying...")
            viewLifecycleOwner.lifecycleScope.launch {
                loadAudioFileSync()
                if (audioFile != null) startPlayback()
            }
            return
        }

        val player = mediaPlayer
        if (player == null) {
            try {
                val newPlayer = MediaPlayer()
                newPlayer.setDataSource(file.absolutePath)
                newPlayer.prepare()
                newPlayer.setOnCompletionListener { stopPlayback() }
                mediaPlayer = newPlayer
            } catch (e: Exception) {
                Log.e("EditFragment", "MediaPlayer create error: ${e.message}")
                return
            }
        } else {
            player.setOnCompletionListener { stopPlayback() }
        }

        val p = mediaPlayer ?: return
        val audioDurationMs = try { p.duration.toLong() } catch (_: Exception) { Long.MAX_VALUE }
        try {
            p.seekTo(startMs.toInt())
            p.start()
            isPlaying = true
            b.timelinePlayButton.setImageResource(R.drawable.ic_stop)
            b.timelinePlayButton.contentDescription = getString(R.string.timeline_stop)

            playbackJob?.cancel()
            playbackJob = lifecycleScope.launch {
                while (isActive && isPlaying) {
                    try {
                        val cur = p.currentPosition.toLong()
                        b.timelineWaveform.setPlaybackPosition(cur)
                        if (cur >= endMs || cur >= audioDurationMs) {
                            stopPlayback()
                        }
                    } catch (_: Exception) {
                        stopPlayback()
                    }
                    delay(50)
                }
            }
        } catch (e: Exception) {
            Log.e("EditFragment", "Playback error: ${e.message}")
        }
    }

    private fun stopPlayback() {
        isPlaying = false
        playbackJob?.cancel()
        playbackJob = null
        try {
            mediaPlayer?.pause()
        } catch (_: Exception) {}

        val b = binding ?: return
        b.timelinePlayButton.setImageResource(R.drawable.ic_play)
        b.timelinePlayButton.contentDescription = getString(R.string.timeline_play)
        b.timelineWaveform.clearPlaybackPosition()
    }

    // N2: local drag PREVIEW only. Moves the dragged unit and keeps BOTH
    // neighboring boundaries contiguous so the handle tracks the finger smoothly:
    // the left handle is also the previous unit's end, the right handle is also the
    // next unit's start. The full cascade (shift downstream units, enforce min gap,
    // clamp to scene duration) is the server's job — it recalculates
    // authoritatively in PUT /timings on release (see saveTimings), and the
    // returned units overwrite this preview.
    private fun handleRangeChange(rawStartMs: Long, rawEndMs: Long) {
        val td = timingData ?: return
        val pos = SharedPositionManager.current.value
        val updated = td.units.toMutableList()
        if (pos.unitIndex in updated.indices) {
            // never past a neighbour, never shorter than MIN_UNIT_MS (the server refuses it)
            val (startMs, endMs) = clampUnitDrag(
                updated.map { it.start_ms }, updated.map { it.end_ms }, pos.unitIndex, rawStartMs, rawEndMs,
                if (audioDurationMs > 0) audioDurationMs else updated.last().end_ms,
            )
            if (startMs != rawStartMs || endMs != rawEndMs) {
                // the handle stops at the limit instead of following the finger past it
                binding?.timelineWaveform?.setSelectionRange(startMs, endMs, updated[pos.unitIndex].unit_id)
            }
            updated[pos.unitIndex] = updated[pos.unitIndex].copy(start_ms = startMs, end_ms = endMs)
            // The handles are SHARED boundaries: the left handle is also the
            // previous unit's end, the right handle is also the next unit's start.
            if (pos.unitIndex > 0) {
                val prev = updated[pos.unitIndex - 1]
                updated[pos.unitIndex - 1] = prev.copy(end_ms = startMs)
            }
            if (pos.unitIndex + 1 < updated.size) {
                val next = updated[pos.unitIndex + 1]
                updated[pos.unitIndex + 1] = next.copy(start_ms = endMs)
            }
            timingData = td.copy(units = updated)
            updateUnitHeaderLabel()
        }
    }

    private fun handleRangeChangeEnd() {
        timelineDirty = true
        viewLifecycleOwner.lifecycleScope.launch {
            saveTimings()
        }
    }

    private suspend fun saveTimings() {
        val td = timingData ?: return
        val sc = currentScene() ?: return
        val ch = chapters.getOrNull(currentChIndex) ?: return
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() } ?: return
        val buildId = viewModel.buildId.takeIf { it.isNotBlank() } ?: return

        val key = trackKey()
        try {
            val boundaries = td.units.map { TimingBoundary(it.unit_id, it.start_ms, it.end_ms) }
            val response = viewModel.repository.updateSceneTimings(
                bookId, ch.chapter_id ?: "", sc.scene_id ?: "", buildId, boundaries
            )
            if (!tracks.holds(key)) return // another track is here by now
            val responseMap = response.units.associateBy { it.unit_id }
            val updatedUnits = td.units.map { u ->
                val r = responseMap[u.unit_id]
                if (r != null) u.copy(start_ms = r.start_ms, end_ms = r.end_ms) else u
            }
            timingData = td.copy(units = updatedUnits)
            updateUnitHeaderLabel()
            updateTimelineSelection()
            timelineDirty = false
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // refused (400 invalid_timings / units_mismatch, 409) or lost: what is on
            // screen was NOT saved — re-read the server timings (parity: web useTimeline)
            if (tracks.holds(key)) loadTimelineData()
        }
    }

    private fun resetCurrentUnitTiming() {
        val orig = originalTimings ?: return
        val td = timingData ?: return
        val pos = SharedPositionManager.current.value

        val updated = td.units.toMutableList()
        if (pos.unitIndex in updated.indices) {
            val unit = updated[pos.unitIndex]
            val origPair = orig[unit.unit_id] ?: return
            updated[pos.unitIndex] = unit.copy(start_ms = origPair.first, end_ms = origPair.second)
            timingData = td.copy(units = updated)
            updateUnitHeaderLabel()
            updateTimelineSelection()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            saveTimings()
        }
    }
}
