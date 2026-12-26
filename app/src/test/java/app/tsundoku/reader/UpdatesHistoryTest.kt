package app.tsundoku.reader

import app.tsundoku.reader.data.prefs.UpdatesSnapshot
import app.tsundoku.reader.data.repo.UpdatesRepository
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdatesHistoryTest {

    @Test
    fun snapshotRoundTripsThroughJson() {
        val snapshot = UpdatesSnapshot(
            scannedAt = 123456L,
            results = listOf(
                UpdatesRepository.UpdateResult(
                    bookId = 7,
                    title = "测试书",
                    newChapters = 2,
                    firstNewIndex = 10,
                    latestChapter = "第十二章",
                    error = null,
                ),
                UpdatesRepository.UpdateResult(8, "失败书", 0, -1, null, "HTTP 403"),
            ),
        )
        val raw = SourceConfigs.json.encodeToString(snapshot)
        val restored = SourceConfigs.json.decodeFromString<UpdatesSnapshot>(raw)
        assertEquals(snapshot, restored)
    }
}
