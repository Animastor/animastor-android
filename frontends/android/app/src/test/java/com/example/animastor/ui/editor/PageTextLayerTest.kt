package com.example.animastor.ui.editor

import com.example.animastor.repository.BookPage
import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.TextLayer
import com.example.animastor.ui.heroes.UiText
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * «Надпись» — the page text layer (VBOOK_FORMAT_V5.md §6.5, VBOOK_V5_API.md §3).
 * The page comes from pageTextLayer.fixture.json, the SAME file as in animastor-web
 * (frontends/app/src/features/pages/pageTextLayer.fixture.json): change both.
 */
class PageTextLayerTest {
    private val root = JsonParser.parseString(
        javaClass.classLoader!!.getResourceAsStream("pageTextLayer.fixture.json")!!.bufferedReader().use { it.readText() }
    ).asJsonObject
    private val page: BookPage = Gson().fromJson(root.get("page"), BookPage::class.java)

    @Test fun `the shared fixture carries the full server text layer`() {
        val layer = page.text_layer!!
        assertEquals("pg-70c87496", page.page_id)
        assertEquals(7, page.rev)
        assertEquals("epigraph", page.kind)
        assertEquals("lora", layer.font)
        assertEquals("regular", layer.weight)
        assertEquals(true, layer.italic)
        assertEquals(0.12, layer.size)
        assertEquals("bottom", layer.zone)
        assertEquals("right", layer.align)
        assertEquals("#aabbcc", layer.color)
        assertEquals("plate", layer.effect)
        assertEquals("model", page.text_rendering)
    }

    @Test fun `the reset layer sent by the server is shown as it came`() {
        val reset: TextLayer = Gson().fromJson(root.get("reset_text_layer"), TextLayer::class.java)
        assertEquals("cormorant-garamond", reset.font)
        assertEquals("regular", reset.weight)
        assertEquals(true, reset.italic)
        assertEquals("auto", reset.size)
        assertEquals("center", reset.zone)
        assertEquals("right", reset.align)
        assertEquals("auto", reset.color)
        assertEquals("auto", reset.effect)
        assertTrue(PageTextLayer.isSizeAuto(reset))
        assertNull(PageTextLayer.numericSize(reset))
        assertEquals("Авто", PageTextLayer.sizeText(reset, "Авто"))
        assertEquals("0.12", PageTextLayer.sizeText(page.text_layer!!, "Авто"))
    }

    @Test fun `every control sends only its own field as a partial text_layer patch`() {
        val expected = listOf(
            PageTextLayer.fontPatch("ruslan") to mapOf("text_layer" to mapOf("font" to "ruslan")),
            PageTextLayer.weightPatch("bold") to mapOf("text_layer" to mapOf("weight" to "bold")),
            PageTextLayer.italicPatch(false) to mapOf("text_layer" to mapOf("italic" to false)),
            PageTextLayer.sizePatch("auto") to mapOf("text_layer" to mapOf("size" to "auto")),
            PageTextLayer.sizePatch(0.15) to mapOf("text_layer" to mapOf("size" to 0.15)),
            PageTextLayer.zonePatch("top") to mapOf("text_layer" to mapOf("zone" to "top")),
            PageTextLayer.alignPatch("left") to mapOf("text_layer" to mapOf("align" to "left")),
            PageTextLayer.colorPatch("#112233") to mapOf("text_layer" to mapOf("color" to "#112233")),
            PageTextLayer.colorPatch("auto") to mapOf("text_layer" to mapOf("color" to "auto")),
            PageTextLayer.effectPatch("shadow") to mapOf("text_layer" to mapOf("effect" to "shadow")),
            PageTextLayer.resetPatch() to mapOf("text_layer" to null),
            PageTextLayer.renderingPatch("overlay") to mapOf("text_rendering" to "overlay"),
            PageTextLayer.renderingPatch("model") to mapOf("text_rendering" to "model"),
            PageTextLayer.renderingPatch(null) to mapOf("text_rendering" to null),
        )
        for ((actual, want) in expected) {
            assertEquals(want, actual)
            assertEquals(1, actual.keys.size)
            val layer = actual["text_layer"]
            if (layer is Map<*, *>) assertEquals(1, layer.keys.size)
        }
    }

    @Test fun `options and rendering match the contract`() {
        assertEquals(
            listOf("pt-serif", "pt-sans", "old-standard", "cormorant-garamond", "playfair", "lora", "alegreya", "ruslan"),
            PageTextLayer.FONTS,
        )
        assertEquals(listOf("regular", "bold"), PageTextLayer.WEIGHTS)
        assertEquals(listOf("top", "center", "bottom"), PageTextLayer.ZONES)
        assertEquals(listOf("left", "center", "right"), PageTextLayer.ALIGNS)
        assertEquals(listOf("auto", "none", "shadow", "plate"), PageTextLayer.EFFECTS)
        assertEquals(listOf("profile", "overlay", "model"), PageTextLayer.RENDERINGS)
        assertEquals("profile", PageTextLayer.renderingValue(null))
        assertEquals("profile", PageTextLayer.renderingValue("model_strict"))
        assertEquals("model", PageTextLayer.renderingValue("model"))
        assertEquals(null, PageTextLayer.fontPatch("lora")["text_rendering"])
    }

    @Test fun `colour and size validation follow the contract`() {
        assertTrue(PageTextLayer.isHexColor("#aabbcc"))
        assertTrue(PageTextLayer.isHexColor("#AABBCC"))
        assertFalse(PageTextLayer.isHexColor("#abc"))
        assertFalse(PageTextLayer.isHexColor("aabbcc"))
        assertTrue(PageTextLayer.isTextSize(0.02))
        assertTrue(PageTextLayer.isTextSize(0.2))
        assertFalse(PageTextLayer.isTextSize(0.019))
        assertFalse(PageTextLayer.isTextSize(0.201))
        assertEquals(0.02, PageTextLayer.sizeOfProgress(0), 0.0)
        assertEquals(0.2, PageTextLayer.sizeOfProgress(18), 0.0)
        assertEquals(0.15, PageTextLayer.sizeOfProgress(13), 0.0)
        assertEquals(10, PageTextLayer.sizeProgress(page.text_layer!!))
        assertEquals(8, PageTextLayer.sizeProgress(Gson().fromJson(root.get("reset_text_layer"), TextLayer::class.java)))
    }

    @Test fun `a refused page PATCH shows the server field and message`() {
        val body = JsonParser.parseString("""{"code":"invalid_page_field","field":"text_layer.size","message":"out of range"}""").asJsonObject
        val invalid = HeroApiError(400, "out of range", "invalid_page_field", "invalid_page_field", body)
        assertEquals(UiText.Key("page_invalid_field", listOf("text_layer.size", "out of range")), PageTextLayer.errorText(invalid))
        val conflict = HeroApiError(409, "conflict", "rev_conflict", "rev_conflict", null)
        assertEquals(UiText.Key("draft_rev_page"), PageTextLayer.errorText(conflict))
    }

    @Test fun `saveTextLayerNow sends the partial patch with if_rev, null stays on the wire and the rev is learned`() = runBlocking {
        val api = FakeDraftApi()
        api.newRevs[Targets.page("pg-70c87496")] = 8
        val store = DraftStore(MemoryDraftStorage())
        store.activate("b1")
        store.reconcile(api.book)
        val saver = DraftSaver(store, api, CoroutineScope(Dispatchers.Unconfined))

        val res = saver.saveTextLayerNow("b1", "pg-70c87496", PageTextLayer.fontPatch("ruslan"), 7)
        assertEquals(8, res.rev)
        assertEquals(
            listOf("pages/pg-70c87496" to mapOf("fields" to mapOf("text_layer" to mapOf("font" to "ruslan")), "if_rev" to 7)),
            api.calls,
        )
        assertEquals(1, saver.writes)

        api.newRevs[Targets.page("pg-70c87496")] = 9
        api.dirtyPage = 2
        val reset = saver.saveTextLayerNow("b1", "pg-70c87496", PageTextLayer.resetPatch(), 8)
        assertEquals(9, reset.rev)
        assertEquals(2, reset.dirty_scenes)
        assertEquals(
            "pages/pg-70c87496" to mapOf("fields" to mapOf("text_layer" to null), "if_rev" to 8),
            api.calls.last(),
        )
        assertEquals(
            JsonParser.parseString("""{"fields":{"text_layer":null},"if_rev":8}"""),
            JsonParser.parseString(HeroRepository.heroGson.toJson(mapOf("fields" to PageTextLayer.resetPatch(), "if_rev" to 8))),
        )
    }
}
