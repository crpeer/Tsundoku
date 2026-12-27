package app.tsundoku.reader.data.source.legado

import app.tsundoku.reader.data.source.web.RuleParser
import org.jsoup.nodes.Element
import com.google.re2j.Pattern

/**
 * Legado（阅读 3.0）规则翻译。
 *
 * 支持 CSS / class. / id. / tag. 选择器、索引、多 class、XPath、`||` 回退、
 * `##` 正则后处理、基础 JSONPath，以及受限 Rhino JavaScript 规则（`@js:` / `<js>`）。
 */
object LegadoRule {

    private val getters = setOf(
        "text", "owntext", "html", "all", "outerhtml", "href", "src", "content",
        "poster", "data-src", "data-original", "data-url", "action", "title", "alt", "value",
    )

    private val indexedTag = Regex("^([A-Za-z][A-Za-z0-9]*)\\.(-?\\d+)$")
    private val prefixedIndexed = Regex("""^(class|id|tag)\.(.+?)\.(-?\d+)$""")
    private val attributeName = Regex("""^[A-Za-z_][A-Za-z0-9_:.-]*$""")

    private val urlAttributes = setOf(
        "href", "src", "content", "poster", "data-src", "data-original", "data-url", "action",
    )
    private val urlAttributeRegex = Regex(
        """/@(?:href|src|content|poster|data-src|data-original|data-url)$""",
        RegexOption.IGNORE_CASE,
    )
    private val xpathAttributePattern = Regex("""^(.*)/@([A-Za-z_][\w:.-]*)\s*$""")
    private val xpathTextSuffix = Regex("""/text\(\)\s*$""")
    private val jsBlock = Regex("""<js>(.*?)</js>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val leadingJs = Regex("""^\s*<js>(.*?)</js>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** 列表规则（bookList / chapterList），返回命中的元素。 */
    fun elements(
        root: Element,
        rule: String,
        js: LegadoJs? = null,
        variables: Map<String, String?> = emptyMap(),
    ): List<Element> {
        val vars = withBaseVariables(variables, root.baseUri())
        val transformed = transformLeadingJs(root, rule, js, vars)
        val workingRoot = transformed?.first ?: root
        val workingRule = transformed?.second ?: rule
        val parts = splitPost(workingRule)
        for (candidate in splitCandidates(parts.base)) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty()) continue
            val rawFirst = stripCssPrefix(trimmed)
            val reverse = rawFirst.startsWith("-")
            val first = rawFirst.trimStart('-', '+').trim()
            if (first.isEmpty() || containsJs(first)) continue
            val nodes = if (isXPath(first)) {
                runCatching { workingRoot.selectXpath(xpathExpression(first)).toList() }.getOrDefault(emptyList())
            } else {
                val parts = first.split("@")
                var current = selectToken(workingRoot, parts.first())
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

    /** 元素规则（详情/目录/正文），返回命中的元素。 */
    fun node(
        root: Element,
        rule: String,
        js: LegadoJs? = null,
        variables: Map<String, String?> = emptyMap(),
    ): Element? {
        val vars = withBaseVariables(variables, root.baseUri())
        val transformed = transformLeadingJs(root, rule, js, vars)
        val workingRoot = transformed?.first ?: root
        val workingRule = transformed?.second ?: rule
        for (candidate in splitCandidates(splitPost(workingRule).base)) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty() || containsJs(trimmed)) continue
            val first = stripCssPrefix(trimmed).trimStart('-', '+').trim()
            if (first.isEmpty()) continue
            val hit = if (isXPath(first)) {
                runCatching { workingRoot.selectXpath(xpathExpression(first)).firstOrNull() }.getOrNull()
            } else {
                val parts = first.split("@")
                var nodes = selectToken(workingRoot, parts.first())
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

    /** 取值规则，返回字符串结果；支持 JS 转换、`##` 后处理与 URL 补全。 */
    fun value(
        root: Element,
        rule: String,
        baseUrl: String?,
        js: LegadoJs? = null,
        variables: Map<String, String?> = emptyMap(),
    ): String? {
        if (rule.isBlank()) return null
        val vars = withBaseVariables(variables, baseUrl ?: root.baseUri())
        if (!containsJs(rule)) return valueNoJs(root, rule, baseUrl, js, vars)

        for (candidate in splitCandidates(rule)) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty()) continue
            val jsIndex = jsMarkerIndex(trimmed)
            if (jsIndex < 0) {
                val result = valueNoJs(root, trimmed, baseUrl, js, vars)
                if (!result.isNullOrBlank()) return result
                continue
            }
            val engine = js ?: continue
            val prefix = trimmed.substring(0, jsIndex).trim()
            val scriptPart = trimmed.substring(jsIndex).trim()
            val initial = if (prefix.isEmpty()) "" else extractRaw(root, prefix, baseUrl, engine, vars)?.first.orEmpty()
            val evaluated = evaluateJsPart(scriptPart, initial, engine, vars, baseUrl)
            val out = evaluated?.trim()
            if (!out.isNullOrEmpty()) return out
        }
        return null
    }

    private fun valueNoJs(
        root: Element,
        rule: String,
        baseUrl: String?,
        js: LegadoJs?,
        variables: Map<String, String?>,
    ): String? {
        val parts = splitPost(rule)
        for (candidate in splitCandidates(parts.base)) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty() || containsJs(trimmed)) continue
            val extracted = extractRaw(root, trimmed, baseUrl, js, variables) ?: continue
            val withPost = if (parts.pattern.isEmpty()) {
                extracted.first
            } else {
                applyRegex(extracted.first, parts.pattern, parts.replacement)
            }
            val out = withPost.trim()
            if (out.isEmpty()) continue
            return if (extracted.second) RuleParser.resolveUrl(out, baseUrl) else out
        }
        return null
    }

    /** 返回 (原值, 是否 URL 属性)。 */
    private fun extractRaw(
        root: Element,
        candidate: String,
        baseUrl: String?,
        js: LegadoJs?,
        variables: Map<String, String?>,
    ): Pair<String, Boolean>? {
        val body = stripCssPrefix(candidate.trim())
        if (body.isEmpty() || body.startsWith("@js:", ignoreCase = true) || containsJs(body)) return null
        if (body.startsWith("@get:", ignoreCase = true)) {
            val key = body.substring(5).trim().removeSurrounding("{", "}")
            return js?.getVariable(key)?.let { it to false }
        }
        return when {
            isXPath(body) -> xpathValue(root, xpathExpression(body))?.let { value ->
                value to urlAttributeRegex.containsMatchIn(body)
            }
            isGetter(body) -> read(root, body)
            else -> rawValue(root, body)
        }
    }

    private fun transformLeadingJs(
        root: Element,
        rule: String,
        js: LegadoJs?,
        variables: Map<String, String?>,
    ): Pair<Element, String>? {
        var rest = rule.trimStart()
        val scripts = mutableListOf<String>()
        while (true) {
            val match = leadingJs.find(rest) ?: break
            scripts += match.groupValues[1]
            rest = rest.substring(match.range.last + 1).trimStart()
        }
        if (scripts.isEmpty() || js == null) return null
        var html = root.outerHtml()
        for (script in scripts) {
            val next = js.evaluate(script, variables + mapOf("result" to html))
            if (next != null) html = next
        }
        return RuleParser.parse(html, root.baseUri()) to rest
    }

    private fun evaluateJsPart(
        part: String,
        initial: String,
        js: LegadoJs,
        variables: Map<String, String?>,
        baseUrl: String?,
    ): String? {
        val trimmed = part.trim()
        val vars = variables + mapOf(
            "result" to initial,
            "baseUrl" to baseUrl.orEmpty(),
            "src" to baseUrl.orEmpty(),
        )
        if (trimmed.startsWith("@js:", ignoreCase = true)) {
            return js.evaluate(trimmed.substring(4).trim(), vars)
        }
        val blocks = jsBlock.findAll(trimmed).toList()
        if (blocks.isEmpty()) return null
        var current = initial
        for (block in blocks) {
            val next = js.evaluate(block.groupValues[1], vars + ("result" to current))
            if (next != null) current = next
        }
        return current
    }

    private fun containsJs(rule: String): Boolean = jsMarkerIndex(rule) >= 0

    private fun jsMarkerIndex(rule: String): Int {
        val block = rule.indexOf("<js", ignoreCase = true)
        val inline = rule.indexOf("@js:", ignoreCase = true)
        return when {
            block < 0 -> inline
            inline < 0 -> block
            else -> minOf(block, inline)
        }
    }

    /** 只在 JS 块之外的 `||` 处切分候选。 */
    private fun splitCandidates(rule: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var index = 0
        var inJsBlock = false
        var jsTail = false
        while (index < rule.length) {
            if (!inJsBlock && !jsTail && rule.regionMatches(index, "<js", 0, 3, ignoreCase = true)) {
                inJsBlock = true
            }
            if (inJsBlock && rule.regionMatches(index, "</js>", 0, 5, ignoreCase = true)) {
                current.append(rule, index, index + 5)
                index += 5
                inJsBlock = false
                continue
            }
            if (!inJsBlock && !jsTail && rule.regionMatches(index, "@js:", 0, 4, ignoreCase = true)) {
                jsTail = true
            }
            if (!inJsBlock && !jsTail && rule.startsWith("||", index)) {
                result += current.toString()
                current.clear()
                index += 2
                continue
            }
            current.append(rule[index])
            index++
        }
        result += current.toString()
        return result
    }

    private fun withBaseVariables(
        variables: Map<String, String?>,
        baseUrl: String?,
    ): Map<String, String?> {
        if (baseUrl.isNullOrBlank()) return variables
        return variables + mapOf("baseUrl" to baseUrl, "src" to baseUrl)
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

    private fun classSelector(raw: String): String =
        raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString("") { name ->
            "." + name.trimStart('.')
        }

    private fun indexed(list: List<Element>, raw: Int): List<Element> {
        val index = if (raw < 0) list.size + raw else raw
        return listOfNotNull(list.getOrNull(index))
    }

    private fun isGetter(token: String): Boolean = token.lowercase() in getters

    private fun isBareAttribute(token: String): Boolean {
        val text = token.trim()
        if (text == "children") return false
        if (text.startsWith("class.") || text.startsWith("id.") || text.startsWith("tag.")) return false
        if (text.startsWith(".") || text.startsWith("#") || text.startsWith("[")) return false
        if (text.startsWith("@CSS:", ignoreCase = true) || text.startsWith("@XPath:", ignoreCase = true)) return false
        return attributeName.matches(text)
    }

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
        require(pattern.length <= MAX_REGEX_PATTERN_CHARS) {
            "书源正则规则过长（上限 $MAX_REGEX_PATTERN_CHARS 字符）"
        }
        require(raw.length <= MAX_REGEX_INPUT_CHARS) {
            "书源正则处理内容过大（上限 $MAX_REGEX_INPUT_CHARS 字符）"
        }
        // RE2/J guarantees linear-time matching and intentionally rejects constructs
        // such as look-behind/backreferences that cannot be evaluated safely.
        return try {
            Pattern.compile(pattern).matcher(raw).replaceAll(replacement)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("书源正则无效或使用了暂不支持的语法：${error.message}", error)
        }
    }

    private const val MAX_REGEX_PATTERN_CHARS = 4_096
    private const val MAX_REGEX_INPUT_CHARS = 16 * 1024 * 1024
}
