package app.tsundoku.reader

import app.tsundoku.reader.ui.reader.sanitizeForScript
import app.tsundoku.reader.ui.reader.sanitizeFragmentForScript
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderHtmlSanitizerTest {

    @Test
    fun stripsActiveContentWithoutDiscardingBookLayout() {
        val raw = """
            <!doctype html>
            <html>
              <head>
                <meta http-equiv="refresh" content="0;url=https://evil.example">
                <style>.lead { color: #222; }</style>
              </head>
              <body onload="evil()">
                <p onclick="evil()">正文<script>evil()</script ></p>
                <img src="images/a.png" onerror="evil()">
                <a href="java&#x73;cript:evil()">坏链接</a>
                <a href="chapter2.xhtml">下一章</a>
                <iframe srcdoc="<script>evil()</script>"></iframe>
              </body>
            </html>
        """.trimIndent()

        val cleaned = sanitizeForScript(raw)

        assertFalse(cleaned.contains("<script", ignoreCase = true))
        assertFalse(cleaned.contains("javascript:", ignoreCase = true))
        assertFalse(cleaned.contains("onload", ignoreCase = true))
        assertFalse(cleaned.contains("onclick", ignoreCase = true))
        assertFalse(cleaned.contains("onerror", ignoreCase = true))
        assertFalse(cleaned.contains("<iframe", ignoreCase = true))
        assertFalse(cleaned.contains("http-equiv", ignoreCase = true))
        assertTrue(cleaned.contains("正文"))
        assertTrue(cleaned.contains(".lead"))
        assertTrue(cleaned.contains("images/a.png"))
        assertTrue(cleaned.contains("chapter2.xhtml"))
    }

    @Test
    fun sanitizesHtmlFragmentsForReaderTemplate() {
        val cleaned = sanitizeFragmentForScript(
            """<div><img src="x.png" onerror="evil()"><p>片段正文</p><script>evil()</script></div>""",
        )

        assertFalse(cleaned.contains("<html", ignoreCase = true))
        assertFalse(cleaned.contains("<script", ignoreCase = true))
        assertFalse(cleaned.contains("onerror", ignoreCase = true))
        assertTrue(cleaned.contains("片段正文"))
        assertTrue(cleaned.contains("x.png"))
    }
}
