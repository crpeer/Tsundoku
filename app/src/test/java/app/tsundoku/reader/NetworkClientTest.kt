package app.tsundoku.reader

import app.tsundoku.reader.data.net.DownloadMetadata
import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.net.readLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class NetworkClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun readLimitedReturnsContentWithinLimit() {
        val bytes = "hello".toByteArray()
        assertArrayEquals(bytes, readLimited(ByteArrayInputStream(bytes), 5, "test"))
    }

    @Test
    fun readLimitedRejectsOversizedContent() {
        try {
            readLimited(ByteArrayInputStream(ByteArray(11)), 10, "test")
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("上限"))
        }
    }

    @Test
    fun getSetsVersionedUserAgentReadsBodyAndRetriesServerErrors() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(500).setBody("temporary"))
            server.enqueue(MockResponse().setBody("hello"))
            val client = NetworkClient(minHostIntervalMs = 0)
            assertEquals("hello", client.get(server.url("/book").toString(), retries = 1))
            assertEquals(2, server.requestCount)
            val first = server.takeRequest()
            assertTrue(first.getHeader("User-Agent").orEmpty().contains("Tsundoku/"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cookiesAreStoredAndSentOnSubsequentRequests() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .addHeader("Set-Cookie", "session=abc123; Path=/; HttpOnly")
                    .setBody("one"),
            )
            server.enqueue(MockResponse().setBody("two"))
            val client = NetworkClient(minHostIntervalMs = 0)
            val url = server.url("/book").toString()
            assertEquals("one", client.get(url))
            assertEquals("two", client.get(url))
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertNull(first.getHeader("Cookie"))
            assertEquals("session=abc123", second.getHeader("Cookie"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancellingCoroutineCancelsUnderlyingHttpCall() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val client = NetworkClient(minHostIntervalMs = 0)
            var cancelled = false
            val job = launch(Dispatchers.IO) {
                try {
                    client.get(server.url("/slow").toString(), retries = 0)
                } catch (_: CancellationException) {
                    cancelled = true
                }
            }
            delay(250)
            job.cancel()
            withTimeout(3_000) { job.join() }
            assertTrue(cancelled)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun downloadFollowsRedirectAndReportsFinalMetadata() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", "/files/final.epub"),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/epub+zip")
                    .addHeader("Content-Disposition", "attachment; filename=\"book.epub\"")
                    .setBody("epub-download-body"),
            )
            val destination = File(tempFolder.root, "download.part")
            var metadata: DownloadMetadata? = null
            val client = NetworkClient(minHostIntervalMs = 0)

            client.download(
                url = server.url("/start").toString(),
                dest = destination,
                retries = 0,
                onMetadata = { metadata = it },
            )

            assertEquals(server.url("/files/final.epub").toString(), metadata?.finalUrl)
            assertEquals("application/epub+zip", metadata?.contentType)
            assertEquals("attachment; filename=\"book.epub\"", metadata?.contentDisposition)
            assertEquals("epub-download-body", destination.readText())
            assertEquals("/start", server.takeRequest().path)
            assertEquals("/files/final.epub", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancellingDownloadRemovesPartialFile() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val body = Buffer().write(ByteArray(1024 * 1024) { 0x41 })
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(body)
                    .throttleBody(1024, 20, TimeUnit.MILLISECONDS),
            )
            val destination = File(tempFolder.root, "cancel.part")
            val client = NetworkClient(minHostIntervalMs = 0)
            var cancelled = false
            val job = launch(Dispatchers.IO) {
                try {
                    client.download(
                        url = server.url("/large.bin").toString(),
                        dest = destination,
                        retries = 0,
                    )
                } catch (_: CancellationException) {
                    cancelled = true
                }
            }
            withTimeout(3_000) {
                while (!destination.exists() || destination.length() == 0L) {
                    delay(20)
                }
            }
            job.cancel()
            withTimeout(3_000) { job.join() }
            assertTrue(cancelled)
            assertFalse(destination.exists())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun importedWebViewCookiesAreSentAndCanBeCleared() {
        val client = NetworkClient(minHostIntervalMs = 0)
        val url = "https://example.com/books/1"
        client.importCookies("https://example.com/login", "sid=abc123; theme=dark")
        val header = client.cookieHeader(url)
        assertTrue(header.contains("sid=abc123"))
        assertTrue(header.contains("theme=dark"))
        assertEquals(2, client.cookiesFor(url).size)
        client.clearCookies()
        assertTrue(client.cookiesFor(url).isEmpty())
    }
}
