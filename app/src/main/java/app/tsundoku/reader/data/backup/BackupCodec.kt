package app.tsundoku.reader.data.backup

import app.tsundoku.reader.data.net.readLimited
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 纯 JVM 的备份编解码/校验，不依赖 Android，方便单元测试。 */
object BackupCodec {

    const val MAX_BACKUP_BYTES: Int = 256 * 1024 * 1024
    const val MAX_ENTRY_BYTES: Int = 128 * 1024 * 1024
    private const val ENTRY_MANIFEST = "manifest.json"
    private const val ENTRY_DATA = "data.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    fun encode(
        payload: BackupPayload,
        createdAt: Long = System.currentTimeMillis(),
        appVersion: String = "",
    ): ByteArray {
        val dataBytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        require(dataBytes.size <= MAX_ENTRY_BYTES) {
            "备份数据过大（单个条目上限 ${MAX_ENTRY_BYTES / 1024 / 1024} MB）"
        }
        val manifest = BackupManifest(
            createdAt = createdAt,
            appVersion = appVersion,
            dataSha256 = sha256Hex(dataBytes),
            sourceCount = payload.sources.size,
            bookCount = payload.books.size,
            chapterCount = payload.books.sumOf { it.chapters.size },
            annotationCount = payload.books.sumOf { it.annotations.size },
            bookmarkCount = payload.books.sumOf { it.bookmarks.size },
        )
        val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put(ENTRY_MANIFEST, manifestBytes)
            put(ENTRY_DATA, dataBytes)
        }
        return output.toByteArray().also { bytes ->
            require(bytes.size <= MAX_BACKUP_BYTES) {
                "备份文件过大（上限 ${MAX_BACKUP_BYTES / 1024 / 1024} MB）"
            }
        }
    }

    fun decode(bytes: ByteArray): DecodedBackup {
        require(bytes.isNotEmpty()) { "备份文件为空" }
        require(bytes.size <= MAX_BACKUP_BYTES) { "备份文件过大（上限 ${MAX_BACKUP_BYTES / 1024 / 1024} MB）" }

        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (name !in setOf(ENTRY_MANIFEST, ENTRY_DATA)) {
                        throw IllegalArgumentException("备份包含未知条目：$name")
                    }
                    if (entries.containsKey(name)) {
                        throw IllegalArgumentException("备份包含重复条目：$name")
                    }
                    val content = readLimited(zip, MAX_ENTRY_BYTES.toLong(), name)
                    total += content.size
                    if (total > MAX_BACKUP_BYTES) {
                        throw IllegalArgumentException("备份解压后过大")
                    }
                    entries[name] = content
                    zip.closeEntry()
                }
            }
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: IOException) {
            throw IllegalArgumentException("备份文件损坏或不是有效 ZIP：${error.message}", error)
        }

        val manifestBytes = entries[ENTRY_MANIFEST] ?: throw IllegalArgumentException("备份缺少 manifest.json")
        val dataBytes = entries[ENTRY_DATA] ?: throw IllegalArgumentException("备份缺少 data.json")
        val manifest = runCatching { json.decodeFromString<BackupManifest>(manifestBytes.toString(Charsets.UTF_8)) }
            .getOrElse { throw IllegalArgumentException("备份清单格式错误：${it.message}", it) }
        require(manifest.format == BackupManifest.FORMAT) { "不是 Tsundoku 备份文件（format=${manifest.format}）" }
        if (manifest.version > BackupManifest.CURRENT_VERSION) {
            throw IllegalArgumentException("备份版本较新（v${manifest.version}），请先升级积读")
        }
        require(manifest.version == BackupManifest.CURRENT_VERSION) {
            "不支持的备份版本：v${manifest.version}"
        }
        val actualSha = sha256Hex(dataBytes)
        require(actualSha.equals(manifest.dataSha256, ignoreCase = true)) {
            "备份数据校验失败，文件可能已损坏"
        }
        val payload = runCatching { json.decodeFromString<BackupPayload>(dataBytes.toString(Charsets.UTF_8)) }
            .getOrElse { throw IllegalArgumentException("备份数据格式错误：${it.message}", it) }
        require(payload.sources.size == manifest.sourceCount) { "备份来源数量与清单不一致" }
        require(payload.books.size == manifest.bookCount) { "备份书籍数量与清单不一致" }
        require(payload.books.sumOf { it.chapters.size } == manifest.chapterCount) { "备份章节数量与清单不一致" }
        require(payload.books.sumOf { it.annotations.size } == manifest.annotationCount) { "备份批注数量与清单不一致" }
        require(payload.books.sumOf { it.bookmarks.size } == manifest.bookmarkCount) { "备份书签数量与清单不一致" }
        return DecodedBackup(manifest, payload)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
}
