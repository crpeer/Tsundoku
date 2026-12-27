package app.tsundoku.reader

import app.tsundoku.reader.data.source.SourceLoginInfo
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.SourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceLoginInfoTest {

    @Test
    fun resolvesLegadoLoginUrlAndFiltersCookieHeader() {
        val config = """
            {
              "bookSourceUrl": "https://example.com#tag",
              "loginUrl": "/user/login",
              "header": "{\"Referer\":\"https://example.com/\",\"Cookie\":\"sid=1\",\"Accept-Language\":\"zh-CN\"}"
            }
        """.trimIndent()
        val page = SourceLoginInfo.resolve(source(config))
        assertEquals("https://example.com/user/login", page.url)
        assertEquals(setOf("example.com"), page.allowedCookieHosts)
        assertEquals("https://example.com/", page.headers["Referer"])
        assertEquals("zh-CN", page.headers["Accept-Language"])
        assertFalse(page.headers.containsKey("Cookie"))
    }

    @Test
    fun fallsBackToSiteRootWhenNoLoginUrl() {
        val page = SourceLoginInfo.resolve(source("""{"bookSourceUrl":"https://example.com##标签"}"""))
        assertEquals("https://example.com", page.url)
        assertEquals(setOf("example.com"), page.allowedCookieHosts)
        assertTrue(page.headers.isEmpty())
    }

    private fun source(config: String) = BookSourceInfo(
        id = 1,
        name = "登录源",
        type = SourceType.LEGADO,
        lang = "zh",
        enabled = true,
        config = config,
        iconUrl = null,
        addedAt = 0,
    )
}
