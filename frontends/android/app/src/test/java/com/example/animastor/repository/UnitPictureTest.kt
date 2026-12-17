package com.example.animastor.repository

import com.example.animastor.util.SimpleDiskCache
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File

/** The carousel's pictures are kept by the version on the server: a regenerated one replaces the old. */
class UnitPictureTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    @After fun tearDown() = server.shutdown()

    /** A new one — the app was started again: only the disk is left. */
    private fun repo() = Repository(
        Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(GsonConverterFactory.create()).build().create(BackendApi::class.java),
        SimpleDiskCache(tmp.root)
    )
    private suspend fun Repository.get(state: ImageState?) = getIuPreview("b1", "ch-1", "sc-1", "iu-a", "build_b1", state)
    private fun png(b: Int) = server.enqueue(MockResponse().setBody(Buffer().writeByte(b)))
    private fun of(b: Int) = byteArrayOf(b.toByte())
    private fun files() = File(tmp.root, "preview").list()!!.toList()
    private val v1 = ImageState(false, "v1")
    private val v2 = ImageState(true, "v2")

    @Test fun `a new version is loaded and shown, the old file goes away`() = runBlocking {
        png(0); png(1); png(2)
        val repo = repo()
        assertArrayEquals(of(0), repo.get(null)) // the states are on their way
        assertEquals("/api/v1/preview/b1/ch-1/sc-1/iu-a?build_id=build_b1", server.takeRequest().path)
        assertArrayEquals(of(1), repo.get(v1)) // the copy of an unknown version is not trusted
        assertEquals("/api/v1/preview/b1/ch-1/sc-1/iu-a?build_id=build_b1&v=v1", server.takeRequest().path)
        assertArrayEquals(of(1), repo.get(v1))
        assertArrayEquals(of(1), repo().get(v1))
        assertArrayEquals(of(2), repo().get(v2))
        assertEquals(3, server.requestCount)
        assertEquals(1, files().size)
        assertArrayEquals(of(2), repo().get(null)) // offline, nothing is known
        assertEquals(3, server.requestCount)
    }

    @Test fun `a hiccup keeps the old picture, 404 does not`() = runBlocking {
        png(1)
        val repo = repo()
        repo.get(v1)
        server.enqueue(MockResponse().setResponseCode(500))
        assertArrayEquals(of(1), repo.get(v2))
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(repo.get(v2))
    }

    @Test fun `no picture on the server - the copy is not shown`() = runBlocking {
        png(1)
        val repo = repo()
        repo.get(v1)
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(repo.get(ImageState(false, null)))
        png(5) // made since the states were read: shown, not kept under any version
        assertArrayEquals(of(5), repo.get(ImageState(false, null)))
        assertArrayEquals(of(1), repo.get(v1))
    }
}
