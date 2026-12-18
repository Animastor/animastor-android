package com.example.animastor.ui.heroes

import com.example.animastor.repository.BackendApi
import com.example.animastor.repository.GenerateApiV2
import com.example.animastor.repository.GenProgress
import com.example.animastor.repository.HeroApi
import com.example.animastor.repository.HeroFixtures
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.ImageCandidatesResponse
import com.example.animastor.repository.LayerConfigResponse
import com.example.animastor.repository.LookImageRefs
import com.example.animastor.repository.Repository
import com.example.animastor.ui.ImageProfile
import com.example.animastor.ui.ImageProfileController
import com.example.animastor.ui.TaskStatusHelpers
import com.example.animastor.util.SimpleDiskCache
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File

/**
 * Image profile «reference» (HERO_CARD.md §6, IMAGE_REFERENCES.md §2): the same fixture as web
 * (HeroOutfit.test.tsx, ImageProfileCard.test.tsx, imageRefs.test.tsx), the texts — from strings.xml.
 */
class ImageProfileTest {
    @get:Rule val tmp = TemporaryFolder()
    private val gson = Gson()
    private val fx: JsonObject = JsonParser.parseString(javaClass.getResource("/imageProfile.fixture.json")!!.readText()).asJsonObject
    private lateinit var server: MockWebServer
    private lateinit var heroes: HeroRepository
    private val seen = mutableListOf<Pair<String, String>>()
    /** "METHOD path" → status + body; anything else is 200 {}. */
    private val answers = mutableMapOf<String, Pair<Int, String>>()

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(seen) { seen += "${request.method} ${request.path}" to request.body.readUtf8() }
                val (code, body) = answers["${request.method} ${request.path!!.substringBefore('?')}"] ?: (200 to "{}")
                return MockResponse().setResponseCode(code).setBody(body)
            }
        }
        server.start()
        heroes = HeroRepository(Retrofit.Builder().baseUrl(server.url("/")).build().create(HeroApi::class.java))
    }

    @After fun tearDown() = server.shutdown()

    private fun obj(vararg path: String): JsonObject = path.fold(fx) { o, k -> o.getAsJsonObject(k) }

    /** look_refs with one patch of `outfit` (web lookRefs(kind, marks)). */
    private fun lookRefs(kind: String? = null, marks: String? = null): JsonObject {
        val refs = obj("look_refs").deepCopy()
        val outfit = refs.getAsJsonObject("outfit")
        if (kind != null) obj("outfit_patch", kind).entrySet().forEach { outfit.add(it.key, it.value) }
        if (kind in listOf("pinned_person", "pinned_auto", "stale_outfit", "stale_portrait", "broken", "feet_near_edge")) {
            outfit.add("reference", obj("outfit_reference"))
            outfit.getAsJsonArray("candidates").first().asJsonObject.addProperty("pinned", true)
        }
        if (marks != null) { refs.addProperty("check_marks", true); refs.add("marks", obj("marks").get(marks)) }
        return refs
    }

    private fun outfit(kind: String? = null): ImageCandidatesResponse = gson.fromJson(lookRefs(kind), LookImageRefs::class.java).outfit!!
    private fun block(kind: String? = null, busy: Boolean = false) = HeroOutfitLogic.block(outfit(kind), busy)

    private val strings = listOf("ru" to "values-ru", "en" to "values").associate { (lang, dir) ->
        lang to Regex("<string name=\"(\\w+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(File("src/main/res/$dir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("\\\"", "\"").replace("&lt;", "<").replace("&amp;", "&") }
    }
    private fun str(lang: String, key: String, args: List<Any> = emptyList()): String {
        val s = strings.getValue(lang)[key] ?: error("$lang: no string $key")
        return if (args.isEmpty()) s else String.format(s, *args.toTypedArray())
    }
    private fun text(lang: String, t: UiText): String = when (t) {
        is UiText.Raw -> t.text
        is UiText.Key -> str(lang, t.name, t.args.map { if (it is UiText) text(lang, it) else it })
        is UiText.Joined -> t.parts.joinToString(t.separator) { text(lang, it) }
    }

    private val look = "/api/v1/book/b1/heroes/yura/looks/coat/image-refs"
    private val affectedPath = "/api/v1/book/b1/heroes/yura/image-refs/affected"
    private fun card() = HeroCardController(heroes, "b1", HeroFixtures.yuraWithPortraits) {}
    private fun click(source: String = HeroOutfitLogic.SOURCE_DESIGN) = HeroCardLogic.clickAction(source)
    private fun writes() = seen.filter { !it.first.startsWith("GET ") }

    // ── 1. The profile of the book ───────────────────────────────────────

    private val profilePath = "/api/v1/book/b1/image-profile/affected"
    private val configPath = "/api/v1/book/b1/layer-config"
    private fun config(name: String) = gson.fromJson(obj("layer_config", name), LayerConfigResponse::class.java)
    private fun settings(name: String = "new_passport"): ImageProfileController {
        val api = Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(GsonConverterFactory.create()).build().create(BackendApi::class.java)
        return ImageProfileController(Repository(api, SimpleDiskCache(tmp.root)), "b1", ImageProfile.of(config(name))!!)
    }

    @Test fun `profile - only the mode is chosen and saved, no generation`() = runBlocking {
        answers["GET $profilePath"] = 200 to obj("profile_affected", "some").toString()
        answers["PUT $configPath"] = 200 to obj("layer_config", "new_draft").toString()
        val c = settings()
        assertFalse(c.apply()) // nothing is chosen
        c.pick(ImageProfile.DRAFT)
        assertEquals(listOf("GET $profilePath?image_reference_mode=draft"), seen.map { it.first })
        assertEquals(listOf("Черновик", "Устареет картинок: 5", "Устареет видео сцен: 2", "Генерация сама не запустится."), c.dialogLines().map { text("ru", it) })
        assertEquals(listOf("Draft", "Images that will go out of date: 5", "Scene videos that will go out of date: 2", "Generation does not start by itself."), c.dialogLines().map { text("en", it) })
        assertEquals("quality", c.current.mode)
        assertTrue(c.apply())
        assertEquals(1, writes().size)
        assertEquals("PUT $configPath", writes()[0].first)
        assertEquals(JsonParser.parseString("""{"image_reference_mode":"draft"}"""), JsonParser.parseString(writes()[0].second))
        assertEquals("draft", c.current.mode); assertEquals(5, c.saved); assertNull(c.ask)
    }

    @Test fun `profile - cancel saves nothing, the same mode asks nothing`() = runBlocking {
        answers["GET $profilePath"] = 200 to obj("profile_affected", "none").toString()
        val c = settings("new_reference")
        c.pick(ImageProfile.DRAFT)
        assertEquals(listOf("Черновик", "Готовые картинки не устареют.", "Генерация сама не запустится."), c.dialogLines().map { text("ru", it) })
        c.cancel()
        assertFalse(c.apply())
        assertEquals("quality", c.current.mode); assertEquals(0, writes().size)
        c.pick(c.current.mode) // the same choice asks nothing
        assertNull(c.ask); assertEquals(1, seen.size)
    }

    @Test fun `profile - 409 image_profile_busy is a clear text, the choice stays`() = runBlocking {
        val busy = fx.getAsJsonArray("errors").first { it.asJsonObject.get("about").asString == "profile" }.asJsonObject
        answers["GET $profilePath"] = 200 to obj("profile_affected", "some").toString()
        answers["PUT $configPath"] = 409 to busy.get("body").toString()
        val c = settings()
        c.pick(ImageProfile.DRAFT)
        assertFalse(c.apply())
        for (lang in listOf("ru", "en")) assertEquals(busy.get(lang).asString, text(lang, c.dialogLines().last()))
        assertEquals("quality", c.current.mode); assertNotNull(c.ask); assertNull(c.saved)
    }

    @Test fun `profile - without the count nothing can be saved`() = runBlocking {
        answers["GET $profilePath"] = 500 to """{"error":"boom"}"""
        val c = settings()
        c.pick(ImageProfile.DRAFT)
        assertFalse(c.canApply); assertFalse(c.apply())
        assertEquals("boom", text("ru", c.dialogLines().last())); assertEquals(0, writes().size)
    }

    @Test fun `profile - an old server has no setting`() {
        assertNull(ImageProfile.of(config("old_server"))); assertNull(ImageProfile.of(null))
        assertEquals(ImageProfile("reference", "quality", null), ImageProfile.of(config("new_reference")))
        assertEquals(ImageProfile("reference", "draft", null), ImageProfile.of(config("new_draft")))
        assertEquals("no_reference_worker", ImageProfile.of(config("new_passport"))!!.pathReason)
    }

    @Test fun `path line - by references and by text without a node in ru and en`() {
        for ((name, key) in listOf("new_reference" to "reference", "new_passport" to "text_no_worker")) {
            val p = ImageProfile.of(config(name))!!
            for (lang in listOf("ru", "en")) {
                val line = str(lang, p.pathReasonKey)
                assertEquals(obj("path_lines", key).get(lang).asString, line)
            }
        }
    }

    // ── 2. «Одежда» ──────────────────────────────────────────────────────

    @Test fun `outfit - opening only reads, two candidates in words`() = runBlocking {
        answers["GET $look"] = 200 to lookRefs().toString()
        val c = card()
        c.loadOutfit("coat")
        assertEquals(listOf("GET $look"), seen.map { it.first }) // no pinned A — nothing to count
        val b = HeroOutfitLogic.block(c.lookRefs!!.outfit!!, false)
        assertEquals("hero_outfit_state_none", b.stateKey); assertEquals("hero_outfit_create", b.createKey); assertTrue(b.createEnabled)
        assertEquals(listOf("m-a1-1 · проверка пройдена · сходство с портретом 62 %", "m-a1-2 · не прошёл: ступни не вошли в кадр · сходство с портретом 58 %"),
            b.options.map { HeroOutfitLogic.candidateLine(it.c) { k, a -> str("ru", k, a) } })
        assertEquals("m-a1-2 · did not pass: the feet are outside the frame · likeness to the portrait 58%", HeroOutfitLogic.candidateLine(b.options[1].c) { k, a -> str("en", k, a) })
        assertEquals(listOf(true to false, false to true), b.options.map { it.canPin to it.canOverride })
    }

    @Test fun `outfit - a click starts ONE series of kind full_body with its action id`() = runBlocking {
        answers["GET $look"] = 200 to lookRefs().toString()
        val c = card(); c.loadOutfit("coat")
        val action = click()
        assertTrue(c.createOutfit("coat", action))
        val (line, body) = writes().single()
        assertEquals("POST /api/v1/book/b1/heroes/yura/image-refs/candidates", line)
        val sent = JsonParser.parseString(body).asJsonObject
        assertEquals("coat", sent.get("look").asString); assertEquals("full_body", sent.get("kind").asString)
        sent.getAsJsonObject("client_action").let {
            assertEquals(action.action_id, it.get("action_id").asString); assertTrue(action.action_id.isNotBlank())
            assertEquals("hero_card.outfit_design", it.get("source").asString)
        }
    }

    @Test fun `outfit - pin, override, unpin, delete, reset, the portrait routes send no kind`() = runBlocking {
        answers["GET $look"] = 200 to lookRefs().toString()
        val c = card(); c.loadOutfit("coat")
        val (first, second) = outfit().candidates!!
        c.pinOutfit("coat", first); c.pinOutfit("coat", second, override = true); c.deleteOutfit("coat", second); c.unpinOutfit("coat"); c.resetOutfit("coat")
        val h = "/api/v1/book/b1/heroes/yura/image-refs"
        assertEquals(listOf("POST $h/reference", "POST $h/reference", "DELETE $h/candidates/coat.m-a1-2.png", "DELETE $h/reference?look=coat&kind=full_body", "POST $h/auto-reset"), writes().map { it.first })
        fun json(s: String) = JsonParser.parseString(s)
        assertEquals(json("""{"look":"coat","candidate_id":"m-a1-1"}"""), json(writes()[0].second))
        assertEquals(json("""{"look":"coat","candidate_id":"m-a1-2","override":true}"""), json(writes()[1].second))
        assertEquals(json("""{"look":"coat","kind":"full_body"}"""), json(writes()[4].second))
        assertTrue(c.outfitReset)
        seen.clear()
        c.unpinPortrait("beard"); c.resetPortrait("beard")
        assertEquals("DELETE $h/reference?look=beard", writes()[0].first); assertEquals(json("""{"look":"beard"}"""), json(writes()[1].second))
    }

    @Test fun `outfit - what each state allows`() {
        block("pinned_person").let { assertTrue(it.locked); assertNull(it.createKey); assertFalse(it.showRecreate); assertTrue(it.options.none { o -> o.canPin || o.canOverride }) }
        block("pinned_auto").let { assertFalse(it.locked); assertTrue(it.auto); assertTrue(it.autoReview); assertEquals("hero_stale_regenerate", it.createKey); assertTrue(it.createEnabled) }
        block("stale_outfit").let { assertTrue(it.stale); assertEquals("hero_outfit_stale_outfit", it.hintKey); assertEquals("hero_stale_regenerate", it.createKey) }
        assertEquals("hero_outfit_stale_portrait", block("stale_portrait").hintKey)
        block("broken").let { assertTrue(it.broken); assertTrue(it.showRecreate); assertEquals("hero_outfit_missing_hint", it.hintKey); assertEquals("hero_outfit_create", it.createKey) }
        block("exhausted").let { assertTrue(it.showRecreate); assertTrue(it.empty) }
        block("no_portrait").let { assertTrue(it.needPortrait); assertFalse(it.createEnabled) }
        block("pending").let { assertTrue(it.pending); assertFalse(it.createEnabled); assertFalse(it.options.single().canDelete) }
        block("without_waist").options.single().let { assertTrue(it.noWaist); assertFalse(it.canPin || it.canOverride); assertTrue(it.canDelete) }
        assertFalse(block(busy = true).createEnabled)
    }

    @Test fun `portrait - one pinned by code is not locked, one pinned by a person is`() {
        val portrait = gson.fromJson(lookRefs(), LookImageRefs::class.java).portrait!!
        assertTrue(HeroModel.imageReferenceLocked(portrait))
        assertFalse(HeroModel.imageReferenceLocked(portrait.copy(reference_origin = "auto")))
        assertFalse(HeroModel.imageReferenceLocked(portrait.copy(reference_state = "outdated")))
        assertFalse(HeroModel.imageReferenceLocked(null))
    }

    @Test fun `outfit - the poll runs while A or the portrait is being made`() = runBlocking {
        val c = card()
        answers["GET $look"] = 200 to lookRefs("pending").toString()
        c.loadOutfit("coat"); assertTrue(c.outfitPending)
        answers["GET $look"] = 200 to lookRefs().also { it.getAsJsonObject("portrait").addProperty("pending", true) }.toString()
        c.loadOutfit("coat"); assertTrue(c.outfitPending)
        answers["GET $look"] = 200 to lookRefs().toString()
        c.loadOutfit("coat"); assertFalse(c.outfitPending)
    }

    // ── 3. «Проверьте приметы», 4. clothes_empty ─────────────────────────

    @Test fun `marks - the note, the hint only for an unclear side`() {
        fun marks(kind: String?) = HeroModel.marksText(gson.fromJson(lookRefs(marks = kind), LookImageRefs::class.java))
        assertNull(marks(null))
        assertEquals(HeroModel.MarksText("«a thin scar on his right temple»", ""), marks("clear"))
        assertEquals("«small dark mole on the left cheek»", marks("unclear")!!.unclear)
        assertEquals("«tattoo of an anchor»", marks("no_side")!!.unclear)
        for (lang in listOf("ru", "en")) str(lang, "hero_marks_unclear", listOf("x")).let { assertTrue(it, it.contains("her left") && it.contains("his left")) }
        assertEquals("Проверьте приметы", str("ru", "hero_marks_title"))
    }

    @Test fun `feet - check_feet candidate says «Проверьте ступни», pinned outfit adds the hint, ru and en from the fixture`() {
        for (lang in listOf("ru", "en")) {
            assertEquals(fx.getAsJsonObject("feet_note").get(lang).asString, str(lang, "hero_feet_note"))
            assertEquals(fx.getAsJsonObject("feet_hint").get(lang).asString, str(lang, "hero_outfit_feet_hint"))
        }
        val b = block("feet_near_edge")
        assertTrue(b.checkFeet); assertFalse(block().checkFeet)
        val cand = b.options.first { it.c.candidate_id == "m-a1-2" }
        assertEquals(true, cand.c.check_feet)
        for (lang in listOf("ru", "en")) {
            val note = str(lang, "hero_feet_note")
            val line = HeroOutfitLogic.candidateLine(cand.c) { key, args -> str(lang, key, args) }
            assertTrue(line, line.contains(note)); assertFalse(line, line.contains(str(lang, "hero_img_cand_rejected")))
        }
        val dialog = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        assertTrue(dialog.contains("if (b.checkFeet) outfitBox.addView(banner("))
        assertTrue(dialog.contains("if (o.c.check_feet == true) box.addView(banner("))
    }

    @Test fun `clothes_empty - the block warns and the dialog asks before the series`() {
        val b = block("clothes_empty")
        assertTrue(b.clothesEmpty); assertNull(b.clothes); assertTrue(b.createEnabled)
        assertFalse(block().clothesEmpty); assertEquals("long dark grey wool coat", block().clothes)
        assertTrue(str("ru", "hero_outfit_clothes_empty").contains("случайной")); assertTrue(str("en", "hero_outfit_clothes_confirm").contains("random"))
        val dialog = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        assertTrue(dialog.contains("if (b.clothesEmpty) confirmNoClothes(lookId) else createOutfit(lookId)"))
    }

    // ── 5. «Устарело картинок: N» ────────────────────────────────────────

    @Test fun `affected - counts IMAGES, starts nothing, the button sends the images only`() = runBlocking {
        answers["GET $look"] = 200 to lookRefs("pinned_person").toString()
        answers["GET $affectedPath"] = 200 to obj("hero_affected").toString()
        val c = card(); c.loadOutfit("coat")
        assertEquals(3, c.outfitAffected!!.frames); assertEquals(1, c.outfitAffected!!.video_scenes)
        assertEquals("Устарело картинок: 3", str("ru", "hero_img_affected", listOf(3))); assertEquals("Images out of date: 3", str("en", "hero_img_affected", listOf(3)))
        c.loadOutfit("coat") // the poll does not count again
        assertEquals(1, seen.count { it.first.startsWith("GET $affectedPath") }); assertEquals(0, writes().size)
        val action = click(HeroOutfitLogic.SOURCE_REGENERATE)
        assertTrue(c.generateOutfitAffected(action))
        val (line, body) = writes().single()
        assertEquals("POST /api/v1/book/b1/generate", line)
        assertEquals(JsonParser.parseString("""{"scope":{"level":"scenes","scene_ids":["sc-000021","sc-000022"]},"layers":["image"],"mode":"missing","client_action_id":"${action.action_id}"}"""), JsonParser.parseString(body))
        assertTrue(c.outfitStarted)
        c.loadOutfit("coat"); assertTrue(c.outfitStarted)
        // Another picture: the line may show again.
        answers["GET $look"] = 200 to lookRefs("pinned_person").also { it.getAsJsonObject("outfit").add("reference", obj("outfit_reference").deepCopy().apply { addProperty("sha256", "9".repeat(64)) }) }.toString()
        c.loadOutfit("coat"); assertFalse(c.outfitStarted); assertEquals(3, c.outfitAffected!!.frames)
    }

    @Test fun `affected - nothing, an outdated reference or a failed count - no line, no error`() = runBlocking {
        val c = card()
        answers["GET $affectedPath"] = 200 to obj("profile_affected", "none").toString()
        answers["GET $look"] = 200 to lookRefs("pinned_person").toString()
        c.loadOutfit("coat"); assertNull(c.outfitAffected)
        answers["GET $look"] = 200 to lookRefs("stale_outfit").toString()
        c.loadOutfit("coat"); assertNull(c.outfitAffected)
        answers["GET $affectedPath"] = 500 to "{}"
        answers["GET $look"] = 200 to lookRefs("pinned_auto").toString()
        c.loadOutfit("coat"); assertNull(c.outfitAffected); assertNull(c.outfitError)
    }

    // ── 6. Progress and 409 ──────────────────────────────────────────────

    @Test fun `progress - «Готовим референсы» and «По тексту» on the images row only`() {
        val p = obj("progress")
        val agg = JsonParser.parseString("""{"book_id":"b1","active":true,"commands":[{"command_id":"c1","status":"active","layers":["image","video"]}]}""").asJsonObject
        agg.getAsJsonArray("commands")[0].asJsonObject.apply {
            add("image_refs_preparing", p.get("image_refs_preparing")); add("skipped", p.get("skipped"))
            add("image_refs_text", p.get("image_refs_text"))
        }
        val (image, video) = GenerateApiV2.aggregateToPanel(gson.fromJson(agg, GenProgress::class.java)).tasks
        assertEquals(p.get("names").asString, image.image_refs_preparing); assertEquals(p.get("skipped_count").asInt, image.image_ref_skipped)
        assertNull(video.image_refs_preparing); assertEquals(0, video.image_ref_skipped)
        assertNotNull(image.image_refs_text); assertNull(video.image_refs_text)
        for (lang in listOf("ru", "en")) {
            val line = GenerateApiV2.imageRefsTextLine(image.image_refs_text) { key, args -> str(lang, key, args) }
            assertEquals(p.get("image_refs_text_$lang").asString, line)
        }
        assertEquals("одежда не описана", str("ru", GenerateApiV2.imageRefsTextReasonKey("clothes_empty")))
        assertEquals("clothes are not described", str("en", GenerateApiV2.imageRefsTextReasonKey("clothes_empty")))
        assertEquals("причина неизвестна", str("ru", GenerateApiV2.imageRefsTextReasonKey("other")))
        assertEquals("Готовим референсы: Юра, anna", str("ru", "gen_image_refs_preparing", listOf(image.image_refs_preparing!!)))
        assertEquals("Пропущено сцен: 4 — нет референса героя", str("ru", "gen_image_ref_skipped", listOf(4)))
        assertEquals("Preparing references: Юра, anna", str("en", "gen_image_refs_preparing", listOf(image.image_refs_preparing!!)))
        assertNull(GenerateApiV2.imageRefsPreparingNames(null)); assertEquals(0, GenerateApiV2.imageRefSkippedCount(null))
        assertNull(GenerateApiV2.imageRefsTextLine(null) { k, a -> str("ru", k, a) })
    }

    @Test fun `every 409 has its text in ru and en`() {
        val abouts = mapOf("portrait" to RefAbout.PORTRAIT, "outfit" to RefAbout.OUTFIT, "voice" to RefAbout.VOICE, "generate" to RefAbout.OUTFIT)
        var checked = 0
        for (e in fx.getAsJsonArray("errors").map { it.asJsonObject }) {
            val about = abouts[e.get("about").asString] ?: continue
            val err = HeroCardLogic.errorText(HeroRepository.toError(e.get("status").asInt, e.get("body").toString()), about)
            for (lang in listOf("ru", "en")) assertEquals(e.get(lang).asString, text(lang, err))
            checked++
        }
        assertEquals(fx.getAsJsonArray("errors").size() - 1, checked)
    }

    @Test fun `refusals of the Generator`() {
        for (e in fx.getAsJsonArray("errors").map { it.asJsonObject }.filter { it.get("about").asString == "generate" }) {
            val r = TaskStatusHelpers.classifyStartError(409, e.get("body").toString(), "HTTP 409", listOf("image")) as TaskStatusHelpers.StartError.ImageRefRequired
            for (lang in listOf("ru", "en")) assertEquals(e.get(lang).asString, str(lang, if (r.autoExhausted) "image_ref_exhausted" else "image_ref_required", listOf(r.characterIds.joinToString(", "))))
        }
    }

    @Test fun `the card tells a voice from a picture`() = runBlocking {
        answers["POST /api/v1/book/b1/heroes/yura/voice/candidates/design"] = 409 to """{"error":"reference_locked","code":"reference_locked","message":"x"}"""
        answers["POST /api/v1/book/b1/heroes/yura/image-refs/candidates"] = 409 to """{"error":"reference_locked","code":"reference_locked","message":"x"}"""
        val c = card()
        c.design(click()); assertEquals(UiText.Key("hero_err_voice_locked"), c.error)
        c.createOutfit("coat", click()); assertEquals(UiText.Key("hero_err_outfit_locked"), c.error)
        c.createPortraits("beard", click()); assertEquals(UiText.Key("hero_err_image_locked"), c.error)
    }

    // ── 7. A server without the routes ───────────────────────────────────

    @Test fun `old server - no block, no marks, no error, the portrait works`() = runBlocking {
        for ((code, body) in listOf(404 to """{"error":"not_found"}""", 503 to """{"error":"image_refs_unavailable","code":"image_refs_unavailable","message":"x"}""")) {
            answers["GET $look"] = code to body
            answers["GET /api/v1/book/b1/heroes/yura/image-refs/candidates"] = 200 to HeroFixtures.imageCandidatesJson
            val c = card()
            c.loadImageCandidates("coat"); c.loadOutfit("coat")
            assertNull(c.lookRefs); assertNull(c.outfitError); assertNull(c.error); assertFalse(c.imagesUnavailable)
            assertNotNull(c.imageCandidates); assertNull(HeroModel.marksText(c.lookRefs))
        }
        answers["GET $look"] = 500 to """{"error":"boom","message":"Internal"}"""
        card().let { it.loadOutfit("coat"); assertEquals(UiText.Raw("Internal"), it.outfitError); assertNull(it.error) }
    }

    @Test fun `another look - the previous answer is never shown under it`() = runBlocking {
        answers["GET $look"] = 200 to lookRefs("pinned_person").toString()
        answers["GET $affectedPath"] = 200 to obj("hero_affected").toString()
        val c = card(); c.loadOutfit("coat"); assertNotNull(c.outfitAffected)
        answers["GET /api/v1/book/b1/heroes/yura/looks/beard/image-refs"] = 500 to "{}"
        c.loadOutfit("beard")
        assertNull(c.lookRefs); assertNull(c.outfitAffected)
    }

    // ── 8. ru and en ─────────────────────────────────────────────────────

    @Test fun `every key of the code exists in both languages`() {
        val files = listOf("ui/heroes/HeroOutfitLogic.kt", "ui/heroes/HeroCardLogic.kt", "ui/heroes/HeroCardDialog.kt", "ui/ImageProfileController.kt", "repository/HeroModel.kt")
        val keys = files.flatMap { Regex("\"((?:hero|image|look)_(?:img|outfit|marks|err|ref|profile|mode)_\\w+)\"").findAll(File("src/main/java/com/example/animastor/$it").readText()).map { m -> m.groupValues[1] } }
            .filter { it !in HeroModel.IMAGE_REF_ERROR_CODES && it !in listOf("image_ref_look") }.toSet()
        val codes = setOf("image_reference_required", "image_reference_auto_exhausted")
        assertTrue(keys.size > 60)
        for (lang in listOf("ru", "en")) assertEquals(emptyList<String>(), (keys - codes).filter { it !in strings.getValue(lang) })
    }
}
