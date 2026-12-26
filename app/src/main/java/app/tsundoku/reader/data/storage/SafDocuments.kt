package app.tsundoku.reader.data.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** SAF 目录树里的一个直接子项。 */
internal data class SafChild(
    val name: String,
    val uri: Uri,
    val isDirectory: Boolean,
)

/**
 * 只依赖系统 [DocumentsContract] 的轻量 SAF 封装，不引入额外依赖。
 *
 * 传入的目录 URI 必须是 `content://<authority>/tree/<root>/document/<doc>` 形式，
 * 这样后续所有子文档 URI 都带同一棵树的授权前缀。
 */
internal class SafDocuments(private val resolver: ContentResolver) {

    fun rootDocumentUri(treeUri: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))

    fun exists(uri: Uri): Boolean = runCatching {
        resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() }
            ?: false
    }.getOrDefault(false)

    fun isDirectory(uri: Uri): Boolean = runCatching {
        resolver.query(uri, arrayOf(Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == Document.MIME_TYPE_DIR
        } ?: false
    }.getOrDefault(false)

    fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    fun findChild(parentUri: Uri, name: String): Uri? = listChildren(parentUri).firstOrNull { it.name == name }?.uri

    fun listChildren(parentUri: Uri): List<SafChild> {
        val parentId = DocumentsContract.getDocumentId(parentUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parentUri, parentId)
        val projection = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
        )
        val result = ArrayList<SafChild>()
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val childId = cursor.getString(idColumn)
                val childUri = DocumentsContract.buildDocumentUriUsingTree(parentUri, childId)
                result += SafChild(
                    name = cursor.getString(nameColumn) ?: continue,
                    uri = childUri,
                    isDirectory = cursor.getString(mimeColumn) == Document.MIME_TYPE_DIR,
                )
            }
        } ?: throw IOException("无法读取存储目录（权限可能已失效，请重新选择文件夹）")
        return result
    }

    fun createDirectory(parentUri: Uri, name: String): Uri =
        DocumentsContract.createDocument(resolver, parentUri, Document.MIME_TYPE_DIR, name)
            ?: throw IOException("无法创建文件夹：$name")

    fun ensureDirectory(parentUri: Uri, name: String): Uri {
        val existing = findChild(parentUri, name)
        if (existing != null) {
            if (!isDirectory(existing)) throw IOException("$name 已存在且不是文件夹")
            return existing
        }
        return createDirectory(parentUri, name)
    }

    fun writeBytes(parentUri: Uri, name: String, mime: String, bytes: ByteArray): Uri =
        write(parentUri, name, mime) { output -> output.write(bytes) }

    fun copyFile(parentUri: Uri, name: String, mime: String, source: File): Uri =
        source.inputStream().use { input -> write(parentUri, name, mime) { output -> input.copyTo(output) } }

    fun copyStream(parentUri: Uri, name: String, mime: String, input: InputStream): Uri =
        write(parentUri, name, mime) { output -> input.copyTo(output) }

    fun readBytes(uri: Uri): ByteArray =
        resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("无法读取文件")

    fun delete(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }

    fun copyDocumentTree(sourceDirUri: Uri, destDirUri: Uri) {
        for (child in listChildren(sourceDirUri)) {
            if (child.isDirectory) {
                val targetDir = findChild(destDirUri, child.name) ?: createDirectory(destDirUri, child.name)
                copyDocumentTree(child.uri, targetDir)
            } else {
                val mime = mimeForName(child.name)
                resolver.openInputStream(child.uri)?.use { input ->
                    copyStream(destDirUri, child.name, mime, input)
                } ?: throw IOException("无法读取文件：${child.name}")
            }
        }
    }

    fun copyLocalTree(sourceDir: File, destDirUri: Uri) {
        val children = sourceDir.listFiles() ?: throw IOException("无法读取文件夹：${sourceDir.name}")
        for (child in children) {
            if (child.isDirectory) {
                val targetDir = findChild(destDirUri, child.name) ?: createDirectory(destDirUri, child.name)
                copyLocalTree(child, targetDir)
            } else {
                copyFile(destDirUri, child.name, mimeForName(child.name), child)
            }
        }
    }

    fun copyDocumentTreeToLocal(sourceDirUri: Uri, destDir: File) {
        destDir.mkdirs()
        for (child in listChildren(sourceDirUri)) {
            val target = File(destDir, child.name)
            if (child.isDirectory) {
                copyDocumentTreeToLocal(child.uri, target)
            } else {
                resolver.openInputStream(child.uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IOException("无法读取文件：${child.name}")
            }
        }
    }

    private fun write(parentUri: Uri, name: String, mime: String, writer: (OutputStream) -> Unit): Uri {
        val existing = findChild(parentUri, name)
        if (existing != null && isDirectory(existing)) throw IOException("$name 是文件夹，不能覆盖为文件")
        val target = existing ?: DocumentsContract.createDocument(resolver, parentUri, mime, name)
            ?: throw IOException("无法创建文件：$name")
        try {
            val output = runCatching { resolver.openOutputStream(target, "wt") }.getOrNull()
                ?: resolver.openOutputStream(target, "w")
                ?: throw IOException("无法写入文件：$name")
            output.use(writer)
        } catch (error: Throwable) {
            if (existing == null) delete(target)
            throw error
        }
        return target
    }

    companion object {
        fun mimeForName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "json" -> "application/json"
            "epub" -> "application/epub+zip"
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "html", "htm", "xhtml" -> "text/html"
            "css" -> "text/css"
            "js" -> "text/javascript"
            else -> "application/octet-stream"
        }
    }
}
