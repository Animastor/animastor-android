package com.example.animastor.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The editor waveform drag never leaves a unit shorter than MIN_UNIT_MS or a
// boundary past its neighbour (the server refuses those, @animastor/player 0.5.2).
// Scene sc-42f603b3 as the editor shows it (proportional, 21.936 s).
// Parity: web frontends/app timingDrag.test.ts.
class TimingDragTest {
    private val starts = listOf(0L, 2032L, 11914L, 17030L)
    private val ends = listOf(2032L, 11914L, 17030L, 21936L)
    private val dur = 21936L

    @Test fun insideTheLimitsKept() {
        assertEquals(2032L to 12500L, clampUnitDrag(starts, ends, 1, 2032, 12500, dur))
    }

    @Test fun rightHandleOntoOrPastNextEnd_stopsMinBefore() {
        assertEquals(2032L to 17030L - MIN_UNIT_MS, clampUnitDrag(starts, ends, 1, 2032, 17030, dur))
        assertEquals(2032L to 17030L - MIN_UNIT_MS, clampUnitDrag(starts, ends, 1, 2032, 30000, dur))
    }

    @Test fun leftHandleOntoPreviousStart_stopsMinAfter() {
        assertEquals(2032L + MIN_UNIT_MS to 17030L, clampUnitDrag(starts, ends, 2, 0, 17030, dur))
    }

    @Test fun draggedUnitKeepsMin() {
        val (s, e) = clampUnitDrag(starts, ends, 2, 15000, 15050, dur)
        assertEquals(MIN_UNIT_MS, e - s)
    }

    @Test fun firstAndLastUnitLimits() {
        assertEquals(0L to 2032L, clampUnitDrag(starts, ends, 0, -500, 2032, dur))
        assertEquals(17030L to dur, clampUnitDrag(starts, ends, 3, 17030, 25000, dur))
        assertEquals(dur - MIN_UNIT_MS to dur, clampUnitDrag(starts, ends, 3, 21900, 21936, dur))
    }

    @Test fun afterTheDragEveryUnitIsMinAndInOrder() {
        for ((idx, s0, e0) in listOf(Triple(1, -1_000_000L, 1_000_000L), Triple(2, 0L, 0L), Triple(0, 5000L, 100L), Triple(3, 0L, 1_000_000L))) {
            val (s, e) = clampUnitDrag(starts, ends, idx, s0, e0, dur)
            val st = starts.toMutableList(); val en = ends.toMutableList()
            st[idx] = s; en[idx] = e
            if (idx > 0) en[idx - 1] = s
            if (idx + 1 < st.size) st[idx + 1] = e
            for (i in st.indices) {
                assertTrue(en[i] - st[i] >= MIN_UNIT_MS)
                if (i > 0) assertEquals(en[i - 1], st[i])
            }
        }
    }
}
