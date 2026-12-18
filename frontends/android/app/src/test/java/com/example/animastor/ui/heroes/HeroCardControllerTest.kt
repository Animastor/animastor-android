package com.example.animastor.ui.heroes

import com.example.animastor.repository.HeroApi
import com.example.animastor.repository.HeroApiError
import com.example.animastor.repository.HeroFixtures
import com.example.animastor.repository.HeroModel
import com.example.animastor.repository.HeroMutationResult
import com.example.animastor.repository.HeroDirtyScene
import com.example.animastor.repository.HeroRepository
import com.example.animastor.repository.LookAssignment
import com.example.animastor.repository.HeroSceneRef
import com.example.animastor.repository.VoiceCandidate
import com.example.animastor.repository.VoiceEdgeCheck
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import java.io.File

/**
 * The hero card: generation and writes ONLY by an explicit action
 * (HERO_CARD.md §6, §10; web HeroesPanel.test.tsx «opening the grid calls no
 * API at all», «opening a card only READS candidates»). Every request of the
 * card goes through [HeroCardController]; MockWebServer counts them.
 */
class HeroCardControllerTest {
    private lateinit var server: MockWebServer
    private lateinit var repo: HeroRepository
    private var changed = 0

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        val api = Retrofit.Builder().baseUrl(server.url("/")).client(OkHttpClient()).build().create(HeroApi::class.java)
        repo = HeroRepository(api)
        changed = 0
    }

    @After fun tearDown() { server.shutdown() }

    private fun controller(hero: com.example.animastor.repository.Hero = HeroFixtures.yura) =
        HeroCardController(repo, "b1", hero) { changed++ }

    private fun answer(code: Int = 200, body: String = "{}") = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    @Test fun `item 15 - opening a card only READS the candidate list - one GET, no command`() = runBlocking {
        answer(body = """{"candidates":[],"pending":false}""")
        val c = controller()
        c.loadCandidates()
        assertEquals(1, server.requestCount)
        val r = server.takeRequest()
        assertEquals("GET", r.method)
        assertEquals("/api/v1/book/b1/heroes/yura/voice/candidates", r.path)
        assertEquals(0, changed)
    }

    @Test fun `a hero without a voice does not even read`() = runBlocking {
        controller(HeroFixtures.hero("""{"id":"mute","name":"М","passport":{}}""")).loadCandidates()
        assertEquals(0, server.requestCount)
    }

    @Test fun `item 12 - 409 book_without_build, 404 and 503 orch_v2_disabled degrade the block, not an error`() = runBlocking {
        for ((code, body) in listOf(409 to """{"error":"book_without_build","message":"no build"}""", 404 to """{"error":"hero_not_found"}""", 503 to """{"error":"orch_v2_disabled","message":"off"}""")) {
            answer(code, body)
            val c = controller()
            c.loadCandidates()
            assertTrue("$code", c.unavailable)
            assertNull("$code", c.error)
        }
        answer(500, """{"error":"boom","message":"Internal"}""")
        val c = controller()
        c.loadCandidates()
        assertFalse(c.unavailable)
        assertEquals(UiText.Raw("Internal"), c.error)
    }

    @Test fun `item 3 - pending candidates are re-read every 3 s (only the list)`() = runBlocking {
        assertEquals(3000L, HeroCardLogic.CANDIDATES_POLL_MS)
        answer(body = """{"candidates":[{"name":"c1.wav","status":"pending"}],"pending":true}""")
        val c = controller()
        c.loadCandidates()
        assertTrue(c.pending)
        // The dialog's poll loop calls loadCandidates() only — a GET, never a command.
        val src = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        val poll = src.substringAfter("private fun maybePoll()").substringBefore("private fun stopPolling()")
        assertTrue(poll.contains("delay(HeroCardLogic.CANDIDATES_POLL_MS)"))
        assertTrue(poll.contains("controller.loadCandidates()"))
        assertFalse(poll.contains("design(") || poll.contains("upload(") || poll.contains("act {"))
    }

    // The save of the hero fields is the editor's (DraftSaver): DraftTest covers the PATCH, the checks and rev_conflict.

    @Test fun `errors - known codes get their own text, others show the server message`() {
        assertEquals(UiText.Key("hero_rev_conflict"), HeroCardLogic.errorText(HeroApiError(409, "changed elsewhere", "rev_conflict", "rev_conflict", null)))
        assertEquals(UiText.Key("hero_err_passport_has_looks"),
            HeroCardLogic.errorText(HeroApiError(400, "passport: null with looks", "invalid_character", "invalid_character", null)))
        assertEquals(UiText.Raw("Name required"), HeroCardLogic.errorText(HeroApiError(400, "Name required", "name_required", "name_required", null)))
    }

    @Test fun `delete - the edits of the hero go before the book is read again`() = runBlocking {
        answer()
        val c = controller()
        var changedAtDrop = -1
        assertTrue(c.deleteHero { changedAtDrop = changed })
        assertEquals("DELETE", server.takeRequest().method)
        assertEquals(0, changedAtDrop); assertEquals(1, changed)
        // Refused — the edits stay.
        answer(500)
        var dropped = false
        assertFalse(c.deleteHero { dropped = true })
        assertFalse(dropped)
    }

    @Test fun `the card has no draft and no save of its own - П3`() {
        val dialog = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        assertFalse(dialog.contains("edit_save"))
        assertTrue(dialog.contains("DraftStatusView("))
        assertFalse(dialog.contains("patchHero"))
        assertFalse(File("src/main/java/com/example/animastor/ui/heroes/HeroCardLogic.kt").readText().contains("patchHero("))
    }

    @Test fun `square face crop keeps the chin of a 3 to 4 portrait`() {
        assertEquals(Triple(0, 115, 768), HeroCardLogic.squareFaceCrop(768, 1024)) // the real portrait 12.12: chin at y ≈ 880
        assertEquals(Triple(128, 0, 768), HeroCardLogic.squareFaceCrop(1024, 768))
        assertEquals(Triple(0, 0, 512), HeroCardLogic.squareFaceCrop(512, 512))
        assertEquals(listOf(0, 0, 768, 1024), HeroCardLogic.portraitCrop(768, 1024))
        assertEquals(listOf(224, 0, 576, 768), HeroCardLogic.portraitCrop(1024, 768))
        assertEquals(listOf(0, 100, 300, 400), HeroCardLogic.portraitCrop(300, 600))
        assertEquals(listOf(0, 0, 1, 1), HeroCardLogic.portraitCrop(1, 1))
    }

    @Test fun `image candidates - another look drops the previous list, a failed read keeps polling state`() = runBlocking {
        val c = controller(HeroFixtures.yuraWithPortraits)
        answer(body = """{"candidates":[],"pending":true}""")
        c.loadImageCandidates("beard")
        assertEquals("beard", c.imageLook); assertEquals(true, c.imageCandidates!!.pending)
        answer(code = 500, body = """{"error":"internal","message":"x"}""")
        c.loadImageCandidates("beard")
        assertEquals(true, c.imageCandidates!!.pending) // one failed read does not end the series on screen
        answer(code = 500, body = """{"error":"internal","message":"x"}""")
        c.loadImageCandidates("base")
        assertEquals(null, c.imageCandidates) // never the list of «beard» under «base»
    }

    @Test fun `a review candidate says why - the reason is in warnings`() {
        assertEquals(listOf("face_share_review"),
            com.example.animastor.repository.HeroModel.imageCandidateLine("ready", "review", emptyList(), null, listOf("face_share_review")).detail)
        assertEquals(emptyList<String>(),
            com.example.animastor.repository.HeroModel.imageCandidateLine("ready", "review", emptyList(), null, listOf("uploaded_not_checked")).detail)
    }

    @Test fun `stage 4 - 409 codes of portrait references become human texts, 401 keeps the sign-in text`() {
        fun err(code: String, body: String = "{}") = HeroApiError(409, "server text", code, code, JsonParser.parseString(body).asJsonObject)
        assertEquals(UiText.Key("hero_err_image_uses_base"), HeroCardLogic.errorText(err("image_reference_uses_base")))
        assertEquals(UiText.Key("hero_err_image_locked"), HeroCardLogic.errorText(err("reference_locked")))
        assertEquals(UiText.Key("hero_err_image_pending"), HeroCardLogic.errorText(err("image_reference_pending")))
        assertEquals(UiText.Key("hero_err_image_not_verified"), HeroCardLogic.errorText(err("candidate_not_verified")))
        assertEquals(UiText.Key("hero_img_episodic_no_hero_file"), HeroCardLogic.errorText(err("image_reference_episodic", """{"reason":"no_hero_file"}""")))
        assertEquals(UiText.Key("hero_img_episodic_no_passport"), HeroCardLogic.errorText(err("image_reference_episodic", """{"reason":"no_passport"}""")))
        assertEquals(UiText.Key("hero_img_episodic_appearance_empty"), HeroCardLogic.errorText(err("image_reference_episodic", """{"reason":"appearance_empty"}""")))
        assertEquals(UiText.Key("hero_err_image_series_exhausted", listOf(2)), HeroCardLogic.errorText(err("image_reference_series_exhausted", """{"series_per_day":2}""")))
        assertEquals(UiText.Key("auth_login_required_write"), HeroCardLogic.errorText(HeroApiError(401, "Sign in", "login_required", "login_required", null)))
    }

    @Test fun `design and upload are commands with the click proof, nothing else starts them`() = runBlocking {
        answer(); answer(body = """{"candidates":[],"pending":true}""")
        val c = controller(HeroFixtures.shopWomen)
        assertTrue(c.design(HeroCardLogic.clickAction(HeroCardLogic.SOURCE_DESIGN)))
        val post = server.takeRequest()
        assertEquals("/api/v1/book/b1/heroes/shop_women/voice/candidates/design", post.path)
        val body = JsonParser.parseString(post.body.readUtf8()).asJsonObject
        assertEquals("user_click", body.getAsJsonObject("client_action").get("kind").asString)
        assertEquals("hero_card.voice_design", body.getAsJsonObject("client_action").get("source").asString)
        assertTrue(body.getAsJsonObject("client_action").get("trusted").asBoolean)
        assertEquals("GET", server.takeRequest().method) // the list is re-read after the command

        // Source guard: the dialog calls design / upload only from their click listeners.
        val src = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        assertEquals(1, Regex("controller\\.design\\(").findAll(src).count())
        assertEquals(1, Regex("controller\\.upload\\(").findAll(src).count())
        val designAt = src.indexOf("controller.design(")
        assertTrue(src.lastIndexOf("HeroCardLogic.clickAction(HeroCardLogic.SOURCE_DESIGN)", designAt) in (designAt - 300) until designAt)
        val uploadAt = src.indexOf("controller.upload(")
        assertTrue(src.lastIndexOf("HeroCardLogic.clickAction(HeroCardLogic.SOURCE_UPLOAD)", uploadAt) in (uploadAt - 600) until uploadAt)
        // show() / refresh() only read.
        val show = src.substringAfter("fun show()").substringBefore("fun dismiss()")
        assertFalse(show.contains("design(") || show.contains("upload(") || show.contains("save("))
    }

    @Test fun `item 15 - the grid builder calls no API`() {
        val src = File("src/main/java/com/example/animastor/ui/heroes/HeroesPanel.kt").readText()
        for (forbidden in listOf("HeroRepository", "repository.heroes", "RetrofitClient", "launch", "HeroCardController")) {
            assertFalse(forbidden, src.contains(forbidden))
        }
    }

    @Test fun `items 4 and 5 - a pinned reference hides the commands, a stale one offers to regenerate`() {
        val yura = HeroFixtures.yura
        val pinned = HeroCardLogic.voiceBlock(yura, emptyList(), pending = false, listOutdated = false, busy = false, timbreDirty = false)
        assertTrue(pinned.pinned); assertTrue(pinned.locked); assertFalse(pinned.showCommands); assertFalse(pinned.outdated)
        assertEquals("hero_ref_pinned_hint", pinned.hint); assertEquals("hero_ref_design", pinned.designKey)
        // IMAGE_REFERENCES.md §7.1: stale locks nothing — «Перегенерировать», candidates can be pinned at once
        val stale = HeroCardLogic.voiceBlock(yura, emptyList(), pending = false, listOutdated = true, busy = false, timbreDirty = false)
        assertTrue(stale.outdated); assertTrue(stale.pinned); assertFalse(stale.locked); assertTrue(stale.showCommands); assertTrue(stale.designEnabled)
        assertEquals("hero_stale_regenerate", stale.designKey); assertFalse(stale.passportChanged)
        // an uploaded sample: only the warning, it stays locked
        val own = HeroCardLogic.voiceBlock(yura.copy(voice = yura.voice!!.copy(reference_freshness = "user_uploaded", reference_warning = "reference_passport_changed")), emptyList(), false, false, false, false)
        assertTrue(own.passportChanged); assertTrue(own.locked); assertFalse(own.outdated); assertFalse(own.showCommands)
        val outdatedByHero = HeroCardLogic.voiceBlock(yura.copy(voice = yura.voice!!.copy(reference_outdated = true)), null, false, false, false, false)
        assertTrue(outdatedByHero.outdated)

        val shop = HeroFixtures.shopWomen
        val free = HeroCardLogic.voiceBlock(shop, emptyList(), false, false, false, false)
        assertTrue(free.showCommands); assertTrue(free.designEnabled); assertTrue(free.uploadEnabled); assertTrue(free.showNoCandidates)
        assertFalse(HeroCardLogic.voiceBlock(shop, emptyList(), pending = true, listOutdated = false, busy = false, timbreDirty = false).designEnabled)
        val dirty = HeroCardLogic.voiceBlock(shop, emptyList(), false, false, false, timbreDirty = true)
        assertFalse(dirty.designEnabled); assertEquals("hero_ref_save_first", dirty.hint)
        val noTimbre = HeroCardLogic.voiceBlock(shop.copy(voice = shop.voice!!.copy(timbre = " ")), emptyList(), false, false, false, false)
        assertFalse(noTimbre.designEnabled); assertTrue(noTimbre.uploadEnabled); assertEquals("hero_ref_need_timbre", noTimbre.hint)
    }

    @Test fun `item 3 - pin only ready + passed and never with a pinned reference, delete except pinned and pending`() {
        val ready = VoiceCandidate(name = "a.wav", status = "ready", verification = "passed")
        assertTrue(HeroCardLogic.canPin(ready, pinnedRef = false))
        assertFalse(HeroCardLogic.canPin(ready, pinnedRef = true))
        assertFalse(HeroCardLogic.canPin(ready.copy(verification = "failed"), false))
        assertFalse(HeroCardLogic.canDelete(ready.copy(status = "pending")))
        assertFalse(HeroCardLogic.canDelete(ready.copy(pinned = true)))
        assertTrue(HeroCardLogic.canDelete(ready))
    }

    @Test fun `pin of an uploaded candidate sends the corrected ref_text, a designed one never does`() = runBlocking {
        answer(); answer()
        val c = controller(HeroFixtures.shopWomen)
        c.pin(VoiceCandidate(name = "u.wav", source = "uploaded", status = "ready", verification = "passed"), "Исправлено.")
        assertEquals(JsonParser.parseString("""{"name":"u.wav","locked":true,"ref_text":"Исправлено."}"""), JsonParser.parseString(server.takeRequest().body.readUtf8()))
        c.pin(VoiceCandidate(name = "d.wav", source = "designed", status = "ready", verification = "passed"), "ignored")
        assertEquals(JsonParser.parseString("""{"name":"d.wav","locked":true}"""), JsonParser.parseString(server.takeRequest().body.readUtf8()))
    }

    @Test fun `assignment - release first, then assign (two POST looks assign)`() = runBlocking {
        answer(); answer()
        val c = controller()
        c.applyAssignment("coat", LookAssignment(listOf("ch-3"), emptyList()), LookAssignment(listOf("ch-2"), listOf(HeroSceneRef("ch-1", "s-1"))))
        val first = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject
        val second = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject
        assertTrue(first.get("look_id").isJsonNull); assertEquals("ch-2", first.getAsJsonArray("chapters")[0].asString)
        assertEquals("coat", second.get("look_id").asString); assertEquals("ch-3", second.getAsJsonArray("chapters")[0].asString)
        assertEquals(1, changed)
    }

    @Test fun `item 8 - dirty notice from dirty_scenes, none for an empty list`() {
        assertEquals(UiText.Key("hero_dirty_scenes", listOf(2, "image")), HeroCardLogic.dirtyNotice(HeroMutationResult(dirty_scenes = listOf(
            HeroDirtyScene("c1", "s1", dirty_layers = listOf("image")), HeroDirtyScene("c1", "s2", dirty_layers = listOf("image"))))))
        assertEquals(UiText.Key("hero_dirty_scenes", listOf(1, "—")), HeroCardLogic.dirtyNotice(HeroMutationResult(dirty_scenes = listOf(HeroDirtyScene("c1", "s1")))))
        assertNull(HeroCardLogic.dirtyNotice(HeroMutationResult(dirty_scenes = emptyList())))
        assertNull(HeroCardLogic.dirtyNotice(null))
    }

    @Test fun `a new habit - probability clamped, default 0_35, id free in the book`() {
        val r = HeroCardLogic.newRule(HeroFixtures.yura, listOf(HeroFixtures.yura), HeroFixtures.globals, "Looks away", listOf("sad"), "1,7")
        assertEquals(1.0, r.probability!!, 0.0); assertEquals("yura.looks_away", r.id); assertEquals(true, r.enabled)
        assertEquals(0.35, HeroCardLogic.newRule(HeroFixtures.yura, emptyList(), null, "x", listOf("sad"), "abc").probability!!, 0.0)
    }

    // ── «Использовать всё равно», recognised text, choose hint (VOICE_REFERENCES.md §5.4; web HeroesPanel.test.tsx) ──

    private val failedHeard = VoiceCandidate(
        name = "c3.wav", status = "ready", source = "designed", verification = "failed",
        verification_problems = listOf("transcript_mismatch"), overridable = true, pinned = false,
        asr_transcript = "В вечер опускался … не громкая музыка.", transcript_cer = 0.0211, transcript_cer_max = 0.05,
        transcript_diff = listOf(
            com.example.animastor.repository.TranscriptSegment("insert", "В"),
            com.example.animastor.repository.TranscriptSegment("equal", "вечер опускался"),
            com.example.animastor.repository.TranscriptSegment("insert", "не громкая"),
            com.example.animastor.repository.TranscriptSegment("delete", "негромкая"),
            com.example.animastor.repository.TranscriptSegment("equal", "музыка."),
        ),
    )

    @Test fun `override - the explicit flag only from pinOverride, a plain pin never sends it`() = runBlocking {
        answer(); answer(); answer()
        val c = controller(HeroFixtures.shopWomen)
        c.pinOverride(failedHeard)
        assertEquals(JsonParser.parseString("""{"name":"c3.wav","locked":true,"override":true}"""), JsonParser.parseString(server.takeRequest().body.readUtf8()))
        c.pin(failedHeard.copy(verification = "passed"), null)
        assertEquals(JsonParser.parseString("""{"name":"c3.wav","locked":true}"""), JsonParser.parseString(server.takeRequest().body.readUtf8()))
    }

    @Test fun `override - offered only where the server allows it and without a pinned reference`() {
        assertTrue(HeroCardLogic.canOverride(failedHeard, pinnedRef = false))
        assertFalse(HeroCardLogic.canOverride(failedHeard, pinnedRef = true))
        assertFalse(HeroCardLogic.canOverride(failedHeard.copy(overridable = false, verification_problems = listOf("too_short")), false))
        assertFalse(HeroCardLogic.canPin(failedHeard, false))
    }

    @Test fun `recognised text - extra words marked, missing struck out, plain text without a diff`() {
        assertTrue(HeroCardLogic.showHeard(failedHeard))
        assertFalse(HeroCardLogic.showHeard(failedHeard.copy(verification = "passed")))
        assertFalse(HeroCardLogic.showHeard(failedHeard.copy(source = "uploaded")))
        val h = HeroCardLogic.heardText("Распознано:", failedHeard)
        assertEquals("Распознано: В вечер опускался не громкая негромкая музыка.", h.text)
        assertEquals(listOf("insert:В", "insert:не громкая", "delete:негромкая"), h.marks.map { "${it.op}:${h.text.substring(it.start, it.end)}" })
        val plain = HeroCardLogic.heardText("Распознано:", failedHeard.copy(transcript_diff = null, asr_transcript = "Коротко."))
        assertEquals("Распознано: Коротко.", plain.text)
        assertTrue(plain.marks.isEmpty())
        assertTrue(HeroCardLogic.showHeard(failedHeard.copy(transcript_diff = null, asr_transcript = "Коротко.")))
    }

    @Test fun `choose hint without a reference, override badge for a reference pinned past the check`() = runBlocking {
        val shop = HeroFixtures.shopWomen
        assertTrue(HeroCardLogic.voiceBlock(shop, listOf(failedHeard.copy(verification = "passed")), false, false, false, false).chooseHint)
        assertFalse(HeroCardLogic.voiceBlock(shop, emptyList(), false, false, false, false).chooseHint)
        assertFalse(HeroCardLogic.voiceBlock(HeroFixtures.yura, listOf(failedHeard), false, false, false, false).chooseHint)
        assertFalse(HeroCardLogic.voiceBlock(HeroFixtures.yura, emptyList(), false, false, false, false).overridden)
        assertTrue(HeroCardLogic.voiceBlock(HeroFixtures.yura, emptyList(), false, false, false, false, listOverride = true).overridden)
        assertFalse(HeroCardLogic.voiceBlock(shop, emptyList(), false, false, false, false, listOverride = true).overridden)
        // the list answer carries it
        answer(body = """{"candidates":[],"pending":false,"reference_verification_override":true}""")
        val c = controller()
        c.loadCandidates()
        assertTrue(c.listOverride)
    }
    // ── Verdict of policy 3 (VOICE_REFERENCES.md §5.6), web HeroesPanel.test.tsx — same texts.

    private val ru = mapOf(
        "hero_ref_review" to "Проверьте: %1\$s",
        "hero_ref_note_transcript" to "текст расходится на %1\$s %% (без пометки — до %2\$s %%)",
        "hero_ref_note_tail" to "после последнего слова %1\$s с тишины или шума",
        "hero_ref_note_tail_words" to "после последнего слова лишнее «%2\$s», %1\$s с",
    )
    private val str: (String, List<String>) -> String = { key, args -> String.format(java.util.Locale.ROOT, ru.getValue(key), *args.toTypedArray()) }

    @Test fun `verdict review - pin stays, yellow line with the reasons, heard text shown, no override`() {
        val review = VoiceCandidate(
            name = "c2.wav", status = "ready", source = "designed", verification = "passed", verdict = "review",
            verdict_warnings = listOf("transcript_review", "tail_review"), verification_problems = emptyList(),
            asr_transcript = "Вечер … звучала музыка.", transcript_cer = 0.0704, transcript_cer_max = 0.05,
            tail_check = VoiceEdgeCheck("review", 1.04, 0.64, emptyList()),
        )
        val line = HeroCardLogic.verdictLine(review, str)!!
        assertTrue(line.review)
        assertEquals("Проверьте: текст расходится на 7.0 % (без пометки — до 5.0 %); после последнего слова 1.0 с тишины или шума", line.text)
        assertTrue(HeroCardLogic.canPin(review, false))
        assertFalse(HeroCardLogic.canOverride(review, false))
        assertTrue(HeroCardLogic.showHeard(review))
        // approved: nothing to say, no heard text
        assertNull(HeroCardLogic.verdictLine(review.copy(verdict = "approved", verdict_warnings = emptyList()), str))
        assertFalse(HeroCardLogic.showHeard(review.copy(verdict = "approved", verdict_warnings = emptyList())))
        // an uploaded sample has no verdict line
        assertNull(HeroCardLogic.verdictLine(review.copy(source = "uploaded"), str))
    }

    @Test fun `verdict retry_needed on the tail - no pin, no override, seconds and the extra words`() {
        val retry = VoiceCandidate(
            name = "c3.wav", status = "ready", source = "designed", verification = "failed", verdict = "retry_needed",
            verification_problems = listOf("tail_excess"), overridable = false,
            tail_check = VoiceEdgeCheck("retry_needed", 2.0, 1.6, listOf("Угу.")),
        )
        val line = HeroCardLogic.verdictLine(retry, str)!!
        assertFalse(line.review)
        assertEquals("после последнего слова лишнее «Угу.», 2.0 с", line.text)
        assertFalse(HeroCardLogic.canPin(retry, false))
        assertFalse(HeroCardLogic.canOverride(retry, false))
    }

    @Test fun `verdict fields are read from the list answer, a review candidate is pinned without override`() = runBlocking {
        answer(body = """{"candidates":[{"name":"c2.wav","status":"ready","source":"designed","verification":"passed","verdict":"review",
            "verdict_warnings":["head_review"],"head_check":{"status":"review","raw_sec":1.2,"excess_sec":0.8,"extra_words":["В"]},
            "tail_check":{"status":"ok","raw_sec":0.4,"excess_sec":0,"extra_words":[]},"transcript_cer_review_max":0.08}],"pending":false}""")
        val c = controller()
        c.loadCandidates()
        val got = c.candidates!!.single()
        assertEquals("review", got.verdict)
        assertEquals(listOf("head_review"), got.verdict_warnings)
        assertEquals(VoiceEdgeCheck("review", 1.2, 0.8, listOf("В")), got.head_check)
        assertEquals(0.08, got.transcript_cer_review_max!!, 1e-9)
        server.takeRequest()
        answer(body = """{"saved":true}""")
        answer(body = """{"candidates":[],"pending":false}""")
        c.pin(got, null)
        assertEquals(JsonParser.parseString("""{"name":"c2.wav","locked":true}"""), JsonParser.parseString(server.takeRequest().body.readUtf8()))
    }

    // ── AUTO_VOICE_REFERENCE.md (2026-12-06) ─────────────────────────────

    private fun autoYura(verdict: String) = HeroFixtures.hero(
        """{"id":"yura","name":"Юра","voice":{"timbre":"T","reference":{"file":"voices/yura/auto-1-1.wav","sha256":"${"a".repeat(64)}","locked":true,"origin":"auto","verdict":"$verdict"},"reference_state":"ok"}}""")

    @Test fun `auto reference - grid mark, card badges, Replace instead of Unpin`() {
        assertEquals("review", HeroCardLogic.autoVoiceMark(autoYura("review")))
        assertEquals("auto", HeroCardLogic.autoVoiceMark(autoYura("approved")))
        assertNull(HeroCardLogic.autoVoiceMark(HeroFixtures.yura))
        val vb = HeroCardLogic.voiceBlock(autoYura("review"), emptyList(), false, false, false, false)
        assertTrue(vb.auto); assertTrue(vb.listen); assertFalse(vb.broken)
        val plain = HeroCardLogic.voiceBlock(HeroFixtures.yura, emptyList(), false, false, false, false)
        assertFalse(plain.auto); assertFalse(plain.listen)
        // the list may say it too (hero data not yet re-read)
        assertTrue(HeroCardLogic.voiceBlock(HeroFixtures.yura, emptyList(), false, false, false, false, false, "auto", "review", false).listen)
        assertTrue(HeroCardLogic.voiceBlock(HeroFixtures.yura, emptyList(), false, false, false, false, false, null, null, true).broken)
        assertEquals(3 to 2, HeroCardLogic.autoCandidateKey(VoiceCandidate(name = "auto-3-2.wav", origin = "auto", auto = com.example.animastor.repository.VoiceAutoKey(3, 2))))
        val src = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        assertTrue(src.contains("if (vb.auto) \"hero_ref_replace\" else \"hero_ref_unpin\""))
    }

    @Test fun `Create again - POST auto-reset by a click, then the list is re-read`() = runBlocking {
        answer(body = """{"saved":true,"unpinned":true}""")
        answer(body = """{"candidates":[]}""")
        val c = controller()
        assertTrue(c.resetAuto())
        val r = server.takeRequest()
        assertEquals("POST", r.method)
        assertEquals("/api/v1/book/b1/heroes/yura/voice/auto-reset", r.path)
        assertTrue(c.resetDone)
        assertEquals("/api/v1/book/b1/heroes/yura/voice/candidates", server.takeRequest().path)
    }

    @Test fun `Regenerate N scenes - affected is a read, the click sends one generate command`() = runBlocking {
        answer(body = """{"count":2,"scenes":[{"chapter_id":"ch1","scene_id":"s1","video_ready":true},{"chapter_id":"ch1","scene_id":"s2","video_ready":false}],"layers":["audio","video"]}""")
        val c = controller()
        c.loadAffected()
        val read = server.takeRequest()
        assertEquals("GET", read.method)
        assertEquals("/api/v1/book/b1/heroes/yura/voice/affected", read.path)
        assertEquals(2, c.affected?.count)
        answer(body = """{"command_id":"cmd1","existing":false}""")
        assertTrue(c.regenerateAffected(HeroCardLogic.clickAction("hero_card.voice_regenerate")))
        val r = server.takeRequest()
        assertEquals("POST", r.method)
        assertEquals("/api/v1/book/b1/generate", r.path)
        val body = JsonParser.parseString(r.body.readUtf8()).asJsonObject
        assertEquals(JsonParser.parseString("""{"level":"scenes","scene_ids":["s1","s2"]}"""), body.get("scope"))
        assertEquals(JsonParser.parseString("""["audio","video"]"""), body.get("layers"))
        assertEquals("missing", body.get("mode").asString)
        assertTrue(body.get("client_action_id").asString.isNotEmpty())
        assertNull(c.affected)
    }

    @Test fun `affected is not read without a pinned reference`() = runBlocking {
        val c = controller(HeroFixtures.hero("""{"id":"mute","name":"М","voice":{"timbre":"T"}}"""))
        c.loadAffected()
        assertEquals(0, server.requestCount)
        assertNull(c.affected)
    }

    // ── Owner addendum items 6–8: zoom, creating dots, Generator nav pulse ──

    @Test fun `item 8 - a portrait series keeps its command_id for the nav pulse`() = runBlocking {
        answer(body = """{"command_id":"cmd-1","existing":false}""")
        answer(body = """{"candidates":[],"pending":false}""")
        val c = controller()
        assertTrue(c.createPortraits("base", HeroCardLogic.clickAction(HeroCardLogic.SOURCE_IMAGE_DESIGN)))
        assertEquals("cmd-1", c.lastSeriesCommandId)
        assertEquals("cmd-1", HeroCardLogic.commandIdOf(JsonParser.parseString("""{"command_id":"cmd-1"}""")))
        assertNull(HeroCardLogic.commandIdOf(JsonParser.parseString("""{"existing":true}""")))
        assertNull(HeroCardLogic.commandIdOf(null))
        // The card hands the id to the host, the host arms the Generator nav pulse.
        val dialog = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        assertTrue(dialog.contains("onSeriesStarted(cid)"))
        val edit = File("src/main/java/com/example/animastor/ui/EditFragment.kt").readText()
        assertTrue(edit.contains("onSeriesStarted = { commandId -> viewModel.noteHeroSeriesStarted(commandId) }"))
        val vm = File("src/main/java/com/example/animastor/ui/GenerateViewModel.kt").readText()
        assertTrue(vm.contains("fun noteHeroSeriesStarted(commandId: String?)"))
        assertTrue(vm.contains("GenerationStatus.RUNNING"))
        assertTrue(vm.contains("_repository.getGenerateProgress(bid)"))
        assertTrue(vm.contains("GenerationStatus.SUCCESS"))
        assertTrue(vm.contains("GenerationStatus.ERROR"))
        assertEquals(1500L, com.example.animastor.ui.GenerateViewModel.HERO_SERIES_POLL_MS)
    }

    @Test fun `items 6 and 7 - zoom closes by X, outside, Esc and Back, pending candidates show Creating dots`() {
        val dialog = File("src/main/java/com/example/animastor/ui/heroes/HeroCardDialog.kt").readText()
        assertTrue(dialog.contains("private fun showHeroZoom(load: suspend () -> ByteArray, label: String)"))
        assertTrue(dialog.contains("R.layout.dialog_edit_zoom"))
        assertTrue(dialog.contains("R.id.zoomBackdrop") && dialog.contains("R.id.zoomClose"))
        assertTrue(dialog.contains("KeyEvent.KEYCODE_BACK") && dialog.contains("KeyEvent.KEYCODE_ESCAPE"))
        assertTrue(dialog.contains("HeroCreatingDots.create(ctx, squareDp = 64)"))
        assertTrue(dialog.contains("HeroCreatingDots.create(ctx, matchWidth = true)"))
        // Reduced motion: the system animator scale 0 turns the dot animation off.
        assertFalse(HeroCreatingDots.shouldAnimate(0f))
        assertTrue(HeroCreatingDots.shouldAnimate(1f))
        val dots = File("src/main/java/com/example/animastor/ui/heroes/HeroCreatingDots.kt").readText()
        assertTrue(dots.contains("ANIMATOR_DURATION_SCALE"))
        assertTrue(dots.contains("repeatCount = ObjectAnimator.INFINITE"))
        for (path in listOf("src/main/res/values/strings.xml", "src/main/res/values-ru/strings.xml")) {
            val xml = File(path).readText()
            assertTrue(path, xml.contains("name=\"hero_img_cand_creating\""))
        }
        assertTrue(File("src/main/res/values-ru/strings.xml").readText().contains(">Создаётся</string>"))
        assertTrue(File("src/main/res/values/strings.xml").readText().contains(">Creating</string>"))
    }
}
