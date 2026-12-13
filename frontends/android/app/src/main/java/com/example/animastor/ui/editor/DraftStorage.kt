package com.example.animastor.ui.editor

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.Executor

// ═══════════════════════════════════════════════════════════════
//  The draft on disk (EDITOR_LAYOUT_V2.md §6.1, решение П4) — pure JVM
// ═══════════════════════════════════════════════════════════════
//  One JSON file per book: {"v":1,"entries":{target:{field:{value,base}}}} —
//  the same shape web keeps in localStorage. Written to a temporary file and
//  renamed, so a killed process leaves either the old draft or the new one.
//  Any failure → the draft works from memory.
// ═══════════════════════════════════════════════════════════════

interface DraftStorage {
    fun read(bookId: String): DraftEntries
    /** Empty entries remove the stored draft. Never throws. */
    fun write(bookId: String, entries: DraftEntries)
}

object DraftJson {
    private const val VERSION = 1

    fun encode(entries: DraftEntries): String {
        val targets = JsonObject()
        for ((key, fields) in entries) {
            val target = JsonObject()
            for ((field, e) in fields) {
                target.add(field, JsonObject().apply { addProperty("value", e.value); addProperty("base", e.base) })
            }
            targets.add(key, target)
        }
        return JsonObject().apply { addProperty("v", VERSION); add("entries", targets) }.toString()
    }

    /** Broken text, another version or an odd entry — skipped, never an exception. */
    fun decode(text: String): DraftEntries = runCatching {
        val root = JsonParser.parseString(text).asJsonObject
        if (root.get("v")?.asInt != VERSION) return emptyMap()
        val out = linkedMapOf<String, Map<String, DraftEntry>>()
        for ((key, target) in root.getAsJsonObject("entries").entrySet()) {
            if (!target.isJsonObject) continue
            val fields = linkedMapOf<String, DraftEntry>()
            for ((field, raw) in target.asJsonObject.entrySet()) {
                val e = raw as? JsonObject ?: continue
                fields[field] = DraftEntry(e.text("value") ?: continue, e.text("base") ?: continue)
            }
            if (fields.isNotEmpty()) out[key] = fields
        }
        out
    }.getOrDefault(emptyMap())

    private fun JsonObject.text(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
}

/**
 * Files in [dir]. Writing goes through [io] (one background thread in the app),
 * a burst of keystrokes writes the last text only; [read] sees what is still
 * waiting to be written.
 */
class FileDraftStorage(private val dir: File, private val io: Executor) : DraftStorage {
    private val lock = Any()
    private val waiting = HashMap<String, DraftEntries>()

    private fun fileOf(bookId: String) = File(dir, "draft-${URLEncoder.encode(bookId, "UTF-8")}.json")

    override fun read(bookId: String): DraftEntries {
        synchronized(lock) { waiting[bookId]?.let { return it.withoutServer() } }
        return runCatching { fileOf(bookId).takeIf { it.exists() }?.readText() }.getOrNull()?.let(DraftJson::decode).orEmpty()
    }

    /** A restored draft is compared with the server again (§6.3). */
    private fun DraftEntries.withoutServer(): DraftEntries =
        mapValues { (_, fields) -> fields.mapValues { (_, e) -> DraftEntry(e.value, e.base) } }

    override fun write(bookId: String, entries: DraftEntries) {
        val queued = synchronized(lock) { waiting.put(bookId, entries) != null }
        if (queued) return
        runCatching { io.execute { flush(bookId) } }.onFailure { flush(bookId) }
    }

    private fun flush(bookId: String) {
        // The entries stay in `waiting` until they are on disk: a read in between must see them.
        while (true) {
            val entries = synchronized(lock) { waiting[bookId] } ?: return
            save(fileOf(bookId), entries)
            synchronized(lock) { if (waiting[bookId] === entries) { waiting.remove(bookId); return } }
        }
    }

    private fun save(file: File, entries: DraftEntries) {
        if (entries.isEmpty()) { runCatching { file.delete() }; return }
        val tmp = File(dir, file.name + ".tmp")
        try {
            dir.mkdirs()
            FileOutputStream(tmp).use { out ->
                out.write(DraftJson.encode(entries).toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) throw java.io.IOException("rename failed")
        } catch (e: Exception) {
            // No space or no access: an old copy must not come back instead of this draft.
            runCatching { tmp.delete() }
            runCatching { file.delete() }
        }
    }
}
