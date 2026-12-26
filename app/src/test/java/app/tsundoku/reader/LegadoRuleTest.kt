package app.tsundoku.reader

import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.source.legado.LegadoRule
import app.tsundoku.reader.data.source.legado.LegadoSource
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.LegadoBookInfoRule
import app.tsundoku.reader.domain.model.LegadoContentRule
import app.tsundoku.reader.domain.model.LegadoExploreRule
import app.tsundoku.reader.domain.model.LegadoSearchRule
import app.tsundoku.reader.domain.model.LegadoSourceConfig
import app.tsundoku.reader.domain.model.LegadoTocRule
import app.tsundoku.reader.domain.model.SourceType
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegadoRuleTest {

    @Test
    fun supportsXPathAndCssPrefix() {
        val doc = Jsoup.parse(
            """<div class="list"><a href="/one">One</a><a href="/two">Two</a></div>""",
            "https://example.com/",
        )
        assertEquals(2, LegadoRule.elements(doc, "@XPath://div/a").size)
        assertEquals("OneTwo", LegadoRule.value(doc, "@XPath://div", "https://example.com")?.trim())
        assertEquals("https://example.com/one", LegadoRule.value(doc, "@XPath://a[1]/@href", "https://example.com/"))
        assertEquals("One", LegadoRule.value(doc, "@CSS:a@text", "https://example.com/")?.trim())
        assertNull(LegadoRule.value(doc, "@js:return 'x'", "https://example.com/"))
    }

    @Test
    fun searchSupportsPostUrlOptionsAndBodyPlaceholders() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """<ul><li><a href="/book/1">Book One</a></li></ul>""",
                ),
            )
            val config = LegadoSourceConfig(
                name = "测试源",
                baseUrl = server.url("/").toString(),
                searchUrl = "/search,{\"method\":\"POST\",\"body\":\"q={{key}}&page={{page}}\"," +
                    "\"charset\":\"UTF-8\",\"headers\":{\"X-Test\":\"1\"}}",
                search = LegadoSearchRule(bookList = "li", name = "a@text", bookUrl = "a@href"),
            )
            val source = LegadoSource(sourceInfo(), config, NetworkClient(minHostIntervalMs = 0))
            val items = source.search("hello", page = 2)
            assertEquals(1, items.size)
            assertEquals("Book One", items.single().title)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("1", request.getHeader("X-Test"))
            assertEquals("q=hello&page=2", request.body.readUtf8())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun chaptersFollowNextTocAndContentAppliesReplaceRegex() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """<a class="ch" href="/c1">第一章</a><a class="next" href="/book?page=2">下一页</a>""",
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    """<a class="ch" href="/c2">第二章</a><a class="ch" href="/c3">第三章</a>""",
                ),
            )
            val chaptersConfig = LegadoSourceConfig(
                name = "目录源",
                baseUrl = server.url("/").toString(),
                bookInfo = LegadoBookInfoRule(tocUrl = ""),
                toc = LegadoTocRule(
                    chapterList = "a.ch",
                    chapterName = "@text",
                    chapterUrl = "@href",
                    nextTocUrl = "a.next@href",
                ),
            )
            val chaptersSource = LegadoSource(sourceInfo(), chaptersConfig, NetworkClient(minHostIntervalMs = 0))
            val chapters = chaptersSource.chapters(server.url("/book").toString())
            assertEquals(listOf("第一章", "第二章", "第三章"), chapters.map { it.title })

            server.enqueue(MockResponse().setBody("""<div class="content">正文AD广告</div>"""))
            val contentConfig = LegadoSourceConfig(
                name = "正文源",
                baseUrl = server.url("/").toString(),
                content = LegadoContentRule(content = "div.content", replaceRegex = "广告|AD"),
            )
            val contentSource = LegadoSource(sourceInfo(), contentConfig, NetworkClient(minHostIntervalMs = 0))
            val content = contentSource.content(server.url("/c1").toString())
            assertTrue(content.contains("正文"))
            assertTrue(!content.contains("AD") && !content.contains("广告"))
        } finally {
            server.shutdown()
        }
    }

    private fun sourceInfo() = BookSourceInfo(
        id = 1,
        name = "测试源",
        type = SourceType.LEGADO,
        lang = "zh",
        enabled = true,
        config = "{}",
        iconUrl = null,
        addedAt = 0,
    )
}
