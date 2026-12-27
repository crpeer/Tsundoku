package app.tsundoku.reader.data.source

import app.tsundoku.reader.data.source.web.RuleParser
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.SourceConfigs
import app.tsundoku.reader.domain.model.SourceType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

data class SourceLoginPage(
    val url: String?,
    val headers: Map<String, String> = emptyMap(),
    /** Hosts from the source origin and configured login URL that may contribute cookies. */
    val allowedCookieHosts: Set<String> = emptySet(),
)

/** 从来源配置中取登录页地址和请求头；登录由应用内 WebView 完成。 */
object SourceLoginInfo {

    fun resolve(info: BookSourceInfo): SourceLoginPage {
        val obj = runCatching { SourceConfigs.json.parseToJsonElement(info.config).jsonObject }.getOrNull()
        val baseUrl = when (info.type) {
            SourceType.LEGADO -> obj?.string("bookSourceUrl")
            SourceType.WEB -> obj?.string("base_url")
            SourceType.RSS -> obj?.string("feed_url")
            SourceType.OPDS -> obj?.string("url")
            SourceType.LOCAL -> null
        }?.substringBefore("##")?.substringBefore('#')?.trim()?.takeIf { it.startsWith("http") }

        val loginRaw = if (info.type == SourceType.LEGADO) obj?.string("loginUrl") else null
        val login = loginRaw
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.startsWith("@js:", ignoreCase = true) }
            ?.substringBefore(",{")
            ?.replace("{{baseUrl}}", baseUrl.orEmpty())
            ?.let { RuleParser.resolveUrl(it, baseUrl) }
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val headers = parseHeaders(obj?.string("header"))
        val allowedHosts = listOfNotNull(baseUrl, login)
            .mapNotNull { runCatching { java.net.URI(it).host?.lowercase() }.getOrNull() }
            .toSet()
        return SourceLoginPage(
            url = login ?: baseUrl,
            headers = headers,
            allowedCookieHosts = allowedHosts,
        )
    }

    private fun parseHeaders(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            SourceConfigs.json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, value) ->
                if (key.equals("cookie", ignoreCase = true)) return@mapNotNull null
                val text = (value as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                key to text
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
}
