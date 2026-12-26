package app.tsundoku.reader.data.repo

import app.tsundoku.reader.data.local.AnnotationDao
import app.tsundoku.reader.data.local.BookDao
import app.tsundoku.reader.data.local.BookmarkDao
import app.tsundoku.reader.data.local.ChapterDao
import app.tsundoku.reader.domain.model.Book
import app.tsundoku.reader.domain.model.BookDetails
import app.tsundoku.reader.domain.model.ChapterItem

/** 把书架中的远端书切换到另一个来源，并尽量保留进度、批注和书签。 */
class SourceSwitchRepository(
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val annotationDao: AnnotationDao,
    private val bookmarkDao: BookmarkDao,
    private val transaction: suspend (suspend () -> Unit) -> Unit,
) {

    suspend fun switchBook(
        bookId: Long,
        newSourceId: Long,
        details: BookDetails,
        remoteChapters: List<ChapterItem>,
    ): SourceSwitchMapper.Result? {
        val book = bookDao.getBook(bookId) ?: return null
        if (book.sourceId == Book.LOCAL_SOURCE_ID || remoteChapters.isEmpty()) return null

        val oldChapters = chapterDao.getChapters(bookId)
        val mapping = SourceSwitchMapper.build(
            bookId = bookId,
            oldChapters = oldChapters,
            remote = remoteChapters,
            oldProgressIndex = book.lastChapterIndex,
        )
        val annotations = annotationDao.getForBook(bookId)
        val bookmarks = bookmarkDao.getForBook(bookId)
        val now = System.currentTimeMillis()

        transaction {
            chapterDao.deleteForBook(bookId)
            chapterDao.insertAll(mapping.chapters)
            annotations.forEach { item ->
                val newIndex = mapping.mapIndex(item.chapterIndex)
                annotationDao.insert(
                    item.copy(
                        chapterIndex = newIndex,
                        chapterTitle = mapping.chapters.getOrNull(newIndex)?.title ?: item.chapterTitle,
                        updatedAt = now,
                    ),
                )
            }
            bookmarks.forEach { item ->
                val newIndex = mapping.mapIndex(item.chapterIndex)
                bookmarkDao.insert(
                    item.copy(
                        chapterIndex = newIndex,
                        chapterTitle = mapping.chapters.getOrNull(newIndex)?.title ?: item.chapterTitle,
                    ),
                )
            }
            bookDao.updateSource(
                id = bookId,
                sourceId = newSourceId,
                url = details.url,
                coverUrl = details.cover,
                author = details.author,
                description = details.description,
                chapterIndex = mapping.progressIndex,
                updatedAt = now,
            )
        }
        return mapping
    }
}
