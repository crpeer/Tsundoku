package app.tsundoku.reader.data.storage

import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

/** 把当前书籍根目录转成用户可读的实际路径。 */
object StoragePathFormatter {

    fun privateBooksPath(filesDir: File): String = File(filesDir, "books").absolutePath

    fun treeBooksPath(treeUri: Uri, displayName: String?): String {
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        return treeBooksPath(treeId, displayName)
    }

    fun treeBooksPath(treeId: String, displayName: String?): String {
        if (treeId.isBlank()) return listOfNotNull(displayName?.takeIf { it.isNotBlank() }, "books").joinToString("/")

        val volume = treeId.substringBefore(':', missingDelimiterValue = "").trim()
        val relative = treeId.substringAfter(':', missingDelimiterValue = "").trim('/')
        val volumeRoot = when {
            volume.equals("primary", ignoreCase = true) -> "/storage/emulated/0"
            VOLUME_ID.matches(volume) -> "/storage/$volume"
            else -> null
        }
        if (volumeRoot != null) {
            return listOf(volumeRoot, relative, "books")
                .filter { it.isNotBlank() }
                .joinToString("/")
                .replace("//", "/")
        }

        val label = displayName?.takeIf { it.isNotBlank() } ?: treeId
        return "$label/books（$treeId）"
    }

    private val VOLUME_ID = Regex("""^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$""")
}
