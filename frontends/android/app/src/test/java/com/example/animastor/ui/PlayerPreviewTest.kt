package com.example.animastor.ui

import com.example.animastor.repository.PlaybackQueue
import com.example.animastor.repository.queueMode
import com.example.animastor.repository.queueRefs
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Draft (preview) playback — android 0.5.0 (29). VBook 5 решение 21 (поправка
// 10.12.2026) and 23 (no silent mp3 placeholders); GET /playback-queue from
// @animastor/player 0.4.0: `mode` ready | preview | none, `preview_duration_sec`,
// `preview_text`, the `preview` counter. Web parity: @animastor/web-player 0.3.0
// test/playbackPreview.test.ts — same cases.
class PlayerPreviewTest {

    private val queueJson = """
    {
      "book_id": "bk", "build_id": "build_bk", "total": 6, "playable": 1, "preview": 4,
      "items": [
        {"index": 0, "kind": "page", "label": "Обложка", "chapter_id": null,
         "gen_chapter_id": "_pages", "gen_scene_id": "pg-cover",
         "state": {"audio": "pending", "image": "pending", "video": "none"},
         "audio": null, "page_id": "pg-cover", "page_kind": "cover", "has_audio": true,
         "image": null, "hold_seconds": 5, "playable": false, "duration_sec": null,
         "mode": "preview", "preview_duration_sec": 5, "preview_text": "Повесть\n\nИван Петров"},
        {"index": 1, "kind": "page", "label": "Титул: Глава 1", "chapter_id": "ch-1",
         "gen_chapter_id": "_pages", "gen_scene_id": "pg-title",
         "state": {"audio": "pending", "image": "ready", "video": "none"},
         "audio": null, "page_id": "pg-title", "page_kind": "chapter_title", "has_audio": true,
         "image": "/api/v1/scene/bk/_pages/pg-title/image?v=1", "hold_seconds": 5,
         "playable": false, "duration_sec": null,
         "mode": "preview", "preview_duration_sec": 6.5, "preview_text": "Глава первая"},
        {"index": 2, "kind": "page", "label": "Эпиграф", "chapter_id": "ch-1",
         "gen_chapter_id": "_pages", "gen_scene_id": "pg-empty",
         "state": {"audio": "none", "image": "pending", "video": "none"},
         "audio": null, "page_id": "pg-empty", "page_kind": "epigraph", "has_audio": false,
         "image": null, "hold_seconds": 5, "playable": false, "duration_sec": null,
         "mode": "none", "preview_duration_sec": null, "preview_text": null},
        {"index": 3, "kind": "scene", "label": "Сцена 1", "chapter_id": "ch-1",
         "gen_chapter_id": "ch-1", "gen_scene_id": "sc-1",
         "state": {"audio": "pending", "image": "pending", "video": "pending"},
         "audio": {"url": "/api/v1/scene/bk/ch-1/sc-1/audio?v=9", "version": "9"},
         "scene_id": "sc-1", "storyboard": "/api/v1/scene/bk/ch-1/sc-1/storyboard?v=0.0",
         "video": null, "playable": false, "duration_sec": null,
         "mode": "preview", "preview_duration_sec": 3.9},
        {"index": 4, "kind": "scene", "label": "Сцена 2", "chapter_id": "ch-1",
         "gen_chapter_id": "ch-1", "gen_scene_id": "sc-2",
         "state": {"audio": "ready", "image": "pending", "video": "pending"},
         "audio": {"url": "/api/v1/scene/bk/ch-1/sc-2/audio?v=a", "version": "a"},
         "scene_id": "sc-2", "storyboard": "/api/v1/scene/bk/ch-1/sc-2/storyboard?v=a.0",
         "video": null, "playable": true, "duration_sec": 4.2, "mode": "ready"},
        {"index": 5, "kind": "scene", "label": "Сцена 3", "chapter_id": "ch-1",
         "gen_chapter_id": "ch-1", "gen_scene_id": "sc-3",
         "state": {"audio": "pending", "image": "pending", "video": "pending"},
         "audio": null, "scene_id": "sc-3", "storyboard": "/api/v1/scene/bk/ch-1/sc-3/storyboard?v=0.0",
         "video": null, "playable": false, "duration_sec": null, "mode": "none"}
      ],
      "background": {"image": null}
    }
    """.trimIndent()

    private fun queue(): PlaybackQueue = Gson().fromJson(queueJson, PlaybackQueue::class.java)

    // ── queue: ready + preview shown, none skipped ──

    @Test fun `ready and preview elements are shown in order, none is skipped`() {
        val refs = queueRefs(queue())
        assertEquals(listOf("pg-cover", "pg-title", "sc-1", "sc-2"), refs.map { it.sceneId })
        assertEquals(listOf(true, true, true, false), refs.map { it.preview })
        assertEquals(4, queue().preview)
        assertEquals(1, queue().playable) // readiness is unchanged
    }

    @Test fun `a draft carries its draft length and never an audio or video URL`() {
        val sc = queueRefs(queue()).first { it.sceneId == "sc-1" }
        assertNull(sc.audioUrl) // even though the server sent one
        assertNull(sc.videoUrl)
        assertEquals(3.9, sc.durationSec!!, 1e-9)
        assertEquals("/api/v1/scene/bk/ch-1/sc-1/storyboard?v=0.0", sc.storyboardUrl)
        val ready = queueRefs(queue()).first { it.sceneId == "sc-2" }
        assertEquals("/api/v1/scene/bk/ch-1/sc-2/audio?v=a", ready.audioUrl)
        assertEquals(4.2, ready.durationSec!!, 1e-9)
    }

    @Test fun `a server without mode falls back to playable`() {
        val legacy = VBookV5Fixtures.queue()
        assertTrue(legacy.items.all { it.mode == null })
        assertEquals(legacy.items.filter { it.playable }.size, queueRefs(legacy).size)
        assertTrue(queueRefs(legacy).none { it.preview })
        assertEquals("none", legacy.items.first { !it.playable }.queueMode())
    }

    // ── page preview: its text over the curtains for preview_duration_sec ──

    @Test fun `a draft page without a picture is the curtains with its text for the draft length`() {
        val cover = queueRefs(queue()).first()
        val u = pageUnit(cover, null)
        assertEquals(IuStatus.CURTAINS, u.status)
        assertEquals("Повесть\n\nИван Петров", u.pageText)
        assertNull(u.text) // not a subtitle
        assertEquals(5000L, u.durationMs)
    }

    @Test fun `a draft page keeps the length 6_5 s and its text`() {
        val title = queueRefs(queue()).first { it.sceneId == "pg-title" }
        assertEquals("/api/v1/scene/bk/_pages/pg-title/image?v=1", title.imageUrl)
        val u = pageUnit(title, null)
        assertEquals(6500L, u.durationMs)
        assertEquals("Глава первая", u.pageText)
    }

    @Test fun `a ready page has no draft text`() {
        val readyPage = queueRefs(VBookV5Fixtures.queue()).first()
        assertNull(pageUnit(readyPage, null).pageText)
    }

    // ── scene preview: the storyboard timer, subtitles, «Не сгенерировано» ──

    private fun iu(id: String, ms: Long, text: String?) =
        IuImageItem(null, ms, id, text, IuStatus.NOT_GENERATED)

    @Test fun `a draft scene plays silently on its storyboard units, unit without a picture is not generated`() {
        val ius = listOf(iu("u1", 1500, "Первый юнит."), iu("u2", 2400, "Второй юнит."))
        // no audio is fetched for a draft → 0 bytes → the silent path
        assertEquals(ScenePlaybackMode.PLACEHOLDER, resolveScenePlayback(0, ius))
        assertEquals(3900L, silentUnitStartMs(ius, ius.size)) // = preview_duration_sec 3.9
        assertTrue(ius.all { it.status == IuStatus.NOT_GENERATED && it.bitmap == null })
        assertFalse(ius.any { it.text.isNullOrBlank() }) // subtitles per unit
    }

    // ── position on a draft: its unit timeline ──

    @Test fun `position on a draft is the start of its unit on the timeline`() {
        val ius = listOf(iu("a", 1500, "1"), iu("b", 2400, "2"), iu("c", 1000, "3"))
        assertEquals(0L, silentUnitStartMs(ius, 0))
        assertEquals(1500L, silentUnitStartMs(ius, 1))
        assertEquals(3900L, silentUnitStartMs(ius, 2))
        assertEquals(0, silentUnitAt(ius, 0))
        assertEquals(0, silentUnitAt(ius, 1499))
        assertEquals(1, silentUnitAt(ius, 1500))
        assertEquals(2, silentUnitAt(ius, 3900))
        assertEquals(2, silentUnitAt(ius, 99_999))
        assertEquals(0, silentUnitAt(emptyList(), 500))
        // save → restore lands on the same unit
        for (i in ius.indices) assertEquals(i, silentUnitAt(ius, silentUnitStartMs(ius, i)))
    }
}
