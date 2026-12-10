package com.example.animastor.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

// fix/player-not-generated-overlay (09.12.2026): the «Не сгенерировано» badge
// must never cover the «Генератор» hint. Same cases as the web suite
// (@animastor/web-player test/playOverlay.test.tsx).
// Pure JVM: PlayOverlay.kt has no Android framework calls.
class PlayOverlayTest {

    private val base = PlayOverlayInput(
        hasBook = true,
        shownCount = 0,
        phase = PlayerPhase.IDLE,
        errorMessage = null,
        missingPosition = false,
        iuMissing = false,
    )

    // ── case 1: no playable element in GET /playback-queue ──

    @Test
    fun noPlayable_onlyGeneratorHint_noBadge_singleStatus() {
        val m = playOverlay(base)
        assertEquals(PlayText.PLAY_PLACEHOLDER_NO_GENERATION, m.placeholder)
        assertEquals(PlayBadge.NONE, m.badge)
        assertEquals(PlayText.IU_NOT_GENERATED, m.status)
        assertNull(m.statusError)
    }

    @Test
    fun noPlayable_seekToNotGenerated_doesNotBringBadgeBack() {
        val m = playOverlay(base.copy(missingPosition = true, iuMissing = true))
        assertEquals(PlayBadge.NONE, m.badge)
        assertEquals(PlayText.PLAY_PLACEHOLDER_NO_GENERATION, m.placeholder)
        assertEquals(PlayText.IU_NOT_GENERATED, m.status)
    }

    @Test
    fun noPlayable_statusNeverRepeatsHint() {
        for (missing in listOf(false, true)) {
            val m = playOverlay(base.copy(missingPosition = missing))
            assertNotEquals(m.placeholder, m.status)
        }
    }

    @Test
    fun noPlayable_errorWinsStatus() {
        val m = playOverlay(base.copy(errorMessage = "boom"))
        assertEquals("Error: boom", m.statusError)
        assertEquals(PlayBadge.NONE, m.badge)
    }

    // ── case 2: playable queue, current element not generated ──

    @Test
    fun playable_missingPosition_badgeOnTop_statusIsPhase() {
        val m = playOverlay(base.copy(shownCount = 3, phase = PlayerPhase.SCENE_READY, missingPosition = true))
        assertEquals(PlayBadge.TOP, m.badge)
        assertNull(m.placeholder)
        assertEquals(PlayText.PLAY_READY, m.status) // no second «Не сгенерировано»
    }

    @Test
    fun playable_unitWithoutPicture_badgeOnTop() {
        val m = playOverlay(base.copy(shownCount = 3, phase = PlayerPhase.PLAYING, iuMissing = true))
        assertEquals(PlayBadge.TOP, m.badge)
        assertEquals(PlayText.PLAY_PLAYING, m.status)
    }

    @Test
    fun playable_allGenerated_noBadge() {
        val m = playOverlay(base.copy(shownCount = 3, phase = PlayerPhase.PLAYING))
        assertEquals(PlayBadge.NONE, m.badge)
    }

    // ── unchanged states ──

    @Test
    fun noBook() {
        val m = playOverlay(base.copy(hasBook = false))
        assertEquals(PlayText.PLAY_PLACEHOLDER, m.placeholder)
        assertEquals(PlayBadge.NONE, m.badge)
        assertEquals(PlayText.EMPTY_STATE, m.status)
    }

    @Test
    fun playableIdle() {
        val m = playOverlay(base.copy(shownCount = 2))
        assertEquals(PlayText.PLAY_GENERATE_HINT, m.placeholder)
        assertEquals(PlayText.EMPTY_STATE_BOOK_LOADED, m.status)
    }

    // ── 10.12.2026: draft (mode=preview), VBook 5 решение 21 поправка ──

    @Test
    fun previewOnlyQueue_noGeneratorHint_whenShown() {
        // A book right after parsing: nothing ready, everything a draft → shown,
        // so the «Начните генерацию…» hint is not the screen.
        val m = playOverlay(base.copy(shownCount = 5, phase = PlayerPhase.PLAYING, currentPreview = true))
        assertNull(m.placeholder)
        assertEquals(true, m.draft)
        assertEquals(PlayText.PLAY_PLAYING, m.status)
    }

    @Test
    fun draftLabel_onlyOnAPreviewElement_andNotIdle() {
        assertEquals(false, playOverlay(base.copy(shownCount = 3, phase = PlayerPhase.PLAYING)).draft)
        assertEquals(false, playOverlay(base.copy(shownCount = 3, phase = PlayerPhase.IDLE, currentPreview = true)).draft)
        assertEquals(true, playOverlay(base.copy(shownCount = 3, phase = PlayerPhase.PAUSED, currentPreview = true)).draft)
        assertEquals(false, playOverlay(base.copy(hasBook = false, phase = PlayerPhase.PLAYING, currentPreview = true)).draft)
    }

    @Test
    fun hint_onlyWhenNeitherReadyNorPreview() {
        assertEquals(PlayText.PLAY_PLACEHOLDER_NO_GENERATION, playOverlay(base.copy(shownCount = 0)).placeholder)
        assertEquals(PlayText.PLAY_GENERATE_HINT, playOverlay(base.copy(shownCount = 1)).placeholder)
    }
}
