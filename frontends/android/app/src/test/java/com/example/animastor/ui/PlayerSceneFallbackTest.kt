package com.example.animastor.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Scene without ready audio → placeholder, not an error
// (animastor-docs 05-frontend/PLAYER_STATE_MACHINE_DESIGN.md §«Сцена без готового аудио»;
// reports/2026-12-05/player-placeholder-fallback.md).
// Same fixtures as the web suite
// (@animastor/web-player test/playbackPlaceholderFallback.test.ts).
// Pure JVM tests: PlayerSceneFallback.kt has no Android framework calls.
class PlayerSceneFallbackTest {

    private fun iu(text: String?, status: IuStatus, durationMs: Long = 1000) = IuImageItem(
        bitmap = null,
        durationMs = durationMs,
        unitId = null,
        text = text,
        status = status,
        startMs = null,
    )

    @Test
    fun audioBytes_isAudio_regardlessOfUnits() {
        assertEquals(ScenePlaybackMode.AUDIO, resolveScenePlayback(3, emptyList()))
        assertEquals(ScenePlaybackMode.AUDIO, resolveScenePlayback(3, null))
    }

    @Test
    fun noAudio_unitWithText_isPlaceholder() {
        // pending / failed / backend placeholder missing / no file
        assertEquals(
            ScenePlaybackMode.PLACEHOLDER,
            resolveScenePlayback(0, listOf(iu("Глава вторая.", IuStatus.NOT_GENERATED)))
        )
    }

    @Test
    fun noAudio_readyImageWithoutText_isPlaceholder() {
        assertEquals(ScenePlaybackMode.PLACEHOLDER, resolveScenePlayback(0, listOf(iu(null, IuStatus.READY))))
    }

    @Test
    fun noAudio_noUnits_isNothing() {
        assertEquals(ScenePlaybackMode.NOTHING, resolveScenePlayback(0, emptyList()))
        assertEquals(ScenePlaybackMode.NOTHING, resolveScenePlayback(0, null))
    }

    @Test
    fun noAudio_blankTextNoImage_isNothing() {
        assertEquals(
            ScenePlaybackMode.NOTHING,
            resolveScenePlayback(0, listOf(iu("  ", IuStatus.NOT_GENERATED), iu(null, IuStatus.FAILED)))
        )
    }

    @Test
    fun isPlayableUnit_andMessage() {
        assertTrue(isPlayableUnit("a", IuStatus.FAILED))
        assertFalse(isPlayableUnit("", IuStatus.NOT_GENERATED))
        assertEquals(
            "Scene ch:sc: nothing to play (no audio and no text) — skipping",
            nothingToPlayMessage("ch:sc")
        )
        assertEquals(2000L, NOTHING_TO_PLAY_SKIP_MS)
    }

    @Test
    fun voicedChapterThenUnvoicedChapter_noSceneStops() {
        // ba_1796217350210, 05.12: voiced chapter → unvoiced chapter.
        val scenes = listOf(
            3 to listOf(iu("Озвучено.", IuStatus.READY)),                  // ch-a:sc-1 voiced
            0 to listOf(iu("Первая фраза.", IuStatus.NOT_GENERATED, 1500),  // ch-b:sc-1 pending
                        iu("Вторая фраза.", IuStatus.NOT_GENERATED, 2500)),
            0 to listOf(iu("Третья.", IuStatus.NOT_GENERATED, 1200)),       // ch-b:sc-2 failed
        )
        assertEquals(
            listOf(ScenePlaybackMode.AUDIO, ScenePlaybackMode.PLACEHOLDER, ScenePlaybackMode.PLACEHOLDER),
            scenes.map { (bytes, ius) -> resolveScenePlayback(bytes, ius) }
        )
    }

    @Test
    fun mixedChapter_voicedPlaceholderVoiced() {
        val scenes = listOf(
            3 to listOf(iu("Раз.", IuStatus.READY)),
            0 to listOf(iu("Два.", IuStatus.READY, 2000)),
            3 to listOf(iu("Три.", IuStatus.READY)),
        )
        assertEquals(
            listOf(ScenePlaybackMode.AUDIO, ScenePlaybackMode.PLACEHOLDER, ScenePlaybackMode.AUDIO),
            scenes.map { (bytes, ius) -> resolveScenePlayback(bytes, ius) }
        )
    }

    @Test
    fun audioReadyButDownloadFailed_isPlaceholder() {
        // getSceneAudio failure → byteArrayOf() (PlaybackViewModel.fetchSceneData)
        assertEquals(
            ScenePlaybackMode.PLACEHOLDER,
            resolveScenePlayback(0, listOf(iu("Текст сцены.", IuStatus.NOT_GENERATED, 3000)))
        )
    }
}
