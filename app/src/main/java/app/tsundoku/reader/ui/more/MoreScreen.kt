package app.tsundoku.reader.ui.more

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Source
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.data.prefs.ReaderSettings
import app.tsundoku.reader.data.prefs.ReaderTheme
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.data.storage.StorageHealthReport
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.BuildConfig
import app.tsundoku.reader.ui.common.SectionTitle
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StorageUiState(
    val label: String,
    val busy: Boolean = false,
    val progress: String? = null,
)

data class BackupUiState(
    val busy: Boolean = false,
    val progress: String? = null,
)

class MoreViewModel(private val container: AppContainer) : ViewModel() {

    val settings: StateFlow<ReaderSettings> = container.settings.readerSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReaderSettings())

    val sources: StateFlow<List<BookSourceInfo>> = container.sources.sources
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val message = MutableStateFlow<String?>(null)

    private val _storageState = MutableStateFlow(
        StorageUiState(label = container.storage.currentRootLabel()),
    )
    val storageState: StateFlow<StorageUiState> = _storageState.asStateFlow()

    private val _backupState = MutableStateFlow(BackupUiState())
    val backupState: StateFlow<BackupUiState> = _backupState.asStateFlow()

    private val _storageHealth = MutableStateFlow<StorageHealthReport?>(null)
    val storageHealth: StateFlow<StorageHealthReport?> = _storageHealth.asStateFlow()
    private val _healthChecking = MutableStateFlow(false)
    val healthChecking: StateFlow<Boolean> = _healthChecking.asStateFlow()

    fun import(uri: Uri) {
        viewModelScope.launch {
            runCatching { container.importer.importUri(uri) }
                .onSuccess { message.value = "已导入到书架" }
                .onFailure { message.value = "导入失败：${it.message}" }
        }
    }

    fun setFontSize(size: Int) {
        viewModelScope.launch { container.settings.setFontSize(size) }
    }

    fun setTheme(theme: ReaderTheme) {
        viewModelScope.launch { container.settings.setTheme(theme) }
    }

    fun setMetadataInBookDir(value: Boolean) {
        viewModelScope.launch { container.settings.setMetadataInBookDir(value) }
    }

    /** 选择新的 SAF 根目录，并把现有本地书籍复制迁移过去。 */
    fun changeStorage(uri: Uri) {
        if (_storageState.value.busy) return
        viewModelScope.launch {
            _storageState.update { it.copy(busy = true, progress = "正在准备迁移…") }
            val result = runCatching {
                container.storageMigrator.switchTo(uri) { done, total ->
                    _storageState.update { current ->
                        current.copy(
                            progress = if (total > 0) {
                                "正在复制书籍 $done / $total …"
                            } else {
                                "正在切换存储位置…"
                            },
                        )
                    }
                }
            }
            result.onSuccess { migrated ->
                _storageState.value = StorageUiState(label = container.storage.currentRootLabel())
                message.value = if (migrated > 0) {
                    "存储位置已切换，已迁移 $migrated 本书"
                } else {
                    "存储位置已切换"
                }
            }.onFailure { error ->
                _storageState.value = StorageUiState(label = container.storage.currentRootLabel())
                message.value = "切换存储位置失败：${error.message ?: "未知错误"}"
            }
        }
    }

    fun exportBackup(uri: Uri) {
        if (_backupState.value.busy) return
        viewModelScope.launch {
            _backupState.value = BackupUiState(busy = true, progress = "正在生成备份…")
            val result = runCatching { container.backup.exportTo(uri) }
            _backupState.value = BackupUiState()
            message.value = result.fold(
                onSuccess = { "备份已导出：${it.text}" },
                onFailure = { "导出备份失败：${it.message ?: "未知错误"}" },
            )
        }
    }

    fun restoreBackup(uri: Uri) {
        if (_backupState.value.busy) return
        viewModelScope.launch {
            _backupState.value = BackupUiState(busy = true, progress = "正在读取并恢复备份…")
            val result = runCatching { container.backup.restoreFrom(uri) }
            _backupState.value = BackupUiState()
            message.value = result.fold(
                onSuccess = { "已恢复备份：${it.text}" },
                onFailure = { "恢复备份失败：${it.message ?: "备份文件可能已损坏"}" },
            )
        }
    }

    fun checkStorage() {
        if (_healthChecking.value) return
        viewModelScope.launch {
            _healthChecking.value = true
            val result = runCatching { container.storageHealth.check() }
            _healthChecking.value = false
            result.onSuccess { report ->
                _storageHealth.value = report
                message.value = when {
                    !report.rootAccessible -> "存储权限可能已失效，请重新选择存储位置"
                    report.healthy -> "存储检查正常：${report.totalBooks} 本书"
                    else -> summarizeHealth(report)
                }
            }.onFailure { error ->
                message.value = "存储检查失败：${error.message ?: "未知错误"}"
            }
        }
    }

    private fun summarizeHealth(report: StorageHealthReport): String = buildString {
        append("缺失文件 ${report.missingFiles} 本，缺失封面 ${report.missingCovers} 个，孤儿目录 ${report.orphanFolders} 个")
    }

    fun consumeMessage() {
        message.value = null
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MoreScreen(
    onAddSource: () -> Unit,
    onManageSources: () -> Unit,
    onOpenLibrary: () -> Unit,
    onImportLegado: () -> Unit,
    onImportUrl: () -> Unit,
    onManageCache: () -> Unit,
) {
    val viewModel = appViewModel { MoreViewModel(it) }
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val storageState by viewModel.storageState.collectAsStateWithLifecycle()
    val backupState by viewModel.backupState.collectAsStateWithLifecycle()
    val storageHealth by viewModel.storageHealth.collectAsStateWithLifecycle()
    val healthChecking by viewModel.healthChecking.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uriHandler = LocalUriHandler.current
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri)
    }
    val storagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.changeStorage(uri)
    }
    val exportBackupPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) viewModel.exportBackup(uri)
    }
    val restoreBackupPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingRestoreUri = uri
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("更多", fontWeight = FontWeight.SemiBold) }) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("积读", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "多来源电子书阅读器 · v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item { HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp)) }
            item { SectionTitle("书库", Modifier.padding(horizontal = 16.dp)) }

            item {
                ListItem(
                    leadingContent = {
                        Icon(Icons.Outlined.FileDownload, contentDescription = null)
                    },
                    headlineContent = { Text("导入本地书籍") },
                    supportingContent = { Text("支持 EPUB / TXT / PDF") },
                    modifier = Modifier.clickable {
                        picker.launch(
                            arrayOf(
                                "application/epub+zip",
                                "text/plain",
                                "application/pdf",
                                "application/octet-stream",
                            ),
                        )
                    },
                )
            }

            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Link, contentDescription = null) },
                    headlineContent = { Text("从网址导入书籍") },
                    supportingContent = { Text("下载 EPUB / TXT / PDF 文件直链") },
                    modifier = Modifier.clickable(onClick = onImportUrl),
                )
            }

            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.FileDownload, contentDescription = null) },
                    headlineContent = { Text("离线缓存") },
                    supportingContent = { Text("批量缓存在线章节、查看进度和清理缓存") },
                    modifier = Modifier.clickable(onClick = onManageCache),
                )
            }

            item {
                ListItem(
                    leadingContent = {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null)
                    },
                    headlineContent = { Text("书籍存储位置") },
                    supportingContent = {
                        Text(
                            if (storageState.busy) {
                                storageState.progress ?: "正在迁移书籍…"
                            } else {
                                "当前路径：${storageState.label}"
                            },
                        )
                    },
                    trailingContent = {
                        Text(if (storageState.busy) "迁移中" else "更改")
                    },
                    modifier = Modifier.clickable(enabled = !storageState.busy) {
                        storagePicker.launch(null)
                    },
                )
            }
            item {
                Text(
                    "建议在内部存储顶层新建 Tsundoku 文件夹后选择；避免选择系统 Documents / Downloads。迁移完成后旧位置文件会保留。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            item {
                val report = storageHealth
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                    headlineContent = { Text("存储健康检查") },
                    supportingContent = {
                        Text(
                            when {
                                healthChecking -> "正在检查书籍文件、封面与目录…"
                                report == null -> "检查书籍文件、封面与孤儿目录（只读，不删除文件）"
                                !report.rootAccessible -> "存储权限可能已失效，请重新选择存储位置"
                                report.healthy -> "正常：${report.totalBooks} 本书（本地 ${report.localBooks} 本）"
                                else -> "缺失文件 ${report.missingFiles} 本 · 缺失封面 ${report.missingCovers} 个 · 孤儿目录 ${report.orphanFolders} 个"
                            },
                        )
                    },
                    modifier = Modifier.clickable(enabled = !healthChecking) { viewModel.checkStorage() },
                )
            }

            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.FileDownload, contentDescription = null) },
                    headlineContent = { Text("导出备份") },
                    supportingContent = {
                        Text(backupState.progress ?: "书库、来源、进度、批注、书签和阅读设置（不含原书文件）")
                    },
                    modifier = Modifier.clickable(enabled = !backupState.busy) {
                        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                        exportBackupPicker.launch("tsundoku-backup-$stamp.zip")
                    },
                )
            }
            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                    headlineContent = { Text("从备份恢复") },
                    supportingContent = { Text("覆盖备份中的同名书籍数据与阅读设置，未在备份中的书籍保留") },
                    modifier = Modifier.clickable(enabled = !backupState.busy) {
                        restoreBackupPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp)) }
            item { SectionTitle("来源", Modifier.padding(horizontal = 16.dp)) }

            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Add, contentDescription = null) },
                    headlineContent = { Text("添加来源") },
                    supportingContent = { Text("从 JSON 文件导入网页源 / OPDS / RSS / 阅读书源") },
                    modifier = Modifier.clickable(onClick = onAddSource),
                )
            }

            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                    headlineContent = { Text("导入阅读书源") },
                    supportingContent = { Text("阅读 / Legado 的 bookSource JSON") },
                    modifier = Modifier.clickable(onClick = onImportLegado),
                )
            }
            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Source, contentDescription = null) },
                    headlineContent = { Text("管理来源") },
                    supportingContent = { Text("已添加 ${sources.size} 个来源") },
                    modifier = Modifier.clickable(onClick = onManageSources),
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp)) }
            item { SectionTitle("阅读设置", Modifier.padding(horizontal = 16.dp)) }

            item {
                val inBookDir = settings.metadataInBookDir
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Description, contentDescription = null) },
                    headlineContent = { Text("元数据位置") },
                    supportingContent = {
                        Text(if (inBookDir) "书籍目录 meta.json（可随书备份）" else "软件目录 meta/<id>.json")
                    },
                    trailingContent = {
                        Switch(checked = inBookDir, onCheckedChange = { viewModel.setMetadataInBookDir(it) })
                    },
                )
            }

            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                    headlineContent = { Text("正文字号") },
                    supportingContent = {
                        Text(
                            "${settings.fontSize} px · 行距 ${settings.lineHeight} · " +
                                "段距 ${settings.paragraphSpacing} em · ${settings.writingMode.label}",
                        )
                    },
                    trailingContent = {
                        Slider(
                            value = settings.fontSize.toFloat(),
                            onValueChange = { viewModel.setFontSize(it.toInt()) },
                            valueRange = 13f..34f,
                            steps = 20,
                            modifier = Modifier.size(width = 160.dp, height = 40.dp),
                        )
                    },
                )
            }

            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReaderTheme.entries.forEach { theme ->
                        FilterChip(
                            selected = theme == settings.theme,
                            onClick = { viewModel.setTheme(theme) },
                            label = { Text(theme.label) },
                        )
                    }
                }
            }

            item { HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp)) }
            item { SectionTitle("关于", Modifier.padding(horizontal = 16.dp)) }

            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Info, contentDescription = null) },
                    headlineContent = { Text("积读 Tsundoku") },
                    supportingContent = {
                        Text(
                            "声明：本应用不内置任何书籍内容，请仅添加你有权访问的来源。",
                        )
                    },
                )
            }
            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Info, contentDescription = null) },
                    headlineContent = { Text("当前版本") },
                    supportingContent = {
                        Text("v${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
                    },
                )
            }
            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Link, contentDescription = null) },
                    headlineContent = { Text("GitHub 仓库") },
                    supportingContent = { Text(REPOSITORY_URL) },
                    trailingContent = { Text("打开") },
                    modifier = Modifier.clickable {
                        runCatching { uriHandler.openUri(REPOSITORY_URL) }
                    },
                )
            }
            item {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Description, contentDescription = null) },
                    headlineContent = { Text("开源许可") },
                    supportingContent = { Text("MIT License") },
                )
            }
            item {
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    pendingRestoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingRestoreUri = null },
            title = { Text("恢复备份") },
            text = {
                Text("将导入备份中的书籍、来源、批注、书签和阅读设置；同名书籍的章节与批注会被备份数据覆盖，未在备份中的书籍保留。是否继续？")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRestoreUri = null
                    viewModel.restoreBackup(uri)
                }) { Text("恢复") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestoreUri = null }) { Text("取消") }
            },
        )
    }
}

private const val REPOSITORY_URL = "https://github.com/crpeer/Tsundoku"
