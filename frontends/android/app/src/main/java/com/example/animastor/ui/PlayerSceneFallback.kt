package com.example.animastor.ui

// Pure scene-fallback decision (no Android framework calls — unit tested in
// PlayerSceneFallbackTest.kt). Web mirror: @animastor/web-player
// src/sceneFallback.ts — same rules, same fixtures.
// Normative: animastor-docs 05-frontend/PLAYER_STATE_MACHINE_DESIGN.md
// §«Сцена без готового аудио».
//
// A scene whose audio is not ready (status.audio_ready=false: pending, failed,
// no placeholder file, or the audio download failed) is NOT an error: it is
// played as a placeholder — silence, the storyboard units in order, each for
// its server duration_ms (the same timeline the subtitles use), images or the
// "missing" placeholder — and the player moves on to the next scene.
// Only a scene with nothing at all to show (no audio, no unit with text or a
// ready image) is reported, and even then the book does not stop: the player
// skips to the next scene after NOTHING_TO_PLAY_SKIP_MS.

enum class ScenePlaybackMode { AUDIO, PLACEHOLDER, NOTHING }

/** How long the "nothing to play" message stays before the skip. */
const val NOTHING_TO_PLAY_SKIP_MS = 2000L

/** A unit is playable when it has text (subtitle) or a ready image. */
fun isPlayableUnit(text: String?, status: IuStatus): Boolean =
    !text.isNullOrBlank() || status == IuStatus.READY

/**
 * Decide how a fetched scene is played.
 * @param audioBytes size of the downloaded scene audio (0 = not ready / not fetched / failed)
 * @param ius        the storyboard units with image status
 */
fun resolveScenePlayback(audioBytes: Int, ius: List<IuImageItem>?): ScenePlaybackMode = when {
    audioBytes > 0 -> ScenePlaybackMode.AUDIO
    ius.orEmpty().any { isPlayableUnit(it.text, it.status) } -> ScenePlaybackMode.PLACEHOLDER
    else -> ScenePlaybackMode.NOTHING
}

/** The message shown for a scene with nothing to play (raw, like the other player errors). */
fun nothingToPlayMessage(sceneKey: String): String =
    "Scene $sceneKey: nothing to play (no audio and no text) — skipping"
