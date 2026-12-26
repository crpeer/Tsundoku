package app.tsundoku.reader

import app.tsundoku.reader.data.backup.BackupAnnotation
import app.tsundoku.reader.data.backup.BackupBook
import app.tsundoku.reader.data.backup.BackupBookmark
import app.tsundoku.reader.data.backup.BackupChapter
import app.tsundoku.reader.data.backup.BackupCodec
import app.tsundoku.reader.data.backup.BackupManifest
import app.tsundoku.reader.data.backup.BackupPayload
import app.tsundoku.reader.data.backup.BackupSource
import app.tsundoku.reader.data.prefs.ReaderLayout
import app.tsundoku.reader.data.prefs.ReaderSettings
import app.tsundoku.reader.data.prefs.ReaderTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupCodecTest {

    private val samplePayload = BackupPayload(
        sources = listOf(
            BackupSource(
                backupId = 7,
                name = "示例源",
                type = "WEB",
                lang = "zh",
                enabled = true,
                config = "{\"name\":\"示例源\"}",
                iconUrl = null,
                addedAt = 100L,
            ),
        ),
        books = listOf(
            BackupBook(
                backupId = 3,
                sourceBackupId = 7,
                title = "测试书",
                author = "作者",
                coverPath = null,
                coverUrl = "https://example.com/cover.png",
                url = "https://example.com/book/3",
                description = "简介",
                format = "HTML",
                inLibrary = true,
                lastReadAt = 200L,
                lastChapterIndex = 1,
                lastPositionOffset = 4,
                pageCount = 0,
                updatedAt = 300L,
                chapters = listOf(
                    BackupChapter(0, "第一章", "https://example.com/1", "<p>一</p>", true, 310L),
                    BackupChapter(1, "第二章", "https://example.com/2", "<p>二</p>", false, 320L),
                ),
                annotations = listOf(
                    BackupAnnotation(
                        id = "a1",
                        chapterIndex = 1,
                        chapterTitle = "第二章",
                        startPath = "0/1",
                        startOffset = 2,
                        endPath = "0/1",
                        endOffset = 4,
                        text = "正文",
                        color = 1,
                        note = "笔记",
                        createdAt = 330L,
                        updatedAt = 331L,
                    ),
                ),
                bookmarks = listOf(
                    BackupBookmark(
                        id = "b1",
                        chapterIndex = 1,
                        chapterTitle = "第二章",
                        offset = 2,
                        ratio = 0.5f,
                        excerpt = "摘录",
                        note = null,
                        createdAt = 340L,
                    ),
                ),
            ),
        ),
        settings = ReaderSettings(
            fontSize = 23,
            theme = ReaderTheme.GREEN,
            layout = ReaderLayout.SCROLL,
            metadataInBookDir = false,
        ),
        bookSettings = mapOf(3L to ReaderSettings(fontSize = 30, theme = ReaderTheme.DARK)),
    )

    @Test
    fun encodeDecodeRoundTripKeepsAllDataAndVerifiesCounts() {
        val bytes = BackupCodec.encode(samplePayload, createdAt = 1_000L, appVersion = "test-version")
        val decoded = BackupCodec.decode(bytes)
        assertEquals(BackupManifest.FORMAT, decoded.manifest.format)
        assertEquals(1_000L, decoded.manifest.createdAt)
        assertEquals("test-version", decoded.manifest.appVersion)
        assertEquals(1, decoded.manifest.sourceCount)
        assertEquals(1, decoded.manifest.bookCount)
        assertEquals(2, decoded.manifest.chapterCount)
        assertEquals(1, decoded.manifest.annotationCount)
        assertEquals(1, decoded.manifest.bookmarkCount)
        assertEquals(samplePayload, decoded.payload)
    }

    @Test
    fun corruptBackupIsRejected() {
        val bytes = BackupCodec.encode(samplePayload, createdAt = 1_000L, appVersion = "test")
        val corrupted = bytes.copyOf()
        corrupted[corrupted.lastIndex / 2] = (corrupted[corrupted.lastIndex / 2].toInt() xor 0xff).toByte()
        try {
            BackupCodec.decode(corrupted)
            fail("expected invalid backup")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("备份") || error.message.orEmpty().contains("ZIP"))
        }
    }

    @Test
    fun futureBackupVersionIsRejectedWithClearError() {
        val json = Json { encodeDefaults = true }
        val manifest = BackupManifest(
            version = BackupManifest.CURRENT_VERSION + 1,
            createdAt = 1L,
            appVersion = "future",
            dataSha256 = "00",
            sourceCount = 0,
            bookCount = 0,
            chapterCount = 0,
            annotationCount = 0,
            bookmarkCount = 0,
        )
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(json.encodeToString(manifest).toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("data.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        try {
            BackupCodec.decode(output.toByteArray())
            fail("expected version rejection")
        } catch (error: IllegalArgumentException) {
            assertNotNull(error.message)
            assertTrue(error.message.orEmpty().contains("升级"))
        }
    }
}
