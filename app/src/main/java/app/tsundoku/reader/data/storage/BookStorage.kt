package app.tsundoku.reader.data.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import app.tsundoku.reader.domain.model.Book
import app.tsundoku.reader.domain.model.BookFormat
import app.tsundoku.reader.domain.model.Chapter
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** 一本书的元数据（进度 + 批注），存成 meta.json，便于随书备份/迁移。 */
@Serializable
data class BookMeta(
    val id: Long,
    val title: String,
    val author: String? = null,
    val format: String = "",
    val sourceUrl: String = "",
    val updatedAt: Long = 0,
    val progress: ProgressMeta = ProgressMeta(),
    val annotations: List<AnnotationMeta> = emptyList(),
    val bookmarks: List<BookmarkMeta> = emptyList(),
)

@Serializable
data class ProgressMeta(
    val chapterIndex: Int = 0,
    val chapterTitle: String? = null,
    val totalChapters: Int = 0,
    val readChapters: Int = 0,
    val lastReadAt: Long = 0,
    /** 章节内位置：滚动偏移（CSS px）或翻页页码。 */
    val positionOffset: Int = 0,
)

@Serializable
data class BookmarkMeta(
    val chapterIndex: Int,
    val chapterTitle: String? = null,
    val offset: Int = 0,
    val ratio: Float = 0f,
    val excerpt: String? = null,
    val note: String? = null,
    val createdAt: Long = 0,
)

@Serializable
data class AnnotationMeta(
    val chapterIndex: Int,
    val chapterTitle: String? = null,
    val quote: String,
    val note: String? = null,
    val color: String = "#FFE082",
    val createdAt: Long = 0,
)

/** 一本书所在的位置：旧的私有目录，或 SAF 选择的外部目录树。 */
sealed interface BookLocation {
    val ref: String

    data class Local(val folder: File) : BookLocation {
        override val ref: String get() = folder.absolutePath
    }

    data class Document(val folderUri: Uri) : BookLocation {
        override val ref: String get() = folderUri.toString()
    }
}

/**
 * Mihon 风格的书籍目录：默认在应用私有目录，也可通过 SAF 选择内部存储中的顶层文件夹。
 *
 * ```
 * [存储根目录]/books/<书名>/
 *   book.epub|book.txt|book.pdf   原始文件
 *   cover.png                     封面（可替换）
 *   meta.json                     进度 + 批注（按设置决定是否放这里）
 *   pages/…                       EPUB 解包出的章节
 * ```
 *
 * 外部模式下 EPUB 的解包页放在应用私有 `files/reader-cache`，原始文件、封面和 meta 仍在
 * 用户选择的书籍文件夹内；这样 WebView 仍可加载本地相对资源，同时用户目录保持整齐。
 */
class BookStorage(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val saf = SafDocuments(context.contentResolver)

    val booksRoot: File
        get() = File(context.filesDir, "books").apply { mkdirs() }

    private val metaRoot: File
        get() = File(context.filesDir, "meta").apply { mkdirs() }

    private val readerCacheRoot: File
        get() = File(context.filesDir, "reader-cache").apply { mkdirs() }

    val externalTreeUri: Uri?
        get() = prefs.getString(KEY_TREE_URI, null)
            ?.takeIf { it.isNotBlank() }
            ?.let(Uri::parse)

    fun currentRootLabel(): String =
        if (externalTreeUri == null) {
            StoragePathFormatter.privateBooksPath(context.filesDir)
        } else {
            StoragePathFormatter.treeBooksPath(
                treeUri = checkNotNull(externalTreeUri),
                displayName = prefs.getString(KEY_TREE_LABEL, null),
            )
        }

    /** 用户通过系统文件夹选择器选定新根目录；同时持久化读写权限。 */
    fun selectExternalTree(uri: Uri) {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        val root = saf.rootDocumentUri(uri)
        val label = saf.displayName(root)?.takeIf { it.isNotBlank() } ?: "外部文件夹"
        prefs.edit()
            .putString(KEY_TREE_URI, uri.toString())
            .putString(KEY_TREE_LABEL, label)
            .apply()
    }

    internal fun restoreExternalTreeUri(uri: Uri?) {
        prefs.edit().apply {
            if (uri == null) {
                remove(KEY_TREE_URI)
                remove(KEY_TREE_LABEL)
            } else {
                putString(KEY_TREE_URI, uri.toString())
                val root = saf.rootDocumentUri(uri)
                putString(KEY_TREE_LABEL, saf.displayName(root) ?: "外部文件夹")
            }
        }.apply()
    }

    /** 书名 -> 安全目录名（同名会追加 -2、-3）。 */
    fun createBookFolder(title: String): BookLocation {
        val base = sanitize(title).ifBlank { "book" }
        val tree = externalTreeUri
        if (tree != null) {
            val root = saf.rootDocumentUri(tree)
            val books = saf.ensureDirectory(root, "books")
            var name = base
            var index = 2
            while (saf.findChild(books, name) != null) {
                name = "$base-$index"
                index++
            }
            return BookLocation.Document(saf.createDirectory(books, name))
        }
        var candidate = File(booksRoot, base)
        var index = 2
        while (candidate.exists()) {
            candidate = File(booksRoot, "$base-$index")
            index++
        }
        candidate.mkdirs()
        return BookLocation.Local(candidate)
    }

    /** 已有书籍所在目录：新记录存书籍目录，旧记录兼容本地文件路径。 */
    fun locationOf(book: Book): BookLocation? {
        val url = book.url
        if (url.isBlank() || url.startsWith("http://") || url.startsWith("https://")) return null
        if (url.startsWith("content://")) {
            val uri = Uri.parse(url)
            return BookLocation.Document(uri).takeIf { saf.exists(uri) && saf.isDirectory(uri) }
        }
        val file = File(url)
        if (!file.exists()) return null
        val dir = if (file.isDirectory) file else file.parentFile
        return dir?.takeIf { it.exists() }?.let(BookLocation::Local)
    }

    fun folderOf(book: Book): File? = (locationOf(book) as? BookLocation.Local)?.folder

    fun readerWorkDir(location: BookLocation): File = when (location) {
        is BookLocation.Local -> location.folder
        is BookLocation.Document -> File(readerCacheRoot, UUID.randomUUID().toString()).apply { mkdirs() }
    }

    fun writeBookFile(location: BookLocation, name: String, source: File): String = when (location) {
        is BookLocation.Local -> {
            val target = File(location.folder, name)
            target.parentFile?.mkdirs()
            source.copyTo(target, overwrite = true)
            target.absolutePath
        }

        is BookLocation.Document -> saf.copyFile(
            location.folderUri,
            name,
            SafDocuments.mimeForName(name),
            source,
        ).toString()
    }

    fun findFileRef(location: BookLocation, name: String): String? = when (location) {
        is BookLocation.Local -> File(location.folder, name).takeIf { it.exists() }?.absolutePath
        is BookLocation.Document -> saf.findChild(location.folderUri, name)?.toString()
    }

    fun coverRef(location: BookLocation): String? = findFileRef(location, "cover.png")

    fun displayName(location: BookLocation): String? = when (location) {
        is BookLocation.Local -> location.folder.name
        is BookLocation.Document -> saf.displayName(location.folderUri)
    }

    fun isCurrentRootAccessible(): Boolean {
        val tree = externalTreeUri ?: return true
        return runCatching { saf.isDirectory(saf.rootDocumentUri(tree)) }.getOrDefault(false)
    }

    fun listBookFolderNames(): List<String> {
        val tree = externalTreeUri
        if (tree != null) {
            val root = saf.rootDocumentUri(tree)
            val books = saf.findChild(root, "books") ?: return emptyList()
            return runCatching { saf.listChildren(books).filter { it.isDirectory }.map { it.name } }
                .getOrDefault(emptyList())
        }
        return booksRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.map { it.name }
            .orEmpty()
    }

    fun existsRef(ref: String?): Boolean {
        if (ref.isNullOrBlank()) return false
        return if (ref.startsWith("content://")) saf.exists(Uri.parse(ref)) else File(ref).exists()
    }

    fun deleteFolder(location: BookLocation) {
        when (location) {
            is BookLocation.Local -> runCatching { location.folder.deleteRecursively() }
            is BookLocation.Document -> saf.delete(location.folderUri)
        }
    }

    fun isBookInTree(book: Book, treeUri: Uri): Boolean {
        val location = locationOf(book) as? BookLocation.Document ?: return false
        return runCatching {
            DocumentsContract.getTreeDocumentId(location.folderUri) == DocumentsContract.getTreeDocumentId(treeUri)
        }.getOrDefault(false)
    }

    fun copyFolder(source: BookLocation, dest: BookLocation) {
        when {
            source is BookLocation.Local && dest is BookLocation.Local ->
                source.folder.copyRecursively(dest.folder, overwrite = true)

            source is BookLocation.Local && dest is BookLocation.Document ->
                saf.copyLocalTree(source.folder, dest.folderUri)

            source is BookLocation.Document && dest is BookLocation.Document ->
                saf.copyDocumentTree(source.folderUri, dest.folderUri)

            source is BookLocation.Document && dest is BookLocation.Local ->
                saf.copyDocumentTreeToLocal(source.folderUri, dest.folder)

            else -> error("不支持的存储迁移组合")
        }
    }

    fun writeMeta(
        book: Book,
        chapters: List<Chapter>,
        inBookDir: Boolean,
        annotations: List<AnnotationMeta> = emptyList(),
        bookmarks: List<BookmarkMeta> = emptyList(),
    ): String? {
        val meta = BookMeta(
            id = book.id,
            title = book.title,
            author = book.author,
            format = book.format.name,
            sourceUrl = book.url,
            updatedAt = System.currentTimeMillis(),
            progress = ProgressMeta(
                chapterIndex = book.lastChapterIndex,
                chapterTitle = chapters.getOrNull(book.lastChapterIndex)?.title,
                totalChapters = chapters.size,
                readChapters = chapters.count { it.read },
                lastReadAt = book.lastReadAt ?: 0,
                positionOffset = book.lastPositionOffset,
            ),
            annotations = annotations,
            bookmarks = bookmarks,
        )
        val json = SourceConfigs.json.encodeToString(meta)
        if (inBookDir) {
            val location = locationOf(book)
            if (location != null) return writeText(location, "meta.json", json)
        }
        // 远端 HTML 书没有本地书籍目录；即使开启「写在书籍目录」也回退到私有 meta 目录。
        val target = File(metaRoot, "${book.id}.json")
        return runCatching {
            target.parentFile?.mkdirs()
            target.writeText(json)
            target.absolutePath
        }.getOrNull()
    }

    fun readMeta(book: Book, inBookDir: Boolean): BookMeta? {
        val json = if (inBookDir) {
            val location = locationOf(book)
            val fromBookDir = when (location) {
                is BookLocation.Local -> File(location.folder, "meta.json").takeIf { it.exists() }?.readText()
                is BookLocation.Document -> saf.findChild(location.folderUri, "meta.json")
                    ?.let { target -> runCatching { saf.readBytes(target).toString(Charsets.UTF_8) }.getOrNull() }
                null -> null
            }
            fromBookDir ?: File(metaRoot, "${book.id}.json").takeIf { it.exists() }?.readText()
        } else {
            File(metaRoot, "${book.id}.json").takeIf { it.exists() }?.readText()
        } ?: return null
        return runCatching {
            SourceConfigs.json.decodeFromString<BookMeta>(json)
        }.getOrNull()
    }

    fun deleteMeta(book: Book, inBookDir: Boolean) {
        if (!inBookDir) {
            runCatching { File(metaRoot, "${book.id}.json").delete() }
            return
        }
        when (val location = locationOf(book)) {
            is BookLocation.Local -> runCatching { File(location.folder, "meta.json").delete() }
            is BookLocation.Document -> runCatching {
                saf.findChild(location.folderUri, "meta.json")?.let(saf::delete)
            }
            null -> runCatching { File(metaRoot, "${book.id}.json").delete() }
        }
    }

    /** 任意图片（jpg/png/webp…）转成 `cover.png`，最长边不超过 1200px。 */
    fun writeCover(location: BookLocation, input: InputStream): String? = runCatching {
        val bitmap = BitmapFactory.decodeStream(input) ?: return@runCatching null
        val scaled = scaleDown(bitmap, 1200)
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        when (location) {
            is BookLocation.Local -> {
                val target = File(location.folder, "cover.png")
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
                target.absolutePath
            }

            is BookLocation.Document ->
                saf.writeBytes(location.folderUri, "cover.png", "image/png", bytes).toString()
        }
    }.getOrNull()

    fun writeCoverForBook(book: Book, input: InputStream): String? {
        val location = locationOf(book) ?: createBookFolder(book.title)
        return writeCover(location, input)
    }

    /** 给 PDF 阅读器打开原文件：兼容旧的本地文件路径和新的 SAF 书籍目录。 */
    fun openBookDescriptor(book: Book): ParcelFileDescriptor {
        val location = locationOf(book) ?: throw IOException("找不到书籍文件")
        val extension = when (book.format) {
            BookFormat.EPUB -> "epub"
            BookFormat.PDF -> "pdf"
            BookFormat.TXT -> "txt"
            else -> book.format.name.lowercase()
        }
        when (location) {
            is BookLocation.Local -> {
                val direct = File(book.url).takeIf { it.isFile && it.exists() }
                val file = direct ?: File(location.folder, "book.$extension")
                if (!file.exists()) throw IOException("找不到书籍文件：${file.name}")
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            is BookLocation.Document -> {
                val fileUri = saf.findChild(location.folderUri, "book.$extension")
                    ?: throw IOException("找不到书籍文件：book.$extension")
                return context.contentResolver.openFileDescriptor(fileUri, "r")
                    ?: throw IOException("无法打开书籍文件")
            }
        }
    }

    private fun writeText(location: BookLocation, name: String, text: String): String? = runCatching {
        when (location) {
            is BookLocation.Local -> {
                val target = File(location.folder, name)
                target.parentFile?.mkdirs()
                target.writeText(text)
                target.absolutePath
            }

            is BookLocation.Document ->
                saf.writeBytes(location.folderUri, name, SafDocuments.mimeForName(name), text.toByteArray(Charsets.UTF_8))
                    .toString()
        }
    }.getOrNull()

    private fun scaleDown(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    internal fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim().take(60)

    companion object {
        private const val PREFS_NAME = "book_storage"
        private const val KEY_TREE_URI = "external_tree_uri"
        private const val KEY_TREE_LABEL = "external_tree_label"
    }
}
