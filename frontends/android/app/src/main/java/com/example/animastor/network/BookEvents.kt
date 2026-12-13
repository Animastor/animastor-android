package com.example.animastor.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * «The book was changed elsewhere» (EDITOR_LAYOUT_V2.md §6.3): the editor follows
 * `GET /book/{id}/events` while it is on screen. Contract — EDITOR_ENTITY_CRUD.md
 * «События книги». Web twin: features/editor/bookEvents.ts.
 *
 *  - an event of another client → `onForeign`; an event with our own X-Client-Id
 *    only moves the version forward;
 *  - the stream broke → again after a pause; `ready` brings the version, so what
 *    was missed meanwhile is noticed — also while the editor was hidden: the
 *    version is kept between two [follow] calls of one book;
 *  - the stream cannot be opened twice in a row → `GET /version` every 30 s, and
 *    the stream is tried again before each of these;
 *  - the server has neither (an older backend), or the book is not ours → silence.
 *
 * [follow] is called from one coroutine at a time (the main thread).
 */
class BookEvents(client: OkHttpClient, baseUrl: String, private val times: Times = Times()) {

    /** Pauses, ms. Tests shorten them. */
    data class Times(
        val reconnect: Long = 3_000,
        val poll: Long = 30_000,
        /** A stream without a `ready` by then is held back by something on the way. */
        val ready: Long = 10_000,
        /** The server sends a heartbeat every 25 s. */
        val silence: Long = 60_000,
        /** A burst of edits is one re-read. */
        val settle: Long = 300,
    )

    // Its own dispatcher: a stream open for an hour must not take one of the five
    // slots the app has for requests to the server.
    private val http = client.newBuilder().dispatcher(Dispatcher()).readTimeout(times.silence, TimeUnit.MILLISECONDS).build()
    private val root = baseUrl.trimEnd('/') + "/api/v1/book/"

    private var book = ""
    /** The version everything up to which is on screen or on its way there. */
    private var known: Long? = null
    /** A change that [follow] was stopped before reporting. */
    private var owed = false

    /** Follows [bookId] until cancelled, or until the server has nothing to say about it. */
    suspend fun follow(bookId: String, onForeign: () -> Unit) {
        if (bookId != book) { book = bookId; known = null; owed = false }
        val changes = Channel<Unit>(Channel.CONFLATED)
        coroutineScope {
            val reporter = launch {
                for (c in changes) {
                    while (withTimeoutOrNull(times.settle) { changes.receive() } != null) { /* a burst */ }
                    owed = false
                    onForeign()
                }
            }
            val changed = { owed = true; changes.trySend(Unit); Unit }
            if (owed) changed()
            var failures = 0
            while (true) {
                failures = if (stream(bookId, failures > 0, changed)) 0 else failures + 1
                if (failures >= 2) {
                    val (code, version) = askVersion(bookId)
                    if (code in FINAL_CODES) break
                    compare(version, true, changed)
                }
                delay(if (failures >= 2) times.poll else times.reconnect)
            }
            reporter.cancel()
        }
    }

    /**
     * The server named its version. The first one belongs to the book the editor has
     * just read — unless it took a second attempt ([late]) to learn it.
     */
    private fun compare(version: Long?, late: Boolean, changed: () -> Unit) {
        if (version == null) return
        val was = known
        known = version
        if (if (was == null) late else was != version) changed()
    }

    /** Until the stream ends. True — it worked, false — it never did. */
    private suspend fun stream(bookId: String, late: Boolean, changed: () -> Unit): Boolean = coroutineScope {
        val frames = Channel<String>(Channel.UNLIMITED)
        val request = Request.Builder().url("$root$bookId/events").header("Accept", "text/event-stream").build()
        val source = EventSources.createFactory(http).newEventSource(request, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) { frames.trySend(data) }
            override fun onClosed(eventSource: EventSource) { frames.close() }
            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) { frames.close() }
        })
        var ready = false
        val watchdog: Job = launch { delay(times.ready); frames.close() }
        try {
            for (data in frames) {
                val event = runCatching { JsonParser.parseString(data) as? JsonObject }.getOrNull() ?: continue
                when (event.text("type")) {
                    "ready" -> { ready = true; watchdog.cancel(); compare(event.long("version"), late, changed) }
                    "book_changed" -> {
                        event.long("version")?.let { known = maxOf(known ?: 0L, it) }
                        if (event.text("client_id") != ClientId.value) changed()
                    }
                }
            }
        } finally {
            watchdog.cancel()
            source.cancel()
        }
        ready
    }

    /** The HTTP code (0 — no answer) and the number. */
    private suspend fun askVersion(bookId: String): Pair<Int, Long?> = suspendCancellableCoroutine { next ->
        val call = http.newCall(Request.Builder().url("$root$bookId/version").build())
        call.timeout().timeout(PollRequests.POLL_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        next.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { next.resume(0 to null) }
            override fun onResponse(call: Call, response: Response) {
                val version = runCatching { (JsonParser.parseString(response.body!!.string()) as? JsonObject)?.long("version") }.getOrNull()
                response.close()
                next.resume(response.code to version.takeIf { response.isSuccessful })
            }
        })
    }

    private fun JsonObject.text(name: String): String? = runCatching { get(name)?.asString }.getOrNull()
    private fun JsonObject.long(name: String): Long? = runCatching { get(name)?.asLong }.getOrNull()

    private companion object {
        /** Not signed in, not our book, no such route: nothing to wait for. */
        val FINAL_CODES = setOf(401, 403, 404)
    }
}
