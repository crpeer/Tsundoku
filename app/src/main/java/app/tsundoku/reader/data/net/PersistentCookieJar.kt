package app.tsundoku.reader.data.net

import android.content.Context
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.CopyOnWriteArrayList

interface AppCookieJar : CookieJar {
    fun importCookieHeader(url: HttpUrl, header: String)
    fun cookiesFor(url: HttpUrl): List<Cookie>
    fun clearAll()
}

@Serializable
private data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val hostOnly: Boolean,
    val path: String,
    val secure: Boolean,
    val httpOnly: Boolean,
    val persistent: Boolean,
    val expiresAt: Long,
)

/** 持久化站点 Cookie，保证登录会话在应用重启后依然有效。 */
class PersistentCookieJar(context: Context) : AppCookieJar {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cookies = CopyOnWriteArrayList<Cookie>()

    init {
        load()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        this.cookies.removeAll { it.expiresAt < now }
        for (cookie in cookies) {
            this.cookies.removeAll {
                it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
            }
            if (cookie.expiresAt >= now) this.cookies += cookie
        }
        persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.persistent && it.expiresAt < now }
        return cookies.filter { it.matches(url) }
    }

    override fun importCookieHeader(url: HttpUrl, header: String) {
        if (header.isBlank()) return
        val expiresAt = System.currentTimeMillis() + DEFAULT_IMPORT_TTL_MS
        var changed = false
        for (part in header.split(';')) {
            val pair = part.trim()
            val separator = pair.indexOf('=')
            if (separator <= 0) continue
            val name = pair.substring(0, separator).trim()
            val value = pair.substring(separator + 1).trim()
            if (name.isEmpty()) continue
            val cookie = runCatching {
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain(url.host)
                    .path("/")
                    .expiresAt(expiresAt)
                    .apply { if (url.isHttps) secure() }
                    .build()
            }.getOrNull() ?: continue
            cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            cookies += cookie
            changed = true
        }
        if (changed) persist()
    }

    override fun cookiesFor(url: HttpUrl): List<Cookie> = loadForRequest(url)

    override fun clearAll() {
        cookies.clear()
        persist()
    }

    private fun load() {
        val raw = prefs.getString(KEY_COOKIES, null)?.takeIf { it.isNotBlank() } ?: return
        val stored = runCatching { SourceConfigs.json.decodeFromString<List<StoredCookie>>(raw) }.getOrNull()
            ?: return
        val now = System.currentTimeMillis()
        for (item in stored) {
            if (item.persistent && item.expiresAt < now) continue
            val cookie = runCatching {
                Cookie.Builder()
                    .name(item.name)
                    .value(item.value)
                    .apply {
                        if (item.hostOnly) hostOnlyDomain(item.domain) else domain(item.domain)
                    }
                    .path(item.path)
                    .apply {
                        if (item.secure) secure()
                        if (item.httpOnly) httpOnly()
                        if (item.persistent) expiresAt(item.expiresAt)
                    }
                    .build()
            }.getOrNull() ?: continue
            cookies += cookie
        }
    }

    private fun persist() {
        val stored = cookies.map {
            StoredCookie(
                name = it.name,
                value = it.value,
                domain = it.domain,
                hostOnly = it.hostOnly,
                path = it.path,
                secure = it.secure,
                httpOnly = it.httpOnly,
                persistent = it.persistent,
                expiresAt = it.expiresAt,
            )
        }
        runCatching {
            prefs.edit()
                .putString(KEY_COOKIES, SourceConfigs.json.encodeToString(stored))
                .apply()
        }
    }

    private companion object {
        const val PREFS_NAME = "site_cookies"
        const val KEY_COOKIES = "cookies_v1"
        const val DEFAULT_IMPORT_TTL_MS = 30L * 24L * 60L * 60L * 1000L
    }
}
