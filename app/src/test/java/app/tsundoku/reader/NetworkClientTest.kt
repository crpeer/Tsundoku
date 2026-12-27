package app.tsundoku.reader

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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class NetworkClientTest {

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
    fun sourceCookieScopesAreIsolatedAndClearedIndependently() {
        val shared = NetworkClient(minHostIntervalMs = 0)
        val sourceA = shared.forSource(101L, "https://example.com")
        val sourceB = shared.forSource(202L, "https://example.com")
        val url = "https://example.com/books/1"

        sourceA.importCookies("https://example.com/login", "session=source-a")
        assertTrue(sourceA.cookieHeader(url).contains("session=source-a"))
        assertTrue(sourceB.cookieHeader(url).isEmpty())

        sourceB.importCookies("https://example.com/login", "session=source-b")
        assertTrue(sourceB.cookieHeader(url).contains("session=source-b"))
        assertTrue(sourceA.cookieHeader(url).contains("session=source-a"))

        sourceA.clearCookies()
        assertTrue(sourceA.cookiesFor(url).isEmpty())
        assertTrue(sourceB.cookieHeader(url).contains("session=source-b"))
    }

    @Test
    fun sourceClientBlocksPrivateNetworkTargetsEvenWhenConfiguredAsOrigin() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val url = server.url("/private").toString()
            val unconfigured = NetworkClient(minHostIntervalMs = 0).forSource(301L)
            try {
                unconfigured.get(url, retries = 0)
                fail("Expected private target to be blocked")
            } catch (error: IOException) {
                assertTrue(error.message.orEmpty().contains("本地或保留地址"))
            }

            // A source must not grant itself LAN access simply by configuring a
            // loopback/private URL as its own origin.
            val configuredAsPrivateOrigin = NetworkClient(minHostIntervalMs = 0)
                .forSource(302L, server.url("/").toString())
            try {
                configuredAsPrivateOrigin.get(url, retries = 0)
                fail("Expected configured private origin to remain blocked")
            } catch (error: IOException) {
                assertTrue(error.message.orEmpty().contains("本地或保留地址"))
            }
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sourceClientBlocksPrivateIpLiteralWithoutCallingDns() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val ipLiteralUrl = server.url("/private")
                .newBuilder()
                .host("127.0.0.1")
                .build()
                .toString()
            val source = NetworkClient(minHostIntervalMs = 0).forSource(303L)

            try {
                source.get(ipLiteralUrl, retries = 0)
                fail("Expected private IP-literal target to be blocked")
            } catch (error: IOException) {
                assertTrue(error.message.orEmpty().contains("本地或保留地址"))
            }
            assertEquals(0, server.requestCount)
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
