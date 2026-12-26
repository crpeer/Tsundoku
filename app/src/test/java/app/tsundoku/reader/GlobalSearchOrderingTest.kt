package app.tsundoku.reader

import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.SearchItem
import app.tsundoku.reader.domain.model.SourceType
import app.tsundoku.reader.ui.search.GlobalSearchViewModel
import app.tsundoku.reader.ui.search.prioritizeSearchResults
import org.junit.Assert.assertEquals
import org.junit.Test

class GlobalSearchOrderingTest {

    @Test
    fun sourcesWithResultsAreMovedToTopAndTiesKeepOrder() {
        val first = source(1, "空一")
        val second = source(2, "有结果")
        val third = source(3, "空二")
        val fourth = source(4, "也有结果")
        val results = listOf(
            GlobalSearchViewModel.SourceResult(first),
            GlobalSearchViewModel.SourceResult(second, listOf(SearchItem("书", "/b", null, null))),
            GlobalSearchViewModel.SourceResult(third),
            GlobalSearchViewModel.SourceResult(fourth, listOf(SearchItem("书2", "/c", null, null))),
        )
        assertEquals(listOf(2L, 4L, 1L, 3L), prioritizeSearchResults(results).map { it.source.id })
    }

    private fun source(id: Long, name: String) = BookSourceInfo(
        id = id,
        name = name,
        type = SourceType.WEB,
        lang = "zh",
        enabled = true,
        config = "{}",
        iconUrl = null,
        addedAt = id,
    )
}
