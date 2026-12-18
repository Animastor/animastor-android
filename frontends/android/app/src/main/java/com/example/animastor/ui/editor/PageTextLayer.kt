package com.example.animastor.ui.editor

import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.TextLayer
import com.example.animastor.ui.heroes.HeroCardLogic
import com.example.animastor.ui.heroes.UiText
import java.util.Locale

// ═══════════════════════════════════════════════════════════════
//  «Надпись» — the page text layer (VBOOK_FORMAT_V5.md §6.5,
//  VBOOK_V5_API.md §3) — pure, JVM-tested.
//  Every control sends ONLY its own field as a partial `text_layer`
//  patch; reset sends `text_layer: null`; the mode sends `text_rendering`.
//  The server keeps the full layer and its defaults — nothing here computes one.
//  Web twin: features/pages/pageTextLayer.ts.
// ═══════════════════════════════════════════════════════════════
object PageTextLayer {
    /** The eight font ids in the documented order. */
    val FONTS = listOf(
        "pt-serif", "pt-sans", "old-standard", "cormorant-garamond",
        "playfair", "lora", "alegreya", "ruslan"
    )
    val WEIGHTS = listOf("regular", "bold")
    val ZONES = listOf("top", "center", "bottom")
    val ALIGNS = listOf("left", "center", "right")
    val EFFECTS = listOf("auto", "none", "shadow", "plate")
    val RENDERINGS = listOf("profile", "overlay", "model")
    const val SIZE_MIN = 0.02
    const val SIZE_MAX = 0.2
    /** UI seed of the slider while the server size is `auto` (not a server default). */
    const val SLIDER_SEED = 0.1

    fun fontLabelKey(font: String): String = "page_text_font_" + font.replace('-', '_')
    fun weightLabelKey(weight: String): String = "page_text_weight_$weight"
    fun zoneLabelKey(zone: String): String = "page_text_zone_$zone"
    fun alignLabelKey(align: String): String = "page_text_align_$align"
    fun effectLabelKey(effect: String): String =
        if (effect == "auto") "page_text_auto" else "page_text_effect_$effect"
    fun renderingLabelKey(rendering: String?): String = "page_text_rendering_" + (rendering ?: "profile")

    /** The value of the rendering spinner for the page: null and unknown mean «по профилю». */
    fun renderingValue(textRendering: String?): String =
        textRendering?.takeIf { it == "overlay" || it == "model" } ?: "profile"

    fun isHexColor(value: String): Boolean = Regex("^#[0-9a-fA-F]{6}$").matches(value)
    fun isTextSize(value: Double): Boolean = value.isFinite() && value >= SIZE_MIN && value <= SIZE_MAX

    fun isSizeAuto(layer: TextLayer): Boolean = layer.size == "auto"
    fun numericSize(layer: TextLayer): Double? = (layer.size as? Number)?.toDouble()

    /** The size as shown: «Авто» or the server value with two decimals. */
    fun sizeText(layer: TextLayer, autoLabel: String): String =
        if (isSizeAuto(layer)) autoLabel else numericSize(layer)?.let { String.format(Locale.US, "%.2f", it) } ?: ""

    /** Slider progress (0..18 → 0.02..0.20): the server number, or the UI seed while auto. */
    fun sizeProgress(layer: TextLayer): Int {
        val n = numericSize(layer) ?: SLIDER_SEED
        return ((n - SIZE_MIN) * 100.0 + 0.5).toInt().coerceIn(0, 18)
    }

    fun sizeOfProgress(progress: Int): Double =
        ((SIZE_MIN + progress.coerceIn(0, 18) * 0.01) * 100.0 + 0.5).toInt() / 100.0

    // ── Patches: the PATCH `fields` object of one changed attribute ──

    fun layerPatch(field: String, value: Any?): Map<String, Any?> =
        mapOf("text_layer" to mapOf(field to value))

    fun fontPatch(font: String): Map<String, Any?> = layerPatch("font", font)
    fun weightPatch(weight: String): Map<String, Any?> = layerPatch("weight", weight)
    fun italicPatch(italic: Boolean): Map<String, Any?> = layerPatch("italic", italic)
    fun sizePatch(size: Any): Map<String, Any?> = layerPatch("size", size)
    fun zonePatch(zone: String): Map<String, Any?> = layerPatch("zone", zone)
    fun alignPatch(align: String): Map<String, Any?> = layerPatch("align", align)
    fun colorPatch(color: String): Map<String, Any?> = layerPatch("color", color)
    fun effectPatch(effect: String): Map<String, Any?> = layerPatch("effect", effect)
    fun resetPatch(): Map<String, Any?> = mapOf("text_layer" to null)
    /** null — by profile; `"overlay"` / `"model"` — this page. */
    fun renderingPatch(rendering: String?): Map<String, Any?> = mapOf("text_rendering" to rendering)

    /** A refused page PATCH: invalid_page_field shows the server's field and message. */
    fun errorText(e: Throwable): UiText {
        if (e is HeroApiError) {
            val code = e.error ?: e.code
            if (code == "invalid_page_field") {
                val field = e.body?.get("field")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                return UiText.Key("page_invalid_field", listOf(field, e.message.orEmpty()))
            }
            if (e.status == 409 && code == "rev_conflict") return UiText.Key("draft_rev_page")
        }
        return HeroCardLogic.errorText(e)
    }
}
