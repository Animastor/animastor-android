package com.example.animastor.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Following the changes of a book made elsewhere (EDITOR_LAYOUT_V2.md §6.3): the
 * stream, its breaks, the polling fallback and an older backend. Same cases as
 * web features/editor/bookEvents.test.ts.
 */
class BookEventsTest {
    private val paths = CopyOnWriteArrayList<String>()
    /** What GET /events answers with, in turn; the last one repeats. */
    @Volatile private var streams: List<MockResponse> = emptyList()
    @Volatile private var version = MockResponse().setResponseCode(404)
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            private val n = AtomicInteger()
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths += request.path!!.substringAfterLast('/')
                if (request.path!!.endsWith("/version")) return version
                return streams[minOf(n.getAndIncrement(), streams.size - 1)]
            }
        }
    }
    private val foreign = AtomicInteger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val times = BookEvents.Times(reconnect = 80, poll = 80, ready = 1_500, silence = 5_000, settle = 40)
    private val events by lazy { BookEvents(OkHttpClient(), server.url("/").toString(), times) }

    @After fun stop() { scope.cancel(); runCatching { server.shutdown() } }

    private fun follow(book: String = "b1"): Job = scope.launch { events.follow(book) { foreign.incrementAndGet() } }
    private fun code(code: Int) = MockResponse().setResponseCode(code).setBody("{}")
    private fun number(v: Int) = MockResponse().setBody("""{"version":$v}""")
    private fun ready(v: Int) = """data: {"type":"ready","version":$v}""" + "\n\n"
    private fun change(v: Int, client: String?) =
        """data: {"type":"book_changed","book_id":"b1","version":$v,"targets":[]""" + (client?.let { ""","client_id":"$it"""" } ?: "") + "}\n\n"
    /** [open] — the stream stays open after the body, as the real one does. */
    private fun stream(body: String, open: Boolean = true) = MockResponse()
        .setHeader("Content-Type", "text/event-stream").removeHeader("Content-Length").setBody(": hi\n\n$body")
        .setHeader("Transfer-Encoding", "identity").removeHeader("Content-Length")
        .setSocketPolicy(if (open) SocketPolicy.KEEP_OPEN else SocketPolicy.DISCONNECT_AT_END)

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 4_000
        while (!ok()) { assertTrue("$what: $paths, foreign=${foreign.get()}", System.currentTimeMillis() < end); Thread.sleep(5) }
    }
    private fun asked(what: String) = paths.count { it == what }

    @Test fun `an edit of another client - one re-read, a burst too`() {
        streams = listOf(stream(ready(10) + change(11, "web-other") + change(12, "web-other") + change(13, null)))
        follow()
        until("re-read") { foreign.get() == 1 }
        Thread.sleep(200)
        assertEquals(listOf(1, 1, 0), listOf(foreign.get(), asked("events"), asked("version")))
    }

    @Test fun `our own edit - nothing, also not after a reconnect`() {
        streams = listOf(stream(ready(10) + change(11, ClientId.value), open = false), stream(ready(11)))
        follow()
        until("reconnect") { asked("events") == 2 }
        Thread.sleep(200)
        assertEquals(0, foreign.get())
    }

    @Test fun `a broken stream - again after a pause, what changed meanwhile is noticed`() {
        streams = listOf(stream(ready(10), open = false), stream(ready(12)))
        follow()
        until("re-read") { foreign.get() == 1 }
        assertEquals(listOf(2, 0), listOf(asked("events"), asked("version")))
    }

    @Test fun `no stream - the version is polled, the stream is taken back when it works`() {
        streams = listOf(code(503)); version = number(10)
        follow()
        until("polling") { asked("version") >= 3 }
        until("learned late") { foreign.get() == 1 }
        version = number(11)
        until("a change") { foreign.get() == 2 }
        streams = listOf(stream(ready(11)))
        Thread.sleep(400)
        val polls = asked("version")
        Thread.sleep(300)
        assertEquals(listOf(polls, 2), listOf(asked("version"), foreign.get()))
    }

    @Test fun `an older backend, no right, not signed in - silence`() {
        for (c in listOf(404, 403, 401)) {
            paths.clear(); streams = listOf(code(c)); version = code(c)
            val job = follow("b$c")
            until("$c ends") { job.isCompleted }
            assertEquals(listOf("events", "events", "version"), paths.toList())
        }
        assertEquals(0, foreign.get())
    }

    @Test fun `a hidden editor - no stream, and what it missed is noticed when it is back`() {
        streams = listOf(stream(ready(10)), stream(ready(14)))
        val first = follow()
        until("open") { asked("events") == 1 }
        Thread.sleep(200)
        first.cancel()
        Thread.sleep(300)
        assertEquals(listOf(1, 0), listOf(asked("events"), foreign.get()))
        follow()
        until("re-read") { foreign.get() == 1 }
    }

    @Test fun `a change reported to nobody because the editor was hidden - reported when it is back`() {
        val slow = BookEvents(OkHttpClient(), server.url("/").toString(), times.copy(settle = 600))
        streams = listOf(stream(ready(10) + change(11, "web-other")), stream(ready(11)))
        val first = scope.launch { slow.follow("b1") { foreign.incrementAndGet() } }
        until("open") { asked("events") == 1 }
        Thread.sleep(250)
        first.cancel()
        assertEquals(0, foreign.get())
        scope.launch { slow.follow("b1") { foreign.incrementAndGet() } }
        until("re-read") { foreign.get() == 1 }
    }

    @Test fun `X-Client-Id - on writes only, in the form the server accepts`() {
        assertTrue(Regex("[A-Za-z0-9_-]{8,64}").matches(ClientId.value))
        assertTrue(RetrofitClient.httpClient.interceptors.any { it is ClientIdInterceptor })
        assertTrue(RetrofitClient.streamHttpClient.interceptors.any { it is ClientIdInterceptor })
        streams = listOf(code(200))
        val http = OkHttpClient.Builder().addInterceptor(ClientIdInterceptor()).build()
        for (method in listOf("POST", "PUT", "PATCH", "DELETE", "GET")) {
            http.newCall(Request.Builder().url(server.url("/x")).method(method, if (method == "GET") null else "{}".toRequestBody()).build()).execute().close()
            val sent = server.takeRequest().getHeader(ClientId.HEADER)
            if (method == "GET") assertNull(sent) else assertEquals(method, ClientId.value, sent)
        }
    }

    @Test fun `401 of the events does not open the sign-in window`() {
        assertEquals(listOf(false, false, true, true), listOf("/events", "/version", "", "/versions")
            .map { LoginRequiredInterceptor.isLoginRequired("/api/v1/book/b1$it", 401) })
    }
}
