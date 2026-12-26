package app.tsundoku.reader

import app.tsundoku.reader.data.source.SourceIconResolver
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.SourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceIconResolverTest {

    @Test
    fun prefersLegadoIconAndFallsBackToSiteFavicon() {
        val withIcon = source(
            """{"bookSourceUrl":"https://example.com/path#tag","bookSourceIcon":"https://cdn.example.com/icon.png"}""",
            iconUrl = null,
        )
        assertEquals("https://cdn.example.com/icon.png", SourceIconResolver.resolve(withIcon))

        val withoutIcon = source(
            """{"bookSourceUrl":"https://example.com/path#tag"}""",
            iconUrl = null,
        )
        assertEquals("https://example.com/favicon.ico", SourceIconResolver.resolve(withoutIcon))
    }

    @Test
    fun resolvesWebRssOpdsAndInvalidUrls() {
        assertEquals(
            "https://example.com:8443/favicon.ico",
            SourceIconResolver.resolve(source("""{"base_url":"https://example.com:8443/x"}""", SourceType.WEB)),
        )
        assertEquals(
            "https://feed.example.com/favicon.ico",
            SourceIconResolver.resolve(source("""{"feed_url":"https://feed.example.com/atom.xml"}""", SourceType.RSS)),
        )
        assertEquals(
            "http://books.example.com/favicon.ico",
            SourceIconResolver.resolve(source("""{"url":"http://books.example.com/opds"}""", SourceType.OPDS)),
        )
        assertNull(SourceIconResolver.faviconUrl("not a url"))
        assertNull(SourceIconResolver.faviconUrl("javascript:alert(1)"))
    }

    private fun source(config: String, type: SourceType = SourceType.LEGADO, iconUrl: String? = null) = BookSourceInfo(
        id = 1,
        name = "测试",
        type = type,
        lang = "zh",
        enabled = true,
        config = config,
        iconUrl = iconUrl,
        addedAt = 0,
    )
}
