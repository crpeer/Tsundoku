package app.tsundoku.reader.data.repo

import app.tsundoku.reader.data.local.AnnotationDao
import app.tsundoku.reader.data.local.BookmarkDao
import app.tsundoku.reader.data.local.BookDao
import app.tsundoku.reader.data.local.BookEntity
import app.tsundoku.reader.data.local.ChapterDao
import app.tsundoku.reader.data.local.ChapterEntity
import app.tsundoku.reader.data.local.ChapterSearchRow
import app.tsundoku.reader.data.local.toModel
import app.tsundoku.reader.domain.model.Book
import app.tsundoku.reader.domain.model.Chapter
import app.tsundoku.reader.domain.model.ChapterItem
import app.tsundoku.reader.domain.model.ReadingStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 书库数据访问。UI 只依赖这一层。 */
class LibraryRepository(
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val annotationDao: AnnotationDao? = null,
    private val bookmarkDao: BookmarkDao? = null,
    /** 事务执行器：由 AppContainer 注入 Room 的 withTransaction。 */
    private val transaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) {

    fun libraryBooks(): Flow<List<Book>> =
        bookDao.observeLibrary().map { list -> list.map { it.toModel() } }

    suspend fun libraryBooksOnce(): List<Book> = bookDao.getLibrary().map { it.toModel() }

    fun book(id: Long): Flow<Book?> =
        bookDao.observeBook(id).map { it?.toModel() }

    /** 全书搜索：在已缓存的章节正文里查文字。 */
    suspend fun searchChapters(bookId: Long, query: String): List<ChapterSearchRow> =
        chapterDao.search(bookId, query)

    fun chapters(bookId: Long): Flow<List<Chapter>> =
        chapterDao.observeChapters(bookId).map { list -> list.map { it.toModel() } }

    suspend fun bookOnce(id: Long): Book? = bookDao.getBook(id)?.toModel()

    suspend fun chaptersOnce(bookId: Long): List<Chapter> =
        chapterDao.getChapters(bookId).map { it.toModel() }

    suspend fun chapterAt(bookId: Long, index: Int): Chapter? =
        chapterDao.getChapter(bookId, index)?.toModel()

    suspend fun findBook(sourceId: Long, url: String): Book? =
        bookDao.findBySourceUrl(sourceId, url)?.toModel()

    suspend fun countBooksForSource(sourceId: Long): Int = bookDao.countBySource(sourceId)

    suspend fun insertBook(book: BookEntity, chapters: List<ChapterEntity>): Long {
        var id = 0L
        transaction {
            id = bookDao.insert(book)
            if (chapters.isNotEmpty()) {
                chapterDao.insertAll(chapters.mapIndexed { position, chapter ->
                    chapter.copy(bookId = id, idx = if (chapter.idx >= 0) chapter.idx else position)
                })
            }
        }
        return id
    }

    suspend fun saveChapters(bookId: Long, chapters: List<ChapterEntity>) {
        chapterDao.insertAll(chapters.mapIndexed { position, chapter ->
            chapter.copy(bookId = bookId, idx = if (chapter.idx >= 0) chapter.idx else position)
        })
    }

    /**
     * 用远端最新目录更新本地章节，**尽量保住**已缓存正文 / 已读状态 / 阅读进度。
     *
     * 整个过程在事务里完成：先读出旧章节到内存，再用合并结果覆盖。
     * 不会简单地把旧章节全部丢掉重来（那会丢正文缓存和已读状态）。
     */
    suspend fun syncChapters(bookId: Long, remote: List<ChapterItem>): ChapterMerge.Result? {
        if (remote.isEmpty()) return null
        var result: ChapterMerge.Result? = null
        transaction {
            // Read, merge, and apply under the same transaction. Otherwise two
            // overlapping refreshes can calculate mappings from the same stale
            // catalog and the later transaction can remap notes a second time.
            val book = bookDao.getBook(bookId) ?: return@transaction
            val local = chapterDao.getChapters(bookId)
            val merged = ChapterMerge.merge(bookId, local, remote, book.lastChapterIndex)
            result = merged
            chapterDao.deleteForBook(bookId)
            chapterDao.insertAll(merged.chapters)
            bookDao.updateProgress(
                id = bookId,
                at = book.lastReadAt ?: System.currentTimeMillis(),
                index = merged.progressIndex,
                offset = book.lastPositionOffset,
            )
            // Keep user annotations/bookmarks attached to the same matched chapter
            // when the remote table inserts, removes, or reorders chapters.
            annotationDao?.getForBook(bookId)?.forEach { item ->
                // Keep notes from removed chapters, but detach them from the new
                // chapter occupying the same numeric index.
                val newIndex = merged.indexMapping[item.chapterIndex]
                val targetIndex = newIndex ?: -1
                val targetTitle = if (newIndex == null) item.chapterTitle else {
                    merged.chapters.getOrNull(newIndex)?.title ?: item.chapterTitle
                }
                if (targetIndex != item.chapterIndex || targetTitle != item.chapterTitle) {
                    annotationDao.update(item.copy(
                        chapterIndex = targetIndex,
                        chapterTitle = targetTitle,
                    ))
                }
            }
            bookmarkDao?.getForBook(bookId)?.forEach { item ->
                // -1 means the original chapter no longer exists; retain the
                // bookmark in the list without making it jump to an unrelated chapter.
                val newIndex = merged.indexMapping[item.chapterIndex]
                val targetIndex = newIndex ?: -1
                val targetTitle = if (newIndex == null) item.chapterTitle else {
                    merged.chapters.getOrNull(newIndex)?.title ?: item.chapterTitle
                }
                if (targetIndex != item.chapterIndex || targetTitle != item.chapterTitle) {
                    bookmarkDao.update(item.copy(
                        chapterIndex = targetIndex,
                        chapterTitle = targetTitle,
                    ))
                }
            }
        }
        return result
    }

    suspend fun dropChaptersFrom(bookId: Long, fromIndex: Int) = chapterDao.deleteFrom(bookId, fromIndex)

    suspend fun updateProgress(bookId: Long, chapterIndex: Int, offset: Int = 0) =
        bookDao.updateProgress(bookId, System.currentTimeMillis(), chapterIndex, offset)

    /** 只更新章节内位置，不动章节索引（滚动/翻页时高频调用）。 */
    suspend fun updatePosition(bookId: Long, chapterIndex: Int, offset: Int) =
        bookDao.updatePositionOffset(bookId, chapterIndex, System.currentTimeMillis(), offset)

    suspend fun markRead(bookId: Long, chapterIndex: Int, read: Boolean) =
        chapterDao.setRead(bookId, chapterIndex, read)

    suspend fun cacheContent(bookId: Long, chapterIndex: Int, html: String) =
        chapterDao.updateContent(bookId, chapterIndex, html)

    suspend fun setInLibrary(bookId: Long, inLibrary: Boolean) =
        bookDao.setInLibrary(bookId, inLibrary)

    suspend fun updateStorageLocation(bookId: Long, url: String, coverPath: String?) =
        bookDao.updateStorageLocation(bookId, url, coverPath, System.currentTimeMillis())

    suspend fun updateMeta(
        bookId: Long,
        title: String,
        author: String?,
        coverUrl: String?,
        coverPath: String?,
        description: String?,
    ) = bookDao.updateMeta(
        id = bookId,
        title = title,
        author = author,
        coverUrl = coverUrl,
        coverPath = coverPath,
        description = description,
        updatedAt = System.currentTimeMillis(),
    )

    suspend fun updateDetails(
        bookId: Long,
        title: String,
        author: String?,
        description: String?,
        category: String?,
        tags: List<String>,
        readingStatus: ReadingStatus,
    ) = bookDao.updateDetails(
        id = bookId,
        title = title.trim().ifBlank { "未命名书籍" },
        author = author?.trim()?.takeIf { it.isNotEmpty() },
        description = description?.trim()?.takeIf { it.isNotEmpty() },
        category = category?.trim()?.takeIf { it.isNotEmpty() },
        tags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",").takeIf { it.isNotEmpty() },
        readingStatus = readingStatus.name,
        updatedAt = System.currentTimeMillis(),
    )

    suspend fun delete(bookId: Long) = bookDao.delete(bookId)
}
