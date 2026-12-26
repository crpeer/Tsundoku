package app.tsundoku.reader

import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.source.legado.LegadoRule
import app.tsundoku.reader.data.source.legado.LegadoSource
import app.tsundoku.reader.data.source.legado.RhinoLegadoJs
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.LegadoExploreRule
import app.tsundoku.reader.domain.model.LegadoSearchRule
import app.tsundoku.reader.domain.model.LegadoSourceConfig
import app.tsundoku.reader.domain.model.SourceType
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

class LegadoJsRuleTest {

    @Test
    fun ruleValuesAndHtmlTransformsSupportJsAndGetVariables() {
        val js = RhinoLegadoJs(NetworkClient(minHostIntervalMs = 0))
        val doc = Jsoup.parse("""<div class="item"><h3>hello</h3></div>""")
        assertEquals(
            "HELLO",
            LegadoRule.value(doc, "class.item@h3@text<js>result.toUpperCase()</js>", null, js),
        )
        assertEquals(
            "fallback",
            LegadoRule.value(doc, "class.missing@text||@js:return 'fallback'", null, js),
        )
        val transformed = LegadoRule.elements(doc, "<js>result.replace('hello', 'world')</js>.item", js)
        assertEquals("world", transformed.single().text())
        js.putVariable("token", "abc")
        assertEquals("abc", LegadoRule.value(doc, "@get:{token}", null, js))
    }

    @Test
    fun searchUrlCanBeGeneratedByJsAndExploreUrlCanBeEvaluated() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""<ul><li><a href="/book/1">Book One</a></li></ul>"""))
            val network = NetworkClient(minHostIntervalMs = 0)
            val js = RhinoLegadoJs(network)
            val config = LegadoSourceConfig(
                name = "JS源",
                baseUrl = server.url("/").toString(),
                searchUrl = "@js:return baseUrl + 'search?q=' + encodeURIComponent(key)",
                exploreUrl = "@js:return JSON.stringify([{title:'全部',url:'/list/{{page}}'}])",
                search = LegadoSearchRule(bookList = "li", name = "a@text", bookUrl = "a@href"),
                explore = LegadoExploreRule(bookList = "li", name = "a@text", bookUrl = "a@href"),
            )
            val source = LegadoSource(sourceInfo(), config, network, js)
            val items = source.search("龙族", page = 1)
            assertEquals(1, items.size)
            assertEquals("Book One", items.single().title)
            assertEquals("/search?q=%E9%BE%99%E6%97%8F", server.takeRequest().path)
            val categories = source.categories()
            assertEquals(1, categories.size)
            assertEquals("全部", categories.single().name)
            assertEquals("/list/{{page}}", categories.single().url)
        } finally {
            server.shutdown()
        }
    }

    private fun sourceInfo() = BookSourceInfo(
        id = 1,
        name = "JS测试源",
        type = SourceType.LEGADO,
        lang = "zh",
        enabled = true,
        config = "{}",
        iconUrl = null,
        addedAt = 0,
    )
}
