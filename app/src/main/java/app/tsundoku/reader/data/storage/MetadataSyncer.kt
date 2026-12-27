package app.tsundoku.reader.data.storage

import app.tsundoku.reader.data.prefs.SettingsRepository
import app.tsundoku.reader.data.repo.AnnotationRepository
import app.tsundoku.reader.data.repo.LibraryRepository
import app.tsundoku.reader.domain.model.Book
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 把书库里的进度/批注同步成 meta.json。 */
class MetadataSyncer(
    private val storage: BookStorage,
    private val library: LibraryRepository,
    private val settings: SettingsRepository,
    private val annotations: AnnotationRepository,
) {

    suspend fun sync(bookId: Long) = withContext(Dispatchers.IO) {
        val book = library.bookOnce(bookId) ?: return@withContext
        val chapters = library.chaptersOnce(bookId)
        checkNotNull(storage.writeMeta(
            book = book,
            chapters = chapters,
            inBookDir = settings.metadataInBookDir(),
            annotations = annotations.annotationMetas(bookId),
            bookmarks = annotations.bookmarkMetas(bookId),
        )) { "无法写入书籍元数据，已中止同步" }
    }

    /**
     * Operations whose database transaction has already committed must not be
     * reported as failed solely because the secondary meta.json copy failed.
     * Keep strict [sync] for operations that can still roll back (for example migration).
     */
    suspend fun syncAfterCommit(bookId: Long) {
        try {
            sync(bookId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("MetadataSyncer", "Database operation committed, but metadata sync failed for book $bookId", error)
        }
    }

    /** 删除前把当前状态落盘，之后再删库记录。 */
    suspend fun keepFor(book: Book) = withContext(Dispatchers.IO) {
        val chapters = library.chaptersOnce(book.id)
        checkNotNull(storage.writeMeta(
            book = book,
            chapters = chapters,
            inBookDir = settings.metadataInBookDir(),
            annotations = annotations.annotationMetas(book.id),
            bookmarks = annotations.bookmarkMetas(book.id),
        )) { "无法保存阅读进度与批注，已中止删除" }
    }

    suspend fun discardFor(book: Book) = withContext(Dispatchers.IO) {
        storage.deleteMeta(book, settings.metadataInBookDir())
    }
}
