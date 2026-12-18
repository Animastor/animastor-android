package com.example.animastor.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 19.12.2026 — «За пределами алгоритмов», Пролог, sc-42f603b3 (4 units, 21.936 s):
// the player showed unit 3 from the scene start and held it; units 1 and 2 never.
// The storyboard answered start_ms = null for units 2 and 3 (@animastor/player
// 0.5.0) and the position → unit loop read null as 0. ONE boundary list
// (PlayerGate.unitStarts) now drives the unit change, the subtitles and the seek
// of "Старт" from a unit. Parity: web-player 0.3.2 playbackUnitTimings.test.ts.
class PlayerUnitTimingsTest {

    private fun iu(startMs: Long?, durationMs: Long) = IuImageItem(
        bitmap = null, durationMs = durationMs, unitId = null, text = null,
        status = IuStatus.READY, startMs = startMs,
    )

    // What @animastor/player 0.5.1 answers for the scene (= GET /timings, the editor).
    private val fixed = listOf(iu(0, 2032), iu(2032, 9882), iu(11914, 5116), iu(17030, 4906))
    // What 0.5.0 answered (image_units 0–17904, 17904–17904 ×2, 17904–21936).
    private val old = listOf(iu(0, 17904), iu(null, 9882), iu(null, 5116), iu(17904, 4032))

    @Test
    fun serverBoundariesTakenAsTheyAre() {
        assertEquals(listOf(0L, 2032L, 11914L, 17030L), unitStarts(fixed))
        assertEquals(listOf(2032L, 11914L, 17030L, 21936L), (0..3).map { unitEndMs(fixed, it) })
    }

    @Test
    fun positionToUnit_everyUnitInItsOwnSpan() {
        assertEquals(listOf(0, 0, 0), listOf(0L, 1500L, 2031L).map { unitIndexAt(fixed, it) })
        assertEquals(listOf(1, 1, 1), listOf(2032L, 6000L, 11913L).map { unitIndexAt(fixed, it) })
        assertEquals(listOf(2, 2), listOf(11914L, 15000L).map { unitIndexAt(fixed, it) })
        assertEquals(listOf(3, 3, 3), listOf(17030L, 21000L, 30000L).map { unitIndexAt(fixed, it) })
    }

    @Test
    fun startFromUnitN_seekAndShownUnitAgree() {
        for (n in fixed.indices) assertEquals(n, unitIndexAt(fixed, unitStartMs(fixed, n)))
        assertEquals(11914L, unitStartMs(fixed, 2))
    }

    @Test
    fun missingStartIsNeverZero_sceneStartShowsUnit1() {
        assertEquals(0, unitIndexAt(old, 0))
        assertEquals(0, unitIndexAt(old, 1000))
        val starts = unitStarts(old)
        for (i in 1 until starts.size) assertTrue(starts[i] >= starts[i - 1])
    }

    @Test
    fun zeroWidthUnitPassedOver() {
        val zero = listOf(iu(0, 1000), iu(1000, 0), iu(1000, 2000))
        assertEquals(2, unitIndexAt(zero, 1000))
        assertEquals(0, unitIndexAt(zero, 999))
    }

    @Test
    fun legacyWithoutTimestamps_cumulative() {
        val legacy = listOf(iu(null, 1000), iu(null, 2000), iu(null, 500))
        assertEquals(listOf(0L, 1000L, 3000L), unitStarts(legacy))
        assertEquals(1, unitIndexAt(legacy, 2999))
    }
}
