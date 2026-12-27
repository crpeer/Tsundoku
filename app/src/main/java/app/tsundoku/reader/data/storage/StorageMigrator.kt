package app.tsundoku.reader.data.storage

import android.net.Uri
import app.tsundoku.reader.data.repo.LibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
                var databaseUpdateAttempted = false
                try {
                    storage.copyFolder(source, dest)
                    val cover = storage.coverRef(dest)
                    // Once the database update is attempted, never delete the destination
                    // until the old location has been restored successfully.
                    databaseUpdateAttempted = true
                    library.updateStorageLocation(book.id, dest.ref, cover)
                    meta.sync(book.id)
                    migrated++
                } catch (error: Throwable) {
                    if (databaseUpdateAttempted) {
                        val rolledBack = runCatching {
                            withContext(NonCancellable) {
                                // Restore the exact original DB URL (which may be a
                                // legacy file URL), not the storage abstraction's parent ref.
                                library.updateStorageLocation(book.id, book.url, book.coverPath)
                            }
                        }.isSuccess
                        if (rolledBack) {
                            storage.deleteFolder(dest)
                        } else {
                            // Keep both copies if rollback fails: the DB may still point here.
                            error.addSuppressed(
                                IllegalStateException("数据库位置回滚失败；为避免丢失数据，保留迁移目标目录：${dest.ref}"),
                            )
                        }
                    } else {
                        storage.deleteFolder(dest)
                    }
                    throw error
                }
                onProgress(index + 1, books.size)
            }
            migrated
        } catch (error: Throwable) {
            if (migrated == 0) storage.restoreExternalTreeUri(previousTree)
            throw error
        }
    }
}
