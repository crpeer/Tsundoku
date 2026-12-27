package app.tsundoku.reader.ui.importbook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

class ImportUrlViewModel(private val container: AppContainer) : ViewModel() {

    data class State(
        val importing: Boolean = false,
        val stage: String? = null,
        val downloaded: Long = 0L,
        val total: Long = -1L,
        val error: String? = null,
        val notice: String? = null,
        val importedBookId: Long? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var importJob: Job? = null

    fun start(url: String) {
        if (_state.value.importing) return
        val cleaned = url.trim()
        val parsed = cleaned.toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
            _state.value = State(error = "请输入有效的 HTTP / HTTPS 文件地址")
            return
        }
        importJob?.cancel()
        importJob = viewModelScope.launch {
            _state.value = State(importing = true, stage = "正在连接…")
            try {
                val bookId = container.importer.importUrl(
                    url = cleaned,
                    onProgress = { done, total ->
                        _state.update {
                            it.copy(
                                stage = "正在下载…",
                                downloaded = done,
                                total = total,
                            )
                        }
                    },
                    onStage = { stage ->
                        _state.update { it.copy(stage = stage) }
                    },
                )
                _state.update {
                    it.copy(
                        importing = false,
                        stage = "导入完成",
                        importedBookId = bookId,
                    )
                }
            } catch (error: CancellationException) {
                _state.value = State(notice = "已取消下载")
                throw error
            } catch (error: Throwable) {
                _state.value = State(error = "导入失败：${error.message ?: "无法下载或解析该文件"}")
            }
        }
    }

    fun cancel() {
        importJob?.cancel()
        importJob = null
    }

    fun updateUrlEditing() {
        val current = _state.value
        if (current.error != null || current.notice != null) {
            _state.value = State()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportUrlScreen(
    onBack: () -> Unit,
    onImported: (Long) -> Unit,
) {
    val viewModel = appViewModel { ImportUrlViewModel(it) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var url by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(state.importedBookId) {
        state.importedBookId?.let(onImported)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("从网址导入") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("下载并加入书架", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "填写 EPUB、TXT 或 PDF 文件的 HTTP(S) 直链。普通网页、需要登录的页面或网页阅读地址不是文件直链，无法通过这里导入。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = url,
                onValueChange = {
                    url = it
                    viewModel.updateUrlEditing()
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("文件地址") },
                placeholder = { Text("https://example.com/book.epub") },
                leadingIcon = { Icon(Icons.Outlined.Link, contentDescription = null) },
                enabled = !state.importing,
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { if (url.isNotBlank()) viewModel.start(url) },
                ),
            )

            state.stage?.let { stage ->
                Text(stage, style = MaterialTheme.typography.labelLarge)
            }
            if (state.importing) {
                if (state.total > 0L) {
                    LinearProgressIndicator(
                        progress = {
                            (state.downloaded.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val percent = (state.downloaded * 100L / state.total).coerceIn(0L, 100L)
                    Text(
                        "${formatBytes(state.downloaded)} / ${formatBytes(state.total)} · $percent%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (state.downloaded > 0L) {
                        Text(
                            "已下载 ${formatBytes(state.downloaded)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (state.importing) {
                OutlinedButton(
                    onClick = viewModel::cancel,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("取消下载")
                }
            } else {
                Button(
                    onClick = { viewModel.start(url) },
                    enabled = url.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("下载并导入")
                }
            }

            state.error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            state.notice?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
