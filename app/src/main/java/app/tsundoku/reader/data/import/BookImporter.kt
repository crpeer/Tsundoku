package app.tsundoku.reader.data.import

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.tsundoku.reader.data.local.BookEntity
import app.tsundoku.reader.data.local.ChapterEntity
import app.tsundoku.reader.data.net.NetworkClient
import app.tsundoku.reader.data.net.DownloadMetadata
import app.tsundoku.reader.data.repo.LibraryRepository
import app.tsundoku.reader.data.storage.BookLocation
import app.tsundoku.reader.data.storage.BookStorage
import app.tsundoku.reader.data.storage.MetadataSyncer
import app.tsundoku.reader.domain.model.Book
import app.tsundoku.reader.domain.model.BookFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 把外部文件（SAF / 下载）转化成书库记录。
 *
 * 目录结构走 Mihon 风格：一本书一个文件夹，里面放原文件、cover.png、meta.json。
 */
class BookImporter(
    private val context: Context,
    private val library: LibraryRepository,
    private val network: NetworkClient,
    private val storage: BookStorage,
    private val syncer: MetadataSyncer,
) {

    suspend fun importUri(uri: Uri, displayName: String? = null): Long = withContext(Dispatchers.IO) {
        val name = sanitize(displayName ?: queryDisplayName(uri) ?: "未命名书籍.txt")
        val temp = File(context.cacheDir, "import-${UUID.randomUUID()}-$name")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException("无法读取所选文件")
            importFile(temp, name)
        } finally {
            temp.delete()
        }
    }

    suspend fun importFile(file: File, name: String): Long = withContext(Dispatchers.IO) {
        val safeName = sanitize(name)
        val title = safeName.substringBeforeLast('.', safeName)
        val location = storage.createBookFolder(title)
        val format = BookFormat.fromName(safeName)
        val extension = safeName.substringAfterLast('.', "txt").lowercase()
        val bookId = try {
            storage.writeBookFile(location, "book.$extension", file)
            when (format) {
                BookFormat.EPUB -> importEpub(file, location, title)
                BookFormat.PDF -> importPdf(file, location, title)
                else -> importTxt(file, location.ref, title)
            }
        } catch (error: Throwable) {
            // 导入失败不留空书目录
            storage.deleteFolder(location)
            throw error
        }
        syncer.sync(bookId)
        bookId
    }

    /** 直接下载 EPUB / TXT / PDF 直链并导入书架；只接受 HTTP(S) URL。 */
    suspend fun importUrl(
        url: String,
        onProgress: ((Long, Long) -> Unit)? = null,
        onStage: ((String) -> Unit)? = null,
    ): Long = withContext(Dispatchers.IO) {
        val cleaned = url.trim()
        val parsed = cleaned.toHttpUrlOrNull()
            ?: throw IOException("请输入有效的 HTTP / HTTPS 网址")
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            throw IOException("只支持 HTTP / HTTPS 网址")
        }
        val temp = File(context.cacheDir, "url-import-${UUID.randomUUID()}.download")
        val metadata = AtomicReference<DownloadMetadata?>(null)
        try {
            onStage?.invoke("正在下载…")
            network.download(
                url = cleaned,
                dest = temp,
                onProgress = onProgress,
                onMetadata = { metadata.set(it) },
            )
            onStage?.invoke("正在识别并导入…")
            val fileName = UrlBookFileHelper.resolveFileName(temp, metadata.get(), cleaned)
            importFile(temp, fileName)
        } finally {
            temp.delete()
        }
    }

    /** OPDS 等远端书籍：下载到本地后按格式导入。 */
    suspend fun importRemoteBook(
        url: String,
        title: String,
        author: String?,
        coverUrl: String?,
        onProgress: ((Long, Long) -> Unit)? = null,
    ): Long = withContext(Dispatchers.IO) {
        val format = BookFormat.fromName(url.substringBefore('?'))
        if (format != BookFormat.EPUB && format != BookFormat.PDF) {
            throw IOException("暂不支持该格式：$url")
        }
        val extension = if (format == BookFormat.EPUB) "epub" else "pdf"
        val location = storage.createBookFolder(title)
        val temp = File(context.cacheDir, "remote-${UUID.randomUUID()}.$extension")
        val bookId = try {
            network.download(url, temp, onProgress = onProgress)
            storage.writeBookFile(location, "book.$extension", temp)
            if (format == BookFormat.EPUB) {
                importEpub(temp, location, title)
            } else {
                importPdf(temp, location, title)
            }
        } catch (error: Throwable) {
            storage.deleteFolder(location)
            throw error
        } finally {
            temp.delete()
        }
        library.updateMeta(
            bookId = bookId,
            title = title.ifBlank { "未命名书籍" },
            author = author,
            coverUrl = coverUrl,
            coverPath = storage.coverRef(location),
            description = null,
        )
        syncer.sync(bookId)
        bookId
    }

    private suspend fun importTxt(file: File, folderRef: String, title: String): Long {
        val now = System.currentTimeMillis()
        // 先建书，再边解析边分批写章节，避免把整本书的章节同时放进内存。
        val bookId = library.insertBook(
            book = BookEntity(
                title = title.ifBlank { "未命名书籍" },
                author = null,
                coverPath = null,
                coverUrl = null,
                sourceId = Book.LOCAL_SOURCE_ID,
                url = folderRef,
                description = null,
                format = BookFormat.TXT.name,
                inLibrary = true,
                lastReadAt = null,
                lastChapterIndex = 0,
                pageCount = 0,
                updatedAt = now,
            ),
            chapters = emptyList(),
        )
        var index = 0
        val result = try {
            TxtImporter.import(file) { batch ->
                val entities = batch.map { draft ->
                    ChapterEntity(
                        bookId = bookId,
                        idx = index++,
                        title = draft.title,
                        url = "",
                        content = draft.html,
                        read = false,
                        updatedAt = now,
                    )
                }
                library.saveChapters(bookId, entities)
            }
        } catch (error: Throwable) {
            library.delete(bookId)
            throw error
        }
        if (result.chapterCount == 0) {
            library.delete(bookId)
            throw IOException("文件内容为空")
        }
        return bookId
    }

    private suspend fun importEpub(file: File, location: BookLocation, fallbackTitle: String): Long {
        val workDir = storage.readerWorkDir(location)
        val pagesDir = File(workDir, "pages")
        val result = EpubImporter().extract(file, pagesDir)
        if (result.chapters.isEmpty()) throw IOException("EPUB 中没有可读章节")
        val cover = toCoverPng(location, result.coverFile)
        val now = System.currentTimeMillis()
        val chapters = result.chapters.mapIndexed { index, chapter ->
            ChapterEntity(
                bookId = 0,
                idx = index,
                title = chapter.title,
                url = "",
                content = chapter.path,
                read = false,
                updatedAt = now,
            )
        }
        return library.insertBook(
            book = BookEntity(
                title = result.title.ifBlank { fallbackTitle.ifBlank { "未命名书籍" } },
                author = result.author,
                coverPath = cover,
                coverUrl = null,
                sourceId = Book.LOCAL_SOURCE_ID,
                url = location.ref,
                description = result.description,
                format = BookFormat.EPUB.name,
                inLibrary = true,
                lastReadAt = null,
                lastChapterIndex = 0,
                pageCount = 0,
                updatedAt = now,
            ),
            chapters = chapters,
        )
    }

    private suspend fun importPdf(file: File, location: BookLocation, title: String): Long {
        val coverTmp = File(context.cacheDir, "pdf-cover-${UUID.randomUUID()}.jpg")
        val info = PdfImporter.inspect(file, coverTmp)
        // 解析不出页数说明 PDF 已损坏或不是有效 PDF，不能当成导入成功。
        if (info.pageCount <= 0) {
            throw IOException("PDF 无法解析（可能已损坏或加密），已取消导入")
        }
        val cover = toCoverPng(location, coverTmp)
        coverTmp.delete()
        val now = System.currentTimeMillis()
        return library.insertBook(
            book = BookEntity(
                title = title.ifBlank { "未命名书籍" },
                author = null,
                coverPath = cover,
                coverUrl = null,
                sourceId = Book.LOCAL_SOURCE_ID,
                url = location.ref,
                description = null,
                format = BookFormat.PDF.name,
                inLibrary = true,
                lastReadAt = null,
                lastChapterIndex = 0,
                pageCount = info.pageCount,
                updatedAt = now,
            ),
            chapters = emptyList(),
        )
    }

    /** 导入时拿到的封面统一转成 `<书目录>/cover.png`。 */
    private fun toCoverPng(location: BookLocation, source: File?): String? {
        if (source == null || !source.exists()) return null
        return source.inputStream().use { storage.writeCover(location, it) }
    }

    /** 用户手动换封面：写进 `<书目录>/cover.png`（远端书先建目录）。 */
    suspend fun replaceCover(book: Book, uri: Uri): String? = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            storage.writeCoverForBook(book, input)
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim().ifBlank { "未命名书籍.txt" }
}
