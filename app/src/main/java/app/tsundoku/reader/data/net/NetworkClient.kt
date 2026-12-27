package app.tsundoku.reader.data.net

import app.tsundoku.reader.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ProtocolException
import java.net.UnknownHostException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 支持协程取消的 HTTP 客户端：带 UA、Cookie、同域限速、重试和自动补全编码。
 *
 * 之前用 `withContext(IO) { call.execute() }`，协程取消不会真正终止底层请求；
 * 现在用 [suspendCancellableCoroutine] 把协程取消连接到 `call.cancel()`。
 */
class NetworkClient(
    private val minHostIntervalMs: Long = 150L,
    private val cookieJar: CookieJar = MemoryCookieJar(),
    private val cookieScopeId: Long? = null,
    private val configuredSourceHost: String? = null,
    private val sharedHostGates: ConcurrentHashMap<String, Any> = ConcurrentHashMap(),
) {

    // Shared across source-scoped clients so importing many sources cannot bypass
    // the per-host request interval by creating a new adapter/client instance.
    private val hostGates = sharedHostGates

    /** Creates a client whose CookieJar reads and writes only this source's partition. */
    fun forSource(sourceId: Long, configuredBaseUrl: String? = null): NetworkClient {
        val configuredHost = runCatching {
            configuredBaseUrl?.toHttpUrlOrNull()?.host?.lowercase()
        }.getOrNull()
        return NetworkClient(minHostIntervalMs, cookieJar, sourceId, configuredHost, hostGates)
    }

    private val sourceDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = Dns.SYSTEM.lookup(hostname)
            if (addresses.any(::isNonPublicAddress)) {
                throw UnknownHostException("书源请求被安全策略拦截：目标主机解析到本地或保留地址")
            }
            return addresses
        }
    }

    private fun isNonPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) return true
        val bytes = address.address
        if (address is Inet4Address) {
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            return first == 0 || first == 10 || first == 127 ||
                (first == 100 && second in 64..127) ||
                (first == 169 && second == 254) ||
                (first == 172 && second in 16..31) ||
                (first == 192 && second == 0) ||
                (first == 192 && second == 168) ||
                (first == 198 && second in 18..19) ||
                first >= 224
        }
        if (address is Inet6Address) {
            // IPv4-mapped IPv6 can otherwise disguise loopback/private IPv4 targets.
            val mappedIpv4 = bytes.take(10).all { it == 0.toByte() } &&
                bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()
            if (mappedIpv4) {
                return isNonPublicAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
            }
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            val documentationAddress = first == 0x20 && second == 0x01 &&
                bytes[2] == 0x0d.toByte() && bytes[3] == 0xb8.toByte()
            return (first and 0xfe) == 0xfc || documentationAddress // ULA / RFC 3849
        }
        return false
    }

    /**
     * OkHttp bypasses Dns.lookup() for IP-literal URLs. Validate literals at the
     * network-exchange boundary as well, which also runs for redirect follow-ups.
     */
    private fun isNonPublicIpLiteral(host: String): Boolean {
        val isIpv6Literal = ':' in host
        val isIpv4Literal = host.contains('.') && host.all { it.isDigit() || it == '.' }
        if (!isIpv6Literal && !isIpv4Literal) return false

        val address = try {
            InetAddress.getByName(host)
        } catch (error: Exception) {
            throw UnknownHostException("书源请求被安全策略拦截：无效的 IP 字面量")
        }
        if (isNonPublicAddress(address)) {
            throw UnknownHostException("书源请求被安全策略拦截：目标主机解析到本地或保留地址")
        }
        return true
    }

    private val scopedCookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (!isAllowedCookieHost(url)) return
            val appJar = cookieJar as? AppCookieJar
            if (cookieScopeId != null && appJar != null) {
                appJar.saveFromResponse(cookieScopeId, url, cookies)
            } else {
                cookieJar.saveFromResponse(url, cookies)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            if (!isAllowedCookieHost(url)) return emptyList()
            val appJar = cookieJar as? AppCookieJar
            return if (cookieScopeId != null && appJar != null) {
                appJar.loadForRequest(cookieScopeId, url)
            } else {
                cookieJar.loadForRequest(url)
            }
        }
    }

    // A source partition may contain cookies for several hosts over time. Only
    // the immutable configured source host is allowed to read/write its cookies,
    // including during OkHttp's automatic redirect handling.
    private fun isAllowedCookieHost(url: HttpUrl): Boolean =
        cookieScopeId == null || configuredSourceHost?.equals(url.host, ignoreCase = true) == true

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .dns(if (cookieScopeId != null) sourceDns else Dns.SYSTEM)
        .apply {
            if (cookieScopeId != null) {
                // Disable OkHttp's internal redirect loop; the application interceptor
                // below must inspect each Location before the next connection is opened.
                followRedirects(false)
                followSslRedirects(false)
                // Use an application interceptor so IP literals are rejected before
                // ConnectInterceptor opens a socket. Redirects are handled here
                // manually so every follow-up URL is checked before connecting.
                addInterceptor { chain ->
                    var request = chain.request()
                    var redirectCount = 0
                    while (true) {
                        isNonPublicIpLiteral(request.url.host)
                        val response = chain.proceed(request)
                        val location = if (response.code in REDIRECT_CODES) {
                            response.header("Location")
                        } else {
                            null
                        }
                        if (location.isNullOrBlank()) {
                            return@addInterceptor response
                        }
                        if (redirectCount++ >= MAX_REDIRECTS) {
                            response.close()
                            throw ProtocolException("Too many redirects: ${request.url}")
                        }
                        val nextUrl = request.url.resolve(location)
                        if (nextUrl == null || nextUrl.scheme !in setOf("http", "https")) {
                            return@addInterceptor response
                        }

                        val crossOrigin = request.url.scheme != nextUrl.scheme ||
                            request.url.host != nextUrl.host ||
                            request.url.port != nextUrl.port
                        val switchToGet = response.code in REDIRECT_TO_GET_CODES &&
                            !request.method.equals("HEAD", ignoreCase = true)
                        val nextRequest = request.newBuilder()
                            .url(nextUrl)
                            .removeHeader("Host")
                            .apply {
                                if (switchToGet) {
                                    method("GET", null)
                                    removeHeader("Content-Length")
                                    removeHeader("Transfer-Encoding")
                                    removeHeader("Content-Type")
                                }
                                if (crossOrigin) {
                                    removeHeader("Authorization")
                                    removeHeader("Proxy-Authorization")
                                    removeHeader("Cookie")
                                }
                            }
                            .build()
                        response.close()
                        request = nextRequest
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("unreachable")
                }
            }
        }
        .cookieJar(scopedCookieJar)
        .build()

    // Used for cross-host JavaScript bridge requests: redirects must not expose
    // cookies belonging to unrelated sites in the shared application jar.
    private val cookieIsolatedClient = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        retries: Int = DEFAULT_RETRIES,
    ): String = request(url, method = "GET", headers = headers, retries = retries)

    suspend fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        charset: String? = null,
        retries: Int = DEFAULT_RETRIES,
    ): String = withRetry(retries) {
        val request = buildRequest(url, method, headers, body)
        rateLimit(url)
        awaitText(request, charset)
    }

    /** 供 Rhino `java.ajax` 使用的阻塞请求；只能在后台线程调用。 */
    fun requestBlocking(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        charset: String? = null,
        includeCookies: Boolean = true,
    ): String {
        // The JS bridge is synchronous, but it must obey the same per-host interval
        // as coroutine-based source requests.
        runBlocking { rateLimit(url) }
        val request = buildRequest(url, method, headers, body)
        val call = (if (includeCookies) client else cookieIsolatedClient).newCall(request)
        // JS evaluation has a 3.2s hard deadline; keep blocking bridge I/O shorter
        // so timed-out scripts cannot occupy both shared JS workers for 8 seconds.
        call.timeout().timeout(2, TimeUnit.SECONDS)
        call.execute().use { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code, url)
            val responseBody = response.body ?: return ""
            val declaredLength = responseBody.contentLength()
            if (declaredLength > MAX_TEXT_BYTES) {
                throw IOException("响应过大：$declaredLength 字节（上限 $MAX_TEXT_BYTES）")
            }
            val bytes = responseBody.byteStream().use { input -> readLimited(input, MAX_TEXT_BYTES, url) }
            return decode(bytes, responseBody.contentType(), charset)
        }
    }

    fun importCookies(url: String, cookieHeader: String) {
        val httpUrl = url.toHttpUrlOrNull() ?: return
        val appJar = cookieJar as? AppCookieJar ?: return
        if (cookieScopeId != null) appJar.importCookieHeader(cookieScopeId, httpUrl, cookieHeader)
        else appJar.importCookieHeader(httpUrl, cookieHeader)
    }

    fun cookiesFor(url: String): List<Cookie> {
        val httpUrl = url.toHttpUrlOrNull() ?: return emptyList()
        return scopedCookieJar.loadForRequest(httpUrl)
    }

    fun cookieHeader(url: String): String {
        val httpUrl = url.toHttpUrlOrNull() ?: return ""
        return scopedCookieJar.loadForRequest(httpUrl).joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun clearCookies() {
        val appJar = cookieJar as? AppCookieJar ?: return
        if (cookieScopeId != null) appJar.clear(cookieScopeId) else appJar.clearAll()
    }

    private fun buildRequest(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
    ): Request {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header(
                "Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
            )
            .apply { headers.forEach { (k, v) -> header(k, v) } }
        if (method.equals("POST", ignoreCase = true)) {
            val contentType = headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value
                ?.toMediaTypeOrNull()
                ?: "application/x-www-form-urlencoded; charset=UTF-8".toMediaTypeOrNull()
            requestBuilder.post((body ?: "").toRequestBody(contentType))
        }
        return requestBuilder.build()
    }

    suspend fun download(
        url: String,
        dest: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: ((Long, Long) -> Unit)? = null,
        retries: Int = DEFAULT_RETRIES,
    ): File = withRetry(retries) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        rateLimit(url)
        awaitDownload(request, dest, onProgress)
    }

    private suspend fun <T> withRetry(retries: Int, block: suspend () -> T): T {
        var lastError: Throwable? = null
        val attempts = retries.coerceAtLeast(0) + 1
        for (attempt in 0 until attempts) {
            try {
                return block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
                if (attempt == attempts - 1 || !isRetryable(error)) throw error
                delay(300L * (attempt + 1))
            }
        }
        throw lastError ?: IOException("请求失败")
    }

    private fun isRetryable(error: Throwable): Boolean = when (error) {
        is HttpStatusException -> error.code == 429 || error.code >= 500
        is IOException -> true
        else -> false
    }

    private suspend fun rateLimit(url: String) {
        if (minHostIntervalMs <= 0L) return
        val host = runCatching { url.toHttpUrlOrNull()?.host }.getOrNull() ?: return
        val gate = hostGates.computeIfAbsent(host) { HostGate() } as HostGate
        gate.mutex.withLock {
            val now = System.nanoTime()
            val waitNanos = minHostIntervalMs * 1_000_000L - (now - gate.lastRequestNanos)
            if (waitNanos > 0L) {
                delay(waitNanos / 1_000_000L + 1L)
            }
            gate.lastRequestNanos = System.nanoTime()
        }
    }

    private suspend fun awaitText(request: Request, charsetOverride: String? = null): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isActive) return
                if (call.isCanceled()) {
                    cont.resumeWithException(CancellationException("请求已取消", e))
                } else {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        if (!it.isSuccessful) {
                            throw HttpStatusException(it.code, request.url.toString())
                        }
                        val body = it.body ?: return@use ""
                        val declaredLength = body.contentLength()
                        if (declaredLength > MAX_TEXT_BYTES) {
                            throw IOException("响应过大：$declaredLength 字节（上限 $MAX_TEXT_BYTES）")
                        }
                        val bytes = body.byteStream().use { input ->
                            readLimited(input, MAX_TEXT_BYTES, request.url.toString())
                        }
                        decode(bytes, body.contentType(), charsetOverride)
                    }
                    if (cont.isActive) cont.resume(text)
                } catch (error: Throwable) {
                    if (cont.isActive) cont.resumeWithException(error)
                }
            }
        })
    }

    private suspend fun awaitDownload(
        request: Request,
        dest: File,
        onProgress: ((Long, Long) -> Unit)?,
    ): File = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation {
            call.cancel()
            dest.delete()
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                dest.delete()
                if (!cont.isActive) return
                if (call.isCanceled()) {
                    cont.resumeWithException(CancellationException("下载已取消", e))
                } else {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) {
                            throw HttpStatusException(it.code, request.url.toString())
                        }
                        val body = it.body ?: throw IOException("Empty body: ${request.url}")
                        val total = body.contentLength()
                        if (total > MAX_DOWNLOAD_BYTES) {
                            throw IOException("下载内容过大：$total 字节（上限 $MAX_DOWNLOAD_BYTES）")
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
                    if (cont.isActive) cont.resume(dest) else dest.delete()
                } catch (error: Throwable) {
                    dest.delete()
                    if (cont.isActive) cont.resumeWithException(error)
                }
            }
        })
    }

    private fun decode(bytes: ByteArray, contentType: MediaType?, charsetOverride: String? = null): String {
        if (bytes.isEmpty()) return ""
        charsetOverride?.takeIf { it.isNotBlank() }?.let { declared ->
            runCatching { return String(bytes, charset(declared)) }
        }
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

    private class HostGate {
        val mutex = Mutex()
        var lastRequestNanos: Long = 0L
    }

    private class MemoryCookieJar : AppCookieJar {
        private val cookies = ConcurrentHashMap<Long, CopyOnWriteArrayList<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) =
            saveFromResponse(0L, url, cookies)

        override fun saveFromResponse(sourceId: Long, url: HttpUrl, cookies: List<Cookie>) {
            val partition = cookiesForScope(sourceId)
            val now = System.currentTimeMillis()
            partition.removeAll { it.persistent && it.expiresAt < now }
            for (cookie in cookies) {
                partition.removeAll {
                    it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                }
                if (!cookie.persistent || cookie.expiresAt >= now) partition += cookie
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            loadForRequest(0L, url)

        override fun loadForRequest(sourceId: Long, url: HttpUrl): List<Cookie> {
            val partition = cookiesForScope(sourceId)
            val now = System.currentTimeMillis()
            partition.removeAll { it.persistent && it.expiresAt < now }
            return partition.filter { it.matches(url) }
        }

        override fun importCookieHeader(url: HttpUrl, header: String) =
            importCookieHeader(0L, url, header)

        override fun importCookieHeader(sourceId: Long, url: HttpUrl, header: String) {
            for (part in header.split(';')) {
                val pair = part.trim()
                val separator = pair.indexOf('=')
                if (separator <= 0) continue
                val name = pair.substring(0, separator).trim()
                val value = pair.substring(separator + 1).trim()
                val cookie = runCatching {
                    Cookie.Builder().name(name).value(value).domain(url.host).path("/").build()
                }.getOrNull() ?: continue
                val partition = cookiesForScope(sourceId)
                partition.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                partition += cookie
            }
        }

        override fun cookiesFor(url: HttpUrl): List<Cookie> = loadForRequest(url)
        override fun cookiesFor(sourceId: Long, url: HttpUrl): List<Cookie> = loadForRequest(sourceId, url)
        override fun clear(sourceId: Long) { cookies.remove(sourceId) }
        override fun clearAll() { cookies.clear() }

        private fun cookiesForScope(sourceId: Long): CopyOnWriteArrayList<Cookie> =
            cookies.computeIfAbsent(sourceId) { CopyOnWriteArrayList() }
    }

    class HttpStatusException(val code: Int, val url: String) : IOException("HTTP $code: $url")

    companion object {
        const val MAX_TEXT_BYTES = 16L * 1024 * 1024
        const val MAX_DOWNLOAD_BYTES = 512L * 1024 * 1024
        const val DEFAULT_RETRIES = 2
        private const val MAX_REDIRECTS = 20
        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
        private val REDIRECT_TO_GET_CODES = setOf(300, 301, 302, 303)

        val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36 Tsundoku/${BuildConfig.VERSION_NAME}"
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
