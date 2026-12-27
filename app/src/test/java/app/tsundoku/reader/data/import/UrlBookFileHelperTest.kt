package app.tsundoku.reader.data.import

import app.tsundoku.reader.data.net.DownloadMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UrlBookFileHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun contentDispositionStarDecodesUtf8AndKeepsPlusSign() {
        val file = tempFile("payload.bin", epubBytes())
        val metadata = DownloadMetadata(
            finalUrl = "https://cdn.example/download?id=1",
            contentType = "application/epub+zip",
            contentDisposition = "attachment; filename*=UTF-8'zh-CN'%E4%B9%A6+1.epub",
        )

        assertEquals("书+1.epub", UrlBookFileHelper.resolveFileName(file, metadata, "https://example.com/get"))
    }

    @Test
    fun quotedContentDispositionAndRedirectFilenameAreUsed() {
        val text = tempFile("text.bin", "第一章 正文".toByteArray())
        val quoted = DownloadMetadata(
            finalUrl = "https://cdn.example/ignored.pdf",
            contentType = "text/plain; charset=utf-8",
            contentDisposition = "attachment; filename=\"My+Book.txt\"",
        )
        assertEquals(
            "My+Book.txt",
            UrlBookFileHelper.resolveFileName(text, quoted, "https://example.com/start"),
        )

        val pdf = tempFile("redirect.pdf", pdfBytes())
        val redirect = DownloadMetadata(
            finalUrl = "https://cdn.example/files/%E6%96%87%E4%BB%B6.pdf",
            contentType = "application/octet-stream",
            contentDisposition = null,
        )
        assertEquals(
            "文件.pdf",
            UrlBookFileHelper.resolveFileName(pdf, redirect, "https://example.com/start"),
        )
    }

    @Test
    fun contentSniffingRecognizesPdfEpubAndTxt() {
        val pdf = tempFile("download.pdf", pdfBytes())
        assertEquals(
            "download.pdf",
            UrlBookFileHelper.resolveFileName(
                pdf,
                DownloadMetadata("https://cdn.example/download?id=1", "application/octet-stream", null),
                "https://example.com/get",
            ),
        )

        val epub = tempFile("download.epub", epubBytes())
        assertEquals(
            "download.epub",
            UrlBookFileHelper.resolveFileName(
                epub,
                DownloadMetadata("https://cdn.example/download", "application/octet-stream", null),
                "https://example.com/get",
            ),
        )

        val txt = tempFile("download.txt", "plain text".toByteArray())
        assertEquals(
            "download.txt",
            UrlBookFileHelper.resolveFileName(
                txt,
                DownloadMetadata("https://cdn.example/download", "text/plain", null),
                "https://example.com/get",
            ),
        )
    }

    @Test
    fun actualFileContentCorrectsWrongExtension() {
        val pdfNamedTxt = tempFile("wrong.txt", pdfBytes())
        val metadata = DownloadMetadata(
            finalUrl = "https://cdn.example/books/novel.txt",
            contentType = "text/plain",
            contentDisposition = null,
        )
        assertEquals(
            "novel.pdf",
            UrlBookFileHelper.resolveFileName(pdfNamedTxt, metadata, metadata.finalUrl),
        )
    }

    @Test
    fun htmlPagesAreRejectedByHeaderOrContent() {
        val htmlByHeader = tempFile("page.txt", "not really html".toByteArray())
        assertThrows(IOException::class.java) {
            UrlBookFileHelper.resolveFileName(
                htmlByHeader,
                DownloadMetadata("https://example.com/book", "text/html; charset=utf-8", null),
                "https://example.com/book",
            )
        }

        val htmlByBody = tempFile("page.bin", "  <!DOCTYPE html><html><body>hello</body></html>".toByteArray())
        assertThrows(IOException::class.java) {
            UrlBookFileHelper.resolveFileName(
                htmlByBody,
                DownloadMetadata("https://example.com/book.txt", "text/plain", null),
                "https://example.com/book",
            )
        }
    }

    @Test
    fun unsupportedImagesAndBinaryFilesAreRejected() {
        val image = tempFile("cover.txt", "plain-looking body".toByteArray())
        assertThrows(IOException::class.java) {
            UrlBookFileHelper.resolveFileName(
                image,
                DownloadMetadata("https://example.com/cover.txt", "image/png", null),
                "https://example.com/cover",
            )
        }

        val binary = tempFile("blob.bin", byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x00, 0x01, 0x02))
        assertThrows(IOException::class.java) {
            UrlBookFileHelper.resolveFileName(
                binary,
                DownloadMetadata("https://example.com/file", "application/octet-stream", null),
                "https://example.com/file",
            )
        }
    }

    @Test
    fun filenameIsSanitizedToBaseName() {
        val text = tempFile("payload", "plain text".toByteArray())
        val metadata = DownloadMetadata(
            finalUrl = "https://example.com/download",
            contentType = "text/plain",
            contentDisposition = "attachment; filename=\"../dir/evil\u0000name.txt\"",
        )
        assertEquals(
            "evil_name.txt",
            UrlBookFileHelper.resolveFileName(text, metadata, metadata.finalUrl),
        )
    }

    private fun tempFile(name: String, bytes: ByteArray): File =
        tempFolder.newFile(name).apply { writeBytes(bytes) }

    private fun pdfBytes(): ByteArray = "%PDF-1.7\n1 0 obj\n".toByteArray()

    private fun epubBytes(): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write("<container/>".toByteArray())
            zip.closeEntry()
        }
        return output.toByteArray()
    }
}
