package app.tsundoku.reader

import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.source.legado.LegadoJs
import app.tsundoku.reader.data.source.legado.RhinoLegadoJs
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegadoJsTest {

    @Test
    fun evaluatesExpressionsReturnStatementsAndSafeHelpers() {
        val js = RhinoLegadoJs(NetworkClient(minHostIntervalMs = 0))
        assertEquals("HELLO", js.evaluate("result.toUpperCase()", mapOf("result" to "hello")))
        assertEquals("fallback", js.evaluate("return key.trim()", mapOf("key" to " fallback ")))
        assertEquals("aGVsbG8=", js.evaluate("return java.base64Encode('hello')"))
        assertEquals("undefined", js.evaluate("return typeof Packages"))
        assertNull(js.evaluate("return java.lang.System.getProperty('java.version')"))
        js.putVariable("token", "abc")
        assertEquals("abc", js.getVariable("token"))
    }

    @Test
    fun ajaxBridgeAndStoreAreAvailableToScripts() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("api-ok"))
            val js = RhinoLegadoJs(NetworkClient(minHostIntervalMs = 0))
            val output = js.evaluate(
                "var body = java.ajax(baseUrl + 'api'); java.put('apiResult', body); return body;",
                mapOf("baseUrl" to server.url("/").toString()),
            )
            assertEquals("api-ok", output)
            assertEquals("api-ok", js.getVariable("apiResult"))
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun javaVariablesPersistWithinOneRuntimeButDoNotCrossRuntimeInstances() {
        val first = RhinoLegadoJs(NetworkClient(minHostIntervalMs = 0))
        val second = RhinoLegadoJs(NetworkClient(minHostIntervalMs = 0))

        assertEquals("source-a", first.evaluate("java.put('token', 'source-a'); return java.get('token')"))
        assertEquals("undefined", second.evaluate("return java.get('token')"))
    }

    @Test
    fun noopEngineDoesNotExecuteScripts() {
        assertNull(LegadoJs.Noop.evaluate("return 'x'"))
        assertTrue(LegadoJs.Noop.getVariable("missing") == null)
    }
}
