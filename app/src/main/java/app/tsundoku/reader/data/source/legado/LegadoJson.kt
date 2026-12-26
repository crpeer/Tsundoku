package app.tsundoku.reader.data.source.legado

import app.tsundoku.reader.data.source.web.RuleParser
import app.tsundoku.reader.domain.model.SearchItem
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Legado 常见的 JSON API 规则：支持 `$.data.books[*]` 这类基础 JSONPath。 */
internal object LegadoJson {

    fun parse(raw: String): JsonElement? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null
        return runCatching { SourceConfigs.json.parseToJsonElement(trimmed) }.getOrNull()
    }

    fun parseItems(
        root: JsonElement,
        listRule: String,
        nameRule: String,
        bookUrlRule: String,
        coverRule: String,
        authorRule: String,
        introRule: String,
        baseUrl: String,
    ): List<SearchItem> {
        val selected = baseCandidates(listRule)
            .filter { it.startsWith("$") }
            .map { path -> select(root, path) }
            .firstOrNull { it.isNotEmpty() }
            ?: return emptyList()
        val nodes = if (selected.size == 1 && selected.first() is JsonArray) {
            (selected.first() as JsonArray).toList()
        } else {
            selected
        }
        return nodes.mapNotNull { node ->
            val title = value(node, nameRule)?.trim().orEmpty()
            val link = resolve(value(node, bookUrlRule), baseUrl)
            if (title.isEmpty() || link.isEmpty()) return@mapNotNull null
            SearchItem(
                title = title,
                url = link,
                cover = resolve(value(node, coverRule), baseUrl),
                author = value(node, authorRule)?.trim()?.takeIf { it.isNotEmpty() },
                description = value(node, introRule)?.trim()?.takeIf { it.isNotEmpty() },
            )
        }.distinctBy { it.url }
    }

    fun value(node: JsonElement, rule: String): String? {
        if (rule.isBlank()) return null
        val pieces = rule.split("##", limit = 3)
        val baseRule = pieces.getOrElse(0) { "" }.trim()
        val pattern = pieces.getOrElse(1) { "" }.trim()
        val replacement = pieces.getOrElse(2) { "" }

        var raw: String? = null
        for (candidate in baseRule.split("||")) {
            val text = candidate.trim()
            if (text.isEmpty() || isUnsupported(text)) continue
            val resolved = when {
                TEMPLATE.containsMatchIn(text) -> fillTemplate(text, node)
                text.startsWith("$") -> select(node, text).joinToString("、") { primitiveText(it) }
                    .takeIf { it.isNotEmpty() }
                text.startsWith("http://") || text.startsWith("https://") -> text
                FIELD_NAME.matches(text) -> (node as? JsonObject)?.get(text)?.let(::primitiveText)
                    ?.takeIf { it.isNotEmpty() }
                else -> null
            }
            if (!resolved.isNullOrBlank()) {
                raw = resolved
                break
            }
        }
        val selected = raw ?: return null
        val result = if (pattern.isEmpty()) {
            selected
        } else {
            runCatching { Regex(pattern).replace(selected, replacement) }.getOrDefault(selected)
        }.trim()
        return result.takeIf { it.isNotEmpty() }
    }

    fun select(root: JsonElement, rawPath: String): List<JsonElement> {
        val path = rawPath.trim()
        if (!path.startsWith("$")) return emptyList()
        var current = listOf(root)
        var rest = path.removePrefix("$")
        while (rest.isNotEmpty()) {
            when {
                rest.startsWith(".*") -> {
                    rest = rest.removePrefix(".*")
                    current = current.flatMap { element ->
                        when (element) {
                            is JsonArray -> element.toList()
                            is JsonObject -> element.values.toList()
                            else -> emptyList()
                        }
                    }
                }
                rest.startsWith(".") -> {
                    rest = rest.removePrefix(".")
                    val name = rest.takeWhile { it != '.' && it != '[' }
                    if (name.isEmpty()) return emptyList()
                    rest = rest.removePrefix(name)
                    current = current.mapNotNull { (it as? JsonObject)?.get(name) }
                }
                rest.startsWith("[*") -> {
                    val close = rest.indexOf(']')
                    if (close < 0) return emptyList()
                    rest = rest.substring(close + 1)
                    current = current.flatMap { element ->
                        when (element) {
                            is JsonArray -> element.toList()
                            is JsonObject -> element.values.toList()
                            else -> emptyList()
                        }
                    }
                }
                rest.startsWith("[") -> {
                    val close = rest.indexOf(']')
                    if (close < 0) return emptyList()
                    val token = rest.substring(1, close).trim()
                    rest = rest.substring(close + 1)
                    current = current.flatMap { element ->
                        when {
                            token.toIntOrNull() != null && element is JsonArray ->
                                listOfNotNull(element.getOrNull(token.toInt()))
                            (token.startsWith("'") && token.endsWith("'")) ||
                                (token.startsWith("\"") && token.endsWith("\"")) -> {
                                val key = token.substring(1, token.length - 1)
                                listOfNotNull((element as? JsonObject)?.get(key))
                            }
                            else -> emptyList()
                        }
                    }
                }
                else -> return emptyList()
            }
            if (current.isEmpty()) return emptyList()
        }
        return current
    }

    private fun fillTemplate(template: String, node: JsonElement): String? {
        var missing = false
        val filled = TEMPLATE.replace(template) { match ->
            val path = match.groupValues[1].trim()
            val value = select(node, path).joinToString("、") { primitiveText(it) }
            if (value.isEmpty()) missing = true
            value
        }
        return filled.takeUnless { missing }
    }

    private fun primitiveText(element: JsonElement): String = when (element) {
        is JsonNull -> ""
        is JsonPrimitive -> element.contentOrNull.orEmpty()
        else -> element.toString()
    }

    private fun resolve(value: String?, baseUrl: String): String {
        val raw = value?.trim().orEmpty()
        return if (raw.isEmpty()) "" else RuleParser.resolveUrl(raw, baseUrl)
    }

    private fun isUnsupported(rule: String): Boolean {
        val lower = rule.lowercase()
        if (lower.startsWith("@js:") || lower.contains("<js") || lower.contains("@js:")) return true
        if (rule.startsWith("class.") || rule.startsWith("id.") || rule.startsWith("tag.")) return true
        if (rule.startsWith("@CSS:", ignoreCase = true) || rule.startsWith("@XPath:", ignoreCase = true)) return true
        if (rule.startsWith(".") || rule.startsWith("#") || rule.startsWith("[")) return true
        if (rule.contains("@") && !TEMPLATE.containsMatchIn(rule)) return true
        return false
    }

    private fun baseCandidates(rule: String): List<String> =
        rule.substringBefore("##").split("||").map { it.trim() }

    private val TEMPLATE = Regex("""\{\s*(\$[^{}]+?)\s*\}""")
    private val FIELD_NAME = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")
}
