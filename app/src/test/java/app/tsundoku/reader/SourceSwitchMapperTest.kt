package app.tsundoku.reader

import app.tsundoku.reader.data.local.ChapterEntity
import app.tsundoku.reader.data.repo.SourceSwitchMapper
import app.tsundoku.reader.domain.model.ChapterItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSwitchMapperTest {

    @Test
    fun mapsShiftedChapterTitlesAndPreservesReadState() {
        val old = listOf(
            chapter(0, "序章", read = true),
            chapter(1, "第一章 开始", read = true),
            chapter(2, "第二章 继续", read = false),
        )
        val remote = listOf(
            ChapterItem(index = 0, title = "第一章 开始", url = "/new/1"),
            ChapterItem(index = 1, title = "第二章 继续", url = "/new/2"),
            ChapterItem(index = 2, title = "第三章 新的", url = "/new/3"),
        )
        val mapping = SourceSwitchMapper.build(1L, old, remote, oldProgressIndex = 1, now = 100L)
        assertEquals(2, mapping.matchedByTitle)
        assertEquals(0, mapping.mapIndex(1))
        assertEquals(1, mapping.mapIndex(2))
        assertEquals(0, mapping.progressIndex)
        assertTrue(mapping.chapters[0].read)
        assertFalse(mapping.chapters[1].read)
        assertEquals("第二章 继续", mapping.chapters[1].title)
    }

    @Test
    fun fallsBackToReadingRatioWhenTitlesCompletelyDiffer() {
        val old = (0..4).map { chapter(it, "旧第${it + 1}章") }
        val remote = (0..9).map { ChapterItem(index = it, title = "New ${it + 1}", url = "/new/$it") }
        val mapping = SourceSwitchMapper.build(1L, old, remote, oldProgressIndex = 2, now = 100L)
        assertEquals(0, mapping.matchedByTitle)
        assertEquals(5, mapping.progressIndex)
        assertEquals(0, mapping.mapIndex(0))
        assertEquals(5, mapping.mapIndex(2))
        assertEquals(9, mapping.mapIndex(4))
        assertTrue(mapping.chapters.none { it.read })
    }

    @Test
    fun clampsOutOfRangeAnnotationChapter() {
        val old = listOf(chapter(0, "一"), chapter(1, "二"))
        val remote = listOf(
            ChapterItem(index = 0, title = "一", url = "/1"),
            ChapterItem(index = 1, title = "二", url = "/2"),
        )
        val mapping = SourceSwitchMapper.build(1L, old, remote, oldProgressIndex = 99, now = 100L)
        assertEquals(1, mapping.progressIndex)
        assertEquals(1, mapping.mapIndex(50))
    }

    private fun chapter(index: Int, title: String, read: Boolean = false) = ChapterEntity(
        id = index.toLong() + 1,
        bookId = 1L,
        idx = index,
        title = title,
        url = "/old/$index",
        content = "cached",
        read = read,
        updatedAt = 1L,
    )
}
