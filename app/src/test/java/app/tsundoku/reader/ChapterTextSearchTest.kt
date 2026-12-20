package app.tsundoku.reader

import app.tsundoku.reader.data.repo.ChapterTextSearch
import app.tsundoku.reader.domain.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterTextSearchTest {

    @Test
    fun searchesLocalXhtmlFileInsteadOfPathText() {
        val chapter = chapter(
            index = 3,
            title = "第三章",
            content = "/books/dragon/pages/chapter3.xhtml",
        )
        val matches = ChapterTextSearch.search(
            chapters = listOf(chapter),
            query = "龙族",
            readFile = { path ->
                if (path == chapter.content) {
                    "<html><body><h1>第三章</h1><p>这是龙族开始的地方。</p></body></html>"
                } else {
                    null
                }
            },
        )

        assertEquals(1, matches.size)
        assertEquals(3, matches.single().chapterIndex)
        assertEquals("第三章", matches.single().chapterTitle)
        assertTrue(matches.single().snippet.contains("龙族"))
        assertFalse(matches.single().snippet.contains("<p>"))
        assertFalse(matches.single().snippet.contains("chapter3.xhtml"))
    }

    @Test
    fun cachedHtmlIsSearchedAsPlainText() {
        val chapter = chapter(
            index = 0,
            title = "第一章",
            content = "<div><p>Hello <b>World</b></p><p>&amp; &lt;tag&gt;</p></div>",
        )
        val matches = ChapterTextSearch.search(listOf(chapter), "world")

        assertEquals(1, matches.size)
        assertTrue(matches.single().snippet.contains("Hello World"))
        assertFalse(matches.single().snippet.contains("<b>"))

        val text = ChapterTextSearch.extractPlainText(chapter.content.orEmpty()).orEmpty()
        assertTrue(text.contains("& <tag>"))
    }

    @Test
    fun markupAndPathNamesDoNotProduceFalseHits() {
        val chapter = chapter(
            index = 1,
            title = "第二章",
            content = "/books/secret-name/pages/chapter2.xhtml",
        )
        val matches = ChapterTextSearch.search(
            chapters = listOf(chapter),
            query = "secret-name",
            readFile = { "<html><body><p class=\"secret-name\">正文没有那个词。</p></body></html>" },
        )

        assertTrue(matches.isEmpty())
    }

    private fun chapter(index: Int, title: String, content: String) = Chapter(
        id = index.toLong(),
        bookId = 1L,
        index = index,
        title = title,
        url = "",
        content = content,
        read = false,
    )
}
