package app.tsundoku.reader.data.source

import app.tsundoku.reader.data.local.SourceDao
import app.tsundoku.reader.data.local.toEntity
import app.tsundoku.reader.data.local.toModel
import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.source.legado.LegadoSource
import app.tsundoku.reader.data.source.legado.LegadoJs
import app.tsundoku.reader.data.source.opds.OpdsSource
import app.tsundoku.reader.data.source.rss.RssSource
import app.tsundoku.reader.data.source.web.WebSource
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.LegadoSourceConfig
import app.tsundoku.reader.domain.model.OpdsConfig
import app.tsundoku.reader.domain.model.RssConfig
import app.tsundoku.reader.domain.model.SourceConfigs
import app.tsundoku.reader.domain.model.SourceType
import app.tsundoku.reader.domain.model.WebSourceConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap

/** 管理已安装的来源，并按类型构造 [BookSource] 实例。 */
class SourceManager(
    private val sourceDao: SourceDao,
    private val network: NetworkClient,
    private val legadoJsFactory: (NetworkClient) -> LegadoJs = { LegadoJs.Noop },
) {

    private data class CachedLegadoRuntime(val config: String, val js: LegadoJs)

    // Keep java.put/get state stable across repeated sourceById() builds, but
    // recreate it whenever the source configuration changes.
    private val legadoRuntimes = ConcurrentHashMap<Long, CachedLegadoRuntime>()

    val sources: Flow<List<BookSourceInfo>> =
        sourceDao.observeAll().map { list -> list.map { it.toModel() } }

    suspend fun enabledSources(): List<BookSourceInfo> =
        sourceDao.getEnabled().map { it.toModel() }

    suspend fun sourcesOnce(): List<BookSourceInfo> =
        sourceDao.getAll().map { it.toModel() }

    suspend fun add(info: BookSourceInfo): Long = sourceDao.insert(info.toEntity())

    suspend fun update(info: BookSourceInfo) {
        legadoRuntimes.remove(info.id)
        sourceDao.update(info.toEntity())
    }

    suspend fun delete(id: Long) {
        legadoRuntimes.remove(id)
        sourceDao.delete(id)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = sourceDao.setEnabled(id, enabled)

    suspend fun isEmpty(): Boolean = sourceDao.count() == 0

    suspend fun sourceById(id: Long): BookSource? =
        sourceDao.get(id)?.toModel()?.let { build(it) }

    /**
     * The configured origin scopes source cookies only. It does not grant private-network
     * access: source-scoped clients reject private and reserved IP targets, including the
     * configured origin, until an explicit user-controlled permission exists.
     */
    private fun configuredBaseUrl(info: BookSourceInfo): String? = runCatching {
        val root = SourceConfigs.json.parseToJsonElement(info.config).jsonObject
        val key = when (info.type) {
            SourceType.LEGADO -> "bookSourceUrl"
            SourceType.WEB -> "base_url"
            SourceType.OPDS -> "url"
            SourceType.RSS -> "feed_url"
            SourceType.LOCAL -> return null
        }
        (root[key] as? JsonPrimitive)?.content
            ?.substringBefore("##")
            ?.substringBefore('#')
            ?.trim()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }.getOrNull()

    private fun legadoRuntime(info: BookSourceInfo, sourceNetwork: NetworkClient): LegadoJs {
        return legadoRuntimes.compute(info.id) { _, cached ->
            if (cached != null && cached.config == info.config) {
                cached
            } else {
                CachedLegadoRuntime(info.config, legadoJsFactory(sourceNetwork))
            }
        }!!.js
    }

    fun build(info: BookSourceInfo): BookSource? {
        // All remote adapters receive a source-scoped client. Network-level rate
        // limiting remains shared, while authentication cookies are partitioned.
        val sourceNetwork = network.forSource(info.id, configuredBaseUrl(info))
        return when (info.type) {
            SourceType.WEB -> runCatching {
                WebSource(info, SourceConfigs.json.decodeFromString<WebSourceConfig>(info.config), sourceNetwork)
            }.getOrNull()

            SourceType.LEGADO -> runCatching {
                LegadoSource(
                    info,
                    SourceConfigs.json.decodeFromString<LegadoSourceConfig>(info.config),
                    sourceNetwork,
                    legadoRuntime(info, sourceNetwork),
                )
            }.getOrNull()

            SourceType.OPDS -> runCatching {
                OpdsSource(info, SourceConfigs.json.decodeFromString<OpdsConfig>(info.config), sourceNetwork)
            }.getOrNull()

            SourceType.RSS -> runCatching {
                RssSource(info, SourceConfigs.json.decodeFromString<RssConfig>(info.config), sourceNetwork)
            }.getOrNull()

            SourceType.LOCAL -> null
        }
    }
}
