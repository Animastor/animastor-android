package com.example.animastor.ui.editor

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.animastor.repository.BookPage
import com.example.animastor.repository.TextLayer
import com.example.animastor.ui.heroes.banner
import com.example.animastor.ui.heroes.button
import com.example.animastor.ui.heroes.column
import com.example.animastor.ui.heroes.dp
import com.example.animastor.ui.heroes.heroStr
import com.example.animastor.ui.heroes.hint
import com.example.animastor.ui.heroes.label
import com.example.animastor.ui.heroes.row
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import java.util.Locale

/** The immediate PATCH of the «Надпись» panel: [done] takes the error text or null. */
internal typealias PageTextLayerRequest = (fields: Map<String, Any?>, ifRev: Int?, done: (String?, Int?) -> Unit) -> Unit

/**
 * «Надпись» — the text layer panel of a page (VBOOK_FORMAT_V5.md §6.5,
 * VBOOK_V5_API.md §3). Every control sends ONLY its own field as a partial
 * `text_layer` patch; reset sends `text_layer: null`; the mode sends
 * `text_rendering`. Values are the server's full layer — nothing is computed
 * here. Web twin: features/pages/PageTextLayer.tsx.
 */
internal fun pageTextLayerPanel(ctx: Context, page: BookPage, onPatch: PageTextLayerRequest): View? {
    val layer: TextLayer = page.text_layer ?: return null
    val controls = mutableListOf<View>()
    var busy = false
    var currentRev = page.rev

    val card = MaterialCardView(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .also { it.bottomMargin = ctx.dp(6) }
        radius = ctx.dp(10).toFloat()
        cardElevation = 0f
        setCardBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceVariant, 0))
    }
    val body = column(ctx).apply { setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(10), ctx.dp(10)) }
    card.addView(body)
    body.addView(label(ctx, ctx.heroStr("page_text_layer"), 12f, bold = true))
    val errorView = banner(ctx, "", "error").apply { visibility = View.GONE }
    fun addError() { body.addView(errorView) }

    fun send(fields: Map<String, Any?>) {
        if (busy) return
        busy = true
        controls.forEach { it.isEnabled = false }
        errorView.visibility = View.GONE
        onPatch(fields, currentRev) { message, rev ->
            if (rev != null) currentRev = rev
            busy = false
            controls.forEach { it.isEnabled = true }
            if (message != null) {
                errorView.text = message
                errorView.visibility = View.VISIBLE
            }
        }
    }

    fun spinnerRow(
        title: String, values: List<String>, labels: List<String>, selected: String,
        onSelect: (String) -> Unit,
    ): View {
        val spinner = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, labels).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setSelection(values.indexOf(selected).coerceAtLeast(0), false)
        }
        var initial = true
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (initial) { initial = false; return }
                val value = values[position]
                if (value != selected) onSelect(value)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        controls += spinner
        return row(ctx).apply {
            addView(label(ctx, title, 12f, colorAttr = com.google.android.material.R.attr.colorOnSurfaceVariant).apply {
                layoutParams = LinearLayout.LayoutParams(ctx.dp(118), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(spinner)
        }
    }

    // Font
    body.addView(spinnerRow(
        ctx.heroStr("page_text_font"),
        PageTextLayer.FONTS,
        PageTextLayer.FONTS.map { ctx.heroStr(PageTextLayer.fontLabelKey(it)) },
        layer.font.orEmpty(),
    ) { send(PageTextLayer.fontPatch(it)) })

    // Weight + italic
    body.addView(spinnerRow(
        ctx.heroStr("page_text_weight"),
        PageTextLayer.WEIGHTS,
        PageTextLayer.WEIGHTS.map { ctx.heroStr(PageTextLayer.weightLabelKey(it)) },
        layer.weight.orEmpty(),
    ) { send(PageTextLayer.weightPatch(it)) })
    val italic = CheckBox(ctx).apply {
        text = ctx.heroStr("page_text_italic")
        isChecked = layer.italic == true
        setOnCheckedChangeListener { _, checked -> if (checked != (layer.italic == true)) send(PageTextLayer.italicPatch(checked)) }
    }
    controls += italic
    body.addView(italic)

    // Size: «Авто» or a slider 0.02–0.20 (share of the page height)
    val sizeRow = row(ctx)
    sizeRow.addView(label(ctx, ctx.heroStr("page_text_size"), 12f, colorAttr = com.google.android.material.R.attr.colorOnSurfaceVariant).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    val sizeValue = label(ctx, PageTextLayer.sizeText(layer, ctx.heroStr("page_text_auto")), 12f, colorAttr = com.google.android.material.R.attr.colorOnSurfaceVariant)
    val autoSize = CheckBox(ctx).apply {
        text = ctx.heroStr("page_text_auto")
        isChecked = PageTextLayer.isSizeAuto(layer)
    }
    controls += autoSize
    val slider = SeekBar(ctx).apply {
        max = 18
        progress = PageTextLayer.sizeProgress(layer)
    }
    controls += slider
    var sizeSuppress = false
    autoSize.setOnCheckedChangeListener { _, checked ->
        if (sizeSuppress) return@setOnCheckedChangeListener
        if (checked) {
            sizeValue.text = ctx.heroStr("page_text_auto")
            send(PageTextLayer.sizePatch("auto"))
        } else if (PageTextLayer.isSizeAuto(layer)) {
            // Leaving «Авто»: the slider's number becomes the explicit choice.
            val n = PageTextLayer.sizeOfProgress(slider.progress)
            sizeValue.text = String.format(Locale.US, "%.2f", n)
            send(PageTextLayer.sizePatch(n))
        }
    }
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (!fromUser) return
            if (autoSize.isChecked) {
                sizeSuppress = true
                autoSize.isChecked = false
                sizeSuppress = false
            }
            sizeValue.text = String.format(Locale.US, "%.2f", PageTextLayer.sizeOfProgress(progress))
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            val n = PageTextLayer.sizeOfProgress(seekBar?.progress ?: 0)
            if (n != PageTextLayer.numericSize(layer)) send(PageTextLayer.sizePatch(n))
        }
    })
    sizeRow.addView(autoSize)
    sizeRow.addView(sizeValue.apply {
        layoutParams = LinearLayout.LayoutParams(ctx.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = ctx.dp(6) }
    })
    body.addView(sizeRow)
    body.addView(slider)
    body.addView(hint(ctx, ctx.heroStr("page_text_size_hint")))

    // Zone + hint
    body.addView(spinnerRow(
        ctx.heroStr("page_text_zone"),
        PageTextLayer.ZONES,
        PageTextLayer.ZONES.map { ctx.heroStr(PageTextLayer.zoneLabelKey(it)) },
        layer.zone.orEmpty(),
    ) { send(PageTextLayer.zonePatch(it)) })
    body.addView(hint(ctx, ctx.heroStr("page_text_zone_hint")))

    // Align
    body.addView(spinnerRow(
        ctx.heroStr("page_text_align"),
        PageTextLayer.ALIGNS,
        PageTextLayer.ALIGNS.map { ctx.heroStr(PageTextLayer.alignLabelKey(it)) },
        layer.align.orEmpty(),
    ) { send(PageTextLayer.alignPatch(it)) })

    // Colour: «Авто» or #rrggbb
    val colorRow = row(ctx)
    colorRow.addView(label(ctx, ctx.heroStr("page_text_color"), 12f, colorAttr = com.google.android.material.R.attr.colorOnSurfaceVariant).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    val autoColor = CheckBox(ctx).apply {
        text = ctx.heroStr("page_text_auto")
        isChecked = layer.color == "auto"
    }
    controls += autoColor
    val colorEdit = EditText(ctx).apply {
        filters = arrayOf(InputFilter.LengthFilter(7))
        hint = "#rrggbb"
        isSingleLine = true
        layoutParams = LinearLayout.LayoutParams(ctx.dp(104), ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = ctx.dp(6) }
    }
    controls += colorEdit
    val colorInvalid = hint(ctx, ctx.heroStr("page_text_color_invalid")).apply {
        setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorError, 0))
        visibility = View.GONE
    }
    // The listener is attached below, so the server value does not trigger a PATCH.
    colorEdit.setText(layer.color?.takeIf { it != "auto" } ?: "")
    var colorSuppress = false
    autoColor.setOnCheckedChangeListener { _, checked ->
        if (colorSuppress) return@setOnCheckedChangeListener
        if (checked) {
            colorSuppress = true
            colorEdit.setText("")
            colorSuppress = false
            colorInvalid.visibility = View.GONE
            send(PageTextLayer.colorPatch("auto"))
        } else if (layer.color == "auto") {
            // Leaving «Авто»: the field is ready for a custom colour.
            colorEdit.requestFocus()
        }
    }
    colorEdit.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (colorSuppress) return
            val v = s?.toString()?.trim().orEmpty()
            if (v.isEmpty()) { colorInvalid.visibility = View.GONE; return }
            if (!PageTextLayer.isHexColor(v)) { colorInvalid.visibility = View.VISIBLE; return }
            colorInvalid.visibility = View.GONE
            if (autoColor.isChecked) {
                colorSuppress = true
                autoColor.isChecked = false
                colorSuppress = false
            }
            if (v != layer.color) send(PageTextLayer.colorPatch(v))
        }
    })
    colorRow.addView(autoColor)
    colorRow.addView(colorEdit)
    body.addView(colorRow)
    body.addView(colorInvalid)

    // Effect
    body.addView(spinnerRow(
        ctx.heroStr("page_text_effect"),
        PageTextLayer.EFFECTS,
        PageTextLayer.EFFECTS.map { ctx.heroStr(PageTextLayer.effectLabelKey(it)) },
        layer.effect.orEmpty(),
    ) { send(PageTextLayer.effectPatch(it)) })

    // Reset
    val reset = button(ctx, ctx.heroStr("page_text_reset")) { send(PageTextLayer.resetPatch()) }
    controls += reset
    body.addView(reset)

    // Text rendering mode + hint
    body.addView(View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).also {
            it.topMargin = ctx.dp(6); it.bottomMargin = ctx.dp(6)
        }
        setBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutlineVariant, 0))
    })
    val currentRendering = PageTextLayer.renderingValue(page.text_rendering)
    body.addView(spinnerRow(
        ctx.heroStr("page_text_rendering"),
        PageTextLayer.RENDERINGS,
        PageTextLayer.RENDERINGS.map { ctx.heroStr(PageTextLayer.renderingLabelKey(if (it == "profile") null else it)) },
        currentRendering,
    ) { selected ->
        send(PageTextLayer.renderingPatch(if (selected == "profile") null else selected))
    })
    body.addView(hint(ctx, ctx.heroStr("page_text_rendering_hint")))
    addError()

    return card
}
