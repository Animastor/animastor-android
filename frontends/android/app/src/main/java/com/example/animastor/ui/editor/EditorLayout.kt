package com.example.animastor.ui.editor

import com.example.animastor.repository.Hero
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.example.animastor.ui.TapeItem
import kotlin.math.abs
import kotlin.math.sign

// ═══════════════════════════════════════════════════════════════
//  Rules of the editor layout (EDITOR_LAYOUT_V2.md §2.1, §3, §4) — pure, JVM-tested
// ═══════════════════════════════════════════════════════════════
//  Web twins: features/editor/frames.ts, quick/quickModel.ts,
//  hooks/useCarouselSwipe.ts.
// ═══════════════════════════════════════════════════════════════

/** Where a draft field is edited; FRAME buttons open a sheet, BOOK ones — a full screen. */
enum class EditorPlace(val group: Group) {
    UNIT(Group.FRAME), SCENE(Group.FRAME), AUDIO(Group.FRAME), CHAPTER(Group.FRAME),
    HEROES(Group.BOOK), LOCATIONS(Group.BOOK), BOOK(Group.BOOK),
    /** The quick block and «Ещё» of a page: no button of their own. */
    QUICK(Group.INLINE), MORE(Group.INLINE);

    enum class Group { FRAME, BOOK, INLINE }
}

object EditorLayout {
    /** П2: these unit fields are in the quick block and nowhere else. */
    val QUICK_UNIT_FIELDS = listOf("text", "image.prompt", "image.negative", "video.action", "image.shot")
    /** A field inside another quick row: open the row of the value to reach it. */
    val QUICK_ROW_OF = mapOf("image.negative" to "image.prompt")
    val UNIT_SHEET_FIELDS = listOf("audio.speaker", "audio.text")
    val QUICK_PAGE_FIELDS = listOf("text", "audioText", "style")
    val PAGE_MORE_FIELDS = listOf("voice", "noAudio", "prompt", "hold")

    /** The codes the book stores; any other value is kept as typed. */
    val SHOT_CODES = listOf("wide", "medium", "close", "detail", "environment", "reaction")

    /** The buttons of an element: a page has no «кадр» group (П1), a scene without units — no «Модуль». */
    fun buttonsOf(item: TapeItem?): List<EditorPlace> {
        val book = EditorPlace.values().filter { it.group == EditorPlace.Group.BOOK }
        if (item !is TapeItem.Unit) return book
        val frame = EditorPlace.values().filter { it.group == EditorPlace.Group.FRAME }
        return (if (item.unit == null) frame - EditorPlace.UNIT else frame) + book
    }

    // ── A tablet in landscape (§7.3) ──

    private const val TABLET_FROM = 600
    /** Narrower (a nearly square window), the inspector would leave nothing for the column. */
    private const val WIDE_FROM = 800
    private const val INSPECTOR_FROM = 420
    private const val INSPECTOR_PART = 0.38f

    /** The buttons at the side and the inspector instead of the sheets; sizes of the window in dp. */
    fun isWide(width: Int, height: Int, smallest: Int): Boolean = smallest >= TABLET_FROM && width > height && width >= WIDE_FROM

    /** The width of the inspector in dp. */
    fun inspectorWidth(width: Int): Int = maxOf(INSPECTOR_FROM, (width * INSPECTOR_PART).toInt())

    /** What the inspector shows: the [chosen] button, «Модуль» by default, the first button when the
     *  element has no such one; MORE — «Ещё» of a page. The choice itself does not change. */
    fun inspected(item: TapeItem?, chosen: EditorPlace?): EditorPlace? = when (item) {
        null -> null
        is TapeItem.Page -> EditorPlace.MORE
        else -> buttonsOf(item).let { has -> (chosen ?: EditorPlace.UNIT).takeIf { it in has } ?: has.first() }
    }

    /** The string key of the message that stands for the fields of «Модуль»; null — the fields are there. */
    fun unitSheetNote(unitId: String?): String? = if (unitId.isNullOrEmpty()) "edit_unit_no_id" else null

    /** The rows of the quick block of a unit, top to bottom. */
    fun quickUnitRows(): List<String> = QUICK_UNIT_FIELDS.filter { it !in QUICK_ROW_OF }

    /** «+ негатив» in the closed row of the prompt. */
    fun hasNegativeMark(negative: String): Boolean = negative.isNotBlank()

    fun placeOf(key: String, field: String): EditorPlace = when (DraftFields.parseTarget(key).kind) {
        TargetKind.UNIT -> if (field in QUICK_UNIT_FIELDS) EditorPlace.QUICK else EditorPlace.UNIT
        TargetKind.SCENE -> if (field.startsWith("audio.")) EditorPlace.AUDIO else EditorPlace.SCENE
        TargetKind.CHAPTER -> EditorPlace.CHAPTER
        TargetKind.PAGE -> if (field in PAGE_MORE_FIELDS) EditorPlace.MORE else EditorPlace.QUICK
        TargetKind.HERO -> EditorPlace.HEROES
        TargetKind.LOCATION -> EditorPlace.LOCATIONS
        else -> EditorPlace.BOOK
    }

    /** The buttons with unsaved edits inside: of THIS unit, scene and chapter, and of the whole book. */
    fun unsavedPlaces(entries: DraftEntries, item: TapeItem?): Set<EditorPlace> {
        val own = (item as? TapeItem.Unit)?.let {
            listOf(Targets.chapter(it.chapterId), Targets.scene(it.chapterId, it.sceneId), Targets.unit(it.chapterId, it.sceneId, it.unit?.id.orEmpty()))
        }.orEmpty()
        return entries.flatMapTo(mutableSetOf()) { (key, fields) ->
            val place = fields.keys.map { placeOf(key, it) }
            if (key in own) place else place.filter { it.group == EditorPlace.Group.BOOK }
        }
    }

    /** After a delete: the index of [id] in [now], else of what stands where it [was], else of the last one. */
    fun neighbour(now: List<String?>, id: String?, was: List<String?>): Int {
        val at = now.indexOf(id)
        return if (at >= 0) at else was.indexOf(id).coerceIn(0, maxOf(0, now.size - 1))
    }

    /** «Не задан» (""), the six codes, then a value outside them as it is. */
    fun shotOptions(current: String): List<String> =
        listOf("") + SHOT_CODES + listOf(current).filter { it.isNotEmpty() && it !in SHOT_CODES }

    /** Heroes of the frame, the server's rule (resolveFrameParticipants): keys of
     *  `unit.state` in the order of the scene, the others after; none → the scene's. */
    fun frameHeroIds(unit: SceneUnit?, scene: Scene?): List<String> {
        val ofScene = scene?.participants.orEmpty().filter { !it.isNullOrEmpty() }
        val state = unit?.state?.takeIf { it.isJsonObject }?.asJsonObject
        val ofUnit = state?.keySet().orEmpty().filter { it.isNotEmpty() }
        if (ofUnit.isEmpty()) return ofScene
        return ofScene.filter { it in ofUnit } + ofUnit.filter { it !in ofScene }
    }

    /** The heroes to show as chips: the frame without the narrator — a voice, not somebody in
     *  the picture. The format fixes the id and the role (VBOOK_FORMAT_V4.md). */
    fun chipHeroIds(unit: SceneUnit?, scene: Scene?, heroes: List<Hero>): List<String> {
        val voices = heroes.filter { it.role == HeroModel.NARRATOR_ID }.map { it.id } + HeroModel.NARRATOR_ID
        return frameHeroIds(unit, scene).filter { it !in voices }
    }

    /** What a quick row shows beside its name; an opened one — only the field under it, and «Готово»
     *  unless the rows of this window never close ([expanded], §7.3). */
    enum class RowPart { PREVIEW, MARK, COUNTER, DONE }

    fun rowParts(open: Boolean, marked: Boolean, limited: Boolean, expanded: Boolean = false): Set<RowPart> = if (expanded) emptySet() else if (open) setOf(RowPart.DONE) else
        setOfNotNull(RowPart.PREVIEW, RowPart.MARK.takeIf { marked }, RowPart.COUNTER.takeIf { limited })

    /** String keys of the message of the voice-text notice in the quick block: one line, whatever it says. */
    fun noticeText(unsaved: Boolean): String = if (unsaved) "full_text_save_first" else "full_text_manual_short"

    /** The lines of the preview of a closed row: the unit text — three, the others — two, at any width (§4). */
    fun previewLines(target: String, field: String): Int = if (field == "text" && target.startsWith("unit:")) 3 else 2

    private val BEFORE_ELLIPSIS = Regex("[\\s.,;:!?…–—-]+$")

    /** The text for a closed row: whole when it fits, else the longest start with «…» —
     *  in place of the punctuation before it («Никого.» → «Никого…»). */
    fun cutPreview(text: String, fits: (String) -> Boolean): String {
        if (fits(text)) return text
        fun cut(n: Int): String {
            val end = if (n > 0 && n < text.length && text[n - 1].isHighSurrogate()) n - 1 else n
            return text.substring(0, end).replace(BEFORE_ELLIPSIS, "") + "…"
        }
        var low = 0
        var high = text.length - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (fits(cut(mid))) low = mid else high = mid - 1
        }
        return cut(low)
    }
}

/**
 * The cards of the carousel in dp: three slots of fixed width, the middle one wider, so the current card is
 * always in the middle. A card lies in its slot in the proportions of its picture, never cropped; without a
 * picture it is 3:4. Web twin: .edit-carousel in styles/base.css.
 */
object CarouselSizes {
    /** The current card is not higher than this share of the screen. */
    const val MAX_PART = 0.4f
    /** Height / width of a card without a picture. */
    private const val NO_PICTURE = 4f / 3
    /** A neighbour: at most this share of the width of the current card, and with a picture — of its height. */
    private const val SMALLER = 0.8f
    private const val TABLET_FROM = 600
    private const val INSET = 8f

    data class Size(val width: Float, val height: Float)

    /** [slot] — the width of a side slot, [middle] — of the slot of the current card. */
    data class Row(val slot: Float, val middle: Float, val gap: Float, val cards: List<Size>) {
        /** From the middle of the current card to the middle of a neighbour. */
        val step: Float get() = middle / 2 + gap + slot / 2
    }

    /** How many times the middle slot is wider than a side one; the window in dp, [wide] — [EditorLayout.isWide]. */
    fun part(windowWidth: Int, wide: Boolean): Float = if (wide) 2.2f else if (windowWidth >= TABLET_FROM) 2.5f else 1.8f

    fun gap(windowWidth: Int): Float = if (windowWidth >= TABLET_FROM) 16f else 12f

    /** [ratios] — height / width of the previous, current and next picture; null — there is none. */
    fun of(row: Float, maxHeight: Float, ratios: List<Float?>, part: Float, gap: Float): Row {
        val slot = ((row - INSET - 2 * gap) / (2 + part)).coerceAtLeast(1f)
        fun known(ratio: Float?) = ratio?.takeIf { it > 0f }
        val shape = known(ratios[1]) ?: NO_PICTURE
        val width = minOf(slot * part, maxHeight / shape)
        val current = Size(width, width * shape)
        fun side(ratio: Float?): Size {
            val r = known(ratio) ?: NO_PICTURE
            // Paper keeps the height: its text has to be read.
            val high = if (known(ratio) == null) current.height else current.height * SMALLER
            val w = minOf(slot, current.width * SMALLER, high / r)
            return Size(w, w * r)
        }
        return Row(slot, slot * part, gap, listOf(side(ratios[0]), current, side(ratios[2])))
    }
}

/** The swipe of the carousel; distances in dp, speed in dp/ms. */
object CarouselSwipe {
    /** No gesture starts this close to the sides of the screen: the system «Назад». */
    const val EDGE = 24f
    const val SLOP = 8f
    private const val PART = 0.25f
    private const val FLICK_PATH = 30f
    private const val FLICK_SPEED = 0.5f
    private const val ELASTIC = 0.25f

    fun canStart(x: Float, screenWidth: Float): Boolean = x >= EDGE && x <= screenWidth - EDGE

    /** null — not decided yet; false — vertical, it scrolls the page. */
    fun isSwipe(dx: Float, dy: Float): Boolean? = if (maxOf(abs(dx), abs(dy)) < SLOP) null else abs(dx) > abs(dy)

    /** Where the cards stand under the finger: they give way where there is nowhere to go. */
    fun offset(dx: Float, hasPrev: Boolean, hasNext: Boolean): Float = if (if (dx > 0) hasPrev else hasNext) dx else dx * ELASTIC

    /** The step on release: -1 — previous, 1 — next, 0 — the cards come back. */
    fun step(dx: Float, speed: Float, cardWidth: Float, hasPrev: Boolean, hasNext: Boolean): Int {
        val far = cardWidth > 0 && abs(dx) >= cardWidth * PART
        val flick = abs(dx) >= FLICK_PATH && abs(speed) >= FLICK_SPEED && sign(speed) == sign(dx)
        if (!far && !flick) return 0
        return if (dx > 0) (if (hasPrev) -1 else 0) else if (hasNext) 1 else 0
    }
}
