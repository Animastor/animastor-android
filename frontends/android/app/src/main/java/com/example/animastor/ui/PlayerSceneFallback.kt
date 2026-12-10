package com.example.animastor.ui

// Pure scene-fallback decision (no Android framework calls — unit tested in
// PlayerSceneFallbackTest.kt). Web mirror: @animastor/web-player
// src/sceneFallback.ts — same rules, same fixtures.
// Normative: animastor-docs 05-frontend/PLAYER_STATE_MACHINE_DESIGN.md
// §«Сцена без готового аудио».
//
// 0.5.0 (VBook 5 решение 21, поправка 10.12; решение 23): this is the path of a
// PREVIEW element of GET /playback-queue (no audio is requested — there is no
// silent file any more) and of ready audio that fails to download.
// A scene without audio is NOT an error: it is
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

/**
 * The one unit of a page: its picture for the whole server duration; no picture
 * → the curtains (решение 15). A draft page carries its text for the curtains.
 */
fun pageUnit(ref: com.example.animastor.repository.SceneRef, image: android.graphics.Bitmap?): IuImageItem =
    IuImageItem(
        bitmap = image,
        durationMs = ((ref.durationSec ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L),
        unitId = null,
        text = null,
        status = if (image != null) IuStatus.READY else IuStatus.CURTAINS,
        startMs = 0L,
        pageText = if (ref.preview) ref.previewText else null
    )

/** Start (ms) of unit [index] on a silent element's timeline (sum of the durations before it). */
fun silentUnitStartMs(ius: List<IuImageItem>, index: Int): Long =
    ius.take(index.coerceIn(0, ius.size)).sumOf { it.durationMs.coerceAtLeast(0L) }

/** The unit of a silent element at [posMs] on its timeline (the last unit past the end). */
fun silentUnitAt(ius: List<IuImageItem>, posMs: Long): Int {
    if (ius.isEmpty()) return 0
    var acc = 0L
    for ((i, u) in ius.withIndex()) {
        acc += u.durationMs.coerceAtLeast(0L)
        if (posMs < acc) return i
    }
    return ius.size - 1
}
