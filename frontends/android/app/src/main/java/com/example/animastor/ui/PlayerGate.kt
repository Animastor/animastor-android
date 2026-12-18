package com.example.animastor.ui

// Pure reveal-gate logic for the player (T2.2 — unit tested in
// PlayerGateTest.kt). No Android framework calls: the whole gate math lives
// here so the three T2.2 scenarios (frame vs position) are testable on the
// JVM. PlayFragment.kt uses these; the tolerance constants moved here so the
// tests exercise the exact values the player uses.

// Reveal tolerance for the video layer after a unit seek: the whole-scene
// video may drift a few frames (~40 ms on LTX builds) from the audio
// master timeline, so revealing exactly at start_ms could show the
// PREVIOUS unit's tail frame. Reveal only once the player is positioned
// comfortably INSIDE the selected unit (150 ms = ~4 frames at 24 fps)
// — the storyboard overlay covers the transition. Audio master timeline
// only: no video_start_ms is computed or consumed.
const val UNIT_REVEAL_TOLERANCE_MS = 150L
// Keep the reveal position inside the SELECTED unit: never land on (or
// past) the unit's end boundary — a unit shorter than the tolerance
// would otherwise reveal the video already inside the NEXT unit.
// ~1 frame at 24fps.
const val UNIT_REVEAL_SAFETY_MARGIN_MS = 40L

/** Start offsets (ms) of ALL units on the AUDIO master timeline — the one
 *  boundary list the unit seek ("Старт" from a unit), the position → unit
 *  mapping (subtitles, unit change) and the reveal gate read (19.12.2026,
 *  parity with web-player 0.3.2 `playbackGate.unitStarts`). The audio
 *  timeline is the ONLY semantic timeline the player knows; no second video
 *  timeline (video_start_ms) is computed or consumed.
 *  A unit's own start_ms (server boundary) when present and not before the
 *  previous unit; otherwise the previous start + its durationMs (cumulative —
 *  legacy storyboards without timestamps). A missing start_ms is never read
 *  as 0: that showed the last such unit from the scene start (sc-42f603b3). */
fun unitStarts(ius: List<IuImageItem>): List<Long> {
    val out = ArrayList<Long>(ius.size)
    for (i in ius.indices) {
        val own = ius[i].startMs
        val floor = if (i > 0) out[i - 1] else 0L
        val prev = if (i > 0) out[i - 1] + maxOf(0L, ius[i - 1].durationMs) else 0L
        out.add(if (own != null && own >= floor) own else prev)
    }
    return out
}

/** Start offset (ms) of a unit on the AUDIO master timeline ([unitStarts]). */
fun unitStartMs(ius: List<IuImageItem>, unitIndex: Int): Long {
    if (ius.isEmpty() || unitIndex <= 0) return 0L
    val starts = unitStarts(ius)
    return starts[minOf(unitIndex, starts.size - 1)]
}

/** End offset (ms) of a unit on the AUDIO master timeline: the next unit's
 *  start ([unitStarts]), the last unit — its start + durationMs. Used to
 *  bound the reveal gate so a unit shorter than the reveal tolerance never
 *  reveals the video already inside the NEXT unit. */
fun unitEndMs(ius: List<IuImageItem>, unitIndex: Int): Long {
    if (ius.isEmpty()) return 0L
    val starts = unitStarts(ius)
    val i = unitIndex.coerceIn(0, ius.size - 1)
    if (i + 1 < starts.size) return starts[i + 1]
    return starts[i] + maxOf(0L, ius[i].durationMs)
}

/** The unit playing at audio position [posMs]: the last unit whose start
 *  ([unitStarts]) is <= posMs — a zero-width unit is passed over. The same
 *  boundaries the unit seek uses, so "Старт" from unit N shows unit N. */
fun unitIndexAt(ius: List<IuImageItem>, posMs: Long): Int {
    if (ius.isEmpty()) return 0
    val starts = unitStarts(ius)
    var idx = 0
    for (i in starts.indices) {
        if (starts[i] <= posMs) idx = i else break
    }
    return idx
}

/** Reveal gate (ms) for the video layer after a unit seek: the raw seek
 *  target plus the tolerance, clamped to stay INSIDE the selected unit
 *  (audio master timeline) — `revealPosition = min(unitStart + tolerance,
 *  unitEnd - safetyMargin)`. Falls back to the raw gate when the unit
 *  boundaries aren't available. */
fun unitRevealGateMs(ius: List<IuImageItem>?, unitIndex: Int, startPosMs: Long): Long {
    val raw = startPosMs + UNIT_REVEAL_TOLERANCE_MS
    if (ius.isNullOrEmpty() || unitIndex !in ius.indices) return raw
    val end = unitEndMs(ius, unitIndex)
    // Clamp to stay inside the selected unit; a unit shorter than the
    // safety margin falls back to the raw target (best effort — sub-frame
    // units can't hold a tolerance window).
    return maxOf(startPosMs, minOf(raw, end - UNIT_REVEAL_SAFETY_MARGIN_MS))
}

/** T2.1/T2.2 AND-gate for the unit-seek reveal. Reveal only when ALL hold:
 *  the player is READY ([playerReady] — a frame is decodable/rendered:
 *  ExoPlayer is READY only when it has buffered data at the current position,
 *  so no separate frame flag is needed on Android), the video has not been
 *  revealed yet, a gate is armed ([revealGateMs] >= 0), the seek has landed
 *  (not in flight), the position is past the gate AND still inside the
 *  selected unit. Each condition alone must NOT reveal. */
fun shouldRevealSeekVideo(
    playerReady: Boolean,
    videoReadyToShow: Boolean,
    hasVideo: Boolean,
    seekInFlight: Boolean,
    revealGateMs: Long,
    posMs: Long,
    unitEndMs: Long,
): Boolean {
    if (!playerReady || videoReadyToShow || !hasVideo || revealGateMs < 0 || seekInFlight) return false
    return posMs >= revealGateMs && posMs < unitEndMs
}
