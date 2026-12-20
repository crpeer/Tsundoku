package app.tsundoku.reader.data.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** 极简 HTTP 客户端：带 UA、自动补全编码、支持下载。 */
class NetworkClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header(
                    "Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                )
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}: $url")
                val body = response.body
                if (body == null) return@use ""
                val declaredLength = body.contentLength()
                if (declaredLength > MAX_TEXT_BYTES) {
                    throw IOException("响应过大：${declaredLength} 字节（上限 $MAX_TEXT_BYTES）")
                }
                val bytes = body.byteStream().use { input ->
                    readLimited(input, MAX_TEXT_BYTES, url)
                }
                decode(bytes, body.contentType())
            }
        }

    suspend fun download(
        url: String,
        dest: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: ((Long, Long) -> Unit)? = null,
    ): File = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}: $url")
                val body = response.body ?: throw IOException("Empty body: $url")
                val total = body.contentLength()
                if (total > MAX_DOWNLOAD_BYTES) {
                    throw IOException("下载内容过大：${total} 字节（上限 $MAX_DOWNLOAD_BYTES）")
                }
                dest.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    dest.outputStream().use { output ->
                        val buffer = ByteArray(8 * 1024)
                        var written = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            written += read
                            if (written > MAX_DOWNLOAD_BYTES) {
                                throw IOException("下载内容超过上限 $MAX_DOWNLOAD_BYTES 字节")
                            }
                            output.write(buffer, 0, read)
                            onProgress?.invoke(written, total)
                        }
                    }
                }
            }
        } catch (error: Throwable) {
            dest.delete()
            throw error
        }
        dest
    }

    private fun decode(bytes: ByteArray, contentType: MediaType?): String {
        if (bytes.isEmpty()) return ""
        contentType?.charset()?.let { return String(bytes, it) }
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val match = Regex("charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(head)
        val declared = match?.groupValues?.getOrNull(1)
        if (declared != null) {
            runCatching { return String(bytes, charset(declared)) }
        }
        return String(bytes, Charsets.UTF_8)
    }

    companion object {
        const val MAX_TEXT_BYTES = 16L * 1024 * 1024
        const val MAX_DOWNLOAD_BYTES = 512L * 1024 * 1024

        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36 Tsundoku/0.1"
    }
}

internal fun readLimited(input: InputStream, maxBytes: Long, source: String): ByteArray {
    val output = ByteArrayOutputStream(minOf(maxBytes, 64L * 1024).toInt())
    val buffer = ByteArray(8 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        total += read
        if (total > maxBytes) {
            throw IOException("内容过大：$source（上限 $maxBytes 字节）")
        }
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}
