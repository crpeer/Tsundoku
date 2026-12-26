package app.tsundoku.reader.data.storage

import android.net.Uri
import app.tsundoku.reader.data.repo.LibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 切换书籍存储根目录，并把现有本地书复制到新目录。
 *
 * 迁移采用「先完整复制、再更新数据库」：单本失败会删除新目录里的半成品，旧位置保持不变。
 * 已迁移的旧文件不会删除，避免用户在迁移过程中或之后立刻丢失数据。
 */
class StorageMigrator(
    private val storage: BookStorage,
    private val library: LibraryRepository,
    private val meta: MetadataSyncer,
) {

    suspend fun switchTo(
        treeUri: Uri,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.IO) {
        val previousTree = storage.externalTreeUri
        storage.selectExternalTree(treeUri)

        val books = library.libraryBooksOnce()
            .filter { storage.locationOf(it) != null && !storage.isBookInTree(it, treeUri) }
        var migrated = 0
        try {
            onProgress(0, books.size)
            for ((index, book) in books.withIndex()) {
                val source = storage.locationOf(book) ?: continue
                val dest = storage.createBookFolder(book.title)
                try {
                    storage.copyFolder(source, dest)
                    val cover = storage.coverRef(dest)
                    library.updateStorageLocation(book.id, dest.ref, cover)
                    meta.sync(book.id)
                    migrated++
                    onProgress(index + 1, books.size)
                } catch (error: Throwable) {
                    storage.deleteFolder(dest)
                    throw error
                }
            }
            migrated
        } catch (error: Throwable) {
            if (migrated == 0) storage.restoreExternalTreeUri(previousTree)
            throw error
        }
    }
}
