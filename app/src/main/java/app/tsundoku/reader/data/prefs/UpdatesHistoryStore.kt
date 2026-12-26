package app.tsundoku.reader.data.prefs

import android.content.Context
import app.tsundoku.reader.data.repo.UpdatesRepository
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

@Serializable
data class UpdatesSnapshot(
    val results: List<UpdatesRepository.UpdateResult> = emptyList(),
    val scannedAt: Long = 0,
)

/** 最近一次追更扫描结果；退出应用后仍然保留。 */
class UpdatesHistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): UpdatesSnapshot? {
        val raw = prefs.getString(KEY_SNAPSHOT, null)?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { SourceConfigs.json.decodeFromString<UpdatesSnapshot>(raw) }.getOrNull()
    }

    fun save(snapshot: UpdatesSnapshot) {
        prefs.edit()
            .putString(KEY_SNAPSHOT, SourceConfigs.json.encodeToString(snapshot))
            .apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_SNAPSHOT).apply()
    }

    private companion object {
        const val PREFS_NAME = "updates_history"
        const val KEY_SNAPSHOT = "last_snapshot"
    }
}
