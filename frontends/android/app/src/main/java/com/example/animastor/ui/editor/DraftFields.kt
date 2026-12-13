package com.example.animastor.ui.editor

import com.example.animastor.repository.BookData
import com.example.animastor.repository.Chapter
import com.example.animastor.repository.Hero
import com.example.animastor.repository.HeroDraft
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.Location
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneLooks
import com.example.animastor.repository.SceneUnit
import com.example.animastor.repository.findPage
import com.example.animastor.ui.PageForm
import com.example.animastor.ui.SceneSave
import com.example.animastor.ui.pageFormOf

// ═══════════════════════════════════════════════════════════════
//  Targets and fields of the editor draft (EDITOR_LAYOUT_V2.md §6.1) — pure
// ═══════════════════════════════════════════════════════════════
//  How a target key is spelled and what the server currently holds for its
//  fields. Everything is read from GET /book. All values are form strings; a
//  flag is "1" / "". Web twin: features/editor/draftFields.ts.
// ═══════════════════════════════════════════════════════════════

/** Declared in the order of §6.2 п.3: units before the scene — a unit `text`
 *  rebuilds audio.full_text, so a manual full_text has to arrive after it. */
enum class TargetKind(val key: String) {
    BOOK("book"), CHAPTER("chapter"), UNIT("unit"), SCENE("scene"), PAGE("page"), LOCATION("location"), HERO("hero")
}

object Targets {
    const val BOOK = "book"
    fun chapter(ch: String) = "chapter:$ch"
    fun scene(ch: String, sc: String) = "scene:$ch/$sc"
    fun unit(ch: String, sc: String, unit: String) = "unit:$ch/$sc/$unit"
    fun page(id: String) = "page:$id"
    fun location(id: String) = "location:$id"
    fun hero(id: String) = "hero:$id"
}

data class ParsedTarget(
    /** null — a key of another app version. */
    val kind: TargetKind?,
    /** Page / location / hero id. */
    val id: String = "",
    val chapterId: String = "",
    val sceneId: String = "",
    val unitId: String = "",
)

data class LookPatchKey(val heroId: String, val field: String)

object DraftFields {
    val LOCATION_ENV_KEYS = listOf("time", "season", "lighting", "weather", "mood", "atmosphere")

    /** Fields edited with a switch, not typed. */
    val FLAG_FIELDS = setOf("noAudio", "hasPassport", "hasVoice")

    fun flag(on: Boolean): String = if (on) "1" else ""

    fun parseTarget(key: String): ParsedTarget {
        val kind = TargetKind.values().firstOrNull { it.key == key.substringBefore(':') }
        val rest = key.substringAfter(':', "")
        if (kind != TargetKind.CHAPTER && kind != TargetKind.SCENE && kind != TargetKind.UNIT) return ParsedTarget(kind, id = rest)
        val parts = rest.split('/')
        return ParsedTarget(kind, chapterId = parts[0], sceneId = parts.getOrElse(1) { "" }, unitId = parts.getOrElse(2) { "" })
    }

    fun bookLocations(book: BookData?): Map<String, Location> = book?.locations ?: book?.bible?.locations ?: emptyMap()

    fun findChapter(book: BookData?, ch: String): Chapter? = book?.chapters?.firstOrNull { it.chapter_id == ch }
    fun findScene(book: BookData?, ch: String, sc: String): Scene? = findChapter(book, ch)?.scenes?.firstOrNull { it.scene_id == sc }
    fun findUnit(book: BookData?, p: ParsedTarget): SceneUnit? = findScene(book, p.chapterId, p.sceneId)?.units?.firstOrNull { it.id == p.unitId }
    fun findHero(book: BookData?, id: String): Hero? = book?.let { HeroModel.findHero(it.heroList(), id) }

    fun readField(sc: Scene, key: String): String {
        val env = sc.location?.environment
        return when (key) {
            "scene_title" -> sc.scene_title
            "type" -> sc.type
            "style" -> sc.style
            "location.id" -> sc.location?.id
            "env.time" -> env?.time
            "env.lighting" -> env?.lighting
            "env.weather" -> env?.weather
            "env.mood" -> env?.mood
            "env.atmosphere" -> env?.atmosphere
            "env.country" -> env?.country
            "env.epoch" -> env?.epoch
            "participants" -> sc.participants?.joinToString(", ")
            "audio.voice" -> sc.audio?.voice
            "audio.full_text" -> sc.audio?.full_text
            else -> null
        }.orEmpty()
    }

    fun readUnitField(u: SceneUnit, key: String): String = when (key) {
        "text" -> u.text
        "audio.speaker" -> u.audio?.speaker
        "audio.text" -> u.audio?.text
        "image.shot" -> u.image?.shot
        "image.prompt" -> u.image?.prompt
        "image.negative" -> u.image?.negative
        "video.action" -> u.video?.action
        else -> null
    }.orEmpty()

    fun lookPatchKey(heroId: String, field: String): String = "${SceneSave.LOOK_PATCH_PREFIX}$heroId.$field"

    /** `look_patch.<hero>.<field>` → its parts; null — another key. */
    fun parseLookPatchKey(key: String): LookPatchKey? {
        if (!key.startsWith(SceneSave.LOOK_PATCH_PREFIX)) return null
        val rest = key.removePrefix(SceneSave.LOOK_PATCH_PREFIX)
        return LookPatchKey(rest.substringBeforeLast('.'), rest.substringAfterLast('.'))
    }

    fun pageToFields(d: PageForm): Map<String, String> = linkedMapOf(
        "text" to d.text, "audioText" to d.audioText, "voice" to d.voice, "style" to d.style,
        "prompt" to d.prompt, "hold" to d.holdSeconds, "noAudio" to flag(d.noAudio),
    )

    fun fieldsToPage(f: Map<String, String>): PageForm = PageForm(
        text = f["text"].orEmpty(), audioText = f["audioText"].orEmpty(), voice = f["voice"].orEmpty(), style = f["style"].orEmpty(),
        prompt = f["prompt"].orEmpty(), holdSeconds = f["hold"].orEmpty(), noAudio = f["noAudio"] == "1",
    )

    fun heroToFields(hero: Hero): Map<String, String> {
        val d = HeroModel.draftFromHero(hero)
        return linkedMapOf(
            "name" to d.name, "role" to d.role, "aliases" to d.aliases, "notes" to d.notes,
            "hasPassport" to flag(d.hasPassport), "appearance" to d.appearance, "clothes" to d.clothes, "videoTokens" to d.videoTokens,
            "hasVoice" to flag(d.hasVoice), "timbre" to d.timbre, "manner" to d.manner,
            "baseline" to d.baseline, "quirks" to d.quirks, "reactions" to d.reactions,
        )
    }

    fun fieldsToHero(f: Map<String, String>): HeroDraft = HeroDraft(
        name = f["name"].orEmpty(), role = f["role"].orEmpty(), aliases = f["aliases"].orEmpty(), notes = f["notes"].orEmpty(),
        hasPassport = f["hasPassport"] == "1", appearance = f["appearance"].orEmpty(), clothes = f["clothes"].orEmpty(), videoTokens = f["videoTokens"].orEmpty(),
        hasVoice = f["hasVoice"] == "1", timbre = f["timbre"].orEmpty(), manner = f["manner"].orEmpty(),
        baseline = f["baseline"].orEmpty(), quirks = f["quirks"].orEmpty(), reactions = f["reactions"].orEmpty(),
    )

    /** The target whose `rev` guards an edit: a unit is guarded by its scene; null — no rev of ours. */
    fun revTarget(key: String): String? {
        val p = parseTarget(key)
        return when (p.kind) {
            TargetKind.UNIT -> Targets.scene(p.chapterId, p.sceneId)
            TargetKind.SCENE, TargetKind.PAGE, TargetKind.LOCATION -> key
            else -> null
        }
    }

    /** `rev` of a [revTarget] in GET /book; null — an older backend. */
    fun bookRev(book: BookData, revKey: String): Int? {
        val p = parseTarget(revKey)
        return when (p.kind) {
            TargetKind.SCENE -> findScene(book, p.chapterId, p.sceneId)?.rev
            TargetKind.PAGE -> book.findPage(p.id)?.rev
            TargetKind.LOCATION -> bookLocations(book)[p.id]?.rev
            else -> null
        }
    }

    /** «Сцену изменили в другом месте» — the string of a target refused with 409 rev_conflict. */
    fun revConflictText(key: String): String = when (parseTarget(key).kind) {
        TargetKind.UNIT, TargetKind.SCENE -> "draft_rev_scene"
        TargetKind.PAGE -> "draft_rev_page"
        TargetKind.LOCATION -> "draft_rev_location"
        else -> "hero_rev_conflict"
    }

    /**
     * What the server holds for a target; null — there is no such target any
     * more. A field absent from the map is empty on the server.
     */
    fun serverFields(book: BookData, key: String): Map<String, String>? {
        val p = parseTarget(key)
        return when (p.kind) {
            TargetKind.BOOK -> {
                val b = book.book
                val w = book.bible
                linkedMapOf(
                    "title" to b?.title.orEmpty(), "author" to b?.author.orEmpty(), "language" to b?.language.orEmpty(),
                    "country" to w?.country.orEmpty(), "epoch" to w?.epoch.orEmpty(),
                    "render_style" to w?.render_rules?.style.orEmpty(), "lighting_default" to w?.render_rules?.lighting_default.orEmpty(),
                    "narration_voice" to b?.defaults?.narration_voice.orEmpty(),
                )
            }
            TargetKind.CHAPTER -> findChapter(book, p.chapterId)?.let { mapOf("title" to it.title.orEmpty()) }
            TargetKind.SCENE -> findScene(book, p.chapterId, p.sceneId)?.let { sc ->
                val out = linkedMapOf<String, String>()
                (SceneSave.SCENE_FIELD_KEYS + SceneSave.SCENE_AUDIO_KEYS).forEach { out[it] = readField(sc, it) }
                sc.look_patch.orEmpty().forEach { (heroId, patch) ->
                    SceneLooks.LOOK_PATCH_FIELDS.forEach { f ->
                        out[lookPatchKey(heroId, f)] = SceneLooks.lookPatchText(SceneLooks.patchValue(patch, f))
                    }
                }
                out
            }
            TargetKind.UNIT -> findUnit(book, p)?.let { u -> SceneSave.UNIT_FIELD_KEYS.associateWith { readUnitField(u, it) } }
            TargetKind.PAGE -> book.findPage(p.id)?.let { pageToFields(pageFormOf(it)) }
            TargetKind.LOCATION -> bookLocations(book)[p.id]?.let { loc ->
                val env = loc.environment
                linkedMapOf(
                    "name" to loc.name.orEmpty(), "description" to loc.description.orEmpty(),
                    "environment.time" to env?.time.orEmpty(), "environment.season" to env?.season.orEmpty(),
                    "environment.lighting" to env?.lighting.orEmpty(), "environment.weather" to env?.weather.orEmpty(),
                    "environment.mood" to env?.mood.orEmpty(), "environment.atmosphere" to env?.atmosphere.orEmpty(),
                )
            }
            TargetKind.HERO -> findHero(book, p.id)?.let(::heroToFields)
            null -> null
        }
    }

    /** Unsaved unit texts or the voice text of the scene: a rebuild would take the older ones (§6.6). */
    fun hasUnsavedVoiceText(entries: DraftEntries, chapterId: String, sceneId: String): Boolean = entries.any { (key, fields) ->
        val p = parseTarget(key)
        p.chapterId == chapterId && p.sceneId == sceneId &&
            (p.kind == TargetKind.UNIT && "text" in fields || p.kind == TargetKind.SCENE && "audio.full_text" in fields)
    }

    /** The draft targets that go together with a deleted chapter / scene / unit (web structureTarget.ts). */
    fun structureTargets(book: BookData?, kind: SceneSave.Kind, chapterId: String, sceneId: String?, unitId: String?): (String) -> Boolean {
        val titlePage = if (kind == SceneSave.Kind.CHAPTER) findChapter(book, chapterId)?.title_page?.page_id?.takeIf { it.isNotEmpty() } else null
        return { key ->
            val p = parseTarget(key)
            when {
                titlePage != null && key == Targets.page(titlePage) -> true
                p.chapterId != chapterId || p.chapterId.isEmpty() -> false
                kind == SceneSave.Kind.CHAPTER -> true
                p.sceneId != sceneId.orEmpty() -> false
                else -> kind == SceneSave.Kind.SCENE || p.unitId == unitId.orEmpty()
            }
        }
    }
}
