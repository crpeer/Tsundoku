package app.tsundoku.reader

import app.tsundoku.reader.data.storage.StoragePathFormatter
import org.junit.Assert.assertEquals
import org.junit.Test

class StoragePathFormatterTest {

    @Test
    fun formatsPrimarySafTreeAsInternalStoragePath() {
        assertEquals(
            "/storage/emulated/0/Tsundoku/books",
            StoragePathFormatter.treeBooksPath("primary:Tsundoku", "Tsundoku"),
        )
        assertEquals(
            "/storage/emulated/0/books",
            StoragePathFormatter.treeBooksPath("primary:", "内部存储"),
        )
    }

    @Test
    fun formatsRemovableVolumeAndFallbackProvider() {
        assertEquals(
            "/storage/1234-5678/Books/books",
            StoragePathFormatter.treeBooksPath("1234-5678:Books", "Books"),
        )
        val fallback = StoragePathFormatter.treeBooksPath("msd:42", "下载")
        assertEquals("下载/books（msd:42）", fallback)
    }
}
