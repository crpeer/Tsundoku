package app.tsundoku.reader.ui.more

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.data.source.ParsedSourceFile
import app.tsundoku.reader.data.source.SourceFileParser
import app.tsundoku.reader.data.source.SourceIconResolver
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.OpdsConfig
import app.tsundoku.reader.domain.model.RssConfig
import app.tsundoku.reader.domain.model.SourceConfigs
import app.tsundoku.reader.domain.model.SourceType
import app.tsundoku.reader.domain.model.WebSourceConfig
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.IOException

private val WEB_TEMPLATE = """
{
  "name": "示例站点",
  "base_url": "https://example.com",
  "lang": "zh",
  "search": {
    "url": "/search?q={{query}}&page={{page}}",
    "item": ".book-item",
    "title": "h3 a@text",
    "link": "h3 a@href",
    "cover": "img@src",
    "author": ".author@text"
  },
  "browse": {
    "url": "/latest?page={{page}}",
    "item": ".book-item",
    "title": "h3 a@text",
    "link": "h3 a@href",
    "cover": "img@src"
  },
  "details": {
    "title": "h1@text",
    "author": ".author@text",
    "cover": ".cover img@src",
    "description": "#intro@text"
  },
  "chapters": {
    "item": "#list dd a",
    "title": "@text",
    "link": "@href",
    "reverse": true
  },
  "content": {
    "selector": "#content",
    "remove": ["script", "style", ".ads"]
  }
}
""".trimIndent()

class AddSourceViewModel(private val container: AppContainer) : ViewModel() {

    data class State(
        val type: SourceType = SourceType.WEB,
        val name: String = "",
        val url: String = "",
        val searchUrl: String = "",
        val lang: String = "zh",
        val config: String = "",
        val saving: Boolean = false,
        val importingFile: Boolean = false,
        val showManual: Boolean = false,
        val message: String? = null,
        val error: String? = null,
        val done: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun setType(type: SourceType) {
        _state.update { current -> current.copy(type = type) }
    }

    fun setName(value: String) = _state.update { it.copy(name = value) }

    fun setUrl(value: String) = _state.update { it.copy(url = value) }

    fun setSearchUrl(value: String) = _state.update { it.copy(searchUrl = value) }

    fun setLang(value: String) = _state.update { it.copy(lang = value) }

    fun setConfig(value: String) = _state.update { it.copy(config = value) }

    fun setShowManual(value: Boolean) = _state.update {
        it.copy(showManual = value, error = null, message = null)
    }

    /** 直接读取用户选择的 JSON 文件；不经过剪贴板，也不受剪贴板大小限制。 */
    fun importFile(context: Context, uri: Uri) {
        if (_state.value.importingFile) return
        viewModelScope.launch {
            _state.update { it.copy(importingFile = true, error = null, message = null) }
            val result = runCatching {
                val raw = withContext(Dispatchers.IO) { readJsonFile(context, uri) }
                val parsed = withContext(Dispatchers.Default) { SourceFileParser.parse(raw) }
                when (parsed) {
                    is ParsedSourceFile.Legado -> {
                        val candidates = withContext(Dispatchers.Default) {
                            container.legadoImporter.parse(parsed.json)
                        }
                        if (candidates.isEmpty()) {
                            error("没有解析到有效的阅读 / Legado 书源")
                        }
                        val added = container.legadoImporter.install(candidates)
                        if (added == 0) "这些书源已经存在，无需重复导入" else "已从文件导入 $added 个阅读书源"
                    }

                    is ParsedSourceFile.Configs -> {
                        val existing = container.sources.sourcesOnce()
                            .map { it.type to it.name }
                            .toMutableSet()
                        var added = 0
                        for (source in parsed.sources) {
                            if (existing.add(source.type to source.name)) {
                                container.sources.add(source)
                                added++
                            }
                        }
                        val skipped = parsed.sources.size - added
                        when {
                            added == 0 -> "文件中的 ${parsed.sources.size} 个来源已经存在"
                            skipped > 0 -> "已导入 $added 个来源，跳过 $skipped 个已存在的来源"
                            else -> "已从文件导入 $added 个来源"
                        }
                    }
                }
            }
            result.onSuccess { message ->
                _state.update { it.copy(importingFile = false, message = message, error = null) }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        importingFile = false,
                        error = error.message ?: "导入文件失败",
                        message = null,
                    )
                }
            }
        }
    }

    private fun readJsonFile(context: Context, uri: Uri): String {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > SourceFileParser.MAX_BYTES) {
                    throw IOException("JSON 文件过大（超过 ${SourceFileParser.MAX_BYTES / 1024 / 1024} MB）")
                }
                output.write(buffer, 0, read)
            }
            return output.toString(Charsets.UTF_8.name())
        }
    }

    fun save() {
        val current = _state.value
        if (current.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null) }
            val result = runCatching {
                val json: String
                val finalName: String
                when (current.type) {
                    SourceType.WEB -> {
                        val parsed = SourceConfigs.json.decodeFromString<WebSourceConfig>(current.config)
                        require(parsed.baseUrl.isNotBlank()) { "base_url 不能为空" }
                        require(parsed.name.isNotBlank()) { "name 不能为空" }
                        json = SourceConfigs.json.encodeToString(parsed)
                        finalName = parsed.name
                    }

                    SourceType.OPDS -> {
                        require(current.name.isNotBlank()) { "名称不能为空" }
                        require(current.url.isNotBlank()) { "目录地址不能为空" }
                        json = SourceConfigs.json.encodeToString(
                            OpdsConfig(
                                name = current.name.trim(),
                                url = current.url.trim(),
                                lang = current.lang.trim(),
                                searchUrl = current.searchUrl.trim(),
                            ),
                        )
                        finalName = current.name.trim()
                    }

                    SourceType.RSS -> {
                        require(current.name.isNotBlank()) { "名称不能为空" }
                        require(current.url.isNotBlank()) { "订阅地址不能为空" }
                        json = SourceConfigs.json.encodeToString(
                            RssConfig(
                                name = current.name.trim(),
                                feedUrl = current.url.trim(),
                                lang = current.lang.trim(),
                                title = current.name.trim(),
                            ),
                        )
                        finalName = current.name.trim()
                    }

                    SourceType.LOCAL -> error("本地来源无需添加")

                    SourceType.LEGADO -> error("阅读书源请用「导入阅读书源」")
                }
                container.sources.add(
                    BookSourceInfo(
                        id = 0,
                        name = finalName,
                        type = current.type,
                        lang = current.lang.trim().ifBlank { "zh" },
                        enabled = true,
                        config = json,
                        iconUrl = when (current.type) {
                            SourceType.WEB -> SourceIconResolver.faviconUrl(
                                runCatching { SourceConfigs.json.decodeFromString<WebSourceConfig>(json).baseUrl }.getOrNull(),
                            )
                            SourceType.OPDS -> SourceIconResolver.faviconUrl(current.url)
                            SourceType.RSS -> SourceIconResolver.faviconUrl(current.url)
                            else -> null
                        },
                        addedAt = System.currentTimeMillis(),
                    ),
                )
            }
            result.onSuccess {
                _state.update { it.copy(saving = false, done = true) }
            }.onFailure { error ->
                _state.update { it.copy(saving = false, error = error.message ?: "保存失败") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSourceScreen(
    onBack: () -> Unit,
    onImportLegado: () -> Unit = {},
) {
    val viewModel = appViewModel { AddSourceViewModel(it) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFile(context, uri)
    }

    LaunchedEffect(state.done) {
        if (state.done) onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("添加来源") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.showManual) {
                        TextButton(onClick = viewModel::save, enabled = !state.saving) {
                            Text(if (state.saving) "保存中…" else "保存")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "直接选择 JSON 文件即可添加，不需要复制粘贴。支持网页源、OPDS、RSS，以及阅读 / Legado 的 bookSource JSON。",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = {
                    filePicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                enabled = !state.importingFile,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.importingFile) "正在读取并导入…" else "从 JSON 文件导入")
            }

            OutlinedButton(
                onClick = onImportLegado,
                enabled = !state.importingFile,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("导入大型 Legado 书源包（可先筛选）")
            }

            if (state.message != null) {
                Text(
                    text = state.message.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(onClick = onBack) { Text("完成，返回来源列表") }
            }

            if (state.error != null) {
                Text(
                    text = state.error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            HorizontalDivider()
            TextButton(onClick = { viewModel.setShowManual(!state.showManual) }) {
                Text(if (state.showManual) "收起手动编辑" else "手动填写 / 粘贴配置（高级）")
            }

            if (state.showManual) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(SourceType.WEB, SourceType.OPDS, SourceType.RSS).forEach { type ->
                        FilterChip(
                            selected = state.type == type,
                            onClick = { viewModel.setType(type) },
                            label = { Text(type.label) },
                        )
                    }
                }

                if (state.type == SourceType.WEB) {
                    Text(
                        "网页源用 JSON 描述抓取规则，格式为 `css选择器@属性`，" +
                            "支持 {{query}} 与 {{page}} 占位符。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = state.config,
                        onValueChange = viewModel::setConfig,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
                        label = { Text("源配置 JSON") },
                        placeholder = { Text("请粘贴或输入你自己的网页源 JSON") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Text(
                        "示例（仅供参考，不会自动填入输入框）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer {
                        Text(
                            text = WEB_TEMPLATE,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    RoundedCornerShape(8.dp),
                                )
                                .padding(12.dp),
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = state.name,
                        onValueChange = viewModel::setName,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("来源名称") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = state.url,
                        onValueChange = viewModel::setUrl,
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(if (state.type == SourceType.OPDS) "OPDS 目录地址" else "RSS / Atom 订阅地址")
                        },
                        singleLine = true,
                    )
                    if (state.type == SourceType.OPDS) {
                        OutlinedTextField(
                            value = state.searchUrl,
                            onValueChange = viewModel::setSearchUrl,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("搜索地址（可选，支持 {{query}}）") },
                            singleLine = true,
                        )
                    }
                    OutlinedTextField(
                        value = state.lang,
                        onValueChange = viewModel::setLang,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("语言代码") },
                        singleLine = true,
                    )
                }

                Button(
                    onClick = viewModel::save,
                    enabled = !state.saving,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("保存来源") }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
