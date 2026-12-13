package com.example.animastor.ui.editor

import com.example.animastor.repository.BookData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ═══════════════════════════════════════════════════════════════
//  The one draft of the editor (EDITOR_LAYOUT_V2.md §6) — pure, JVM-tested
// ═══════════════════════════════════════════════════════════════
//  What the person typed and has not saved yet, for the whole open book.
//
//    key = target + field;  entry = typed value + the server value it started from
//
//   - typed back to the server value → the entry leaves the draft;
//   - an untouched field is not here at all and follows the server;
//   - the server value under an entry changed (`server` is set) → a conflict the
//     person resolves; the typed text is never overwritten silently (§6.3).
//
//  Owned by EditorViewModel, not by a screen: units, tabs, the hero card, other
//  screens and a rotation do not touch it. Every change is also written to
//  [DraftStorage] by book_id, so it survives the process (решение П4).
//  Web twin: features/editor/draftStore.ts. Main thread only.
// ═══════════════════════════════════════════════════════════════

data class DraftEntry(
    val value: String,
    val base: String,
    /** Another value appeared on the server after [base] was read. */
    val server: String? = null,
)

typealias DraftEntries = Map<String, Map<String, DraftEntry>>

data class DraftState(
    /** Book whose draft is loaded; "" — no book. */
    val bookId: String = "",
    val entries: DraftEntries = emptyMap(),
    /** Targets refused with 409 rev_conflict and not resolved yet. */
    val revConflicts: Set<String> = emptySet(),
) {
    /** Number of changed fields — «Не сохранено: N». */
    val count: Int get() = entries.values.sumOf { it.size }
}

class DraftStore(private val storage: DraftStorage) {
    private val _state = MutableStateFlow(DraftState())
    val state: StateFlow<DraftState> = _state.asStateFlow()

    private val _book = MutableStateFlow<BookData?>(null)

    /** The canonical book the draft was last compared with. */
    val book: StateFlow<BookData?> = _book.asStateFlow()

    /** Frame-prompt limit of GET /config (null — not known, the server decides). */
    var promptLimit: Int? = null

    val bookId: String get() = _state.value.bookId
    val entries: DraftEntries get() = _state.value.entries
    val revConflicts: Set<String> get() = _state.value.revConflicts
    val count: Int get() = _state.value.count

    // Saved values the book on screen does not show yet: between a PATCH and the
    // re-read (or after a failed re-read) the field must not jump back.
    private var overlay: Map<String, Map<String, String>> = emptyMap()

    // Values of the request being sent. A field typed back to its old value
    // meanwhile is still a change: the server is about to hold the sent one.
    private var inflightKey: String? = null
    private var inflight: Map<String, String> = emptyMap()
    private var stale = false

    // `rev` the server named last, by revTarget: the answers of a save come before the
    // re-read, and the next request of the same scene must already carry it.
    private var revs: Map<String, Int> = emptyMap()

    // ── The field being typed into (§6.5: it is not sent meanwhile) ──────
    private var typing: Pair<Any, () -> String?>? = null

    /** The place (`target|field`) of the text field with the focus; null — none, or it is not a draft field. */
    fun typingPlace(): String? = typing?.second?.invoke()

    /** A field lost the focus: the trigger of the automatic save. */
    var onFieldLeft: () -> Unit = {}

    fun fieldEntered(owner: Any, place: () -> String?) { typing = owner to place }

    fun fieldLeft(owner: Any) {
        if (typing?.first !== owner) return
        typing = null
        onFieldLeft()
    }

    private fun isSending(key: String, field: String) = inflightKey == key && field in inflight

    // ── Changes ──────────────────────────────────────────────────────────

    private fun commit(next: DraftEntries) {
        val s = _state.value
        // A conflict of a target without edits is nobody's question any more.
        _state.value = s.copy(entries = next, revConflicts = s.revConflicts.filterTo(linkedSetOf()) { it in next })
        if (s.bookId.isNotEmpty()) storage.write(s.bookId, next)
    }

    /** Load the draft of a book (the same book — no-op); true — another book. */
    fun activate(bookId: String): Boolean {
        if (bookId == this.bookId) return false
        overlay = emptyMap()
        revs = emptyMap()
        stale = false
        _book.value = null
        _state.value = DraftState(bookId, if (bookId.isEmpty()) emptyMap() else storage.read(bookId))
        return true
    }

    /** «Не сохранять»: drop every edit of the open book. */
    fun clear() = commit(emptyMap())

    /** Forget the stored draft of a book (it was deleted). */
    fun forget(bookId: String) {
        if (bookId == this.bookId) clear() else storage.write(bookId, emptyMap())
    }

    private var serverCache: Pair<BookData, MutableMap<String, Map<String, String>>>? = null

    /** What [book] holds for a field ("" — nothing, or there is no such target). */
    fun serverValue(key: String, field: String): String {
        val book = _book.value ?: return ""
        val cache = serverCache?.takeIf { it.first === book } ?: (book to mutableMapOf<String, Map<String, String>>()).also { serverCache = it }
        return cache.second.getOrPut(key) { DraftFields.serverFields(book, key).orEmpty() }[field].orEmpty()
    }

    fun entryOf(key: String, field: String): DraftEntry? = entries[key]?.get(field)

    /** What a field shows: the typed text, else the saved one, else the server's. */
    fun fieldValue(key: String, field: String, server: String): String =
        entryOf(key, field)?.value ?: overlay[key]?.get(field) ?: server

    fun fieldValue(key: String, field: String): String = fieldValue(key, field, serverValue(key, field))

    /** Every field of a target as the form shows it. */
    fun formOf(key: String, server: Map<String, String>): Map<String, String> =
        server + overlay[key].orEmpty() + entries[key].orEmpty().mapValues { it.value.value }

    fun setField(key: String, field: String, value: String, server: String) {
        val was = entryOf(key, field)
        val base = was?.base ?: overlay[key]?.get(field) ?: server
        val back = value == (was?.server ?: base)
        val next = if (back && !isSending(key, field)) null else DraftEntry(value, base, was?.server)
        if (next != was) commit(entries.withField(key, field, next))
    }

    fun setField(key: String, field: String, value: String) = setField(key, field, value, serverValue(key, field))

    /** Drop the edits of deleted targets. */
    fun dropTargets(match: (String) -> Boolean) = commit(entries.filterKeys { !match(it) })

    fun countTargets(match: (String) -> Boolean): Int = entries.entries.sumOf { if (match(it.key)) it.value.size else 0 }

    // ── Server copy ──────────────────────────────────────────────────────

    /** The book may have changed since [book] was read: re-read before sending. */
    fun markBookStale() { stale = true }
    val needsBook: Boolean get() = stale || _book.value == null

    /**
     * A fresh GET /book: typed text stays, an entry equal to the server leaves,
     * an entry whose start value changed becomes a conflict. [own] — fields
     * (`target|field`) this client has just saved: the server may have normalised
     * them, that is not a conflict. Entries of a vanished target stay until the
     * person removes them.
     */
    fun reconcile(fresh: BookData, own: Set<String> = emptySet()) {
        overlay = emptyMap()
        stale = false
        var next = entries
        for ((key, fields) in entries) {
            val server = DraftFields.serverFields(fresh, key) ?: continue
            for ((field, e) in fields) {
                if (isSending(key, field)) continue // commitSend / failSend settles it
                val now = server[field].orEmpty()
                next = next.withField(key, field, when {
                    now == e.value -> null
                    now == e.base || placeOf(key, field) in own -> DraftEntry(e.value, now)
                    else -> DraftEntry(e.value, e.base, now)
                })
            }
        }
        if (next != entries) commit(next)
        _book.value = fresh
    }

    /** True when the target of an edit does not exist on the server any more. */
    fun isGone(key: String): Boolean = _book.value?.let { DraftFields.serverFields(it, key) == null } ?: false

    fun hasConflict(key: String, field: String): Boolean = entryOf(key, field)?.server != null

    /** «Взять с сервера» — one field, or every field of the target. */
    fun takeServer(key: String, field: String? = null) {
        if (field == null) return dropTargets { it == key }
        val next = entries.withField(key, field, null)
        settleRev(key, next)
        commit(next)
    }

    private fun dropRevConflict(key: String) {
        _state.value = _state.value.let { it.copy(revConflicts = it.revConflicts - key) }
    }

    /**
     * The answer about the last conflicting field answers the refusal of its target
     * too: the other fields stand on the values the server still holds.
     */
    private fun settleRev(key: String, next: DraftEntries) {
        if (next[key].orEmpty().values.none { it.server != null }) dropRevConflict(key)
    }

    /** «Оставить моё»: the typed text now stands on the fresh server value. */
    fun keepMine(key: String, field: String? = null) {
        var next = entries
        for ((f, e) in entries[key].orEmpty()) {
            if ((field == null || f == field) && e.server != null) next = next.withField(key, f, DraftEntry(e.value, e.server))
        }
        if (field == null) dropRevConflict(key) else settleRev(key, next)
        commit(next)
    }

    fun markRevConflict(key: String) {
        _state.value = _state.value.let { it.copy(revConflicts = it.revConflicts + key) }
    }

    /** At this field the refusal of the whole target is asked about: the first edited one, when no field has a conflict of its own. */
    fun asksForTarget(key: String, field: String): Boolean {
        val fields = entries[key].orEmpty()
        return key in revConflicts && fields.keys.firstOrNull() == field && fields.values.none { it.server != null }
    }

    /**
     * `if_rev` of a request (§6.3): the rev the edits of the target stand on — that
     * of the book they were compared with, or a newer one from an answer. null for
     * other targets and for a backend without `rev`.
     */
    fun ifRev(key: String): Int? {
        val revKey = DraftFields.revTarget(key) ?: return null
        val read = _book.value?.let { DraftFields.bookRev(it, revKey) } ?: return null
        return maxOf(read, revs[revKey] ?: 0)
    }

    /** The rev in an answer, of a success or of a refusal. */
    fun learnRev(bookId: String, key: String, rev: Int?) {
        val revKey = DraftFields.revTarget(key) ?: return
        if (rev != null && bookId == this.bookId) revs = revs + (revKey to rev)
    }

    // ── Saving (DraftSaver) ──────────────────────────────────────────────

    fun beginSend(key: String, sent: Map<String, String>) {
        inflightKey = key
        inflight = sent
    }

    private fun endSend() {
        inflightKey = null
        inflight = emptyMap()
    }

    /** The request failed: the edits stay, a field typed back meanwhile leaves. */
    fun failSend(key: String) {
        endSend()
        var next = entries
        for ((f, e) in entries[key].orEmpty()) if (e.value == e.base && e.server == null) next = next.withField(key, f, null)
        if (next != entries) commit(next)
    }

    /** The server holds [sent] now; what was typed during the request stays. */
    fun commitSend(bookId: String, key: String, sent: Map<String, String>) {
        endSend()
        val open = bookId == this.bookId
        var next = if (open) entries else storage.read(bookId)
        for ((field, value) in sent) {
            val e = next[key]?.get(field) ?: continue
            next = next.withField(key, field, if (e.value == value) null else DraftEntry(e.value, value))
        }
        if (!open) { storage.write(bookId, next); return }
        overlay = overlay + (key to (overlay[key].orEmpty() + sent))
        commit(next)
    }

    companion object {
        /** One place of the draft — the key of a field on screen. */
        fun placeOf(key: String, field: String): String = "$key|$field"

        private fun DraftEntries.withField(key: String, field: String, entry: DraftEntry?): DraftEntries {
            val fields = LinkedHashMap(this[key].orEmpty())
            if (entry != null) fields[field] = entry else fields.remove(field)
            val next = LinkedHashMap(this)
            if (fields.isNotEmpty()) next[key] = fields else next.remove(key)
            return next
        }
    }
}
