package app.tsundoku.reader.ui.reader

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import java.util.Locale

private val DANGEROUS_TAGS = listOf(
    "script",
    "iframe",
    "frame",
    "frameset",
    "object",
    "embed",
    "applet",
    "form",
    "base",
    "meta[http-equiv]",
)

private val URL_ATTRIBUTES = setOf(
    "href",
    "src",
    "data",
    "poster",
    "action",
    "formaction",
    "xlink:href",
)

/** 清洗一份完整 HTML 文档（EPUB 本地章节）。 */
internal fun sanitizeForScript(raw: String): String {
    val doc = Jsoup.parse(raw)
    sanitizeDocument(doc)
    return doc.html()
}

/** 清洗要嵌入阅读器模板的 HTML 片段（TXT / 网页书源缓存）。 */
internal fun sanitizeFragmentForScript(raw: String): String {
    val doc = Jsoup.parseBodyFragment(raw)
    sanitizeDocument(doc)
    return doc.body().html()
}

private fun sanitizeDocument(doc: Document) {
    doc.outputSettings()
        .prettyPrint(false)
        .escapeMode(Entities.EscapeMode.xhtml)
        .charset(Charsets.UTF_8)

    DANGEROUS_TAGS.forEach { selector ->
        doc.select(selector).remove()
    }

    for (element in doc.allElements) {
        val attributes = element.attributes()
        val remove = attributes.map { it.key }.filter { key ->
            val normalized = key.lowercase(Locale.ROOT)
            normalized.startsWith("on") ||
                normalized == "srcdoc" ||
                (normalized in URL_ATTRIBUTES && isDangerousUrl(attributes[key]))
        }
        remove.forEach(element::removeAttr)
    }
}

private fun isDangerousUrl(value: String): Boolean {
    val normalized = value
        .trim()
        .filterNot { it.isWhitespace() || it.isISOControl() }
        .lowercase(Locale.ROOT)
    return normalized.startsWith("javascript:") ||
        normalized.startsWith("vbscript:") ||
        normalized.startsWith("data:text/html")
}
