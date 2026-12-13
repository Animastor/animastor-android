package com.example.animastor.ui.editor

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.os.bundleOf
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.FragmentManager
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.label
import com.example.animastor.ui.heroes.row
import com.example.animastor.ui.heroes.textButton
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors

/**
 * What a button of the «кадр» group opens (EDITOR_LAYOUT_V2.md §7.1): at most
 * 90% of the screen, closed by a swipe, «✕», the background and the system
 * «Назад». The fragment manager brings it back after a rotation; the fields are
 * built by the editor ([Host]). Web twins: ui/BottomSheet.tsx, FramePanel.tsx.
 */
class FrameSheet : BottomSheetDialogFragment() {
    interface Host {
        /** Build the fields of [place]; false — there is nothing to show them for. */
        fun fillSheet(place: EditorPlace, body: ViewGroup): Boolean
        fun sheetStatus(): View
        fun sheetMessages(): View
        fun onSheetReady(place: EditorPlace)
        /** The person closed it, or there is nothing to show in it any more. */
        fun onSheetClosed()
    }

    private var body: FrameLayout? = null
    private var scroll: NestedScrollView? = null
    private var redraw: LazyRedraw? = null

    val place: EditorPlace get() = EditorPlace.valueOf(requireArguments().getString(PLACE)!!)
    private val host: Host? get() = parentFragment as? Host

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = column(ctx).apply { followKeyboard() }
        root.addView(row(ctx).apply {
            setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(4), 0)
            addView(label(ctx, EditorRail.labelOf(ctx, place), 18f, bold = true).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
            host?.let { addView(it.sheetStatus()) }
            addView(textButton(ctx, "✕") { dismissAllowingStateLoss() }.apply { contentDescription = ctx.heroStr("edit_close"); layoutParams = LinearLayout.LayoutParams(ctx.dp(48), ctx.dp(48)) })
        })
        val fields = FrameLayout(ctx)
        body = fields
        redraw = LazyRedraw(fields) { draw() }
        scroll = NestedScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(12))
            clipToPadding = false
            addView(fields)
        }
        root.addView(scroll)
        host?.let { root.addView(it.sheetMessages()) }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        refresh()
    }

    override fun onStart() {
        super.onStart()
        val sheet = dialog as? BottomSheetDialog ?: return
        @Suppress("DEPRECATION") // below Android 15 the window makes room for the keyboard itself
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.backgroundTintList =
            ColorStateList.valueOf(MaterialColors.getColor(requireContext(), com.google.android.material.R.attr.colorSurface, 0))
        sheet.behavior.apply {
            maxHeight = (resources.displayMetrics.heightPixels * MAX_HEIGHT).toInt()
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        host?.onSheetReady(place)
    }

    /** Show the fresh book; a field being typed into is not touched. */
    fun refresh() { redraw?.request() }

    private fun draw() {
        val frame = body ?: return
        val at = scroll?.scrollY ?: 0
        var shown = true
        keepFocus(frame) {
            frame.removeAllViews()
            shown = host?.fillSheet(place, frame) ?: false
        }
        if (!shown) { dismissAllowingStateLoss(); return }
        scroll?.post { scroll?.scrollTo(0, at) }
    }

    fun focus(key: String): Boolean = body?.let { focusPlace(it, key) } ?: false

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        // Also called when the screen is recreated: the sheet comes back then, as a sheet or as the inspector.
        if (activity?.isChangingConfigurations != true) host?.onSheetClosed()
    }

    override fun onDestroyView() {
        body = null
        redraw = null
        scroll = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "frame"
        private const val PLACE = "place"
        const val MAX_HEIGHT = 0.9

        fun of(fm: FragmentManager): FrameSheet? = fm.findFragmentByTag(TAG) as? FrameSheet

        /** One sheet at a time: another button replaces it. */
        fun open(fm: FragmentManager, place: EditorPlace) {
            if (fm.isStateSaved) return
            val old = of(fm)
            if (old?.place == place && old.dialog?.isShowing == true) return
            val tx = fm.beginTransaction()
            if (old != null) tx.remove(old)
            tx.add(FrameSheet().apply { arguments = bundleOf(PLACE to place.name) }, TAG).commitNow()
        }

        /** Take the sheet away without closing it for the person; its place, null — there was none. */
        fun take(fm: FragmentManager): EditorPlace? {
            val sheet = of(fm) ?: return null
            if (!fm.isStateSaved) fm.beginTransaction().remove(sheet).commitNow()
            return sheet.place
        }
    }
}
