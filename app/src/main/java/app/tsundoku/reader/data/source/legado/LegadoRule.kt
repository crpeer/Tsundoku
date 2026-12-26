package app.tsundoku.reader.data.source.legado

import app.tsundoku.reader.data.source.web.RuleParser
import org.jsoup.nodes.Element

/**
 * Legado（阅读 3.0）书源规则的最小可用子集。
 *
 * 支持：
 *  - 选择器：`class.xxx` / `id.xxx` / `tag.xxx` / 原生 CSS
 *  - 链式下钻：`class.list@tag.a@href`，带索引的 `tr.0` / `a.1` / `td.-1`
 *  - 选择器：`@XPath:` / 以 `/` 开头的 XPath、`@CSS:` 前缀
 *  - 取值：`@text` / `@ownText` / `@html` / `@all` / `@href` / `@src`，
 *    也兼容直接写 `href` / `ownText` 等取值
 *  - 兜底：`||`（列表与取值均逐个尝试，取第一个非空）
 *  - 后处理：`##正则`（删除匹配）与 `##正则##替换`
 *
 * 不支持（遇到时返回 null，由上层提示用户换源）：`@js:`、`@get:` 变量、`&&` 合并、`%%`。
 */
object LegadoRule {

    private val getters = setOf(
        "text", "owntext", "html", "all", "outerhtml", "href", "src", "content",
        "poster", "data-src", "data-original", "data-url", "action", "title", "alt", "value",
    )

    private val indexedTag = Regex("^([A-Za-z][A-Za-z0-9]*)\\.(-?\\d+)$")

    /** 列表规则（bookList / chapterList），返回命中的元素。 */
    fun elements(root: Element, rule: String): List<Element> {
        for (candidate in splitPost(rule).base.split("||")) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("@js:") || containsScript(trimmed)) continue
            // Legado 的列表规则以 `-` 开头表示倒序，以 `+` 开头表示正序。
            val rawFirst = stripCssPrefix(trimmed)
            val reverse = rawFirst.startsWith("-")
            val first = rawFirst.trimStart('-', '+').trim()
            if (first.isEmpty()) continue
            val nodes = if (isXPath(first)) {
                runCatching { root.selectXpath(xpathExpression(first)).toList() }.getOrDefault(emptyList())
            } else {
                val parts = first.split("@")
                var current = selectToken(root, parts.first())
                for (index in 1 until parts.size) {
                    val token = parts[index].trim()
                    if (token.isEmpty()) continue
                    if (isGetter(token)) break
                    current = current.flatMap { selectToken(it, token) }
                }
                current
            }
            if (nodes.isNotEmpty()) return if (reverse) nodes.asReversed() else nodes
        }
        return emptyList()
    }

    /** 元素规则（详情/目录/正文），返回最后一个命中元素。 */
    fun node(root: Element, rule: String): Element? {
        for (candidate in splitPost(rule).base.split("||")) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("@js:") || containsScript(trimmed)) continue
            val first = stripCssPrefix(trimmed).trimStart('-', '+').trim()
            if (first.isEmpty()) continue
            val hit = if (isXPath(first)) {
                runCatching { root.selectXpath(xpathExpression(first)).firstOrNull() }.getOrNull()
            } else {
                val parts = first.split("@")
                var nodes = selectToken(root, parts.first())
                for (index in 1 until parts.size) {
                    val token = parts[index].trim()
                    if (token.isEmpty() || isGetter(token)) continue
                    nodes = nodes.flatMap { selectToken(it, token) }
                }
                nodes.firstOrNull()
            }
            if (hit != null) return hit
        }
        return null
    }

    /** 取值规则，返回字符串结果（先做 `##` 后处理，再补全 URL）。 */
    fun value(root: Element, rule: String, baseUrl: String?): String? {
        if (rule.isBlank()) return null
        val (baseRule, pattern, replacement) = splitPost(rule)
        for (candidate in baseRule.split("||")) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("@js:") || containsScript(trimmed)) continue
            val body = stripCssPrefix(trimmed)
            val extracted = when {
                isXPath(body) -> xpathValue(root, xpathExpression(body))?.let { value ->
                    value to urlAttributeRegex.containsMatchIn(body)
                }
                isGetter(body) -> read(root, body)
                else -> rawValue(root, body)
            } ?: continue
            val withPost = if (pattern.isEmpty()) extracted.first else applyRegex(extracted.first, pattern, replacement)
            val out = withPost.trim()
            if (out.isEmpty()) continue
            return if (extracted.second) RuleParser.resolveUrl(out, baseUrl) else out
        }
        return null
    }

    private data class RuleParts(val base: String, val pattern: String, val replacement: String)

    private fun splitPost(rule: String): RuleParts {
        val pieces = rule.split("##", limit = 3)
        return RuleParts(
            base = pieces.getOrElse(0) { "" }.trim(),
            pattern = pieces.getOrElse(1) { "" }.trim(),
            replacement = pieces.getOrElse(2) { "" },
        )
    }

    private fun stripCssPrefix(rule: String): String =
        if (rule.startsWith("@CSS:", ignoreCase = true)) rule.substring(5).trim() else rule.trim()

    private fun isXPath(rule: String): Boolean =
        rule.startsWith("@XPath:", ignoreCase = true) || rule.startsWith("/")

    private fun xpathExpression(rule: String): String =
        if (rule.startsWith("@XPath:", ignoreCase = true)) rule.substring(7) else rule

    private fun xpathValue(root: Element, expression: String): String? {
        val attr = xpathAttributePattern.matchEntire(expression.trim())
        if (attr != null) {
            val nodeExpr = attr.groupValues[1]
            val name = attr.groupValues[2]
            val node = runCatching { root.selectXpath(nodeExpr).firstOrNull() }.getOrNull()
            return node?.attr(name)?.trim()?.takeIf { it.isNotEmpty() }
        }
        val nodeExpr = expression.trim().replace(xpathTextSuffix, "")
        return runCatching { root.selectXpath(nodeExpr).firstOrNull()?.text()?.trim() }.getOrNull()
    }

    private val urlAttributeRegex = Regex(
        """/@(?:href|src|content|poster|data-src|data-original|data-url)$""",
        RegexOption.IGNORE_CASE,
    )
    private val xpathAttributePattern = Regex("""^(.*)/@([A-Za-z_][\w:.-]*)\s*$""")
    private val xpathTextSuffix = Regex("""/text\(\)\s*$""")

    /** 返回 (原值, 是否 URL 属性)。 */
    private fun rawValue(root: Element, spec: String): Pair<String, Boolean>? {
        if (spec.isEmpty()) return null
        val parts = spec.split("@")
        var nodes = selectToken(root, parts.first())
        if (nodes.isEmpty()) return null
        for (index in 1 until parts.size) {
            val token = parts[index].trim()
            if (token.isEmpty()) continue
            if (isGetter(token) || (index == parts.lastIndex && isBareAttribute(token))) {
                val element = nodes.firstOrNull() ?: return null
                return read(element, token)
            }
            nodes = nodes.flatMap { selectToken(it, token) }
            if (nodes.isEmpty()) return null
        }
        return nodes.firstOrNull()?.text()?.let { it to false }
    }

    private fun selectToken(element: Element, token: String): List<Element> {
        val text = token.trim()
        if (text.isEmpty()) return listOf(element)
        if (text == "children") return element.children()
        prefixedIndexed.find(text)?.let { match ->
            val kind = match.groupValues[1]
            val name = match.groupValues[2]
            val selector = when (kind) {
                "class" -> classSelector(name)
                "id" -> "#$name"
                else -> name
            }
            val list = runCatching { element.select(selector) }.getOrDefault(emptyList())
            return indexed(list, match.groupValues[3].toInt())
        }
        if (text.startsWith("class.")) {
            return runCatching { element.select(classSelector(text.removePrefix("class."))) }
                .getOrDefault(emptyList())
        }
        if (text.startsWith("id.")) {
            return runCatching { element.select("#" + text.removePrefix("id.")) }
                .getOrDefault(emptyList())
        }
        if (text.startsWith("tag.")) {
            return runCatching { element.select(text.removePrefix("tag.")) }
                .getOrDefault(emptyList())
        }
        indexedTag.find(text)?.let { match ->
            val list = runCatching { element.select(match.groupValues[1]) }
                .getOrDefault(emptyList())
            return indexed(list, match.groupValues[2].toInt())
        }
        return runCatching { element.select(text) }.getOrDefault(emptyList())
    }

    /** Legado 的 `class.list bg rank` 表示同时具备多个 class。 */
    private fun classSelector(raw: String): String =
        raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString("") { name ->
            "." + name.trimStart('.')
        }

    private fun indexed(list: List<Element>, raw: Int): List<Element> {
        val index = if (raw < 0) list.size + raw else raw
        return listOfNotNull(list.getOrNull(index))
    }

    private fun isGetter(token: String): Boolean = token.lowercase() in getters

    /** 取值尾部允许任意属性名，例如 `@data-url`、`@aria-label`。 */
    private fun isBareAttribute(token: String): Boolean {
        val text = token.trim()
        if (text == "children") return false
        if (text.startsWith("class.") || text.startsWith("id.") || text.startsWith("tag.")) return false
        if (text.startsWith(".") || text.startsWith("#") || text.startsWith("[")) return false
        if (text.startsWith("@CSS:", ignoreCase = true) || text.startsWith("@XPath:", ignoreCase = true)) return false
        return attributeName.matches(text)
    }

    private val prefixedIndexed = Regex("""^(class|id|tag)\.(.+?)\.(-?\d+)$""")
    private val attributeName = Regex("""^[A-Za-z_][A-Za-z0-9_:.-]*$""")

    private val urlAttributes = setOf(
        "href", "src", "content", "poster", "data-src", "data-original", "data-url", "action",
    )

    private fun read(element: Element, getter: String): Pair<String, Boolean> {
        val name = getter.lowercase()
        if (name == "content") {
            val original = element.attr(getter).trim()
            val isUrl = looksLikePath(original)
            val value = if (isUrl) element.absUrl(getter).ifBlank { original } else original
            return value.trim() to isUrl
        }
        val isUrl = name in urlAttributes || name.endsWith("src") || name.endsWith("url")
        val value = when (name) {
            "text" -> element.text()
            "owntext" -> element.ownText()
            "html" -> element.html()
            "all", "outerhtml" -> element.outerHtml()
            else -> if (isUrl) {
                element.absUrl(getter).ifBlank { element.attr(getter) }
            } else {
                element.attr(getter)
            }
        }.trim()
        return value to isUrl
    }

    private fun looksLikePath(value: String): Boolean =
        value.startsWith("http://") ||
            value.startsWith("https://") ||
            value.startsWith("//") ||
            value.startsWith("/") ||
            value.startsWith("./") ||
            value.startsWith("../")

    private fun applyRegex(raw: String, pattern: String, replacement: String): String {
        if (pattern.isEmpty()) return raw
        return runCatching { Regex(pattern).replace(raw, replacement) }.getOrDefault(raw)
    }

    private fun containsScript(raw: String): Boolean {
        val lower = raw.lowercase()
        return lower.contains("@js:") || lower.contains("<js") || lower.contains("</js>")
    }
}
