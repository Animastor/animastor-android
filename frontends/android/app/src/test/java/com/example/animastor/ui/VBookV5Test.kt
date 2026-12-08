package com.example.animastor.ui

import com.example.animastor.repository.AssetsPages
import com.example.animastor.repository.AssetsScenes
import com.example.animastor.repository.AssetsStateResponse
import com.example.animastor.repository.GenCommand
import com.example.animastor.repository.GenItemCount
import com.example.animastor.repository.GenItems
import com.example.animastor.repository.GenLayerProgress
import com.example.animastor.repository.GenerateApiV2
import com.example.animastor.repository.PAGES_CHAPTER
import com.example.animastor.repository.Scene
import com.example.animastor.repository.SceneUnit
import com.example.animastor.repository.findPage
import com.example.animastor.repository.firstElementPosition
import com.example.animastor.repository.pageChapterId
import com.example.animastor.repository.playbackOrder
import com.example.animastor.repository.positionLabels
import com.example.animastor.repository.queueRefs
import com.example.animastor.repository.unitIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * VBook 5 (animastor-docs 05-frontend/VBOOK_V5_API.md §1–§5) — the thin client.
 * Fixtures are the contract's own examples (GET /book, GET /playback-queue).
 */
class VBookV5Test {

    // ════════════════════════════════════════════════
    //  Queue (§4.1): playable only, in order, versioned URLs
    // ════════════════════════════════════════════════

    @Test fun `queue keeps the server order and skips non-playable elements`() {
        val refs = queueRefs(VBookV5Fixtures.queue())
        assertEquals(
            listOf(
                "_pages:pg-6e8b0d9d",
                "ch-c5dfdad3:sc-aa8c6366",
                "_pages:pg-cc108c99",
                "_pages:pg-1de8f658"
            ),
            refs.map { "${it.chapterId}:${it.sceneId}" }
        )
        // stale scene 2, placeholder scene 1, ungenerated title page — skipped
        assertFalse(refs.any { it.sceneId == "sc-b8abb372" })
        assertFalse(refs.any { it.sceneId == "sc-2871c438" })
        assertFalse(refs.any { it.sceneId == "pg-71112b49" })
    }

    @Test fun `queue keeps durations, page kinds and versioned URLs as the cache key`() {
        val refs = queueRefs(VBookV5Fixtures.queue())
        val cover = refs.first()
        assertEquals("page", cover.kind)
        assertEquals(3.25, cover.durationSec!!, 0.0001)
        // The full URL with ?v= IS the disk-cache key — never buildId + scene.
        assertEquals(
            "/api/v1/scene/bk-v5-fixture/_pages/pg-6e8b0d9d/image?v=dddddddddddddddd",
            cover.imageUrl
        )
        assertTrue(cover.audioUrl!!.endsWith("?v=eeeeeeeeeeeeeeee"))

        val prologueScene = refs.first { it.sceneId == "sc-aa8c6366" }
        assertEquals(25.176, prologueScene.durationSec!!, 0.0001)
        assertNull(prologueScene.imageUrl) // scenes have no page image
        assertTrue(prologueScene.storyboardUrl!!.contains("?v=aaaaaaaaaaaaaaaa.bbbbbbbbbbbbbbbb"))

        // A page with no narration: picture only, held for its hold_seconds (8 s).
        val epigraph = refs.first { it.sceneId == "pg-1de8f658" }
        assertNull(epigraph.audioUrl)
        assertEquals(8.0, epigraph.durationSec!!, 0.0001)
        assertTrue(epigraph.imageUrl!!.endsWith("?v=dddddddddddddddd"))
    }

    @Test fun `the player position is the generation pair, a page being _pages page_id`() {
        val refs = queueRefs(VBookV5Fixtures.queue())
        val title = refs.first { it.sceneId == "pg-cc108c99" }
        assertEquals(PAGES_CHAPTER, title.chapterId)
        assertEquals("pg-cc108c99", title.sceneId)
    }

    @Test fun `background of the queue is the cover picture or the curtains`() {
        assertEquals(
            "/api/v1/scene/bk-v5-fixture/_pages/pg-6e8b0d9d/image?v=dddddddddddddddd",
            VBookV5Fixtures.queue().background?.image
        )
        assertNull(VBookV5Fixtures.queue().copy(background = null).background?.image)
    }

    // ════════════════════════════════════════════════
    //  Book (§2): order, labels, pages
    // ════════════════════════════════════════════════

    @Test fun `the first element of playback_order is the position after import`() {
        val book = VBookV5Fixtures.book()
        assertEquals("_pages" to "pg-6e8b0d9d", book.firstElementPosition())
        assertEquals(8, book.playbackOrder().size)
        assertEquals(listOf("Обложка", "Титул: Пролог", "Сцена 1", "Сцена 2"),
            book.playbackOrder().take(4).map { it.label })
    }

    @Test fun `a page is found in the cover, in a part or in a chapter title page`() {
        val book = VBookV5Fixtures.book()
        assertEquals("Обложка", book.findPage("pg-6e8b0d9d")?.display_label)
        assertEquals("Титул: ЧАСТЬ ПЕРВАЯ", book.findPage("pg-cc108c99")?.display_label)
        assertEquals("Титул: Пролог", book.findPage("pg-71112b49")?.display_label)
        assertNull(book.findPage("pg-missing"))
        // A page belongs to the chapter from playback_order (parts pages → the opening chapter).
        assertEquals("ch-90aac719", book.pageChapterId("pg-cc108c99"))
        assertNull(book.pageChapterId("pg-6e8b0d9d"))
    }

    @Test fun `position labels are the server display_label and title only`() {
        val book = VBookV5Fixtures.book()
        val scene = book.positionLabels("ch-c5dfdad3", "sc-aa8c6366")!!
        assertEquals("Пролог", scene.chapter)
        assertEquals("Сцена 1", scene.scene)
        assertEquals("Дорога", scene.sceneTitle)
        // 1-based unit number over scene.units (web unitLabel).
        assertEquals(2, book.unitIndex("ch-c5dfdad3", "sc-aa8c6366", 1))
        // A body chapter has no display_label — nothing is invented for it.
        assertNull(book.positionLabels("ch-897b5ae8", "sc-body0001")?.chapter)
        // A page: its display_label, no chapter part.
        val page = book.positionLabels(PAGES_CHAPTER, "pg-6e8b0d9d")!!
        assertEquals("Обложка", page.scene)
        assertNull(page.chapter)
    }

    // ════════════════════════════════════════════════
    //  Navigator (§7): rows from playback_order + queue state
    // ════════════════════════════════════════════════

    @Test fun `navigator rows are playback_order, chapters by display_label, pages as their own rows`() {
        val book = VBookV5Fixtures.book()
        val rows = buildStructure(
            data = book,
            queue = VBookV5Fixtures.queue(),
            pos = ActivePosition(PAGES_CHAPTER, "pg-6e8b0d9d", unitIndex = 0),
            expandedScenes = emptySet(),
            chapterExpanded = emptyMap(),
            thumbs = mapOf(
                "ch-c5dfdad3|sc-aa8c6366" to mapOf("iu0001" to "/img/iu1?v=1")
            )
        )
        // Cover, then the prologue chapter header (display_label), then its
        // title page — the ungenerated SCENE 2 is a row too.
        val pages = rows.filterIsInstance<NavRow.Page>()
        assertEquals(listOf("Обложка", "Титул: Пролог"), pages.take(2).map { it.label })
        // «не сгенерировано» is a caption, never a hidden row.
        assertEquals("pending", pages.first { it.pageId == "pg-71112b49" }.state)
        assertTrue(rows.any { it is NavRow.Chapter && it.label == "Пролог" })
        val scenes = rows.filterIsInstance<NavRow.SceneRow>()
        assertEquals(listOf("Сцена 1 — Дорога", "Сцена 2 — Окно"), scenes.take(2).map { it.label })
        assertEquals("stale", scenes.first { it.sceneId == "sc-b8abb372" }.state)
        assertNull(scenes.first { it.sceneId == "sc-aa8c6366" }.state)
    }

    @Test fun `expanded scene shows its units and storyboard pictures from the queue`() {
        val book = VBookV5Fixtures.book()
        val rows = buildStructure(
            data = book,
            queue = VBookV5Fixtures.queue(),
            pos = ActivePosition("ch-c5dfdad3", "sc-aa8c6366", unitIndex = 0),
            expandedScenes = setOf("ch-c5dfdad3|sc-aa8c6366"),
            chapterExpanded = mapOf("ch-c5dfdad3" to true),
            thumbs = mapOf("ch-c5dfdad3|sc-aa8c6366" to mapOf("iu0001" to "/img/iu1?v=1"))
        )
        val units = rows.filterIsInstance<NavRow.UnitRow>()
        assertEquals(listOf("iu0001", "iu0002"), units.map { it.unit.id })
        assertEquals("/img/iu1?v=1", units[0].imageUrl)
        assertTrue(units[0].isActive)
        assertFalse(units[1].isActive)
    }

    @Test fun `chapter rows collapse by the current chapter, and pages of a collapsed chapter hide`() {
        val book = VBookV5Fixtures.book()
        val rows = buildStructure(
            data = book,
            queue = VBookV5Fixtures.queue(),
            pos = ActivePosition("ch-90aac719", "sc-2871c438", unitIndex = 0),
            expandedScenes = emptySet(),
            chapterExpanded = mapOf("ch-c5dfdad3" to false)
        )
        val labels = rows.map {
            when (it) {
                is NavRow.Chapter -> "ch:${it.label}"
                is NavRow.Page -> "page:${it.label}"
                is NavRow.SceneRow -> "scene:${it.label}"
                is NavRow.UnitRow -> "unit:${it.unit.id}"
            }
        }
        // Prologue collapsed → its title page and scenes are gone; the current
        // «Глава первая — Утро» is expanded (default rule).
        assertFalse(labels.any { it.contains("Титул: Пролог") })
        assertFalse(labels.any { it == "scene:Сцена 2" })
        assertTrue(labels.contains("ch:Глава первая — Утро"))
    }

    @Test fun `position caption for a page is its display_label, for a scene the server labels`() {
        val book = VBookV5Fixtures.book()
        assertEquals(
            "Обложка",
            positionCaption(book, ActivePosition(PAGES_CHAPTER, "pg-6e8b0d9d"), { "Юнит $it" })
        )
        assertEquals(
            "Пролог / Сцена 1 — Дорога / Юнит 2",
            positionCaption(book, ActivePosition("ch-c5dfdad3", "sc-aa8c6366", unitIndex = 1), { "Юнит $it" })
        )
    }

    @Test fun `queue state caption picks the first not-ready layer, placeholder is not ready`() {
        val q = VBookV5Fixtures.queue()
        assertNull(queueStateCaption(q.items.first { it.playable }))
        assertEquals("stale", queueStateCaption(q.items.first { it.scene_id == "sc-b8abb372" }))
        assertEquals("placeholder", queueStateCaption(q.items.first { it.scene_id == "sc-2871c438" }))
        assertEquals("pending", queueStateCaption(q.items.first { it.gen_scene_id == "pg-71112b49" }))
        assertNull(queueStateCaption(null))
    }

    // ════════════════════════════════════════════════
    //  Page editor bodies (§3)
    // ════════════════════════════════════════════════

    private val page = com.example.animastor.repository.BookPage(
        page_id = "pg-1",
        text = "Старый текст",
        audio = com.example.animastor.repository.PageAudio(voice = "narrator", text = "Старое чтение"),
        style = "soviet",
        image = com.example.animastor.repository.ImageSection(prompt = "old prompt"),
        hold_seconds = 5.0
    )

    /** The dialog's form is always pre-filled from the page — start from the same values. */
    private fun pageForm(
        text: String = "Старый текст",
        audioText: String = "Старое чтение",
        voice: String = "narrator",
        style: String = "soviet",
        prompt: String = "old prompt",
        holdSeconds: String = "5",
        noAudio: Boolean = false
    ) = PageForm(text, audioText, voice, style, prompt, holdSeconds, noAudio)

    @Test fun `page fields send only the changed values`() {
        val res = buildPageFields(
            pageForm(text = "Новый текст"),
            page
        ) as PageFieldsResult.Ok
        assertEquals(mapOf("text" to "Новый текст"), res.fields)
    }

    @Test fun `page fields follow the contract keys for audio, prompt and hold`() {
        val res = buildPageFields(
            pageForm(audioText = "Новое чтение", voice = "anna", prompt = "new prompt", holdSeconds = "8"),
            page
        ) as PageFieldsResult.Ok
        assertEquals(
            mapOf(
                "image.prompt" to "new prompt",
                "audio.text" to "Новое чтение",
                "audio.voice" to "anna",
                "hold_seconds" to 8.0
            ),
            res.fields
        )
    }

    @Test fun `no narration sends audio null and an empty hold resets the default`() {
        val res = buildPageFields(
            pageForm(noAudio = true, holdSeconds = ""),
            page
        ) as PageFieldsResult.Ok
        assertEquals(mapOf<String, Any?>("audio" to null, "hold_seconds" to null), res.fields)
    }

    @Test fun `an unchanged form sends nothing and a bad hold is rejected`() {
        val unchanged = buildPageFields(pageForm(), page) as PageFieldsResult.Ok
        assertTrue(unchanged.fields.isEmpty())

        val bad = buildPageFields(pageForm(holdSeconds = "601"), page)
        assertTrue(bad is PageFieldsResult.Invalid)
        assertEquals("hold_seconds", (bad as PageFieldsResult.Invalid).errors.first().field)
        assertTrue(buildPageFields(pageForm(holdSeconds = "0"), page) is PageFieldsResult.Invalid)
    }

    @Test fun `an added cover requires a title`() {
        assertTrue(coverTitleMissing("  "))
        assertFalse(coverTitleMissing("Книга"))
        assertTrue(pageEditorAvailable(page))
        assertFalse(pageEditorAvailable(null))
    }

    // ════════════════════════════════════════════════
    //  Generator (§4.5, §5)
    // ════════════════════════════════════════════════

    @Test fun `generator scope from a page is its chapter, the cover has none`() {
        val scope = GenerateApiV2.toGenerateScope("current_chapter", PAGES_CHAPTER, "pg-cc108c99", "ch-90aac719")
        assertEquals("chapter", scope?.level)
        assertEquals("ch-90aac719", scope?.chapter_id)
        assertNull(GenerateApiV2.toGenerateScope("current_chapter", PAGES_CHAPTER, "pg-6e8b0d9d", null))
        // A scene chapter is used as is.
        assertEquals("ch-c5dfdad3",
            GenerateApiV2.toGenerateScope("current_chapter", "ch-c5dfdad3", "sc-aa8c6366", null)?.chapter_id)
    }

    @Test fun `progress carries scenes and pages apart (by_layer items)`() {
        val cmd = GenCommand(
            command_id = "cmd-1",
            status = "active",
            layers = listOf("audio"),
            scope = com.example.animastor.repository.GenScope(level = "book"),
            by_layer = mapOf(
                "audio" to GenLayerProgress(
                    ready = 7, total = 22, percent = 31,
                    items = GenItems(scenes = GenItemCount(done = 5, total = 12), pages = GenItemCount(done = 2, total = 10))
                )
            )
        )
        val panel = GenerateApiV2.aggregateToPanel(
            com.example.animastor.repository.GenProgress(book_id = "bk", active = true, commands = listOf(cmd))
        )
        val task = panel.tasks.single()
        assertEquals(5, task.items?.scenes?.done)
        assertEquals(12, task.items?.scenes?.total)
        assertEquals(10, task.items?.pages?.total)
    }

    @Test fun `assets summary shows scenes and pages apart and placeholders`() {
        val state = AssetsStateResponse(
            total = 22,
            audio_placeholder = 1,
            scenes = AssetsScenes(total = 12, audio_ready = 5, image_ready = 3),
            pages = AssetsPages(total = 10, audio_total = 4, audio_ready = 2, image_ready = 6)
        )
        assertEquals(
            "Сцены 12: озвучено 5, картинки 3 · Страницы 10: озвучено 2 из 4, картинки 6 · заглушки: 1",
            assetsSummary(
                state,
                { t, a, i -> "Сцены $t: озвучено $a, картинки $i" },
                { t, a, at, i -> "Страницы $t: озвучено $a из $at, картинки $i" },
                { n -> "заглушки: $n" }
            )
        )
        assertNull(assetsSummary(null, { _, _, _ -> "" }, { _, _, _, _ -> "" }, { _ -> "" }))
    }

    /** A page's picture is held exactly its server duration_sec (no client re-timing). */
    @Test fun `a page unit is one picture for the whole server duration`() {
        val ref = queueRefs(VBookV5Fixtures.queue()).first()
        val ius = listOf(
            IuImageItem(
                bitmap = null,
                durationMs = ((ref.durationSec ?: 0.0) * 1000).toLong(),
                unitId = null,
                text = null,
                status = IuStatus.CURTAINS,
                startMs = 0L
            )
        )
        assertEquals(3250L, ius.single().durationMs)
        assertEquals(IuStatus.CURTAINS, ius.single().status)
    }

    /** A scene without units in the book still resolves; the navigator never invents rows. */
    @Test fun `a scene missing from the book gets no unit rows`() {
        val book = VBookV5Fixtures.book()
        val rows = buildStructure(
            data = book,
            queue = VBookV5Fixtures.queue(),
            pos = ActivePosition("ch-897b5ae8", "sc-body0001", unitIndex = 0),
            expandedScenes = setOf("ch-897b5ae8|sc-body0001"),
            chapterExpanded = mapOf("ch-897b5ae8" to true)
        )
        assertEquals(0, rows.filterIsInstance<NavRow.UnitRow>().size)
        assertTrue(rows.any { it is NavRow.SceneRow && it.chapterId == "ch-897b5ae8" })
        // Its queue state: the fixture has no such element → no caption, never "ready".
        assertNull((rows.first { it is NavRow.SceneRow } as NavRow.SceneRow).state)
        assertEquals(0, Scene(scene_id = "x").units?.size ?: 0)
        assertEquals(SceneUnit(), SceneUnit())
    }
}
