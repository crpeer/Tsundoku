package app.tsundoku.reader.data.source

import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.SourceConfigs
import app.tsundoku.reader.domain.model.SourceType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.URI

/** 优先使用书源自带图标，否则从站点地址推导 favicon。 */
object SourceIconResolver {

    fun resolve(info: BookSourceInfo): String? {
        info.iconUrl?.takeIf(::isHttpUrl)?.let { return it }
        val obj = runCatching { SourceConfigs.json.parseToJsonElement(info.config).jsonObject }.getOrNull()
            ?: return null
        if (info.type == SourceType.LEGADO) {
            obj.string("bookSourceIcon")?.takeIf(::isHttpUrl)?.let { return it }
        }
        val baseUrl = when (info.type) {
            SourceType.LEGADO -> obj.string("bookSourceUrl")
            SourceType.WEB -> obj.string("base_url")
            SourceType.RSS -> obj.string("feed_url")
            SourceType.OPDS -> obj.string("url")
            SourceType.LOCAL -> null
        }
        return faviconUrl(baseUrl)
    }

    fun faviconUrl(rawBaseUrl: String?): String? {
        val cleaned = rawBaseUrl?.trim()
            ?.substringBefore("##")
            ?.substringBefore('#')
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
        val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
        return "$scheme://$authority/favicon.ico"
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }

    private fun isHttpUrl(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)
}
