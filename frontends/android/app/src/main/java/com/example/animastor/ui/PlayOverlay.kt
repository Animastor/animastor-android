package com.example.animastor.ui

// What the Play viewport shows over the picture and in the status row: the
// centred placeholder, the «Не сгенерировано» badge and the status text.
//
// Thin client: the only readiness inputs are the server's — the number of
// PLAYABLE elements of GET /playback-queue (`playableCount` =
// PlaybackViewModel.sceneQueueSize = queueRefs(queue).size) and the engine's
// "the current element/unit is not generated" flags, which come from the
// queue/storyboard states themselves. No readiness is derived here.
//
// Rules (fix/player-not-generated-overlay, 09.12.2026):
//   1. No playable element → only the centred hint «Начните генерацию …
//      «Генератор»»; no badge (it used to cover the hint); the status row says
//      «Не сгенерировано» once — never the same text as the hint.
//   2. Playable elements exist but the current one is not generated → the
//      badge at the TOP of the stage (fragment_play.xml iuMissingOverlay,
//      top|center_horizontal); the status row shows the phase text.
// Web parity: @animastor/web-player src/playOverlay.ts (0.2.1), same rules.
// Pure JVM: no Android framework calls (unit-tested in PlayOverlayTest).

/** Text keys; PlayFragment maps them to R.string (same names as the web keys). */
enum class PlayText {
    PLAY_PLACEHOLDER,
    PLAY_PLACEHOLDER_NO_GENERATION,
    PLAY_GENERATE_HINT,
    IU_NOT_GENERATED,
    PLAY_LOADING,
    PLAY_READY,
    PLAY_PLAYING,
    PLAY_PAUSED,
    EMPTY_STATE,
    EMPTY_STATE_BOOK_LOADED,
}

enum class PlayBadge { NONE, TOP }

data class PlayOverlayInput(
    /** A book is open (player or generator view model). */
    val hasBook: Boolean,
    /** Playable elements of GET /playback-queue (the server's `playable`). */
    val playableCount: Int,
    val phase: PlayerPhase,
    val errorMessage: String?,
    /** External seek to an element that is not in the playable queue. */
    val missingPosition: Boolean,
    /** The current unit has no generated picture. */
    val iuMissing: Boolean,
)

data class PlayOverlayModel(
    /** Centred placeholder, or null (hidden). */
    val placeholder: PlayText?,
    val badge: PlayBadge,
    /** Status row key; ignored when [statusError] is set. */
    val status: PlayText,
    /** Literal error line for the status row ("Error: …"), or null. */
    val statusError: String?,
)

private fun phaseStatus(i: PlayOverlayInput): PlayText = when (i.phase) {
    PlayerPhase.LOADING_BOOK, PlayerPhase.GENERATING, PlayerPhase.DOWNLOADING,
    PlayerPhase.BUFFERING, PlayerPhase.IMPORTING_TXT -> PlayText.PLAY_LOADING
    PlayerPhase.SCENE_READY -> PlayText.PLAY_READY
    PlayerPhase.PLAYING -> PlayText.PLAY_PLAYING
    PlayerPhase.PAUSED -> PlayText.PLAY_PAUSED
    PlayerPhase.IDLE -> if (!i.hasBook) PlayText.EMPTY_STATE else PlayText.EMPTY_STATE_BOOK_LOADED
}

fun playOverlay(i: PlayOverlayInput): PlayOverlayModel {
    val error = i.errorMessage?.let { "Error: $it" }
    val noPlayable = i.hasBook && i.playableCount == 0 && i.phase == PlayerPhase.IDLE
    if (noPlayable) {
        return PlayOverlayModel(
            placeholder = PlayText.PLAY_PLACEHOLDER_NO_GENERATION,
            badge = PlayBadge.NONE,
            status = PlayText.IU_NOT_GENERATED,
            statusError = error,
        )
    }
    val placeholder = when {
        i.phase != PlayerPhase.IDLE -> null
        !i.hasBook -> PlayText.PLAY_PLACEHOLDER
        else -> PlayText.PLAY_GENERATE_HINT
    }
    return PlayOverlayModel(
        placeholder = placeholder,
        badge = if (i.missingPosition || i.iuMissing) PlayBadge.TOP else PlayBadge.NONE,
        status = phaseStatus(i),
        statusError = error,
    )
}
