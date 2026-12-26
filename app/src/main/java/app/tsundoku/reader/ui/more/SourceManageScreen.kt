package app.tsundoku.reader.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.ui.common.EmptyState
import app.tsundoku.reader.ui.common.SourceAvatar
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SourceManageViewModel(private val container: AppContainer) : ViewModel() {
    val sources: StateFlow<List<BookSourceInfo>> = container.sources.sources
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setEnabled(source: BookSourceInfo, enabled: Boolean) {
        viewModelScope.launch { container.sources.setEnabled(source.id, enabled) }
    }

    data class DeletePrompt(val source: BookSourceInfo, val bookCount: Int)

    private val _deletePrompt = MutableStateFlow<DeletePrompt?>(null)
    val deletePrompt: StateFlow<DeletePrompt?> = _deletePrompt.asStateFlow()

    fun requestDelete(source: BookSourceInfo) {
        viewModelScope.launch {
            val count = runCatching { container.library.countBooksForSource(source.id) }.getOrDefault(0)
            _deletePrompt.value = DeletePrompt(source, count)
        }
    }

    fun dismissDelete() {
        _deletePrompt.value = null
    }

    fun confirmDelete() {
        val target = _deletePrompt.value?.source ?: return
        viewModelScope.launch {
            container.sources.delete(target.id)
            _deletePrompt.value = null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceManageScreen(
    onBack: () -> Unit,
    onAddSource: () -> Unit,
    onDiagnose: (BookSourceInfo) -> Unit = {},
    onLogin: (BookSourceInfo) -> Unit = {},
) {
    val viewModel = appViewModel { SourceManageViewModel(it) }
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val deletePrompt by viewModel.deletePrompt.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("来源管理") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = onAddSource) {
                        Icon(Icons.Outlined.Add, contentDescription = "添加来源")
                    }
                },
            )
        },
    ) { padding ->
        if (sources.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                EmptyState(
                    title = "还没有来源",
                    hint = "添加网页源、OPDS 或 RSS 订阅",
                    actionLabel = "添加来源",
                    onAction = onAddSource,
                )
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            items(sources, key = { it.id }) { source ->
                ListItem(
                    leadingContent = { SourceAvatar(source, Modifier.size(42.dp)) },
                    headlineContent = { Text(source.name) },
                    supportingContent = {
                        Text(source.type.label + if (source.lang.isNotBlank()) " · ${source.lang}" else "")
                    },
                    trailingContent = {
                        Column(horizontalAlignment = Alignment.End) {
                            Switch(
                                checked = source.enabled,
                                onCheckedChange = { viewModel.setEnabled(source, it) },
                            )
                            Row {
                                TextButton(onClick = { onLogin(source) }) {
                                    Icon(
                                        Icons.Outlined.Key,
                                        contentDescription = "登录",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                TextButton(onClick = { onDiagnose(source) }) {
                                    Icon(
                                        Icons.Outlined.PlayArrow,
                                        contentDescription = "诊断",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                TextButton(onClick = { viewModel.requestDelete(source) }) {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        contentDescription = "删除",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    deletePrompt?.let { prompt ->
        val source = prompt.source
        AlertDialog(
            onDismissRequest = viewModel::dismissDelete,
            title = { Text("删除来源") },
            text = {
                if (prompt.bookCount > 0) {
                    Text(
                        "删除「${source.name}」？有 ${prompt.bookCount} 本书使用此来源。" +
                            "删除后这些书仍留在书架，已缓存章节可以继续阅读，但将无法更新目录或下载新章节。",
                    )
                } else {
                    Text("删除「${source.name}」？当前没有书籍使用此来源。")
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmDelete) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDelete) { Text("取消") }
            },
        )
    }
}
