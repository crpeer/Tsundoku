package app.tsundoku.reader.data.source.legado

import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.source.BookSource
import app.tsundoku.reader.data.source.BrowseCategory
import app.tsundoku.reader.data.source.SourceException
import app.tsundoku.reader.data.source.web.ContentPaginator
import app.tsundoku.reader.data.source.web.RuleParser
import app.tsundoku.reader.domain.model.BookDetails
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.ChapterItem
import app.tsundoku.reader.domain.model.LegadoContentRule
import app.tsundoku.reader.domain.model.LegadoSourceConfig
import app.tsundoku.reader.domain.model.SearchItem
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Legado（阅读）书源适配器：把 Legado 的规则 DSL 翻译成 Jsoup 查询。
 *
 * 只覆盖纯 HTML 站点（无登录、无 JS 注入）。`@js:` 类规则会让该字段为空，
 * 这时搜索/目录结果为空，UI 会提示换一个书源。
 */
class LegadoSource(
    override val info: BookSourceInfo,
    private val config: LegadoSourceConfig,
    private val network: NetworkClient,
) : BookSource {

    private val headers: Map<String, String> by lazy { parseHeader(config.header) }

    /** Legado 的 bookSourceUrl 允许带 `#标签` / `##标签` 后缀，这里只取真正的站点地址。 */
    private val origin: String = config.baseUrl.substringBefore("##").substringBefore('#').trim().trimEnd('/')

    override suspend fun search(query: String, page: Int): List<SearchItem> {
        val rule = config.search
        if (config.searchUrl.isBlank() || rule.bookList.isBlank()) {
            throw SourceException("该书源未提供搜索规则")
        }
        val (html, url) = fetchHtml(config.searchUrl, query = query, page = page)
        val doc = RuleParser.parse(html, url)
        val base = doc.baseUri().ifBlank { url }
        val items = LegadoRule.elements(doc, rule.bookList).mapNotNull { element ->
            val title = textOf(element, rule.name, base)
            val link = LegadoRule.value(element, rule.bookUrl, base)?.trim().orEmpty()
            if (title.isEmpty() || link.isEmpty()) return@mapNotNull null
            SearchItem(
                title = title,
                url = RuleParser.resolveUrl(fill(link), base),
                cover = LegadoRule.value(element, rule.coverUrl, base),
                author = LegadoRule.value(element, rule.author, base),
                description = LegadoRule.value(element, rule.intro, base),
            )
        }.distinctBy { it.url }
        if (items.isEmpty()) throw SourceException("没有解析到搜索结果（规则可能不支持）")
        return items
    }

    override suspend fun browse(url: String?, page: Int): List<SearchItem> {
        val target = url?.takeIf { it.isNotBlank() } ?: return emptyList()
        if (page > 1 && !target.contains("{{page}}") && !target.contains("{{page-1}}")) {
            return emptyList()
        }
        val (html, fetchUrl) = fetchHtml(target, page = page)
        val doc = RuleParser.parse(html, fetchUrl)
        val base = doc.baseUri().ifBlank { fetchUrl }

        // 优先用 explore 规则；没有就用 search 规则凑合（很多源两者结构一致）。
        val explore = config.explore
        val listRule = explore.bookList.ifBlank { config.search.bookList }
        if (listRule.isBlank()) throw SourceException("该书源未提供分类列表规则")
        val items = LegadoRule.elements(doc, listRule).mapNotNull { element ->
            val title = textOfOr(element, explore.name.ifBlank { config.search.name }, base)
            val link = LegadoRule.value(element, explore.bookUrl.ifBlank { config.search.bookUrl }, base)
                ?.trim().orEmpty()
            if (title.isEmpty() || link.isEmpty()) return@mapNotNull null
            SearchItem(
                title = title,
                url = RuleParser.resolveUrl(fill(link), base),
                cover = LegadoRule.value(
                    element,
                    explore.coverUrl.ifBlank { config.search.coverUrl },
                    base,
                ),
                author = LegadoRule.value(
                    element,
                    explore.author.ifBlank { config.search.author },
                    base,
                ),
                description = LegadoRule.value(
                    element,
                    explore.intro.ifBlank { config.search.intro },
                    base,
                ),
            )
        }.distinctBy { it.url }
        if (items.isEmpty()) throw SourceException("没有解析到分类结果（规则可能不支持）")
        return items
    }

    override fun categories(): List<BrowseCategory> = LegadoExplore.parse(config.exploreUrl)

    private fun textOfOr(element: Element, rule: String, base: String): String =
        if (rule.isBlank()) element.text().trim() else LegadoRule.value(element, rule, base).orEmpty().trim()

    override suspend fun details(url: String): BookDetails {
        val (html, fetchUrl) = fetchHtml(url)
        val doc = RuleParser.parse(html, fetchUrl)
        val base = doc.baseUri().ifBlank { fetchUrl }
        val rule = config.bookInfo
        return BookDetails(
            title = textOf(doc, rule.name, base).ifBlank { doc.title() },
            author = LegadoRule.value(doc, rule.author, base),
            cover = LegadoRule.value(doc, rule.coverUrl, base),
            description = LegadoRule.value(doc, rule.intro, base),
            url = url,
        )
    }

    override suspend fun chapters(bookUrl: String): List<ChapterItem> {
        val rule = config.toc
        if (rule.chapterList.isBlank()) throw SourceException("该书源未提供目录规则")
        val listRule = rule.chapterList.trim().removePrefix("-").removePrefix("+")
        if (listRule.isBlank()) throw SourceException("该书源目录列表规则为空")

        var pageUrl = bookUrl
        val first = fetchHtml(pageUrl)
        var doc = RuleParser.parse(first.first, first.second)
        val tocUrl = LegadoRule.value(doc, config.bookInfo.tocUrl, doc.baseUri().ifBlank { pageUrl })?.trim()
        if (!tocUrl.isNullOrBlank()) {
            val target = RuleParser.resolveUrl(fill(tocUrl), doc.baseUri().ifBlank { pageUrl })
            if (target != pageUrl) {
                pageUrl = target
                val tocPage = fetchHtml(pageUrl)
                pageUrl = tocPage.second
                doc = RuleParser.parse(tocPage.first, pageUrl)
            }
        }
        val chapters = LinkedHashMap<String, String>()
        val visitedPages = hashSetOf(pageUrl)
        var currentDoc = doc
        var currentBase = currentDoc.baseUri().ifBlank { pageUrl }
        var pages = 0
        while (pages < MAX_TOC_PAGES) {
            pages++
            LegadoRule.elements(currentDoc, listRule).forEach { element ->
                val title = textOf(element, rule.chapterName, currentBase)
                val link = LegadoRule.value(element, rule.chapterUrl, currentBase)?.trim().orEmpty()
                if (title.isNotEmpty() && link.isNotEmpty()) {
                    chapters.putIfAbsent(RuleParser.resolveUrl(fill(link), currentBase), title)
                }
            }
            if (rule.nextTocUrl.isBlank()) break
            val nextRaw = LegadoRule.value(currentDoc, rule.nextTocUrl, currentBase)?.trim().orEmpty()
            if (nextRaw.isEmpty()) break
            val next = RuleParser.resolveUrl(fill(nextRaw), currentBase)
            if (!visitedPages.add(next)) break
            val nextPage = fetchHtml(next, baseUrl = currentBase)
            currentDoc = RuleParser.parse(nextPage.first, nextPage.second)
            currentBase = currentDoc.baseUri().ifBlank { nextPage.second }
            visitedPages += nextPage.second
        }
        if (chapters.isEmpty()) throw SourceException("没有解析到目录（规则可能不支持）")
        return chapters.entries.mapIndexed { index, (link, title) ->
            ChapterItem(title = title, url = link, index = index)
        }
    }

    override suspend fun content(chapterUrl: String): String {
        val rule = config.content
        val result = ContentPaginator.collect(
            firstUrl = chapterUrl,
            maxPages = ContentPaginator.DEFAULT_MAX_PAGES,
            fetch = { url -> fetchHtml(url).first },
            parse = { html, url -> parseContentPage(html, url, rule) },
        )
        val html = applyReplaceRegex(rule.replaceRegex, result.html)
        if (html.isBlank()) {
            throw SourceException(result.errors.firstOrNull() ?: "正文为空")
        }
        return html
    }

    private fun parseContentPage(
        html: String,
        pageUrl: String,
        rule: LegadoContentRule,
    ): ContentPaginator.ParsedPage {
        val doc = RuleParser.parse(html, pageUrl)
        val container = LegadoRule.node(doc, rule.content) ?: doc.body()
        container.select("script,style,iframe,noscript").remove()
        container.select("img").forEach { image ->
            val raw = image.attr("data-src").ifBlank { image.attr("src") }
            if (raw.isNotBlank()) image.attr("src", RuleParser.resolveUrl(raw, pageUrl))
        }
        container.select("a").forEach { anchor ->
            val href = anchor.attr("href")
            if (href.isNotBlank()) anchor.attr("href", RuleParser.resolveUrl(href, pageUrl))
        }
        val next = if (rule.nextContentUrl.isBlank()) {
            null
        } else {
            LegadoRule.value(doc, rule.nextContentUrl, pageUrl)
                ?.let { RuleParser.resolveUrl(it, pageUrl) }
        }
        return ContentPaginator.ParsedPage(container.html(), next)
    }

    private fun textOf(element: Element, rule: String, base: String): String =
        if (rule.isBlank()) element.text().trim() else LegadoRule.value(element, rule, base).orEmpty().trim()

    private data class UrlOptions(
        val method: String = "GET",
        val body: String? = null,
        val charset: String? = null,
        val headers: Map<String, String> = emptyMap(),
        val retry: Int? = null,
    )

    /**
     * 解析 Legado URL 末尾的 `,{...}` 选项，并执行请求。
     * 支持 method/body/charset/headers/retry；尚未支持 webView/webJs/js。
     */
    private suspend fun fetchHtml(
        rawUrl: String,
        query: String? = null,
        page: Int? = null,
        baseUrl: String = "$origin/",
    ): Pair<String, String> {
        val prepared = when {
            page != null -> fillPlaceholders(rawUrl, query.orEmpty(), page)
            query != null -> rawUrl.replace("{{key}}", URLEncoder.encode(query, "UTF-8")).replace("{{baseUrl}}", origin)
            else -> fill(rawUrl)
        }
        val (urlPart, options) = parseUrlOptions(prepared)
        val finalUrl = RuleParser.resolveUrl(fill(urlPart).trim(), baseUrl)
        val requestBody = options.body?.let { body ->
            if (page != null) fillPlaceholders(body, query.orEmpty(), page) else fill(body)
        }
        val requestHeaders = headers + options.headers
        val html = network.request(
            url = finalUrl,
            method = options.method,
            headers = requestHeaders,
            body = requestBody,
            charset = options.charset,
            retries = (options.retry ?: NetworkClient.DEFAULT_RETRIES).coerceIn(0, 5),
        )
        return html to finalUrl
    }

    private fun parseUrlOptions(raw: String): Pair<String, UrlOptions> {
        val optionStart = raw.indexOf(",{")
        if (optionStart < 0) return raw to UrlOptions()
        val urlPart = raw.substring(0, optionStart).trim()
        val optionJson = raw.substring(optionStart + 1)
        val obj = runCatching { SourceConfigs.json.parseToJsonElement(optionJson).jsonObject }.getOrNull()
            ?: return urlPart to UrlOptions()
        val method = (obj["method"] as? JsonPrimitive)?.content?.uppercase()?.takeIf { it == "POST" } ?: "GET"
        val body = (obj["body"] as? JsonPrimitive)?.content
        val charset = (obj["charset"] as? JsonPrimitive)?.content
        val retry = (obj["retry"] as? JsonPrimitive)?.intOrNull
        val headerMap = (obj["headers"] as? kotlinx.serialization.json.JsonObject)?.mapNotNull { (key, value) ->
            (value as? JsonPrimitive)?.content?.let { key to it }
        }?.toMap().orEmpty()
        return urlPart to UrlOptions(method, body, charset, headerMap, retry)
    }

    private fun applyReplaceRegex(rule: String, html: String): String {
        if (rule.isBlank()) return html
        val pieces = rule.split("##", limit = 2)
        val pattern = pieces.first().trim()
        if (pattern.isEmpty()) return html
        val replacement = pieces.getOrElse(1) { "" }
        return runCatching { Regex(pattern).replace(html, replacement) }.getOrDefault(html)
    }

    /** 支持 `{{key}}`、`{{page}}`、`{{page-1}}`、`{{page+1}}`、`{{baseUrl}}`。 */
    private fun fillPlaceholders(raw: String, query: String, page: Int): String {
        var out = raw.replace("{{key}}", URLEncoder.encode(query, "UTF-8"))
        out = pagePattern.replace(out) { match ->
            val offset = match.groupValues[1].replace(" ", "").toIntOrNull() ?: 0
            (page + offset).toString()
        }
        return out.replace("{{baseUrl}}", origin)
    }

    private val pagePattern = Regex("""\{\{\s*page\s*([+-]\s*\d+)?\s*\}\}""")

    private fun fill(raw: String): String = raw.replace("{{baseUrl}}", origin)

    private fun parseHeader(raw: String): Map<String, String> {
        val custom = if (raw.isBlank()) {
            emptyMap()
        } else {
            runCatching {
                SourceConfigs.json.parseToJsonElement(raw).jsonObject.mapValues { entry ->
                    (entry.value as? JsonPrimitive)?.content.orEmpty()
                }.filterValues { it.isNotBlank() }
            }.getOrDefault(emptyMap())
        }
        // 很多站点按 Referer / Accept-Language 拦截裸请求。
        return buildMap {
            put("Referer", "$origin/")
            put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            putAll(custom)
        }
    }

    private companion object {
        const val MAX_TOC_PAGES = 50
    }
}
