package app.tsundoku.reader.data.storage

import app.tsundoku.reader.data.repo.LibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class StorageHealthReport(
    val totalBooks: Int,
    val localBooks: Int,
    val missingFiles: Int,
    val missingCovers: Int,
    val orphanFolders: Int,
    val rootAccessible: Boolean,
) {
    val healthy: Boolean
        get() = rootAccessible && missingFiles == 0 && missingCovers == 0 && orphanFolders == 0
}

/** 只读检查当前书籍存储位置；不会自动删除任何孤儿目录或用户文件。 */
class StorageHealthChecker(
    private val storage: BookStorage,
    private val library: LibraryRepository,
) {
    suspend fun check(): StorageHealthReport = withContext(Dispatchers.IO) {
        val books = library.libraryBooksOnce()
        var localBooks = 0
        var missingFiles = 0
        var missingCovers = 0
        val usedFolders = hashSetOf<String>()
        for (book in books) {
            val location = storage.locationOf(book)
            if (book.sourceId == 0L) {
                localBooks++
                if (location == null) missingFiles++
            }
            location?.let { storage.displayName(it)?.let(usedFolders::add) }
            if (!book.coverPath.isNullOrBlank() && !storage.existsRef(book.coverPath)) {
                missingCovers++
            }
        }
        val rootAccessible = storage.isCurrentRootAccessible()
        val folders = if (rootAccessible) storage.listBookFolderNames() else emptyList()
        StorageHealthReport(
            totalBooks = books.size,
            localBooks = localBooks,
            missingFiles = missingFiles,
            missingCovers = missingCovers,
            orphanFolders = folders.count { it !in usedFolders },
            rootAccessible = rootAccessible,
        )
    }
}
