package app.tsundoku.reader.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.tsundoku.reader.domain.model.SourceConfigs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

@Serializable
enum class ReaderTheme(val label: String, val bg: String, val fg: String) {
    SYSTEM("跟随系统", "#FFFFFF", "#1B1B1B"),
    PAPER("纸质", "#F5EFE1", "#2B2118"),
    LIGHT("白纸", "#FFFFFF", "#1B1B1B"),
    GREEN("护眼", "#CCE8CF", "#1F2B22"),
    DARK("夜间", "#14161A", "#C9CDD4"),
    ;

    /** SYSTEM resolves against the platform dark-mode flag; others are fixed. */
    fun resolved(systemDark: Boolean): ReaderTheme =
        if (this == SYSTEM) (if (systemDark) DARK else LIGHT) else this
}

@Serializable
enum class ReaderFontFamily(val label: String, val css: String) {
    DEFAULT("默认", "inherit"),
    SERIF("宋体", "\"Noto Serif CJK SC\", \"Source Han Serif SC\", \"Songti SC\", serif"),
    SANS("黑体", "\"Noto Sans CJK SC\", \"Source Han Sans SC\", sans-serif"),
    KAI("楷体", "\"Kaiti SC\", \"KaiTi\", \"STKaiti\", serif"),
    MONO("等宽", "\"Noto Sans Mono CJK SC\", monospace"),
}

@Serializable
enum class ReaderFontWeight(val label: String, val css: Int) {
    NORMAL("常规", 400),
    MEDIUM("中等", 500),
    BOLD("加粗", 700),
}

@Serializable
enum class ReaderWritingMode(val label: String, val css: String) {
    HORIZONTAL("横排", "horizontal-tb"),
    VERTICAL("竖排", "vertical-rl"),
}

/** 阅读模式：整章滚动，或左右翻页（Mihon 式的 pager 手感）。 */
@Serializable
enum class ReaderLayout(val label: String) {
    SCROLL("滚动"),
    PAGED("翻页"),
}

/** 翻页动画：无 / 滑动 / 覆盖 / 淡入（仿真翻页成本高，暂不提供）。 */
@Serializable
enum class ReaderPageAnim(val label: String) {
    NONE("无"),
    SLIDE("滑动"),
    COVER("覆盖"),
    FADE("淡入"),
}

/** 点击区域布局，参考 Mihon 的 NavigationMode。 */
@Serializable
enum class ReaderTapZone(val label: String, val key: String) {
    DEFAULT("三栏", "default"),
    L_SHAPED("L 形", "lshape"),
    KINDLE("Kindle 式", "kindle"),
    EDGE("边缘", "edge"),
    RIGHT_LEFT("左右两栏", "rightleft"),
    DISABLED("禁用", "disabled"),
}

@Serializable
data class ReaderSettings(
    val fontSize: Int = 19,
    val theme: ReaderTheme = ReaderTheme.SYSTEM,
    val fontFamily: ReaderFontFamily = ReaderFontFamily.DEFAULT,
    val fontWeight: ReaderFontWeight = ReaderFontWeight.NORMAL,
    val lineHeight: Float = 1.85f,
    val paragraphSpacing: Float = 0.85f,
    val textIndent: Float = 2f,
    val horizontalPadding: Int = 20,
    val writingMode: ReaderWritingMode = ReaderWritingMode.HORIZONTAL,
    val layout: ReaderLayout = ReaderLayout.PAGED,
    val letterSpacing: Float = 0f,
    val wordSpacing: Float = 0f,
    val justify: Boolean = false,
    val pageAnim: ReaderPageAnim = ReaderPageAnim.NONE,
    val tapZone: ReaderTapZone = ReaderTapZone.DEFAULT,
    val volumeKeys: Boolean = false,
    val highlightOpacity: Float = 0.35f,
    /** true = meta.json 写进书籍目录；false = 写到 files/meta/<id>.json。 */
    val metadataInBookDir: Boolean = true,
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {

    private val fontSizeKey = intPreferencesKey("reader_font_size")
    private val themeKey = stringPreferencesKey("reader_theme")
    private val fontFamilyKey = stringPreferencesKey("reader_font_family")
    private val fontWeightKey = stringPreferencesKey("reader_font_weight")
    private val lineHeightKey = floatPreferencesKey("reader_line_height")
    private val paragraphSpacingKey = floatPreferencesKey("reader_paragraph_spacing")
    private val textIndentKey = floatPreferencesKey("reader_text_indent")
    private val paddingKey = intPreferencesKey("reader_horizontal_padding")
    private val writingModeKey = stringPreferencesKey("reader_writing_mode")
    private val metaInBookDirKey = booleanPreferencesKey("metadata_in_book_dir")
    private val layoutKey = stringPreferencesKey("reader_layout")
    private val letterSpacingKey = floatPreferencesKey("reader_letter_spacing")
    private val wordSpacingKey = floatPreferencesKey("reader_word_spacing")
    private val justifyKey = booleanPreferencesKey("reader_justify")
    private val pageAnimKey = stringPreferencesKey("reader_page_anim")
    private val tapZoneKey = stringPreferencesKey("reader_tap_zone")
    private val volumeKeysKey = booleanPreferencesKey("reader_volume_keys")
    private val highlightOpacityKey = floatPreferencesKey("reader_highlight_opacity")

    val readerSettings: Flow<ReaderSettings> = context.settingsDataStore.data.map { prefs ->
        ReaderSettings(
            fontSize = prefs[fontSizeKey] ?: 19,
            theme = enumOf(prefs[themeKey], ReaderTheme.SYSTEM),
            fontFamily = enumOf(prefs[fontFamilyKey], ReaderFontFamily.DEFAULT),
            fontWeight = enumOf(prefs[fontWeightKey], ReaderFontWeight.NORMAL),
            lineHeight = prefs[lineHeightKey] ?: 1.85f,
            paragraphSpacing = prefs[paragraphSpacingKey] ?: 0.85f,
            textIndent = prefs[textIndentKey] ?: 2f,
            horizontalPadding = prefs[paddingKey] ?: 20,
            writingMode = enumOf(prefs[writingModeKey], ReaderWritingMode.HORIZONTAL),
            metadataInBookDir = prefs[metaInBookDirKey] ?: true,
            layout = enumOf(prefs[layoutKey], ReaderLayout.PAGED),
            letterSpacing = prefs[letterSpacingKey] ?: 0f,
            wordSpacing = prefs[wordSpacingKey] ?: 0f,
            justify = prefs[justifyKey] ?: false,
            pageAnim = enumOf(prefs[pageAnimKey], ReaderPageAnim.NONE),
            tapZone = enumOf(prefs[tapZoneKey], ReaderTapZone.DEFAULT),
            volumeKeys = prefs[volumeKeysKey] ?: false,
            highlightOpacity = prefs[highlightOpacityKey] ?: 0.35f,
        )
    }

    private inline fun <reified T : Enum<T>> enumOf(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    suspend fun setFontSize(size: Int) {
        context.settingsDataStore.edit { it[fontSizeKey] = size.coerceIn(13, 34) }
    }

    suspend fun setTheme(theme: ReaderTheme) {
        context.settingsDataStore.edit { it[themeKey] = theme.name }
    }

    suspend fun setFontFamily(family: ReaderFontFamily) {
        context.settingsDataStore.edit { it[fontFamilyKey] = family.name }
    }

    suspend fun setFontWeight(weight: ReaderFontWeight) {
        context.settingsDataStore.edit { it[fontWeightKey] = weight.name }
    }

    suspend fun setLineHeight(value: Float) {
        context.settingsDataStore.edit { it[lineHeightKey] = value.coerceIn(1.2f, 2.6f) }
    }

    suspend fun setParagraphSpacing(value: Float) {
        context.settingsDataStore.edit { it[paragraphSpacingKey] = value.coerceIn(0f, 2f) }
    }

    suspend fun setTextIndent(value: Float) {
        context.settingsDataStore.edit { it[textIndentKey] = value.coerceIn(0f, 3f) }
    }

    suspend fun setHorizontalPadding(value: Int) {
        context.settingsDataStore.edit { it[paddingKey] = value.coerceIn(12, 40) }
    }

    suspend fun setWritingMode(mode: ReaderWritingMode) {
        context.settingsDataStore.edit { it[writingModeKey] = mode.name }
    }

    suspend fun metadataInBookDir(): Boolean =
        context.settingsDataStore.data.map { it[metaInBookDirKey] ?: true }.first()

    suspend fun setMetadataInBookDir(value: Boolean) {
        context.settingsDataStore.edit { it[metaInBookDirKey] = value }
    }

    suspend fun setLayout(layout: ReaderLayout) {
        context.settingsDataStore.edit { it[layoutKey] = layout.name }
    }

    suspend fun setLetterSpacing(value: Float) {
        context.settingsDataStore.edit { it[letterSpacingKey] = value.coerceIn(0f, 0.3f) }
    }

    suspend fun setWordSpacing(value: Float) {
        context.settingsDataStore.edit { it[wordSpacingKey] = value.coerceIn(0f, 0.5f) }
    }

    suspend fun setJustify(value: Boolean) {
        context.settingsDataStore.edit { it[justifyKey] = value }
    }

    suspend fun setPageAnim(anim: ReaderPageAnim) {
        context.settingsDataStore.edit { it[pageAnimKey] = anim.name }
    }

    suspend fun setTapZone(zone: ReaderTapZone) {
        context.settingsDataStore.edit { it[tapZoneKey] = zone.name }
    }

    suspend fun setVolumeKeys(value: Boolean) {
        context.settingsDataStore.edit { it[volumeKeysKey] = value }
    }

    suspend fun setHighlightOpacity(value: Float) {
        context.settingsDataStore.edit { it[highlightOpacityKey] = value.coerceIn(0.1f, 0.8f) }
    }

    /** 恢复备份时整体替换阅读设置，保持与导出时的字段一一对应。 */
    suspend fun replaceReaderSettings(value: ReaderSettings) {
        context.settingsDataStore.edit { prefs ->
            prefs[fontSizeKey] = value.fontSize.coerceIn(13, 34)
            prefs[themeKey] = value.theme.name
            prefs[fontFamilyKey] = value.fontFamily.name
            prefs[fontWeightKey] = value.fontWeight.name
            prefs[lineHeightKey] = value.lineHeight.coerceIn(1.2f, 2.6f)
            prefs[paragraphSpacingKey] = value.paragraphSpacing.coerceIn(0f, 2f)
            prefs[textIndentKey] = value.textIndent.coerceIn(0f, 3f)
            prefs[paddingKey] = value.horizontalPadding.coerceIn(12, 40)
            prefs[writingModeKey] = value.writingMode.name
            prefs[metaInBookDirKey] = value.metadataInBookDir
            prefs[layoutKey] = value.layout.name
            prefs[letterSpacingKey] = value.letterSpacing.coerceIn(0f, 0.3f)
            prefs[wordSpacingKey] = value.wordSpacing.coerceIn(0f, 0.5f)
            prefs[justifyKey] = value.justify
            prefs[pageAnimKey] = value.pageAnim.name
            prefs[tapZoneKey] = value.tapZone.name
            prefs[volumeKeysKey] = value.volumeKeys
            prefs[highlightOpacityKey] = value.highlightOpacity.coerceIn(0.1f, 0.8f)
        }
    }

    // ---------- 每本书独立覆盖 ----------

    fun bookReaderSettings(bookId: Long): Flow<ReaderSettings?> =
        context.settingsDataStore.data.map { prefs ->
            prefs[bookReaderSettingsKey(bookId)]?.let { raw ->
                runCatching { SourceConfigs.json.decodeFromString<ReaderSettings>(raw) }.getOrNull()
            }
        }

    suspend fun setBookReaderSettings(bookId: Long, value: ReaderSettings) {
        context.settingsDataStore.edit { prefs ->
            prefs[bookReaderSettingsKey(bookId)] = SourceConfigs.json.encodeToString(value)
        }
    }

    suspend fun clearBookReaderSettings(bookId: Long) {
        context.settingsDataStore.edit { prefs ->
            prefs.remove(bookReaderSettingsKey(bookId))
        }
    }

    suspend fun allBookReaderSettings(): Map<Long, ReaderSettings> {
        val prefs = context.settingsDataStore.data.first()
        return prefs.asMap().mapNotNull { (key, value) ->
            if (!key.name.startsWith(BOOK_SETTINGS_PREFIX)) return@mapNotNull null
            val id = key.name.removePrefix(BOOK_SETTINGS_PREFIX).toLongOrNull() ?: return@mapNotNull null
            val raw = value as? String ?: return@mapNotNull null
            val settings = runCatching { SourceConfigs.json.decodeFromString<ReaderSettings>(raw) }.getOrNull()
                ?: return@mapNotNull null
            id to settings
        }.toMap()
    }

    suspend fun replaceBookReaderSettings(
        restoredBookIds: Set<Long>,
        values: Map<Long, ReaderSettings>,
    ) {
        // Only books included in this restore are reconciled. A restored book
        // absent from the backup used global settings, so remove its old override;
        // books not restored at all keep their local overrides untouched.
        context.settingsDataStore.edit { prefs ->
            restoredBookIds.forEach { bookId ->
                val key = bookReaderSettingsKey(bookId)
                val value = values[bookId]
                if (value == null) prefs.remove(key)
                else prefs[key] = SourceConfigs.json.encodeToString(value)
            }
        }
    }

    private fun bookReaderSettingsKey(bookId: Long) =
        stringPreferencesKey("$BOOK_SETTINGS_PREFIX$bookId")

    private companion object {
        const val BOOK_SETTINGS_PREFIX = "reader_book_settings_"
    }
}
