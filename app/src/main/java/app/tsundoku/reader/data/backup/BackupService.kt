package app.tsundoku.reader.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import app.tsundoku.reader.BuildConfig
import app.tsundoku.reader.data.local.AnnotationEntity
import app.tsundoku.reader.data.local.AppDatabase
import app.tsundoku.reader.data.local.BookEntity
import app.tsundoku.reader.data.local.BookmarkEntity
import app.tsundoku.reader.data.local.ChapterEntity
import app.tsundoku.reader.data.local.SourceEntity
import app.tsundoku.reader.data.net.readLimited
import app.tsundoku.reader.data.prefs.SettingsRepository
import app.tsundoku.reader.data.storage.MetadataSyncer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 用户可操作的完整备份/恢复：书库、章节、来源、进度、批注、书签和阅读设置。
 *
 * v1 备份不包含本地原书文件（EPUB/TXT/PDF），只保存数据库记录和元数据；
 * 原书文件仍位于书籍存储位置，可以由用户自行复制或通过书籍目录备份。
 */
class BackupService(
    private val context: Context,
    private val database: AppDatabase,
    private val settings: SettingsRepository,
    private val meta: MetadataSyncer,
) {

    suspend fun exportTo(uri: Uri): BackupSummary = withContext(Dispatchers.IO) {
        val payload = collectPayload()
        val bytes = BackupCodec.encode(payload, appVersion = BuildConfig.VERSION_NAME)
        val output = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: context.contentResolver.openOutputStream(uri, "w")
            ?: throw IOException("无法写入备份文件")
        output.use { it.write(bytes) }
        payload.toSummary()
    }

    suspend fun restoreFrom(uri: Uri): BackupSummary = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            readLimited(input, BackupCodec.MAX_BACKUP_BYTES.toLong(), "备份文件")
        } ?: throw IOException("无法读取备份文件")
        val decoded = BackupCodec.decode(bytes)
        val payload = decoded.payload

        val restoredBookIds = database.withTransaction {
            val sourceMap = restoreSources(payload.sources)
            restoreBooks(payload.books, sourceMap)
        }
        payload.settings?.let { settings.replaceReaderSettings(it) }
        settings.replaceBookReaderSettings(
            restoredBookIds.values.toSet(),
            payload.bookSettings.mapNotNull { (oldBookId, value) ->
                restoredBookIds[oldBookId]?.let { it to value }
            }.toMap(),
        )
        for (bookId in restoredBookIds.values) {
            meta.syncAfterCommit(bookId)
        }
        payload.toSummary()
    }

    private suspend fun collectPayload(): BackupPayload {
        val bookDao = database.bookDao()
        val chapterDao = database.chapterDao()
        val annotationDao = database.annotationDao()
        val bookmarkDao = database.bookmarkDao()

        val sources = database.sourceDao().getAll().map { source ->
            BackupSource(
                backupId = source.id,
                name = source.name,
                type = source.type,
                lang = source.lang,
                enabled = source.enabled,
                config = source.config,
                iconUrl = source.iconUrl,
                addedAt = source.addedAt,
            )
        }
        val books = bookDao.getAll().map { book ->
            BackupBook(
                backupId = book.id,
                sourceBackupId = book.sourceId,
                title = book.title,
                author = book.author,
                coverPath = book.coverPath,
                coverUrl = book.coverUrl,
                url = book.url,
                description = book.description,
                format = book.format,
                inLibrary = book.inLibrary,
                lastReadAt = book.lastReadAt,
                lastChapterIndex = book.lastChapterIndex,
                lastPositionOffset = book.lastPositionOffset,
                pageCount = book.pageCount,
                updatedAt = book.updatedAt,
                category = book.category,
                tags = book.tags.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                readingStatus = book.readingStatus,
                chapters = chapterDao.getChapters(book.id).map { chapter ->
                    BackupChapter(
                        idx = chapter.idx,
                        title = chapter.title,
                        url = chapter.url,
                        // EPUB chapter content stores an extracted absolute path.
                        // Never restore a stale path as if it were chapter HTML.
                        content = chapter.content?.takeIf { content ->
                            !book.format.equals("EPUB", ignoreCase = true) ||
                                !looksLikeLocalPath(content) || localFileExists(content)
                        },
                        read = chapter.read,
                        updatedAt = chapter.updatedAt,
                    )
                },
                annotations = annotationDao.getForBook(book.id).map { annotation ->
                    BackupAnnotation(
                        id = annotation.id,
                        chapterIndex = annotation.chapterIndex,
                        chapterTitle = annotation.chapterTitle,
                        startPath = annotation.startPath,
                        startOffset = annotation.startOffset,
                        endPath = annotation.endPath,
                        endOffset = annotation.endOffset,
                        text = annotation.text,
                        color = annotation.color,
                        note = annotation.note,
                        createdAt = annotation.createdAt,
                        updatedAt = annotation.updatedAt,
                    )
                },
                bookmarks = bookmarkDao.getForBook(book.id).map { bookmark ->
                    BackupBookmark(
                        id = bookmark.id,
                        chapterIndex = bookmark.chapterIndex,
                        chapterTitle = bookmark.chapterTitle,
                        offset = bookmark.offset,
                        ratio = bookmark.ratio,
                        excerpt = bookmark.excerpt,
                        note = bookmark.note,
                        createdAt = bookmark.createdAt,
                    )
                },
            )
        }
        return BackupPayload(
            sources = sources,
            books = books,
            settings = settings.readerSettings.first(),
            bookSettings = settings.allBookReaderSettings(),
        )
    }

    /** 返回 backupSourceId -> 当前数据库 sourceId；本地来源固定为 0。 */
    private suspend fun restoreSources(backupSources: List<BackupSource>): Map<Long, Long> {
        val sourceDao = database.sourceDao()
        val existing = sourceDao.getAll().toMutableList()
        val mapping = mutableMapOf(0L to 0L)
        for (backup in backupSources) {
            val match = existing.firstOrNull { it.type == backup.type && it.name == backup.name }
            val sourceId = if (match != null) {
                sourceDao.update(
                    match.copy(
                        lang = backup.lang,
                        enabled = backup.enabled,
                        config = backup.config,
                        iconUrl = backup.iconUrl,
                    ),
                )
                match.id
            } else {
                val inserted = SourceEntity(
                    id = 0,
                    name = backup.name,
                    type = backup.type,
                    lang = backup.lang,
                    enabled = backup.enabled,
                    config = backup.config,
                    iconUrl = backup.iconUrl,
                    addedAt = backup.addedAt,
                )
                val id = sourceDao.insert(inserted)
                existing += inserted.copy(id = id)
                id
            }
            mapping[backup.backupId] = sourceId
        }
        return mapping
    }

    private suspend fun restoreBooks(
        backupBooks: List<BackupBook>,
        sourceIdMap: Map<Long, Long>,
    ): Map<Long, Long> {
        val bookDao = database.bookDao()
        val chapterDao = database.chapterDao()
        val annotationDao = database.annotationDao()
        val bookmarkDao = database.bookmarkDao()
        val existingBooks = bookDao.getAll().toMutableList()
        val restoredIds = linkedMapOf<Long, Long>()

        for (backup in backupBooks) {
            val sourceId = sourceIdMap[backup.sourceBackupId] ?: backup.sourceBackupId
            val match = existingBooks.firstOrNull { it.sourceId == sourceId && it.url == backup.url }
                ?: if (sourceId == 0L) {
                    existingBooks.firstOrNull {
                        it.sourceId == 0L && it.title == backup.title && it.format == backup.format
                    }
                } else {
                    null
                }
            // A backup does not contain original local book files. If its absolute
            // paths belong to another device, retain a valid local copy already present
            // in this installation rather than replacing it with a dead path.
            val restoredUrl = preserveExistingPath(backup.url, match?.url)
            val restoredCoverPath = backup.coverPath?.let { preserveExistingPath(it, match?.coverPath) }
            val entity = BookEntity(
                id = match?.id ?: 0,
                title = backup.title,
                author = backup.author,
                coverPath = restoredCoverPath,
                coverUrl = backup.coverUrl,
                sourceId = sourceId,
                url = restoredUrl,
                description = backup.description,
                format = backup.format,
                inLibrary = backup.inLibrary,
                lastReadAt = backup.lastReadAt,
                lastChapterIndex = backup.lastChapterIndex,
                lastPositionOffset = backup.lastPositionOffset,
                pageCount = backup.pageCount,
                updatedAt = backup.updatedAt,
                category = backup.category,
                tags = backup.tags.joinToString(",").takeIf { it.isNotEmpty() },
                readingStatus = backup.readingStatus,
            )
            val bookId = if (match != null) {
                bookDao.update(entity)
                match.id
            } else {
                bookDao.insert(entity)
            }
            existingBooks.removeAll { it.id == bookId }
            existingBooks += entity.copy(id = bookId)

            val existingChapters = if (match != null) chapterDao.getChapters(bookId) else emptyList()
            val existingChapterByUrl = existingChapters.filter { it.url.isNotBlank() }.associateBy { it.url }
            val existingChapterByIndex = existingChapters.associateBy { it.idx }
            chapterDao.deleteForBook(bookId)
            chapterDao.insertAll(
                backup.chapters.map { chapter ->
                    val backupContent = chapter.content?.takeIf { value ->
                        !backup.format.equals("EPUB", ignoreCase = true) ||
                            !looksLikeLocalPath(value) || localFileExists(value)
                    }
                    val existingContent = (
                        existingChapterByUrl[chapter.url]?.content
                            ?: existingChapterByIndex[chapter.idx]?.content
                        )?.takeIf { value ->
                            !looksLikeLocalPath(value) || localFileExists(value)
                        }
                    ChapterEntity(
                        bookId = bookId,
                        idx = chapter.idx,
                        title = chapter.title,
                        url = chapter.url,
                        // Prefer the backup cache when valid; otherwise retain a valid
                        // chapter file already present on this device before replacing rows.
                        content = backupContent ?: existingContent,
                        read = chapter.read,
                        updatedAt = chapter.updatedAt,
                    )
                },
            )

            annotationDao.deleteForBook(bookId)
            for (a in backup.annotations) {
                annotationDao.insert(
                    AnnotationEntity(
                        id = a.id,
                        bookId = bookId,
                        chapterIndex = a.chapterIndex,
                        chapterTitle = a.chapterTitle,
                        startPath = a.startPath,
                        startOffset = a.startOffset,
                        endPath = a.endPath,
                        endOffset = a.endOffset,
                        text = a.text,
                        color = a.color,
                        note = a.note,
                        createdAt = a.createdAt,
                        updatedAt = a.updatedAt,
                    ),
                )
            }

            bookmarkDao.deleteForBook(bookId)
            for (b in backup.bookmarks) {
                bookmarkDao.insert(
                    BookmarkEntity(
                        id = b.id,
                        bookId = bookId,
                        chapterIndex = b.chapterIndex,
                        chapterTitle = b.chapterTitle,
                        offset = b.offset,
                        ratio = b.ratio,
                        excerpt = b.excerpt,
                        note = b.note,
                        createdAt = b.createdAt,
                    ),
                )
            }
            restoredIds[backup.backupId] = bookId
        }
        return restoredIds
    }

    private fun preserveExistingPath(backupPath: String, currentPath: String?): String {
        if (!isStoragePath(backupPath) || storagePathExists(backupPath)) return backupPath
        return currentPath?.takeIf { isStoragePath(it) && storagePathExists(it) } ?: backupPath
    }

    private fun isStoragePath(value: String): Boolean =
        looksLikeLocalPath(value) || value.startsWith("content://")

    private fun looksLikeLocalPath(value: String): Boolean =
        value.startsWith("/") || value.startsWith("file://")

    private fun storagePathExists(value: String): Boolean =
        if (value.startsWith("content://")) {
            runCatching {
                context.contentResolver.query(
                    Uri.parse(value),
                    arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                    null,
                    null,
                    null,
                )?.use { it.moveToFirst() } ?: false
            }.getOrDefault(false)
        } else {
            localFileExists(value)
        }

    private fun localFileExists(value: String): Boolean = runCatching {
        val path = if (value.startsWith("file://")) Uri.parse(value).path ?: return@runCatching false else value
        File(path).exists()
    }.getOrDefault(false)

    private fun BackupPayload.toSummary(): BackupSummary = BackupSummary(
        sources = sources.size,
        books = books.size,
        chapters = books.sumOf { it.chapters.size },
        annotations = books.sumOf { it.annotations.size },
        bookmarks = books.sumOf { it.bookmarks.size },
    )
}
