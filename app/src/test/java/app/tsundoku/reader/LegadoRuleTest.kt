package app.tsundoku.reader

import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.source.legado.LegadoRule
import app.tsundoku.reader.data.source.legado.LegadoSource
import app.tsundoku.reader.data.source.SourceException
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.LegadoBookInfoRule
import app.tsundoku.reader.domain.model.LegadoContentRule
import app.tsundoku.reader.domain.model.LegadoExploreRule
import app.tsundoku.reader.domain.model.LegadoSearchRule
import app.tsundoku.reader.domain.model.LegadoSourceConfig
import app.tsundoku.reader.domain.model.LegadoTocRule
import app.tsundoku.reader.domain.model.SourceType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LegadoRuleTest {

    @Test
    fun nonNovelLegadoSourceIsExplicitlyRejected() = runBlocking {
        val config = LegadoSourceConfig(
            name = "漫画源",
            baseUrl = "https://example.com",
            sourceType = 1,
        )
        val info = BookSourceInfo(
            id = 42,
            name = "漫画源",
            type = SourceType.LEGADO,
            lang = "zh",
            enabled = false,
            config = app.tsundoku.reader.domain.model.SourceConfigs.json.encodeToString(config),
            iconUrl = null,
            addedAt = 0L,
        )
        val source = LegadoSource(info, config, NetworkClient(minHostIntervalMs = 0))
        assertTrue(!source.supportsSearch)
        try {
            source.search("test", 1)
            fail("Expected unsupported source type to be rejected")
        } catch (error: SourceException) {
            assertTrue(error.message.orEmpty().contains("只支持小说"))
        }
    }

    @Test
    fun regexUsesLinearTimeEngineAndRejectsUnsupportedLookbehind() {
        val source = "a".repeat(100_000) + "b"
        val result = LegadoRule.value(
            root = org.jsoup.Jsoup.parse("<p>${source}</p>"),
            rule = "p@text##^(a+)+$##x",
            baseUrl = "https://example.com",
        )
        assertEquals(source, result)

        try {
            LegadoRule.value(
                root = org.jsoup.Jsoup.parse("<p>abc</p>"),
                rule = "p@text##(?<=a)b##x",
                baseUrl = "https://example.com",
            )
            fail("Expected unsupported lookbehind to be reported")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("暂不支持"))
        }
    }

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
    fun indexedPrefixedSelectorsAndArbitraryAttributesWork() {
        val doc = Jsoup.parse(
            """
                <div class="meta">
                  <a href="/one">One</a>
                  <a href="/two" data-url="/real-two">Two</a>
                </div>
            """.trimIndent(),
            "https://example.com/",
        )
        assertEquals("One", LegadoRule.value(doc, "class.meta@tag.a.0@text", "https://example.com/"))
        assertEquals(
            "https://example.com/real-two",
            LegadoRule.value(doc, "class.meta@tag.a.1@data-url", "https://example.com/"),
        )
        val reversed = LegadoRule.elements(doc, "-class.meta@tag.a")
        assertEquals(2, reversed.size)
        assertEquals("Two", reversed.first().text())
    }

    @Test
    fun listFallbackBareGettersMultiClassAndGlobalPostWork() {
        val doc = Jsoup.parse(
            """
                <div class="library">
                  <ul><li><a class="bookname" href="/book/7"> 作者甲 丨 轻之文库 </a><span class="author">甲</span></li></ul>
                </div>
                <div class="list bg rank"><li>排行书<a href="/book/8">详情</a></li></div>
            """.trimIndent(),
            "https://example.com/",
        )
        val library = LegadoRule.elements(doc, ".missing@li||.library@li")
        val ranking = LegadoRule.elements(doc, "class.list bg rank@li")
        assertEquals(1, library.size)
        assertEquals(1, ranking.size)
        assertEquals(
            "https://example.com/book/7",
            LegadoRule.value(library.single(), "a@href", "https://example.com/"),
        )
        assertEquals("排行书", LegadoRule.value(ranking.single(), "ownText", "https://example.com/"))
        assertEquals(
            "作者甲",
            LegadoRule.value(library.single(), "a@text||span@text##\\s*丨.+$", "https://example.com/"),
        )
    }

    @Test
    fun browseFallsBackToSearchRuleAndStopsAfterLastPage() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""<div class="item"><a href="/book/1">Book One</a></div>"""))
            server.enqueue(MockResponse().setBody("""<div class="item"><a href="/book/2">Book Two</a></div>"""))
            val config = LegadoSourceConfig(
                name = "发现测试",
                baseUrl = server.url("/").toString(),
                searchUrl = "/search?q={{key}}",
                search = LegadoSearchRule(bookList = "div.item", name = "a@text", bookUrl = "a@href"),
                explore = LegadoExploreRule(bookList = "@js:return []"),
            )
            val source = LegadoSource(sourceInfo(), config, NetworkClient(minHostIntervalMs = 0))
            val items = source.browse(server.url("/").toString() + "list/{{page}}.html", page = 1)
            assertEquals(listOf("Book One"), items.map { it.title })
            assertEquals("/list/1.html", server.takeRequest().path)

            // 没有 {{page}} 的搜索地址只能在第 1 页翻动，不能反复请求同一页。
            assertEquals(1, source.search("hello", page = 1).size)
            assertTrue(source.search("hello", page = 2).isEmpty())
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun detailsUseMetaFallbacksWhenRulesAreBlank() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                        <html><head>
                          <title>站点标题 - 页面</title>
                          <meta property="og:novel:book_name" content="真正的书名">
                          <meta property="og:novel:author" content="作者甲">
                          <meta property="og:image" content="/cover.jpg">
                          <meta property="og:description" content="一段简介">
                        </head><body>整页正文不应成为书名</body></html>
                    """.trimIndent(),
                ),
            )
            val source = LegadoSource(sourceInfo(), LegadoSourceConfig(name = "详情测试", baseUrl = server.url("/").toString()), NetworkClient(minHostIntervalMs = 0))
            val details = source.details(server.url("/book/1").toString())
            assertEquals("真正的书名", details.title)
            assertEquals("作者甲", details.author)
            assertEquals(server.url("/cover.jpg").toString(), details.cover)
            assertEquals("一段简介", details.description)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun emptyResponseAndJsShellGiveActionableErrors() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val config = LegadoSourceConfig(
                name = "空页面源",
                baseUrl = server.url("/").toString(),
                searchUrl = "/search?q={{key}}",
                search = LegadoSearchRule(bookList = "li", name = "@text", bookUrl = "a@href"),
            )
            val source = LegadoSource(sourceInfo(), config, NetworkClient(minHostIntervalMs = 0))
            server.enqueue(MockResponse().setResponseCode(204))
            val emptyError = runCatching { source.search("test", 1) }.exceptionOrNull()?.message.orEmpty()
            assertTrue(emptyError.contains("空内容"))

            server.enqueue(
                MockResponse().setBody(
                    """<html><body><div id="app"></div><noscript>本页面需要浏览器启用JavaScript</noscript><script type="module" src="/app.js"></script></body></html>""",
                ),
            )
            val jsError = runCatching { source.search("test", 1) }.exceptionOrNull()?.message.orEmpty()
            assertTrue(jsError.contains("JavaScript"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun chaptersFallBackToVisibleTextWhenTitleRuleIsJs() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""<div class="chapter"><a href="/c1">第一章 启程</a></div>"""))
            val config = LegadoSourceConfig(
                name = "目录回退源",
                baseUrl = server.url("/").toString(),
                toc = LegadoTocRule(
                    chapterList = ".chapter",
                    chapterName = "@js:return title",
                    chapterUrl = "a@href",
                ),
            )
            val source = LegadoSource(sourceInfo(), config, NetworkClient(minHostIntervalMs = 0))
            val chapters = source.chapters(server.url("/book/1").toString())
            assertEquals(1, chapters.size)
            assertEquals("第一章 启程", chapters.single().title)
            assertEquals(server.url("/c1").toString(), chapters.single().url)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun browseSupportsJsonApiRulesAndLinkTemplates() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                        {"code":0,"data":{"books":[
                          {"id":102788,"name":"龙族/映画之谜","author":"粉丝","about":"简介","coverUrl":"https://s.com/cover.jpg","cat":{"1":"幻想","2":"战斗"}}
                        ]}}
                    """.trimIndent(),
                ),
            )
            val config = LegadoSourceConfig(
                name = "JSON源",
                baseUrl = server.url("/").toString(),
                searchUrl = "/search?q={{key}}",
                search = LegadoSearchRule(bookList = ".book", name = ".name@text", bookUrl = "a@href"),
                explore = LegadoExploreRule(
                    bookList = ".rank-book||$.data.books[*]",
                    name = "a.0@text||$.name",
                    author = ".book-extra@text||$.author",
                    intro = ".book-intro@text||$.about",
                    coverUrl = "img@src||$.coverUrl",
                    bookUrl = "a.0@href||https://s.com/book/{$.id}.html",
                ),
            )
            val source = LegadoSource(sourceInfo(), config, NetworkClient(minHostIntervalMs = 0))
            val items = source.browse(server.url("/").toString() + "rank/{{page}}", page = 1)
            assertEquals(1, items.size)
            val item = items.single()
            assertEquals("龙族/映画之谜", item.title)
            assertEquals("粉丝", item.author)
            assertEquals("简介", item.description)
            assertEquals("https://s.com/cover.jpg", item.cover)
            assertEquals("https://s.com/book/102788.html", item.url)
        } finally {
            server.shutdown()
        }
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
