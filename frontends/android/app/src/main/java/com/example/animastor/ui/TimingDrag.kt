package com.example.animastor.ui

// Manual unit boundaries in the editor waveform (19.12.2026, parity: web
// frontends/app features/editor/hooks/timingDrag.ts). The server
// (@animastor/player 0.5.2 PUT /timings) refuses a unit shorter than
// MIN_UNIT_MS or a boundary past its neighbour; the drag never produces one:
// the dragged unit keeps at least MIN_UNIT_MS, its left handle stops
// MIN_UNIT_MS after the previous unit's start, its right handle MIN_UNIT_MS
// before the next unit's end (the last one — at the audio end).

const val MIN_UNIT_MS = 200L

/** The dragged range of unit [idx] clamped so every unit stays >= MIN_UNIT_MS
 *  and in order. [starts]/[ends] are the current unit boundaries. */
fun clampUnitDrag(starts: List<Long>, ends: List<Long>, idx: Int, startMs: Long, endMs: Long, durationMs: Long): Pair<Long, Long> {
    val lo = if (idx > 0) starts[idx - 1] + MIN_UNIT_MS else 0L
    val hi = if (idx + 1 < ends.size) ends[idx + 1] - MIN_UNIT_MS else durationMs
    val s = maxOf(lo, minOf(startMs, hi - MIN_UNIT_MS))
    val e = maxOf(s + MIN_UNIT_MS, minOf(endMs, hi))
    return s to e
}
