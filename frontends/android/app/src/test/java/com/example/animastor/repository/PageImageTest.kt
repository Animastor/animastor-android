package com.example.animastor.repository

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** The page picture of the editor carousel: the scene-media route, revalidated by ETag. */
class PageImageTest {

    private val server = MockWebServer()
    private val repo by lazy {
        Repository(
            Retrofit.Builder().baseUrl(server.url("/"))
                .addConverterFactory(GsonConverterFactory.create())
                .build().create(BackendApi::class.java)
        )
    }

    @After fun tearDown() = server.shutdown()

    private fun png(vararg b: Byte, etag: String) =
        MockResponse().setHeader("ETag", etag).setBody(Buffer().write(b))

    @Test fun `a regenerated page is shown, an unchanged one is not downloaded again, 404 is not generated`() = runBlocking {
        server.enqueue(png(1, 2, etag = "\"a\""))
        server.enqueue(MockResponse().setResponseCode(304))
        server.enqueue(png(3, 4, etag = "\"b\""))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(404))
        suspend fun get() = repo.getPageImage("b1", "pg-1", "build_b1")

        assertArrayEquals(byteArrayOf(1, 2), get())
        server.takeRequest().let {
            assertEquals("/api/v1/scene/b1/_pages/pg-1/image?build_id=build_b1", it.path)
            assertNull(it.getHeader("If-None-Match"))
        }
        assertArrayEquals(byteArrayOf(1, 2), get())
        assertEquals("\"a\"", server.takeRequest().getHeader("If-None-Match"))
        assertArrayEquals(byteArrayOf(3, 4), get())
        assertArrayEquals(byteArrayOf(3, 4), get()) // a server hiccup keeps the picture
        assertNull(get())
    }
}
