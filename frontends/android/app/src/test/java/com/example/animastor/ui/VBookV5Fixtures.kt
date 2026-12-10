package com.example.animastor.ui

import com.example.animastor.repository.BookData
import com.example.animastor.repository.BookMeta
import com.example.animastor.repository.BookPage
import com.example.animastor.repository.BookPart
import com.example.animastor.repository.BookStructure
import com.example.animastor.repository.Chapter
import com.example.animastor.repository.PlaybackQueue
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.google.gson.Gson

/**
 * Fixtures copied from animastor-docs 05-frontend/VBOOK_V5_API.md §2 and §4.1
 * (the step-2 test book): a cover, a prologue title page, a part title page,
 * an epigraph (picture only, 8 s), chapters with scenes, one stale scene, one
 * placeholder scene, a page with no narration and an ungenerated scene.
 */
object VBookV5Fixtures {

    const val BOOK_ID = "bk-v5-fixture"

    /** GET /playback-queue — the §4.1 example as a server BEFORE player 0.4.0 sent it
     *  (no `mode`; the legacy `placeholder` state): the client falls back to `playable`. */
    val queueJson = """
    {
      "book_id": "bk-v5-fixture",
      "build_id": "build_bk-v5-fixture",
      "total": 8,
      "playable": 4,
      "items": [
        {
          "index": 0, "kind": "page", "label": "Обложка",
          "chapter_id": null, "gen_chapter_id": "_pages", "gen_scene_id": "pg-6e8b0d9d",
          "state": {"audio": "ready", "image": "ready", "video": "none"},
          "audio": {"url": "/api/v1/scene/bk-v5-fixture/_pages/pg-6e8b0d9d/audio?v=eeeeeeeeeeeeeeee", "version": "eeeeeeeeeeeeeeee"},
          "page_id": "pg-6e8b0d9d", "page_kind": "cover", "has_audio": true,
          "image": "/api/v1/scene/bk-v5-fixture/_pages/pg-6e8b0d9d/image?v=dddddddddddddddd",
          "hold_seconds": 5, "playable": true, "duration_sec": 3.25
        },
        {
          "index": 1, "kind": "page", "label": "Титул: Пролог",
          "chapter_id": "ch-c5dfdad3", "gen_chapter_id": "_pages", "gen_scene_id": "pg-71112b49",
          "state": {"audio": "pending", "image": "pending", "video": "none"},
          "audio": null, "page_id": "pg-71112b49", "page_kind": "chapter_title",
          "has_audio": false, "image": null, "hold_seconds": 5,
          "playable": false, "duration_sec": null
        },
        {
          "index": 2, "kind": "scene", "label": "Сцена 1",
          "chapter_id": "ch-c5dfdad3", "gen_chapter_id": "ch-c5dfdad3", "gen_scene_id": "sc-aa8c6366",
          "state": {"audio": "ready", "image": "ready", "video": "pending"},
          "audio": {"url": "/api/v1/scene/bk-v5-fixture/ch-c5dfdad3/sc-aa8c6366/audio?v=aaaaaaaaaaaaaaaa", "version": "aaaaaaaaaaaaaaaa"},
          "scene_id": "sc-aa8c6366", "playable": true, "duration_sec": 25.176,
          "storyboard": "/api/v1/scene/bk-v5-fixture/ch-c5dfdad3/sc-aa8c6366/storyboard?v=aaaaaaaaaaaaaaaa.bbbbbbbbbbbbbbbb",
          "video": null
        },
        {
          "index": 3, "kind": "scene", "label": "Сцена 2",
          "chapter_id": "ch-c5dfdad3", "gen_chapter_id": "ch-c5dfdad3", "gen_scene_id": "sc-b8abb372",
          "state": {"audio": "stale", "image": "pending", "video": "pending"},
          "audio": null, "scene_id": "sc-b8abb372", "playable": false, "duration_sec": null,
          "storyboard": "/api/v1/scene/bk-v5-fixture/ch-c5dfdad3/sc-b8abb372/storyboard?v=0.0",
          "video": null
        },
        {
          "index": 5, "kind": "scene", "label": "Сцена 1",
          "chapter_id": "ch-897b5ae8", "gen_chapter_id": "ch-897b5ae8", "gen_scene_id": "sc-2871c438",
          "state": {"audio": "placeholder", "image": "pending", "video": "pending"},
          "audio": null, "scene_id": "sc-2871c438", "playable": false, "duration_sec": null,
          "storyboard": "/api/v1/scene/bk-v5-fixture/ch-897b5ae8/sc-2871c438/storyboard?v=0.0",
          "video": null
        },
        {
          "index": 7, "kind": "page", "label": "Титул: ЧАСТЬ ПЕРВАЯ",
          "chapter_id": "ch-90aac719", "gen_chapter_id": "_pages", "gen_scene_id": "pg-cc108c99",
          "state": {"audio": "ready", "image": "pending", "video": "none"},
          "audio": {"url": "/api/v1/scene/bk-v5-fixture/_pages/pg-cc108c99/audio?v=eeeeeeeeeeeeeeee", "version": "eeeeeeeeeeeeeeee"},
          "page_id": "pg-cc108c99", "page_kind": "part_title", "has_audio": true,
          "image": null, "hold_seconds": 5, "playable": true, "duration_sec": 3.25
        },
        {
          "index": 8, "kind": "page", "label": "Эпиграф: ЧАСТЬ ПЕРВАЯ",
          "chapter_id": "ch-90aac719", "gen_chapter_id": "_pages", "gen_scene_id": "pg-1de8f658",
          "state": {"audio": "none", "image": "ready", "video": "none"},
          "audio": null, "page_id": "pg-1de8f658", "page_kind": "epigraph",
          "has_audio": false,
          "image": "/api/v1/scene/bk-v5-fixture/_pages/pg-1de8f658/image?v=dddddddddddddddd",
          "hold_seconds": 8, "playable": true, "duration_sec": 8
        }
      ],
      "background": {"image": "/api/v1/scene/bk-v5-fixture/_pages/pg-6e8b0d9d/image?v=dddddddddddddddd"},
      "total_scenes": 22,
      "windows_done": true
    }
    """.trimIndent()

    fun queue(): PlaybackQueue = Gson().fromJson(queueJson, PlaybackQueue::class.java)

    /** A GET /book shape with cover, one part, two chapters and a playback_order. */
    fun book(): BookData {
        val cover = BookPage(
            page_id = "pg-6e8b0d9d",
            kind = "cover",
            text = "Повесть о дальней дороге\n\nИван Петров",
            display_label = "Обложка"
        )
        val partTitle = BookPage(
            page_id = "pg-cc108c99",
            kind = "part_title",
            display_label = "Титул: ЧАСТЬ ПЕРВАЯ"
        )
        val prologueTitle = BookPage(
            page_id = "pg-71112b49",
            kind = "chapter_title",
            display_label = "Титул: Пролог"
        )
        val prologue = Chapter(
            chapter_id = "ch-c5dfdad3",
            type = "prologue",
            label = "Пролог",
            title = "Пролог",
            display_label = "Пролог",
            title_page = prologueTitle,
            scenes = listOf(
                Scene(
                    scene_id = "sc-aa8c6366",
                    display_label = "Сцена 1",
                    scene_title = "Дорога",
                    units = listOf(
                        SceneUnit(id = "iu0001", type = "narration", text = "Снег."),
                        SceneUnit(id = "iu0002", type = "dialogue", text = "«Поехали».")
                    )
                ),
                Scene(scene_id = "sc-b8abb372", display_label = "Сцена 2", scene_title = "Окно")
            )
        )
        val part = Chapter(
            chapter_id = "ch-90aac719",
            type = "chapter",
            label = "Глава",
            number_text = "первая",
            title = "Утро",
            part_id = "pt-46e90fb3",
            display_label = "Глава первая — Утро",
            title_page = BookPage(page_id = "pg-90c0ffee", kind = "chapter_title", display_label = "Титул: Глава первая"),
            scenes = listOf(Scene(scene_id = "sc-2871c438", display_label = "Сцена 1", scene_title = "Рассвет"))
        )
        val body = Chapter(chapter_id = "ch-897b5ae8", type = "body", scenes = emptyList())

        val order = listOf(
            orderPage(label = "Обложка", pageId = "pg-6e8b0d9d", pageKind = "cover", chapterId = null),
            orderPage(label = "Титул: Пролог", pageId = "pg-71112b49", pageKind = "chapter_title", chapterId = "ch-c5dfdad3"),
            orderScene(label = "Сцена 1", ch = "ch-c5dfdad3", sc = "sc-aa8c6366"),
            orderScene(label = "Сцена 2", ch = "ch-c5dfdad3", sc = "sc-b8abb372"),
            orderPage(label = "Титул: ЧАСТЬ ПЕРВАЯ", pageId = "pg-cc108c99", pageKind = "part_title", chapterId = "ch-90aac719"),
            orderPage(label = "Титул: Глава первая", pageId = "pg-90c0ffee", pageKind = "chapter_title", chapterId = "ch-90aac719"),
            orderScene(label = "Сцена 1", ch = "ch-90aac719", sc = "sc-2871c438"),
            orderScene(label = "Сцена 1", ch = "ch-897b5ae8", sc = "sc-body0001")
        )

        val meta = BookMeta(
            book_id = BOOK_ID,
            title = "Повесть о дальней дороге",
            author = "Иван Петров",
            language = "ru",
            cover = cover,
            structure = BookStructure(
                chapters_order = listOf("ch-c5dfdad3", "ch-90aac719", "ch-897b5ae8"),
                parts = listOf(
                    BookPart(
                        part_id = "pt-46e90fb3",
                        label = "ЧАСТЬ",
                        number_text = "ПЕРВАЯ",
                        title = "ДОРОГА",
                        header_line = "ЧАСТЬ ПЕРВАЯ",
                        title_page = partTitle
                    )
                )
            )
        )

        return BookData(
            book = meta,
            chapters = listOf(prologue, part, body),
            playback_order = order
        )
    }

    private fun orderPage(label: String, pageId: String, pageKind: String, chapterId: String?) =
        com.example.animastor.repository.PlaybackOrderItem(
            kind = "page",
            page_id = pageId,
            page_kind = pageKind,
            chapter_id = chapterId,
            gen_chapter_id = "_pages",
            gen_scene_id = pageId,
            label = label
        )

    private fun orderScene(label: String, ch: String, sc: String) =
        com.example.animastor.repository.PlaybackOrderItem(
            kind = "scene",
            scene_id = sc,
            chapter_id = ch,
            gen_chapter_id = ch,
            gen_scene_id = sc,
            label = label
        )
}
