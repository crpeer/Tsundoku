package app.tsundoku.reader

import app.tsundoku.reader.data.source.ParsedSourceFile
import app.tsundoku.reader.data.source.SourceFileParser
import app.tsundoku.reader.domain.model.SourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceFileParserTest {

    @Test
    fun parsesWebSourceFile() {
        val parsed = SourceFileParser.parse(
            """
            {
              "name": "示例网页源",
              "base_url": "https://example.com",
              "search": {"url": "/search?q={{query}}", "item": ".item"}
            }
            """.trimIndent(),
        )
        assertTrue(parsed is ParsedSourceFile.Configs)
        val source = (parsed as ParsedSourceFile.Configs).sources.single()
        assertEquals("示例网页源", source.name)
        assertEquals(SourceType.WEB, source.type)
    }

    @Test
    fun parsesOpdsAndRssConfigs() {
        val opds = SourceFileParser.parse(
            """{"name":"标准书库","url":"https://example.com/opds"}""",
        ) as ParsedSourceFile.Configs
        assertEquals(SourceType.OPDS, opds.sources.single().type)

        val rss = SourceFileParser.parse(
            """{"name":"我的订阅","feed_url":"https://example.com/feed.xml"}""",
        ) as ParsedSourceFile.Configs
        assertEquals(SourceType.RSS, rss.sources.single().type)
    }

    @Test
    fun parsesWebConfigArray() {
        val parsed = SourceFileParser.parse(
            """
            [
              {"name":"A","base_url":"https://a.example"},
              {"name":"B","base_url":"https://b.example"}
            ]
            """.trimIndent(),
        ) as ParsedSourceFile.Configs
        assertEquals(listOf("A", "B"), parsed.sources.map { it.name })
    }

    @Test
    fun detectsLegadoSingleAndArray() {
        val single = SourceFileParser.parse(
            """{"bookSourceName":"源A","bookSourceUrl":"https://a.example"}""",
        )
        assertTrue(single is ParsedSourceFile.Legado)

        val array = SourceFileParser.parse(
            """[{"bookSourceName":"源A","bookSourceUrl":"https://a.example"},{"bookSourceName":"源B","bookSourceUrl":"https://b.example"}]""",
        )
        assertTrue(array is ParsedSourceFile.Legado)
        assertEquals(2, (array as ParsedSourceFile.Legado).declaredCount)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnknownObject() {
        SourceFileParser.parse("""{"hello":"world"}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidJson() {
        SourceFileParser.parse("{not-json")
    }
}
