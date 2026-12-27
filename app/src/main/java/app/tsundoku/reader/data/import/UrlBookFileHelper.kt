package app.tsundoku.reader.data.import

import app.tsundoku.reader.data.net.DownloadMetadata
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipFile

/** 根据响应信息和文件内容为 URL 下载结果确定安全文件名与格式。 */
object UrlBookFileHelper {

    private val contentDispositionStar = Regex(
        """filename\*\s*=\s*utf-8'[^']*'([^;]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val contentDispositionQuoted = Regex(
        """filename\s*=\s*"([^"]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val contentDispositionPlain = Regex(
        """filename\s*=\s*([^;]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val htmlPrefix = Regex(
        """^\uFEFF?\s*(?:<!doctype\s+html|<html\b)""",
        RegexOption.IGNORE_CASE,
    )

    fun resolveFileName(
        file: File,
        metadata: DownloadMetadata?,
        requestedUrl: String,
    ): String {
        val rawName = contentDispositionName(metadata?.contentDisposition)
            ?: pathName(metadata?.finalUrl)
            ?: pathName(requestedUrl)
            ?: "book"
        val safeName = sanitize(rawName).ifBlank { "book" }
        // 以实际文件内容为准纠正扩展名：错误标成 .txt 的 PDF 仍会按 PDF 导入，
        // 伪装成电子书的图片/压缩包/网页则会被拒绝。
        val actualExtension = sniffExtension(file, metadata?.contentType)
        val base = safeName.substringBeforeLast('.', safeName).ifBlank { "book" }
        return "$base.$actualExtension"
    }

    internal fun contentDispositionName(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val raw = contentDispositionStar.find(header)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
            ?: contentDispositionQuoted.find(header)?.groupValues?.getOrNull(1)?.trim()
            ?: contentDispositionPlain.find(header)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
            ?: return null
        // URLDecoder 是表单解码，先把 '+' 保护成 '%2B'，避免文件名里的加号变空格。
        return runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(raw).trim().takeIf { it.isNotEmpty() }
    }

    internal fun sniffExtension(file: File, contentType: String?): String {
        val type = contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (isPdf(file)) return "pdf"
        if (isEpub(file)) return "epub"
        ensureNotHtml(file, contentType)
        if (looksBinary(file)) throw IOException("链接返回的内容不是支持的电子书格式")
        if (type.isNotBlank() && !type.startsWith("text/") &&
            !type.contains("octet-stream") && !type.contains("xml") && !type.contains("json")
        ) {
            throw IOException("链接返回了不支持的文件类型：$contentType")
        }
        return "txt"
    }

    private fun pathName(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val path = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotBlank() } ?: return null
        return path.takeIf { it.isNotBlank() }
    }

    private fun isPdf(file: File): Boolean = runCatching {
        val header = ByteArray(5)
        file.inputStream().use { input ->
            if (input.read(header) < header.size) return@use false
            String(header, Charsets.US_ASCII) == "%PDF-"
        }
    }.getOrDefault(false)

    private fun isEpub(file: File): Boolean = runCatching {
        if (!file.isFile) return@runCatching false
        ZipFile(file).use { zip ->
            val mime = zip.getEntry("mimetype")?.let { entry ->
                zip.getInputStream(entry).use { input ->
                    val buffer = ByteArray(64)
                    val count = input.read(buffer)
                    count > 0 && String(buffer, 0, count, Charsets.US_ASCII).trim() == "application/epub+zip"
                }
            } == true
            val container = zip.getEntry("META-INF/container.xml") != null
            mime || container
        }
    }.getOrDefault(false)

    private fun ensureNotHtml(file: File, contentType: String?) {
        val type = contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        val head = readHead(file, 2048)
        if (type.contains("text/html") || type.contains("application/xhtml") || htmlPrefix.containsMatchIn(head)) {
            throw IOException("该网址返回的是网页，不是 EPUB / TXT / PDF 文件")
        }
    }

    private fun looksBinary(file: File): Boolean {
        val head = readHead(file, 8192)
        return head.any { it == 0.toChar() }
    }

    private fun readHead(file: File, maxChars: Int): String = runCatching {
        val bytes = ByteArray(maxChars)
        val count = file.inputStream().use { it.read(bytes) }
        if (count <= 0) "" else String(bytes, 0, count, Charsets.UTF_8)
    }.getOrDefault("")

    private fun sanitize(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]"), "_")
            .trim()
            .trim('.')
            .take(120)
}
