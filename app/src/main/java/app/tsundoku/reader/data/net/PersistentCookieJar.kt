package app.tsundoku.reader.data.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Cookie storage used by the app. The source-aware overloads keep each imported
 * source's login session separate; legacy callers remain in the default scope.
 */
interface AppCookieJar : CookieJar {
    fun importCookieHeader(url: HttpUrl, header: String)
    fun cookiesFor(url: HttpUrl): List<Cookie>
    fun clearAll()

    fun saveFromResponse(sourceId: Long, url: HttpUrl, cookies: List<Cookie>) =
        saveFromResponse(url, cookies)
    fun loadForRequest(sourceId: Long, url: HttpUrl): List<Cookie> =
        loadForRequest(url)
    fun importCookieHeader(sourceId: Long, url: HttpUrl, header: String) =
        importCookieHeader(url, header)
    fun cookiesFor(sourceId: Long, url: HttpUrl): List<Cookie> =
        cookiesFor(url)
    fun clear(sourceId: Long) = clearAll()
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
    // Old entries deserialize into the legacy/default scope. They are deliberately
    // not copied into every source, which would silently preserve cross-source sharing.
    val sourceId: Long = 0L,
)

private data class ScopedCookie(val sourceId: Long, val cookie: Cookie)

/** Persistent, source-partitioned site cookies. */
class PersistentCookieJar(context: Context) : AppCookieJar {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cookies = CopyOnWriteArrayList<ScopedCookie>()

    init {
        load()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) =
        saveFromResponse(DEFAULT_SCOPE, url, cookies)

    override fun saveFromResponse(sourceId: Long, url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        this.cookies.removeAll { it.cookie.persistent && it.cookie.expiresAt < now }
        for (cookie in cookies) {
            this.cookies.removeAll {
                it.sourceId == sourceId && it.cookie.name == cookie.name &&
                    it.cookie.domain == cookie.domain && it.cookie.path == cookie.path
            }
            if (!cookie.persistent || cookie.expiresAt >= now) {
                this.cookies += ScopedCookie(sourceId, cookie)
            }
        }
        persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        loadForRequest(DEFAULT_SCOPE, url)

    override fun loadForRequest(sourceId: Long, url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.cookie.persistent && it.cookie.expiresAt < now }
        return cookies.asSequence()
            .filter { it.sourceId == sourceId && it.cookie.matches(url) }
            .map { it.cookie }
            .toList()
    }

    override fun importCookieHeader(url: HttpUrl, header: String) =
        importCookieHeader(DEFAULT_SCOPE, url, header)

    override fun importCookieHeader(sourceId: Long, url: HttpUrl, header: String) {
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
            cookies.removeAll {
                it.sourceId == sourceId && it.cookie.name == cookie.name &&
                    it.cookie.domain == cookie.domain && it.cookie.path == cookie.path
            }
            cookies += ScopedCookie(sourceId, cookie)
            changed = true
        }
        if (changed) persist()
    }

    override fun cookiesFor(url: HttpUrl): List<Cookie> = loadForRequest(url)

    override fun cookiesFor(sourceId: Long, url: HttpUrl): List<Cookie> =
        loadForRequest(sourceId, url)

    override fun clear(sourceId: Long) {
        cookies.removeAll { it.sourceId == sourceId }
        persist()
    }

    override fun clearAll() {
        cookies.clear()
        persist()
    }

    private fun load() {
        // v1 was plaintext and globally shared. Do not migrate it into every source:
        // that would preserve the very cross-source credential leak this partitioning fixes.
        // Users may need to sign in again after upgrading.
        if (prefs.contains(LEGACY_KEY_COOKIES)) {
            prefs.edit().remove(LEGACY_KEY_COOKIES).apply()
        }
        val encrypted = prefs.getString(KEY_COOKIES, null)?.takeIf { it.isNotBlank() } ?: return
        val raw = runCatching { decrypt(encrypted) }.getOrNull() ?: return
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
            cookies += ScopedCookie(item.sourceId, cookie)
        }
    }

    private fun persist() {
        val stored = cookies.map { scoped ->
            val cookie = scoped.cookie
            StoredCookie(
                name = cookie.name,
                value = cookie.value,
                domain = cookie.domain,
                hostOnly = cookie.hostOnly,
                path = cookie.path,
                secure = cookie.secure,
                httpOnly = cookie.httpOnly,
                persistent = cookie.persistent,
                expiresAt = cookie.expiresAt,
                sourceId = scoped.sourceId,
            )
        }
        runCatching {
            val encrypted = encrypt(SourceConfigs.json.encodeToString(stored))
            prefs.edit()
                .putString(KEY_COOKIES, encrypted)
                .remove(LEGACY_KEY_COOKIES)
                .apply()
        }
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = cipher.iv + encrypted
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > GCM_IV_BYTES) { "Cookie 密文长度无效" }
        val iv = combined.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = combined.copyOfRange(GCM_IV_BYTES, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PREFS_NAME = "site_cookies"
        const val KEY_COOKIES = "cookies_v2_encrypted"
        const val LEGACY_KEY_COOKIES = "cookies_v1"
        const val KEY_ALIAS = "tsundoku_source_cookie_key"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val DEFAULT_SCOPE = 0L
        const val DEFAULT_IMPORT_TTL_MS = 30L * 24L * 60L * 60L * 1000L
    }
}
