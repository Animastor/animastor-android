package com.example.animastor.ui.editor

import com.example.animastor.repository.BookData
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The screen side of the draft: the blocks «passport in this scene» (web
 * SceneLookPatch.tsx) and the rule «no copy of a field outside the draft».
 */
class EditorScreenTest {
    private val scene = Targets.scene("ch-0", "sc-1")
    private val rows = mutableMapOf<String, List<LookRow>>()

    private fun store(participants: List<String>, patch: String? = null): DraftStore {
        val base = draftBook()
        val book: BookData = base.copy(chapters = base.chapters!!.map { ch ->
            ch.copy(scenes = ch.scenes!!.map { sc ->
                if (sc.scene_id != "sc-1") sc
                else Gson().fromJson("""{"look_patch":${patch ?: "null"}}""", com.example.animastor.repository.Scene::class.java)
                    .let { sc.copy(participants = participants, look_patch = it.look_patch) }
            })
        })
        return DraftStore(MemoryDraftStorage()).apply { activate("b1"); reconcile(book) }
    }

    private fun blocks(s: DraftStore) = LookPatchRows(s, scene, rows)

    @Test fun `look blocks - the stored ones and one free while there are heroes left`() {
        val one = blocks(store(listOf("yura"), """{"yura":{"clothes":"coat"}}"""))
        assertEquals(1, one.limit())
        assertEquals(listOf("yura"), one.shown().map { it.id })
        val two = blocks(store(listOf("yura", "anna"), """{"yura":{"clothes":"coat"}}"""))
        assertEquals(listOf("yura", "?1"), two.shown().map { it.id })
        val unknown = blocks(store(emptyList()))
        assertEquals(null, unknown.limit())
        assertEquals(listOf(LookRow("?1", "")), unknown.shown())
    }

    @Test fun `look blocks - values typed before the hero id move to the hero, an invalid id sends them back`() {
        val s = store(emptyList())
        val b = blocks(s)
        b.setValue(0, "clothes", "red coat")
        assertEquals(setOf("look_patch.?1.clothes"), s.entries[scene]!!.keys)
        b.rename(0, "Юра") // not an id yet: the text is kept, the values stay
        assertEquals(LookRow("?1", "Юра"), b.shown()[0])
        b.rename(0, "yura")
        assertEquals(mapOf("look_patch.yura.clothes" to DraftEntry("red coat", "")), s.entries[scene])
        assertEquals(listOf("yura", "?1"), b.shown().map { it.id })
        b.rename(0, "yura !")
        assertEquals("red coat", b.valueOf(b.shown()[0].id, "clothes"))
        assertTrue(s.entries[scene]!!.keys.single().startsWith("look_patch.?"))
        // Two blocks of one hero would write into each other.
        b.rename(0, "yura"); b.setValue(1, "clothes", "hat"); b.rename(1, "yura")
        assertEquals(listOf("yura", "?1"), b.shown().map { it.id })
    }

    @Test fun `look blocks - another hero in a stored block clears the old one and sets the new one`() {
        val s = store(listOf("yura", "anna"), """{"yura":{"clothes":"coat"}}""")
        blocks(s).rename(0, "anna")
        assertEquals(mapOf("look_patch.yura.clothes" to DraftEntry("", "coat"), "look_patch.anna.clothes" to DraftEntry("coat", "")), s.entries[scene])
        blocks(s).rename(0, "yura") // back — nothing is unsaved
        assertEquals(0, s.count)
    }

    @Test fun `a field shows the draft, then the server, and an unknown target is empty`() {
        val s = store(listOf("yura"))
        assertEquals("Повесть", s.fieldValue(Targets.BOOK, "title"))
        s.setField(Targets.BOOK, "title", "Роман")
        assertEquals("Роман", s.fieldValue(Targets.BOOK, "title"))
        s.setField(Targets.BOOK, "title", "Повесть")
        assertEquals(0, s.count)
        s.reconcile(draftBook(title = "Другая"))
        assertEquals("Другая", s.fieldValue(Targets.BOOK, "title"))
        assertEquals("", s.fieldValue(Targets.unit("no", "no", "no"), "text"))
    }

    private fun source(name: String) = File("src/main/java/com/example/animastor/ui/$name").readText()

    @Test fun `EditFragment keeps no copy of a field, no «Сохранить» and no PATCH of its own`() {
        val src = source("EditFragment.kt")
        for (gone in listOf("fieldValues", "fieldBase", "patchScene", "patchPage", "patchLocation", "patchBookMetadata", "PassportOverrideBlock",
            "saveButton", "bindSave", "saveDraft", "TabLayout", "propertyTabs", "entityAddButton")) {
            assertFalse(gone, src.contains(gone))
        }
        // The triggers of §6.5: the background, another element, sheet or screen.
        assertTrue(src.substringAfter("fun onStop()").take(120).contains("editor.saver.start()"))
        assertTrue(src.substringAfter("fun leavePlace()").take(160).contains("editor.saver.autosave()"))
        for (f in listOf("fun onSheetClosed()", "fun onScreenClosed(")) assertTrue(f, src.substringAfter(f).take(260).contains("editor.saver.autosave()"))
        for (f in listOf("fun goToTapeItem(", "fun openFrame(", "fun openScreen(", "fun onHiddenChanged(")) assertTrue(f, src.substringAfter(f).take(160).contains("leavePlace()"))
        // Every read of the book goes through readBook → acceptBook, i.e. through the draft.
        assertEquals(1, Regex("repository\\.getBook\\(").findAll(src).count())
    }

    @Test fun `every way out of the open book asks first`() {
        for (f in listOf("MainActivity.kt", "FileFragment.kt")) {
            val src = source(f)
            for (call in listOf(".importBookFromFile(", ".createBlankBook(")) {
                var at = src.indexOf(call)
                while (at >= 0) {
                    assertTrue("$f $call", src.substring(0, at).takeLast(250).contains("leaveBookThen"))
                    at = src.indexOf(call, at + 1)
                }
            }
        }
        assertTrue(source("LibraryFragment.kt").substringBefore("openBookById(").takeLast(300).contains("confirmLeaveBook()"))
        assertTrue(source("MyBookActions.kt").substringBefore("repository.deleteBook(").contains("confirmLeaveBook()"))
        assertTrue(source("MyBookActions.kt").contains("store.forget(bookId)"))
    }
}
