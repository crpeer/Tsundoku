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
import com.google.re2j.Pattern
import java.net.URLEncoder

/**
 * Legado（阅读）书源适配器：把 Legado 的规则 DSL 翻译成 Jsoup 查询。
 *
 * 只覆盖纯 HTML 站点（无登录、无 JS 注入）。`@js:` 类规则会让该字段为空，
 * 这时搜索/目录结果为空，UI 会提示换一个书源。
 */
private fun sourceTypeLabel(type: Int): String = when (type) {
    0 -> "小说"
    1 -> "漫画"
    2 -> "听书"
    3 -> "音乐"
    4 -> "影视"
    else -> "未知类型($type)"
}

class LegadoSource(
    override val info: BookSourceInfo,
    private val config: LegadoSourceConfig,
    private val network: NetworkClient,
    private val js: LegadoJs = LegadoJs.Noop,
) : BookSource {

    private val headers: Map<String, String> by lazy { parseHeader(config.header) }

    override val supportsSearch: Boolean
        get() = config.sourceType == NOVEL_SOURCE_TYPE &&
            config.searchUrl.isNotBlank() &&
            hasUsableRule(config.search.bookList) &&
            (!containsScript(config.searchUrl) || hasJs)

    private fun ensureSupportedType() {
        if (config.sourceType != NOVEL_SOURCE_TYPE) {
            throw SourceException(
                "该 Legado 来源类型为${sourceTypeLabel(config.sourceType)}，当前版本只支持小说书源",
            )
        }
    }

    private val hasJs: Boolean get() = js !== LegadoJs.Noop

    /** Legado 的 bookSourceUrl 允许带 `#标签` / `##标签` 后缀，这里只取真正的站点地址。 */
    private val origin: String = config.baseUrl.substringBefore("##").substringBefore('#').trim().trimEnd('/')

    override suspend fun search(query: String, page: Int): List<SearchItem> {
        ensureSupportedType()
        val rule = config.search
        if (config.searchUrl.isBlank() || !hasUsableRule(rule.bookList)) {
            throw SourceException("该书源未提供搜索规则")
        }
        if (containsScript(config.searchUrl) && !hasJs) {
            throw SourceException("该书源的搜索规则使用了 JS，当前版本暂不支持")
        }
        if (query.isBlank()) return emptyList()
        if (page > 1 && !hasPagePlaceholder(config.searchUrl)) return emptyList()
        val (html, url) = fetchHtml(config.searchUrl, query = query, page = page)
        LegadoJson.parse(html)?.let { root ->
            val items = LegadoJson.parseItems(
                root = root,
                listRule = rule.bookList,
                nameRule = rule.name,
                bookUrlRule = rule.bookUrl,
                coverRule = rule.coverUrl,
                authorRule = rule.author,
                introRule = rule.intro,
                baseUrl = url,
            )
            if (items.isEmpty()) throw SourceException("接口返回 JSON，但搜索规则没有匹配到数据（需要 JSONPath 规则）")
            return items
        }
        val doc = RuleParser.parse(html, url)
        val base = doc.baseUri().ifBlank { url }
        val items = parseItems(
            doc = doc,
            base = base,
            listRule = rule.bookList,
            nameRule = rule.name,
            bookUrlRule = rule.bookUrl,
            coverRule = rule.coverUrl,
            authorRule = rule.author,
            introRule = rule.intro,
            query = query,
            page = page,
        )
        if (items.isEmpty()) throw SourceException("没有解析到搜索结果（规则可能与当前网页不匹配）")
        return items
    }

    override suspend fun browse(url: String?, page: Int): List<SearchItem> {
        ensureSupportedType()
        val target = url?.takeIf { it.isNotBlank() } ?: return emptyList()
        if (containsScript(target) && !hasJs) throw SourceException("该书源的发现地址使用了 JS，当前版本暂不支持")
        if (page > 1 && !hasPagePlaceholder(target)) return emptyList()
        val (html, fetchUrl) = fetchHtml(target, page = page)

        // 优先用 explore 规则；为空或解析不到时再尝试 search 规则（很多源两者结构一致）。
        val explore = config.explore
        val attempts = buildList {
            if (explore.bookList.isNotBlank()) {
                add(
                    BrowseRuleSet(
                        listRule = explore.bookList,
                        nameRule = explore.name.ifBlank { config.search.name },
                        bookUrlRule = explore.bookUrl.ifBlank { config.search.bookUrl },
                        coverRule = explore.coverUrl.ifBlank { config.search.coverUrl },
                        authorRule = explore.author.ifBlank { config.search.author },
                        introRule = explore.intro.ifBlank { config.search.intro },
                    ),
                )
            }
            if (config.search.bookList.isNotBlank() && config.search.bookList != explore.bookList) {
                add(
                    BrowseRuleSet(
                        listRule = config.search.bookList,
                        nameRule = config.search.name,
                        bookUrlRule = config.search.bookUrl,
                        coverRule = config.search.coverUrl,
                        authorRule = config.search.author,
                        introRule = config.search.intro,
                    ),
                )
            }
        }
        if (attempts.isEmpty()) throw SourceException("该书源未提供分类列表规则")

        LegadoJson.parse(html)?.let { root ->
            for (attempt in attempts) {
                if (!hasUsableRule(attempt.listRule)) continue
                val items = LegadoJson.parseItems(
                    root = root,
                    listRule = attempt.listRule,
                    nameRule = attempt.nameRule,
                    bookUrlRule = attempt.bookUrlRule,
                    coverRule = attempt.coverRule,
                    authorRule = attempt.authorRule,
                    introRule = attempt.introRule,
                    baseUrl = fetchUrl,
                )
                if (items.isNotEmpty()) return items
            }
            throw SourceException("接口返回 JSON，但发现规则没有匹配到书籍（需要 JSONPath 规则）")
        }

        val doc = RuleParser.parse(html, fetchUrl)
        val base = doc.baseUri().ifBlank { fetchUrl }

        var sawScriptRule = false
        for (attempt in attempts) {
            if (!hasUsableRule(attempt.listRule)) {
                sawScriptRule = true
                continue
            }
            val items = parseItems(
                doc = doc,
                base = base,
                listRule = attempt.listRule,
                nameRule = attempt.nameRule,
                bookUrlRule = attempt.bookUrlRule,
                coverRule = attempt.coverRule,
                authorRule = attempt.authorRule,
                introRule = attempt.introRule,
                page = page,
            )
            if (items.isNotEmpty()) return items
        }
        if (sawScriptRule && attempts.all { !hasUsableRule(it.listRule) }) {
            throw SourceException("该书源的分类列表规则使用了 JS，当前版本暂不支持")
        }
        throw SourceException("没有解析到分类结果（规则可能与当前网页不匹配）")
    }

    private data class BrowseRuleSet(
        val listRule: String,
        val nameRule: String,
        val bookUrlRule: String,
        val coverRule: String,
        val authorRule: String,
        val introRule: String,
    )

    private fun parseItems(
        doc: Element,
        base: String,
        listRule: String,
        nameRule: String,
        bookUrlRule: String,
        coverRule: String,
        authorRule: String,
        introRule: String,
        query: String? = null,
        page: Int? = null,
    ): List<SearchItem> {
        val vars = jsVars(base, key = query, page = page)
        return LegadoRule.elements(doc, listRule, js, vars).mapNotNull { element ->
            val title = textOfOr(element, nameRule, base, vars)
            val link = linkOf(element, bookUrlRule, base, vars)
            if (title.isEmpty() || link.isEmpty()) return@mapNotNull null
            SearchItem(
                title = title,
                url = link,
                cover = resolveOptionalUrl(LegadoRule.value(element, coverRule, base, js, vars), base),
                author = LegadoRule.value(element, authorRule, base, js, vars)
                    ?.trim()?.takeIf { it.isNotEmpty() },
                description = LegadoRule.value(element, introRule, base, js, vars)
                    ?.trim()?.takeIf { it.isNotEmpty() },
            )
        }.distinctBy { it.url }
    }

    private fun linkOf(
        element: Element,
        rule: String,
        base: String,
        variables: Map<String, String?> = jsVars(base),
    ): String {
        if (rule.isNotBlank() && hasUsableRule(rule)) {
            LegadoRule.value(element, rule, base, js, variables)?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                return RuleParser.resolveUrl(fill(value), base)
            }
        }
        val anchor = if (element.tagName().equals("a", ignoreCase = true)) {
            element
        } else {
            element.selectFirst("a[href]")
        }
        val raw = anchor?.absUrl("href")?.ifBlank { anchor?.attr("href").orEmpty() }.orEmpty().trim()
        return if (raw.isEmpty()) "" else RuleParser.resolveUrl(fill(raw), base)
    }

    private fun resolveOptionalUrl(raw: String?, base: String): String? =
        raw?.let(::fill)?.trim()?.takeIf { it.isNotEmpty() }?.let { RuleParser.resolveUrl(it, base) }

    override fun categories(): List<BrowseCategory> {
        val raw = config.exploreUrl
        val resolved = if (raw.isBlank()) {
            raw
        } else {
            evaluateJsTemplate(raw, emptyMap(), origin) ?: raw
        }
        return LegadoExplore.parse(resolved)
    }

    private fun textOfOr(
        element: Element,
        rule: String,
        base: String,
        variables: Map<String, String?> = jsVars(base),
    ): String {
        if (rule.isNotBlank() && hasUsableRule(rule)) {
            LegadoRule.value(element, rule, base, js, variables).orEmpty().trim()
                .takeIf { it.isNotEmpty() }?.let { return it }
        }
        return element.select("a").firstOrNull { it.text().isNotBlank() }?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: element.text().trim()
    }

    override suspend fun details(url: String): BookDetails {
        ensureSupportedType()
        val (html, fetchUrl) = fetchHtml(url)
        val doc = RuleParser.parse(html, fetchUrl)
        val base = doc.baseUri().ifBlank { fetchUrl }
        val vars = jsVars(base)
        val rule = config.bookInfo
        val ruledTitle = if (rule.name.isBlank() || !hasUsableRule(rule.name)) {
            ""
        } else {
            LegadoRule.value(doc, rule.name, base, js, vars).orEmpty().trim()
        }
        val title = ruledTitle
            .ifBlank {
                metaContent(
                    doc,
                    "meta[property=og:novel:book_name]",
                    "meta[property=og:title]",
                ).orEmpty()
            }
            .ifBlank { doc.selectFirst("h1")?.text()?.trim().orEmpty() }
            .ifBlank { doc.title().trim() }
        val author = LegadoRule.value(doc, rule.author, base, js, vars)?.trim()?.takeIf { it.isNotEmpty() }
            ?: metaContent(doc, "meta[property=og:novel:author]", "meta[name=author]")
        val cover = resolveOptionalUrl(
            LegadoRule.value(doc, rule.coverUrl, base, js, vars)
                ?: metaContent(doc, "meta[property=og:image]", "meta[name=og:image]"),
            base,
        )
        val description = LegadoRule.value(doc, rule.intro, base, js, vars)?.trim()?.takeIf { it.isNotEmpty() }
            ?: metaContent(
                doc,
                "meta[property=og:description]",
                "meta[name=description]",
            )
        return BookDetails(
            title = title.ifBlank { "未命名书籍" },
            author = author,
            cover = cover,
            description = description,
            url = url,
        )
    }

    override suspend fun chapters(bookUrl: String): List<ChapterItem> {
        ensureSupportedType()
        val rule = config.toc
        if (rule.chapterList.isBlank()) throw SourceException("该书源未提供目录规则")
        if (!hasUsableRule(rule.chapterList)) {
            throw SourceException("该书源目录规则使用了 JS，当前版本暂不支持")
        }
        val listRule = rule.chapterList.trim()
        if (listRule.isBlank()) throw SourceException("该书源目录列表规则为空")

        var pageUrl = bookUrl
        val first = fetchHtml(pageUrl)
        var doc = RuleParser.parse(first.first, first.second)
        val firstBase = doc.baseUri().ifBlank { pageUrl }
        val firstVars = jsVars(firstBase)
        val tocUrl = LegadoRule.value(doc, config.bookInfo.tocUrl, firstBase, js, firstVars)?.trim()
        if (!tocUrl.isNullOrBlank()) {
            val target = RuleParser.resolveUrl(fill(tocUrl), firstBase)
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
            val vars = jsVars(currentBase)
            LegadoRule.elements(currentDoc, listRule, js, vars).forEach { element ->
                val title = textOfOr(element, rule.chapterName, currentBase, vars)
                val link = linkOf(element, rule.chapterUrl, currentBase, vars)
                if (title.isNotEmpty() && link.isNotEmpty()) {
                    chapters.putIfAbsent(link, title)
                }
            }
            if (rule.nextTocUrl.isBlank()) break
            val nextRaw = LegadoRule.value(currentDoc, rule.nextTocUrl, currentBase, js, vars)?.trim().orEmpty()
            if (nextRaw.isEmpty()) break
            val next = RuleParser.resolveUrl(fill(nextRaw), currentBase)
            if (!visitedPages.add(next)) break
            val nextPage = fetchHtml(next, baseUrl = currentBase)
            currentDoc = RuleParser.parse(nextPage.first, nextPage.second)
            currentBase = currentDoc.baseUri().ifBlank { nextPage.second }
            visitedPages += nextPage.second
        }
        if (chapters.isEmpty()) throw SourceException("没有解析到目录（规则可能与当前网页不匹配）")
        return chapters.entries.mapIndexed { index, (link, title) ->
            ChapterItem(title = title, url = link, index = index)
        }
    }

    override suspend fun content(chapterUrl: String): String {
        ensureSupportedType()
        val rule = config.content
        if (!hasUsableRule(rule.content)) {
            throw SourceException("该书源正文规则使用了 JS，当前版本暂不支持")
        }
        val result = ContentPaginator.collect(
            firstUrl = chapterUrl,
            maxPages = ContentPaginator.DEFAULT_MAX_PAGES,
            fetch = { url -> fetchHtml(url).first },
            parse = { html, url -> parseContentPage(html, url, rule) },
        )
        if (result.truncated || result.errors.isNotEmpty()) {
            throw SourceException(result.errors.firstOrNull() ?: "正文分页未完整加载，已停止缓存")
        }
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
        val vars = jsVars(pageUrl)
        val container = LegadoRule.node(doc, rule.content, js, vars) ?: doc.body()
        container.select("script,style,iframe,noscript").remove()
        container.select("img").forEach { image ->
            val raw = image.attr("data-original").ifBlank { image.attr("data-src").ifBlank { image.attr("src") } }
            if (raw.isNotBlank()) image.attr("src", RuleParser.resolveUrl(raw, pageUrl))
        }
        container.select("a").forEach { anchor ->
            val href = anchor.attr("href")
            if (href.isNotBlank()) anchor.attr("href", RuleParser.resolveUrl(href, pageUrl))
        }
        val next = if (rule.nextContentUrl.isBlank()) {
            null
        } else {
            LegadoRule.value(doc, rule.nextContentUrl, pageUrl, js, vars)
                ?.let { RuleParser.resolveUrl(fill(it), pageUrl) }
        }
        return ContentPaginator.ParsedPage(container.html(), next)
    }

    private fun metaContent(root: Element, vararg selectors: String): String? =
        selectors.firstNotNullOfOrNull { selector ->
            root.selectFirst(selector)?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
        }

    private fun containsScript(raw: String): Boolean {
        val lower = raw.lowercase()
        return lower.contains("@js:") || lower.contains("<js") || lower.contains("</js>")
    }

    private fun hasUsableRule(rule: String): Boolean =
        rule.isNotBlank() && (!containsScript(rule) || hasJs)

    private fun jsVars(
        baseUrl: String,
        key: String? = null,
        page: Int? = null,
        variables: Map<String, String?> = emptyMap(),
    ): Map<String, String?> = buildMap {
        putAll(variables)
        put("baseUrl", baseUrl)
        put("src", baseUrl)
        put("source", origin)
        if (key != null) {
            put("key", key)
            put("searchKey", key)
        }
        if (page != null) put("page", page.toString())
    }

    private fun hasPagePlaceholder(raw: String): Boolean = pagePattern.containsMatchIn(raw)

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
        val variables = jsVars(baseUrl, key = query, page = page)
        val scriptResolved = evaluateJsTemplate(rawUrl, variables, baseUrl) ?: rawUrl
        val prepared = interpolateUrl(scriptResolved, query.orEmpty(), page, variables)
        val (urlPart, options) = parseUrlOptions(prepared)
        if (containsScript(urlPart)) throw SourceException("该书源请求地址的 JS 无法执行或没有返回有效地址")
        val unknown = unknownPlaceholder.find(urlPart)?.groupValues?.getOrNull(1)
        if (unknown != null) {
            throw SourceException("该书源地址使用了暂不支持的动态占位符：{{$unknown}}")
        }
        val finalUrl = RuleParser.resolveUrl(fill(urlPart).trim(), baseUrl)
        if (!finalUrl.startsWith("http://") && !finalUrl.startsWith("https://")) {
            throw SourceException("无效的来源地址：${urlPart.take(120)}")
        }
        val requestBody = options.body?.let { body ->
            val scriptResolvedBody = evaluateJsTemplate(body, variables, baseUrl) ?: body
            interpolateUrl(scriptResolvedBody, query.orEmpty(), page, variables)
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
        if (html.isBlank()) {
            throw SourceException("站点返回空内容，书源可能已失效或需要登录 / 浏览器验证")
        }
        val lower = html.lowercase()
        if (looksLikeBrowserChallenge(lower)) {
            throw SourceException("站点启用了浏览器验证，当前版本暂不支持绕过验证")
        }
        if (looksLikeJsShell(lower)) {
            throw SourceException("页面由 JavaScript 动态渲染，当前版本暂不支持 WebView / JS 书源")
        }
        return html to finalUrl
    }

    private fun looksLikeBrowserChallenge(lowerHtml: String): Boolean =
        lowerHtml.contains("cf-chl") || lowerHtml.contains("challenge-platform")

    private fun looksLikeJsShell(lowerHtml: String): Boolean {
        val hasLikelyContent = lowerHtml.contains("class=\"book") ||
            lowerHtml.contains("<article") ||
            lowerHtml.contains("<main") ||
            lowerHtml.contains("<table") ||
            lowerHtml.length > 30_000
        val noscriptJs = lowerHtml.contains("<noscript>") &&
            (lowerHtml.contains("javascript") || lowerHtml.contains("启用javascript")) &&
            !hasLikelyContent
        val emptyAppShell = (lowerHtml.contains("id=\"app\"") || lowerHtml.contains("id='app'")) &&
            (lowerHtml.contains("type=\"module\"") || lowerHtml.contains("type='module'")) &&
            lowerHtml.contains("</script>") &&
            !hasLikelyContent
        return noscriptJs || emptyAppShell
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
        val trimmed = rule.trim()
        if (trimmed.isBlank()) return html
        val leadingSeparator = trimmed.startsWith("##")
        val pieces = if (leadingSeparator) trimmed.removePrefix("##").split("##", limit = 2) else trimmed.split("##", limit = 2)
        val pattern = pieces.first().trim()
        if (pattern.isEmpty()) return html
        val replacement = pieces.getOrElse(1) { "" }
        require(pattern.length <= MAX_REGEX_PATTERN_CHARS) {
            "书源正文正则过长（上限 $MAX_REGEX_PATTERN_CHARS 字符）"
        }
        require(html.length <= MAX_REGEX_INPUT_CHARS) {
            "书源正文正则处理内容过大（上限 $MAX_REGEX_INPUT_CHARS 字符）"
        }
        return try {
            Pattern.compile(pattern).matcher(html).replaceAll(replacement)
        } catch (error: RuntimeException) {
            throw SourceException("书源正文正则无效或使用了暂不支持的语法：${error.message}", error)
        }
    }

    /** 支持内置占位符，并用受限 JS 求值其它 `{{表达式}}`。 */
    private fun interpolateUrl(
        raw: String,
        query: String,
        page: Int?,
        variables: Map<String, String?>,
    ): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        var out = raw.replace("{{key}}", encoded).replace("{{searchKey}}", encoded)
        out = out.replace("{{baseUrl}}", origin)
        if (page != null) {
            out = pagePattern.replace(out) { match ->
                val offset = match.groupValues[1].replace(" ", "").toIntOrNull() ?: 0
                (page + offset).toString()
            }
        }
        if (!raw.contains("{{key}}") && !raw.contains("{{searchKey}}") && out.contains("%s")) {
            out = out.replaceFirst("%s", encoded)
        }
        if (!hasJs) return out
        val exprVars = jsVars(
            baseUrl = variables["baseUrl"].orEmpty(),
            key = query,
            page = page,
            variables = variables,
        )
        return unknownPlaceholder.replace(out) { match ->
            val expression = match.groupValues[1]
            js.evaluate(expression, exprVars)?.takeIf { it.isNotBlank() } ?: match.value
        }
    }

    private fun evaluateJsTemplate(raw: String, variables: Map<String, String?>, baseUrl: String): String? {
        if (!hasJs) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val vars = jsVars(baseUrl, variables = variables)
        if (trimmed.startsWith("@js:", ignoreCase = true)) {
            return js.evaluate(trimmed.substring(4).trim(), vars)
        }
        if (!trimmed.contains("<js", ignoreCase = true)) return null
        var out = trimmed
        var guard = 0
        while (guard++ < 10) {
            val match = inlineJs.find(out) ?: break
            val replacement = js.evaluate(match.groupValues[1], vars) ?: ""
            out = out.replaceRange(match.range, replacement)
        }
        return out
    }

    private val pagePattern = Regex("""\{\{\s*page\s*([+-]\s*\d+)?\s*\}\}""")
    private val unknownPlaceholder = Regex("""\{\{\s*([^{}]+?)\s*\}\}""")
    private val inlineJs = Regex("""<js>(.*?)</js>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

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
        const val NOVEL_SOURCE_TYPE = 0
        const val MAX_TOC_PAGES = 50
        const val MAX_REGEX_PATTERN_CHARS = 4_096
        const val MAX_REGEX_INPUT_CHARS = 16 * 1024 * 1024
    }
}
