package com.example.animastor.ui.editor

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
    val QUICK_UNIT_FIELDS = listOf("image.prompt", "video.action", "image.shot")
    val UNIT_SHEET_FIELDS = listOf("text", "audio.speaker", "audio.text", "image.negative")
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

    fun placeOf(key: String, field: String): EditorPlace = when (DraftFields.parseTarget(key).kind) {
        TargetKind.UNIT -> if (field in QUICK_UNIT_FIELDS) EditorPlace.QUICK else EditorPlace.UNIT
        TargetKind.SCENE -> if (field.startsWith("audio.")) EditorPlace.AUDIO else EditorPlace.SCENE
        TargetKind.CHAPTER -> EditorPlace.CHAPTER
        TargetKind.PAGE -> if (field in PAGE_MORE_FIELDS) EditorPlace.MORE else EditorPlace.QUICK
        TargetKind.HERO -> EditorPlace.HEROES
        TargetKind.LOCATION -> EditorPlace.LOCATIONS
        else -> EditorPlace.BOOK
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
