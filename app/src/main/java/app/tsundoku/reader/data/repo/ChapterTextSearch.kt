package app.tsundoku.reader.data.repo

import app.tsundoku.reader.domain.model.Chapter
import org.jsoup.Jsoup
import java.io.File
import java.util.Locale

data class ChapterTextMatch(
    val chapterIndex: Int,
    val chapterTitle: String,
    val snippet: String,
)

/**
 * 书内搜索的纯文本提取与匹配。
 *
 * `chapters.content` 可能有两种形态：
 * - EPUB：本地 XHTML 文件路径；
 * - TXT / 网页缓存：HTML 片段。
 *
 * 搜索前统一转成纯文本，既能让 EPUB 搜到正文，也能避免把标签和实体显示到摘要里。
 */
object ChapterTextSearch {

    private const val MAX_CHAPTER_FILE_BYTES = 32L * 1024 * 1024

    fun search(
        chapters: List<Chapter>,
        query: String,
        readFile: (String) -> String? = ::readChapterFile,
    ): List<ChapterTextMatch> {
        val needle = query.trim().replace(Regex("\\s+"), " ")
        if (needle.isEmpty()) return emptyList()
        return chapters.mapNotNull { chapter ->
            val stored = chapter.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val text = extractPlainText(stored, readFile) ?: return@mapNotNull null
            val at = text.indexOf(needle, ignoreCase = true)
            if (at < 0) return@mapNotNull null
            ChapterTextMatch(
                chapterIndex = chapter.index,
                chapterTitle = chapter.title,
                snippet = snippetAround(text, at, needle.length),
            )
        }
    }

    fun extractPlainText(
        stored: String,
        readFile: (String) -> String? = ::readChapterFile,
    ): String? {
        val trimmed = stored.trim()
        if (trimmed.isEmpty()) return null
        val raw = if (trimmed.contains('<')) {
            trimmed
        } else {
            readFile(trimmed) ?: trimmed
        }
        // 保留了换行的 textContent 语义：块级标签之间补空格，纯文本再压缩空白。
        val doc = Jsoup.parse(raw)
        doc.outputSettings().prettyPrint(false)
        val text = doc.body().text().replace(Regex("\\s+"), " ").trim()
        return text.takeIf { it.isNotEmpty() }
    }

    private fun snippetAround(text: String, at: Int, length: Int): String {
        val start = (at - 30).coerceAtLeast(0)
        val end = (at + length + 60).coerceAtMost(text.length)
        return buildString {
            if (start > 0) append('…')
            append(text.substring(start, end))
            if (end < text.length) append('…')
        }
    }

    private fun readChapterFile(path: String): String? = runCatching {
        val file = File(path)
        if (!file.isFile || file.length() > MAX_CHAPTER_FILE_BYTES) return@runCatching null
        file.readText()
    }.getOrNull()
}
