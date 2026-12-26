package app.tsundoku.reader.data.source

import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.OpdsConfig
import app.tsundoku.reader.domain.model.RssConfig
import app.tsundoku.reader.domain.model.SourceConfigs
import app.tsundoku.reader.domain.model.SourceType
import app.tsundoku.reader.domain.model.WebSourceConfig
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 一次从文件读取并解析成功的来源集合。 */
sealed interface ParsedSourceFile {
    /** Tsundoku 自己的网页源 / OPDS / RSS 配置，可直接入库。 */
    data class Configs(val sources: List<BookSourceInfo>) : ParsedSourceFile

    /** Legado 的 bookSource JSON，需要交给 [app.tsundoku.reader.data.source.legado.LegadoImporter]。 */
    data class Legado(val json: String, val declaredCount: Int) : ParsedSourceFile
}

/**
 * 来源 JSON 文件解析：不依赖 Android，可单元测试。
 *
 * 支持：
 * - Tsundoku [WebSourceConfig]（单个对象或数组）
 * - Tsundoku [OpdsConfig]
 * - Tsundoku [RssConfig]
 * - Legado 的 bookSource 对象或数组
 */
object SourceFileParser {

    /** 16 MB 足够容纳数千个 Legado 书源，同时避免误选大文件导致内存压力。 */
    const val MAX_BYTES: Int = 16 * 1024 * 1024

    fun parse(json: String, now: Long = System.currentTimeMillis()): ParsedSourceFile {
        require(json.isNotBlank()) { "JSON 文件为空" }
        val root = runCatching { SourceConfigs.json.parseToJsonElement(json) }
            .getOrElse { throw IllegalArgumentException("JSON 格式不正确：${it.message ?: "解析失败"}") }
        val elements: List<JsonObject> = when (root) {
            is JsonArray -> {
                require(root.isNotEmpty()) { "JSON 数组里没有来源" }
                root.mapIndexed { index, element ->
                    element as? JsonObject ?: throw IllegalArgumentException("第 ${index + 1} 项不是 JSON 对象")
                }
            }

            is JsonObject -> listOf(root)
            else -> throw IllegalArgumentException("来源文件顶层必须是 JSON 对象或数组")
        }

        // Legado 的 bookSource 对象以 bookSourceName / bookSourceUrl 标识。
        if (elements.any { it.containsKey("bookSourceName") || it.containsKey("bookSourceUrl") }) {
            return ParsedSourceFile.Legado(json = json, declaredCount = elements.size)
        }

        val sources = elements.mapIndexed { index, obj ->
            runCatching { decodeConfig(obj, now) }.getOrElse { error ->
                throw IllegalArgumentException("第 ${index + 1} 项无法识别为来源：${error.message ?: "格式不支持"}")
            }
        }
        return ParsedSourceFile.Configs(sources)
    }

    private fun decodeConfig(obj: JsonObject, now: Long): BookSourceInfo {
        val typeHint = (obj["type"] as? JsonPrimitive)?.content?.uppercase()
        return when {
            typeHint == "WEB" || obj.containsKey("base_url") -> {
                val config = SourceConfigs.json.decodeFromString<WebSourceConfig>(obj.toString())
                require(config.name.isNotBlank()) { "网页源缺少 name" }
                require(config.baseUrl.isNotBlank()) { "网页源缺少 base_url" }
                BookSourceInfo(
                    id = 0,
                    name = config.name.trim(),
                    type = SourceType.WEB,
                    lang = config.lang.trim().ifBlank { "zh" },
                    enabled = true,
                    config = SourceConfigs.json.encodeToString(config),
                    iconUrl = SourceIconResolver.faviconUrl(config.baseUrl),
                    addedAt = now,
                )
            }

            typeHint == "RSS" || typeHint == "ATOM" || obj.containsKey("feed_url") -> {
                val config = SourceConfigs.json.decodeFromString<RssConfig>(obj.toString())
                require(config.name.isNotBlank()) { "RSS 源缺少 name" }
                require(config.feedUrl.isNotBlank()) { "RSS 源缺少 feed_url" }
                BookSourceInfo(
                    id = 0,
                    name = config.name.trim(),
                    type = SourceType.RSS,
                    lang = config.lang.trim().ifBlank { "zh" },
                    enabled = true,
                    config = SourceConfigs.json.encodeToString(config),
                    iconUrl = SourceIconResolver.faviconUrl(config.feedUrl),
                    addedAt = now,
                )
            }

            typeHint == "OPDS" || obj.containsKey("url") -> {
                val config = SourceConfigs.json.decodeFromString<OpdsConfig>(obj.toString())
                require(config.name.isNotBlank()) { "OPDS 源缺少 name" }
                require(config.url.isNotBlank()) { "OPDS 源缺少 url" }
                BookSourceInfo(
                    id = 0,
                    name = config.name.trim(),
                    type = SourceType.OPDS,
                    lang = config.lang.trim().ifBlank { "zh" },
                    enabled = true,
                    config = SourceConfigs.json.encodeToString(config),
                    iconUrl = SourceIconResolver.faviconUrl(config.url),
                    addedAt = now,
                )
            }

            else -> error("缺少 base_url、feed_url 或 url 字段")
        }
    }
}
