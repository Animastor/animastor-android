package com.example.animastor.ui.editor

import com.example.animastor.repository.BookData
import com.example.animastor.repository.SceneLooks
import com.example.animastor.repository.findPage

/**
 * Human names of draft targets and fields («Не сохранено» list, save results).
 * [str] resolves a string resource by its name. Web twin: draftLabels.ts.
 */
class DraftLabels(private val str: (String) -> String) {

    fun fieldLabel(key: String, field: String): String {
        val look = DraftFields.parseLookPatchKey(field)
        if (look != null) {
            val name = FIELD_KEYS[look.field]?.let(str) ?: look.field
            return if (look.heroId.startsWith(SceneLooks.NO_HERO_PREFIX)) name else "${look.heroId}: $name"
        }
        val res = when (DraftFields.parseTarget(key).kind) {
            TargetKind.PAGE -> PAGE_FIELD_KEYS[field]
            TargetKind.HERO -> HERO_FIELD_KEYS[field]
            TargetKind.CHAPTER -> "field_chapter_title"
            else -> FIELD_KEYS[field]
        }
        return res?.let(str) ?: field
    }

    fun targetLabel(book: BookData?, key: String): String {
        val p = DraftFields.parseTarget(key)
        fun name(vararg options: String?): String = options.firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        fun chapter(): String = DraftFields.findChapter(book, p.chapterId).let { name(it?.display_label, it?.title, p.chapterId) }
        fun scene(): String = DraftFields.findScene(book, p.chapterId, p.sceneId).let { name(it?.scene_title, it?.display_label, p.sceneId) }
        return when (p.kind) {
            TargetKind.BOOK -> str("edit_tabs_global_book")
            TargetKind.CHAPTER -> chapter()
            TargetKind.SCENE -> "${chapter()} · ${scene()}"
            TargetKind.UNIT -> {
                val i = DraftFields.findScene(book, p.chapterId, p.sceneId)?.units?.indexOfFirst { it.id == p.unitId } ?: -1
                "${chapter()} · ${scene()} · " + if (i >= 0) "${str("navigate_unit")} ${i + 1}" else p.unitId
            }
            TargetKind.PAGE -> name(book?.findPage(p.id)?.display_label, p.id)
            TargetKind.LOCATION -> "${str("draft_target_location")} · ${name(DraftFields.bookLocations(book)[p.id]?.name, p.id)}"
            TargetKind.HERO -> "${str("draft_target_hero")} · ${name(DraftFields.findHero(book, p.id)?.name, p.id)}"
            null -> key
        }
    }

    companion object {
        val FIELD_KEYS = mapOf(
            // scene and unit
            "type" to "field_type", "text" to "field_text", "scene_title" to "field_scene_title", "style" to "field_style", "participants" to "field_participants",
            "audio.speaker" to "field_speaker", "audio.text" to "field_audio_text",
            "image.shot" to "field_shot", "image.prompt" to "field_prompt", "image.negative" to "field_negative", "video.action" to "field_action",
            "env.time" to "field_time", "env.lighting" to "field_lighting", "env.weather" to "field_weather", "env.mood" to "field_mood",
            "env.atmosphere" to "field_atmosphere", "env.country" to "field_country", "env.epoch" to "field_epoch",
            "audio.voice" to "field_voice", "audio.full_text" to "field_full_text",
            // look patch
            "appearance" to "field_appearance", "clothes" to "field_clothes", "video_tokens" to "field_video_tokens",
            // book
            "title" to "field_title", "author" to "field_author", "language" to "field_language", "country" to "field_country", "epoch" to "field_epoch",
            "render_style" to "field_render_style", "lighting_default" to "field_lighting_default", "narration_voice" to "field_narrator_instruction",
            // location
            "name" to "field_name", "description" to "field_description",
            "environment.time" to "field_time", "environment.season" to "field_season", "environment.lighting" to "field_lighting",
            "environment.weather" to "field_weather", "environment.mood" to "field_mood", "environment.atmosphere" to "field_atmosphere",
        )
        val PAGE_FIELD_KEYS = mapOf(
            "text" to "page_field_text", "audioText" to "page_field_audio_text", "voice" to "page_field_voice", "style" to "page_field_style",
            "prompt" to "page_field_prompt", "hold" to "page_field_hold", "noAudio" to "page_no_audio",
        )
        val HERO_FIELD_KEYS = mapOf(
            "name" to "hero_field_name", "role" to "hero_field_role", "aliases" to "hero_field_aliases", "notes" to "hero_field_notes",
            "hasPassport" to "hero_section_passport", "appearance" to "field_appearance", "clothes" to "field_clothes", "videoTokens" to "field_video_tokens",
            "hasVoice" to "hero_section_voice", "timbre" to "hero_field_timbre", "manner" to "hero_field_manner",
            "baseline" to "field_baseline", "quirks" to "field_quirks", "reactions" to "field_reactions",
        )
    }
}
