package app.tsundoku.reader.data.backup

import app.tsundoku.reader.data.prefs.ReaderSettings
import kotlinx.serialization.Serializable

/**
 * Tsundoku 备份文件中的单个书籍条目。
 *
 * 用 backupId 表达备份内部的书籍/来源引用，恢复时再映射到目标数据库的真实 ID，
 * 这样导入到已有书库时不会因为自增 ID 冲突而误覆盖其它书。
 */
@Serializable
data class BackupBook(
    val backupId: Long,
    val sourceBackupId: Long,
    val title: String,
    val author: String?,
    val coverPath: String?,
    val coverUrl: String?,
    val url: String,
    val description: String?,
    val format: String,
    val inLibrary: Boolean,
    val lastReadAt: Long?,
    val lastChapterIndex: Int,
    val lastPositionOffset: Int,
    val pageCount: Int,
    val updatedAt: Long,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    val readingStatus: String = "UNREAD",
    val chapters: List<BackupChapter> = emptyList(),
    val annotations: List<BackupAnnotation> = emptyList(),
    val bookmarks: List<BackupBookmark> = emptyList(),
)

@Serializable
data class BackupChapter(
    val idx: Int,
    val title: String,
    val url: String,
    val content: String?,
    val read: Boolean,
    val updatedAt: Long,
)

@Serializable
data class BackupAnnotation(
    val id: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val startPath: String,
    val startOffset: Int,
    val endPath: String,
    val endOffset: Int,
    val text: String,
    val color: Int,
    val note: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BackupBookmark(
    val id: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val offset: Int,
    val ratio: Float,
    val excerpt: String?,
    val note: String?,
    val createdAt: Long,
)

@Serializable
data class BackupSource(
    val backupId: Long,
    val name: String,
    val type: String,
    val lang: String,
    val enabled: Boolean,
    val config: String,
    val iconUrl: String?,
    val addedAt: Long,
)

@Serializable
data class BackupPayload(
    val sources: List<BackupSource> = emptyList(),
    val books: List<BackupBook> = emptyList(),
    val settings: ReaderSettings? = null,
    val bookSettings: Map<Long, ReaderSettings> = emptyMap(),
)

@Serializable
data class BackupManifest(
    val format: String = FORMAT,
    val version: Int = CURRENT_VERSION,
    val createdAt: Long,
    val appVersion: String,
    val dataSha256: String,
    val sourceCount: Int,
    val bookCount: Int,
    val chapterCount: Int,
    val annotationCount: Int,
    val bookmarkCount: Int,
) {
    companion object {
        const val FORMAT = "tsundoku-backup"
        const val CURRENT_VERSION = 1
    }
}

data class DecodedBackup(
    val manifest: BackupManifest,
    val payload: BackupPayload,
)

data class BackupSummary(
    val sources: Int,
    val books: Int,
    val chapters: Int,
    val annotations: Int,
    val bookmarks: Int,
) {
    val text: String
        get() = "$books 本书、$sources 个来源、$annotations 条批注、$bookmarks 个书签"
}
