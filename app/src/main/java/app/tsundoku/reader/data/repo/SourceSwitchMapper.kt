package app.tsundoku.reader.data.repo

import app.tsundoku.reader.data.local.ChapterEntity
import app.tsundoku.reader.domain.model.ChapterItem
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 换源时重建目录并映射旧章节：
 * 1. 优先按章节标题精确匹配；
 * 2. 标题对不上时按原阅读比例映射，避免进度/批注直接丢失。
 */
object SourceSwitchMapper {

    data class Result(
        val chapters: List<ChapterEntity>,
        val indexMap: Map<Int, Int>,
        val progressIndex: Int,
        val matchedByTitle: Int,
        val oldSize: Int,
        val newSize: Int,
    ) {
        fun mapIndex(oldIndex: Int): Int =
            if (oldIndex < 0) -1 else indexMap[oldIndex] ?: fallbackIndex(oldIndex, oldSize, newSize)
    }

    fun build(
        bookId: Long,
        oldChapters: List<ChapterEntity>,
        remote: List<ChapterItem>,
        oldProgressIndex: Int,
        now: Long = System.currentTimeMillis(),
    ): Result {
        if (remote.isEmpty()) {
            return Result(
                chapters = emptyList(),
                indexMap = emptyMap(),
                progressIndex = oldProgressIndex.coerceAtLeast(0),
                matchedByTitle = 0,
                oldSize = oldChapters.size,
                newSize = 0,
            )
        }

        val newTitles = remote.map { normalizeTitle(it.title) }
        val byTitle = newTitles.withIndex()
            .filter { it.value.isNotEmpty() }
            .groupBy({ it.value }, { it.index })

        val exactMap = mutableMapOf<Int, Int>()
        oldChapters.forEachIndexed { oldIndex, chapter ->
            val candidates = byTitle[normalizeTitle(chapter.title)].orEmpty()
            if (candidates.isNotEmpty()) {
                exactMap[oldIndex] = candidates.minByOrNull { abs(it - oldIndex) } ?: candidates.first()
            }
        }

        val indexMap = oldChapters.indices.associateWith { oldIndex ->
            exactMap[oldIndex] ?: fallbackIndex(oldIndex, oldChapters.size, remote.size)
        }
        val progressIndex = exactMap[oldProgressIndex]
            ?: fallbackIndex(oldProgressIndex.coerceAtLeast(0), oldChapters.size, remote.size)

        val readByNewIndex = mutableMapOf<Int, Boolean>()
        exactMap.forEach { (oldIndex, newIndex) ->
            readByNewIndex[newIndex] = readByNewIndex[newIndex] == true || oldChapters[oldIndex].read
        }
        val chapters = remote.mapIndexed { index, item ->
            ChapterEntity(
                id = 0,
                bookId = bookId,
                idx = index,
                title = item.title,
                url = item.url,
                content = null,
                read = readByNewIndex[index] ?: false,
                updatedAt = now,
            )
        }
        return Result(
            chapters = chapters,
            indexMap = indexMap,
            progressIndex = progressIndex,
            matchedByTitle = exactMap.size,
            oldSize = oldChapters.size,
            newSize = remote.size,
        )
    }

    private fun fallbackIndex(oldIndex: Int, oldSize: Int, newSize: Int): Int {
        if (newSize <= 0) return 0
        if (oldSize <= 1 || newSize == 1) {
            return if (oldSize <= 1) 0 else (if (oldIndex > 0) newSize - 1 else 0)
        }
        val clamped = oldIndex.coerceIn(0, oldSize - 1)
        val ratio = clamped.toDouble() / (oldSize - 1).toDouble()
        return (ratio * (newSize - 1)).roundToInt().coerceIn(0, newSize - 1)
    }

    private fun normalizeTitle(title: String): String =
        title.trim().lowercase().replace(TITLE_NOISE, "")

    private val TITLE_NOISE = Regex("""[\s\u3000·•:：,，.。!！?？\-—_()（）\[\]【】「」『』《》<>/+\\|"'“”‘’]+""")
}
