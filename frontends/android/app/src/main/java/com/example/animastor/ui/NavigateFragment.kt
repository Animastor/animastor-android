package com.example.animastor.ui

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.animastor.R
import com.example.animastor.databinding.FragmentNavigateBinding
import com.example.animastor.repository.BookData
import com.example.animastor.repository.PAGES_CHAPTER
import com.example.animastor.repository.PlaybackQueue
import com.example.animastor.repository.ResilientReloader
import com.example.animastor.repository.ResourceInvalidations
import com.example.animastor.repository.ReorderChapter
import com.example.animastor.repository.SceneUnit
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.launch

/**
 * Book tree (VBook 5, animastor-docs 05-frontend/VBOOK_V5_API.md §2, §4.1):
 * rows in the order of the server's `playback_order` — pages as their own
 * rows, scenes under their chapter's `display_label`, readiness from the
 * queue's `state`, unit thumbnails from the storyboard's versioned
 * `image.url`. Nothing is numbered or translated on the client.
 * Web twin: packages/animastor-web-navigator/src/NavigatePage.tsx.
 */
class NavigateFragment : Fragment(R.layout.fragment_navigate) {

    private var binding: FragmentNavigateBinding? = null
    private val viewModel: GenerateViewModel by activityViewModels {
        GenerateViewModel.factory
    }
    private val playbackViewModel: PlaybackViewModel by activityViewModels {
        PlaybackViewModel.factory
    }

    private var bookData: BookData? = null
    private var queue: PlaybackQueue? = null
    /** Unit pictures of expanded scenes: `chapter|scene` → (unitId → versioned URL). */
    private var thumbs: SceneThumbs = emptyMap()
    /** Storyboard URL last read for a scene key (a new version → re-read). */
    private val storyboardSeen = mutableMapOf<String, String>()
    private val expandedScenes = mutableSetOf<String>()
    // Persistent user overrides for chapter expansion (chapterId → explicitly
    // expanded/collapsed). Absent entries follow the default rule below.
    private val chapterExpandedOverrides = mutableMapOf<String, Boolean>()
    private var lastPositionKey: String? = null
    private var isLoading = false
    private val adapter = BookStructureAdapter(
        onClick = { item ->
            when (item) {
                is StructureItem.UnitItem -> {
                    SharedPositionManager.navigateTo(
                        chapterId = item.chapterId,
                        sceneId = item.sceneId,
                        unitId = item.unit.id,
                        unitIndex = item.index
                    )
                    if (item.chapterId != null && item.sceneId != null) {
                        playbackViewModel.seekToPosition(item.chapterId, item.sceneId, item.index, item.unit.id)
                    }
                    (requireActivity() as? MainActivity)?.switchToPlayTab()
                }
                is StructureItem.PageItem -> {
                    SharedPositionManager.navigateTo(
                        chapterId = PAGES_CHAPTER,
                        sceneId = item.pageId,
                        unitId = null,
                        unitIndex = 0
                    )
                    playbackViewModel.seekToPosition(PAGES_CHAPTER, item.pageId, 0)
                    (requireActivity() as? MainActivity)?.switchToPlayTab()
                }
                is StructureItem.SceneItem -> {
                    if (item.chapterId != null && item.sceneId != null) {
                        val key = "${item.chapterId}|${item.sceneId}"
                        if (expandedScenes.contains(key)) expandedScenes.remove(key)
                        else expandedScenes.add(key)
                    }
                    rebuildStructure()
                }
                is StructureItem.ChapterItem -> {
                    chapterExpandedOverrides[item.chapterId] = !item.expanded
                    rebuildStructure()
                }
            }
        },
        previewLoader = { item, imageView ->
            loadUnitThumb(item, imageView)
        },
        onReorder = { _ -> }
    )

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = FragmentNavigateBinding.bind(view)
        barBinding = binding?.positionBar

        binding?.structureList?.layoutManager = LinearLayoutManager(requireContext())
        binding?.structureList?.adapter = adapter

        var wasDragged = false
        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun getDragDirs(recyclerView: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                val pos = vh.bindingAdapterPosition
                if (pos in adapter.items.indices && adapter.items[pos] is StructureItem.SceneItem) {
                    return ItemTouchHelper.UP or ItemTouchHelper.DOWN
                }
                return 0
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from !in adapter.items.indices || to !in adapter.items.indices) return false
                val fromItem = adapter.items[from] as? StructureItem.SceneItem ?: return false
                val toItem = adapter.items[to] as? StructureItem.SceneItem ?: return false
                if (fromItem.chapterId != toItem.chapterId) return false
                wasDragged = true
                adapter.moveItem(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    vh?.itemView?.alpha = 0.6f
                }
            }

            override fun clearView(recyclerView: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, vh)
                vh.itemView.alpha = 1f
                if (wasDragged) {
                    wasDragged = false
                    val chapters = mutableListOf<ReorderChapter>()
                    var currentChapter: String? = null
                    var currentScenes = mutableListOf<String>()
                    for (item in adapter.items) {
                        when (item) {
                            is StructureItem.ChapterItem -> {
                                if (currentChapter != null) {
                                    chapters.add(ReorderChapter(currentChapter, currentScenes.toList()))
                                }
                                currentChapter = item.chapterId
                                currentScenes = mutableListOf()
                            }
                            is StructureItem.SceneItem -> {
                                item.sceneId?.let { currentScenes.add(it) }
                            }
                            else -> {}
                        }
                    }
                    if (currentChapter != null) {
                        chapters.add(ReorderChapter(currentChapter, currentScenes.toList()))
                    }
                    viewModel.reorderChapters(chapters)
                }
            }
        })
        touchHelper.attachToRecyclerView(binding?.structureList)

        observePosition()
        observeReloads()
        loadBook()
    }

    private fun observePosition() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SharedPositionManager.current.collect { pos ->
                    updatePositionBar(pos)
                    rebuildStructure()
                }
            }
        }
    }

    private var barBinding: com.example.animastor.databinding.IncludePositionBarBinding? = null

    private fun positionLabel(): TextView? = barBinding?.positionLabel

    private fun updatePositionBar(pos: ActivePosition) {
        if (binding == null) return
        val data = bookData ?: run {
            positionLabel()?.text = getString(R.string.navigate_no_position)
            return
        }
        val caption = positionCaption(data, pos) { u -> "${getString(R.string.navigate_unit)} $u" }
        positionLabel()?.text = caption.ifBlank { getString(R.string.navigate_no_position) }
    }

    private fun observeReloads() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Both collectors live in their own launch: SharedFlow.collect
                // returns Nothing, so a bare collect would make any code after
                // it in this block unreachable (and the second collector dead).
                launch {
                    viewModel.playbackPrepared.collect { prep ->
                        // Generation finished → re-read the book and the queue
                        // (new labels, new readiness, new storyboard versions).
                        if (viewModel.bookId.isNotBlank() && viewModel.bookId == prep.bookId) {
                            loadBook()
                        }
                    }
                }
                launch {
                    ResourceInvalidations.events.collect { event ->
                        val currentBook = viewModel.bookId
                        if (event.kind != ResourceInvalidations.Kind.EXTERNAL) return@collect
                        if (currentBook.isBlank() || event.resource != ResourceInvalidations.Keys.book(currentBook)) return@collect
                        loadBook()
                    }
                }
            }
        }
    }

    private fun loadBook() {
        val bookId = viewModel.bookId.takeIf { it.isNotBlank() }
        if (bookId == null) {
            bookData = null
            queue = null
            adapter.submitList(emptyList())
            binding?.emptyState?.visibility = View.VISIBLE
            binding?.loadingIndicator?.visibility = View.GONE
            return
        }
        if (isLoading) return
        isLoading = true
        binding?.emptyState?.visibility = View.GONE
        binding?.loadingIndicator?.visibility = View.VISIBLE
        lifecycleScope.launch {
            // Reload recovery layer: bounded backoff + connectivity fast path.
            // The tree keeps its current data when the reload finally fails.
            val result = viewModel.resilientReloader.reload {
                viewModel.repository.getBook(bookId)
            }
            try {
                if (result is ResilientReloader.Result.Success) {
                    bookData = result.value
                }
                // Readiness of the rows — the queue's `state` (non-fatal:
                // the rows still show without it).
                queue = runCatching { viewModel.repository.getPlaybackQueue(bookId) }.getOrNull()
                if (bookData != null) {
                    rebuildStructure()
                    updatePositionBar(SharedPositionManager.current.value)
                    loadThumbs()
                }
            } finally {
                binding?.loadingIndicator?.visibility = View.GONE
                if (bookData == null) {
                    binding?.emptyState?.visibility = View.VISIBLE
                }
                isLoading = false
            }
        }
    }

    /** Unit pictures of the expanded scenes: storyboard `image.url` (state ready). */
    private fun loadThumbs() {
        val q = queue ?: return
        for (item in q.items) {
            if (item.kind != "scene") continue
            val url = item.storyboard ?: continue
            val key = "${item.gen_chapter_id}|${item.gen_scene_id}"
            if (!expandedScenes.contains(key) || storyboardSeen[key] == url) continue
            storyboardSeen[key] = url
            lifecycleScope.launch {
                val sb = runCatching { viewModel.repository.getStoryboardByUrl(url) }.getOrNull()
                if (sb == null) {
                    storyboardSeen.remove(key)
                    return@launch
                }
                if (storyboardSeen[key] != url) return@launch // superseded by a newer version
                val pics = sb.ius.mapNotNull { iu ->
                    val img = iu.image
                    if (img?.state == "ready" && !img.url.isNullOrBlank()) iu.unit_id to img.url!! else null
                }.toMap()
                thumbs = thumbs + (key to pics)
                rebuildStructure()
            }
        }
    }

    private fun rebuildStructure() {
        val data = bookData ?: return
        val pos = SharedPositionManager.current.value
        val items = mutableListOf<StructureItem>()

        // Auto-expand only the current position's scene, collapse others on scene change
        val posKey = if (pos.chapterId != null && pos.sceneId != null) "${pos.chapterId}|${pos.sceneId}" else null
        if (posKey != null && posKey != lastPositionKey) {
            expandedScenes.clear()
            expandedScenes.add(posKey)
            lastPositionKey = posKey
        }

        for (row in buildStructure(data, queue, pos, expandedScenes, chapterExpandedOverrides, thumbs)) {
            when (row) {
                is NavRow.Chapter -> items.add(
                    StructureItem.ChapterItem(
                        id = row.id,
                        label = row.label,
                        expanded = row.expanded,
                        chapterId = row.chapterId
                    )
                )
                is NavRow.Page -> items.add(
                    StructureItem.PageItem(
                        id = row.id,
                        label = row.label,
                        pageId = row.pageId,
                        nested = row.nested,
                        isActive = row.isActive,
                        stateCaption = row.state?.let { getString(stateStringRes(it)) },
                        chapterId = row.chapterId
                    )
                )
                is NavRow.SceneRow -> items.add(
                    StructureItem.SceneItem(
                        id = row.id,
                        label = row.label,
                        type = row.type,
                        style = row.style,
                        expanded = row.expanded,
                        units = row.units,
                        chapterId = row.chapterId,
                        sceneId = row.sceneId,
                        stateCaption = row.state?.let { getString(stateStringRes(it)) }
                    )
                )
                is NavRow.UnitRow -> items.add(
                    StructureItem.UnitItem(
                        id = row.id,
                        label = if (row.label.isNotBlank()) "${getString(R.string.navigate_unit)} ${row.index + 1} — ${row.label}"
                            else "${getString(R.string.navigate_unit)} ${row.index + 1}",
                        type = row.type,
                        isActive = row.isActive,
                        unit = row.unit,
                        index = row.index,
                        chapterId = row.chapterId,
                        sceneId = row.sceneId,
                        imageUrl = row.imageUrl
                    )
                )
            }
        }

        adapter.submitList(items)
        scrollToActivePosition()
    }

    private fun stateStringRes(state: String): Int = when (state) {
        "stale" -> R.string.navigate_state_stale
        "pending" -> R.string.navigate_state_pending
        "missing" -> R.string.navigate_state_missing
        "placeholder" -> R.string.navigate_state_placeholder
        else -> R.string.navigate_state_pending
    }

    private fun scrollToActivePosition() {
        val pos = SharedPositionManager.current.value
        if (pos.chapterId == null) return
        val activeIndex = adapter.items.indexOfFirst {
            (it is StructureItem.UnitItem && it.isActive) ||
                (it is StructureItem.PageItem && it.isActive)
        }
        if (activeIndex >= 0) {
            binding?.structureList?.post {
                binding?.structureList?.smoothScrollToPosition(activeIndex)
            }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            lastPositionKey = null
            // Chapters collapse back to the default rule (current chapter or ≤3
            // chapters expanded) on re-entry — the fragment instance survives tab
            // switches, so the override map must be reset explicitly.
            chapterExpandedOverrides.clear()
            thumbs = emptyMap()
            storyboardSeen.clear()
            loadBook()
        }
    }

    /** The unit picture: the storyboard's versioned URL (queue data), else the offline icon. */
    private fun loadUnitThumb(item: StructureItem.UnitItem, imageView: ImageView) {
        imageView.setImageResource(R.drawable.ic_image_off)
        imageView.imageTintList = android.content.res.ColorStateList.valueOf(
            MaterialColors.getColor(imageView, com.google.android.material.R.attr.colorOnSurfaceVariant)
        )
        val url = item.imageUrl ?: return
        lifecycleScope.launch {
            val bytes = runCatching { viewModel.repository.getMediaByUrl(url, "image") }.getOrNull()
            if (bytes == null) return@launch
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp != null) {
                imageView.imageTintList = null
                imageView.setImageBitmap(bmp)
            }
        }
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }
}

sealed interface StructureItem {
    val id: String
    data class ChapterItem(
        override val id: String,
        val label: String,
        var expanded: Boolean,
        val chapterId: String
    ) : StructureItem

    data class PageItem(
        override val id: String,
        val label: String,
        val pageId: String,
        val nested: Boolean,
        val isActive: Boolean,
        /** Readiness of the element from the queue; null when it plays. */
        val stateCaption: String?,
        val chapterId: String?
    ) : StructureItem

    data class SceneItem(
        override val id: String,
        val label: String,
        val type: String?,
        val style: String?,
        var expanded: Boolean,
        val units: List<SceneUnit>,
        val chapterId: String?,
        val sceneId: String?,
        /** Readiness of the element from the queue; null when it plays. */
        val stateCaption: String? = null
    ) : StructureItem

    data class UnitItem(
        override val id: String,
        val label: String,
        val type: String?,
        val isActive: Boolean,
        val unit: SceneUnit,
        val index: Int,
        val chapterId: String?,
        val sceneId: String?,
        /** Versioned unit picture from the storyboard (`image.url`, state ready). */
        val imageUrl: String? = null
    ) : StructureItem
}

class BookStructureAdapter(
    private val onClick: (StructureItem) -> Unit,
    private val previewLoader: (StructureItem.UnitItem, ImageView) -> Unit,
    private val onReorder: (List<ReorderChapter>) -> Unit
) : RecyclerView.Adapter<BookStructureAdapter.ViewHolder>() {

    var items: List<StructureItem> = emptyList()
        private set

    fun submitList(newItems: List<StructureItem>) {
        val old = items
        items = newItems
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newItems.size
            override fun areItemsTheSame(oi: Int, ni: Int) = old[oi].id == newItems[ni].id
            override fun areContentsTheSame(oi: Int, ni: Int) = old[oi] == newItems[ni]
        })
        diff.dispatchUpdatesTo(this)
    }

    fun moveItem(from: Int, to: Int) {
        val mutable = items.toMutableList()
        val moved = mutable.removeAt(from)
        mutable.add(to, moved)
        items = mutable
        notifyItemMoved(from, to)
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is StructureItem.ChapterItem -> 0
            is StructureItem.SceneItem -> 1
            is StructureItem.UnitItem -> 2
            is StructureItem.PageItem -> 3
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val ctx = parent.context
        val card = MaterialCardView(ctx).apply {
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.setMargins(0, 0, 0, 4) }
            radius = 12f
            cardElevation = 0f
            isClickable = true
            isFocusable = true
        }
        val ll = LinearLayout(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val iv = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                44, 44
            ).also { it.setMargins(0, 0, 0, 0) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        ll.addView(iv)
        val text = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            textSize = 14f
            setPadding(12, 14, 16, 14)
        }
        ll.addView(text)
        card.addView(ll)
        return ViewHolder(card, iv, text)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val ctx = holder.itemView.context
        val secondary = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSecondary, 0)
        val onSurface = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0)
        val onSurfaceVariant = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)

        fun withState(label: String, state: String?): String =
            if (state == null) label else "$label  [$state]"

        when (item) {
            is StructureItem.ChapterItem -> {
                holder.imageView.visibility = View.GONE
                val indent = 8
                holder.textView.setPadding(indent * 2, 14, 16, 14)
                holder.textView.text = item.label
                holder.textView.setTextColor(secondary)
                holder.textView.textSize = 15f
                holder.textView.setTypeface(null, android.graphics.Typeface.BOLD)
                holder.card.setCardBackgroundColor(
                    MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurface, 0)
                )
                holder.card.setOnClickListener { onClick(item) }
            }
            is StructureItem.PageItem -> {
                holder.imageView.visibility = View.GONE
                val indent = if (item.nested) 24 else 8
                holder.textView.setPadding(indent * 2, 12, 16, 12)
                holder.textView.text = withState(item.label, item.stateCaption)
                holder.textView.setTextColor(if (item.isActive) secondary else onSurface)
                holder.textView.textSize = 14f
                holder.textView.setTypeface(
                    null,
                    if (item.isActive) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                )
                holder.card.setCardBackgroundColor(
                    MaterialColors.getColor(
                        ctx,
                        if (item.isActive) com.google.android.material.R.attr.colorSecondaryContainer
                        else com.google.android.material.R.attr.colorSurface, 0
                    )
                )
                holder.card.setOnClickListener { onClick(item) }
            }
            is StructureItem.SceneItem -> {
                holder.imageView.visibility = View.GONE
                val indent = 24
                holder.textView.setPadding(indent * 2, 12, 16, 12)
                val head = if (item.style != null) "${item.label} — ${item.type} (${item.style})"
                    else "${item.label} (${item.type ?: ctx.getString(R.string.navigate_scene_type)})"
                holder.textView.text = withState(head, item.stateCaption)
                holder.textView.setTextColor(onSurface)
                holder.textView.textSize = 14f
                holder.textView.setTypeface(null, android.graphics.Typeface.NORMAL)
                holder.card.setCardBackgroundColor(
                    MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceVariant, 0)
                )
                holder.card.setOnClickListener { onClick(item) }
            }
            is StructureItem.UnitItem -> {
                holder.textView.setPadding(12, 10, 16, 10)
                val typeTag = if (item.type != null) "[${item.type}] " else ""
                holder.textView.text = "$typeTag${item.label}"
                holder.textView.textSize = 13f
                holder.textView.maxLines = 1
                holder.textView.ellipsize = android.text.TextUtils.TruncateAt.END
                holder.textView.setTypeface(null, if (item.isActive) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                holder.textView.setTextColor(if (item.isActive) secondary else onSurfaceVariant)
                holder.card.setCardBackgroundColor(
                    if (item.isActive) MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSecondaryContainer, 0)
                    else MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurface, 0)
                )
                holder.imageView.visibility = View.VISIBLE
                holder.imageView.imageTintList = null
                holder.imageView.setImageResource(R.drawable.ic_image_off)
                previewLoader(item, holder.imageView)
                holder.card.setOnClickListener { onClick(item) }
            }
        }
    }

    override fun getItemCount() = items.size

    class ViewHolder(
        val card: MaterialCardView,
        val imageView: ImageView,
        val textView: TextView
    ) : RecyclerView.ViewHolder(card)
}
