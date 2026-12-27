package app.tsundoku.reader.ui.cache

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.data.cache.ChapterCacheStatus
import app.tsundoku.reader.data.cache.ChapterCacheTask
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.domain.model.Book
import app.tsundoku.reader.domain.model.BookCacheSummary
import app.tsundoku.reader.domain.model.ChapterSummary
import app.tsundoku.reader.ui.common.EmptyState
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class OfflineCacheViewModel(
    private val container: AppContainer,
    private val bookId: Long,
) : ViewModel() {
    val summaries: StateFlow<List<BookCacheSummary>> = container.library.cacheSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val chapters: StateFlow<List<ChapterSummary>> = (
        if (bookId > 0) container.library.chapterSummaries(bookId) else flowOf(emptyList())
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val book: StateFlow<Book?> = (
        if (bookId > 0) container.library.book(bookId) else flowOf(null)
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val task: StateFlow<ChapterCacheTask?> = container.cache.state

    private val _clearing = MutableStateFlow(false)
    val clearing: StateFlow<Boolean> = _clearing.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun start() {
        if (bookId <= 0) return
        if (!container.cache.start(bookId)) {
            _message.value = "已有缓存任务正在运行，请先等待完成或取消"
        }
    }

    fun cancel() {
        container.cache.cancel()
    }

    fun clear() {
        if (bookId <= 0 || _clearing.value) return
        viewModelScope.launch {
            _clearing.value = true
            val result = runCatching { container.cache.clearBook(bookId) }
            _clearing.value = false
            _message.value = result.fold(
                onSuccess = { "已清空本书的离线缓存" },
                onFailure = { "清空缓存失败：${it.message ?: "未知错误"}" },
            )
        }
    }

    fun consumeMessage() {
        _message.value = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineCacheScreen(
    bookId: Long,
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit,
    onOpenChapter: (Long, Int) -> Unit,
) {
    val viewModel = appViewModel { OfflineCacheViewModel(it, bookId) }
    val summaries by viewModel.summaries.collectAsStateWithLifecycle()
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val book by viewModel.book.collectAsStateWithLifecycle()
    val task by viewModel.task.collectAsStateWithLifecycle()
    val clearing by viewModel.clearing.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    val isBookPage = bookId > 0
    val title = if (isBookPage) book?.title ?: "离线缓存" else "离线缓存"

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (!isBookPage) {
            CacheOverview(
                summaries = summaries,
                task = task,
                onCancel = viewModel::cancel,
                onOpenBook = onOpenBook,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        } else {
            BookCacheContent(
                book = book,
                chapters = chapters,
                task = task,
                clearing = clearing,
                onStart = viewModel::start,
                onCancel = viewModel::cancel,
                onRequestClear = { confirmClear = true },
                onOpenChapter = { index -> onOpenChapter(bookId, index) },
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        }
    }

    if (confirmClear) {
        val cached = chapters.count { it.cached }
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空离线缓存") },
            text = {
                Text("将清空本书已缓存的 $cached 章正文。书架记录、阅读进度、书签和批注都会保留，下次阅读时再重新获取正文。")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clear()
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CacheOverview(
    summaries: List<BookCacheSummary>,
    task: ChapterCacheTask?,
    onCancel: () -> Unit,
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (summaries.isEmpty() && task == null) {
        Box(modifier = modifier) {
            EmptyState(
                title = "还没有可缓存的书籍",
                hint = "把网页书源或订阅加入书架后，就可以在这里批量缓存章节正文，离线阅读。",
                modifier = Modifier.align(Alignment.Center),
            )
        }
        return
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        task?.let { current ->
            item(key = "active-task") {
                CacheTaskCard(
                    task = current,
                    showBookTitle = true,
                    onCancel = onCancel,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
        item(key = "cache-note") {
            Text(
                "已缓存的章节正文保存在应用私有数据库中；清理缓存不会删除书架、阅读进度或批注。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        items(summaries, key = { it.bookId }) { summary ->
            CacheSummaryRow(summary = summary, onClick = { onOpenBook(summary.bookId) })
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}

@Composable
private fun CacheSummaryRow(summary: BookCacheSummary, onClick: () -> Unit) {
    val fraction = if (summary.totalChapters > 0) {
        summary.cachedChapters.toFloat() / summary.totalChapters
    } else {
        0f
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                summary.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${summary.cachedChapters} / ${summary.totalChapters} 章",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun BookCacheContent(
    book: Book?,
    chapters: List<ChapterSummary>,
    task: ChapterCacheTask?,
    clearing: Boolean,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onRequestClear: () -> Unit,
    onOpenChapter: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (book == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text("正在读取书籍信息…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    if (book.isLocal) {
        Box(modifier = modifier) {
            EmptyState(
                title = "本地书籍无需离线缓存",
                hint = "原始文件已经保存在书籍目录中，可以直接离线阅读。",
                modifier = Modifier.align(Alignment.Center),
            )
        }
        return
    }

    val cached = chapters.count { it.cached }
    val total = chapters.size
    val uncached = total - cached
    val fraction = if (total > 0) cached.toFloat() / total else 0f
    val running = task?.takeIf { it.isRunning }
    val thisBookRunning = running?.bookId == book.id
    val otherBookRunning = running != null && running.bookId != book.id
    val visibleTask = task?.takeIf { it.bookId == book.id }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item(key = "summary") {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "已缓存 $cached / $total 章",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${(fraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { fraction.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "正文按章节缓存，阅读时会优先读取本地缓存；清理缓存不会删除书架、进度、书签或批注。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // 状态卡紧跟固定的首项摘要；否则任务开始时在列表顶部插入新项，LazyColumn 会继续
        // 锚定原摘要，导致运行进度和失败详情被顶到屏幕外。
        if (visibleTask != null) {
            item(key = "book-task") {
                CacheTaskCard(
                    task = visibleTask,
                    showBookTitle = false,
                    onCancel = onCancel,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }
        if (otherBookRunning) {
            item(key = "other-task") {
                Text(
                    "《${running?.bookTitle?.ifBlank { "另一本书" } ?: "另一本书"}》正在缓存中。同一时间只运行一个缓存任务，请等待完成或到全局缓存页取消。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        item(key = "actions") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (thisBookRunning) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                        Text("取消缓存")
                    }
                } else {
                    Button(
                        onClick = onStart,
                        enabled = uncached > 0 && !otherBookRunning && !clearing,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                total > 0 && uncached == 0 -> "已全部缓存"
                                cached > 0 -> "继续缓存剩余 $uncached 章"
                                else -> "缓存全部 $total 章"
                            },
                        )
                    }
                }
                OutlinedButton(
                    onClick = onRequestClear,
                    enabled = cached > 0 && !clearing,
                ) {
                    Text(if (clearing) "清空中…" else "清空")
                }
            }
        }
        item(key = "chapters-header") {
            Text(
                "章节 · $total 章",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        if (chapters.isEmpty()) {
            item(key = "no-chapters") {
                Text(
                    "这本书没有章节记录，可能还在加载或来源目录解析失败。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            items(chapters, key = { it.index }) { chapter ->
                val isCurrent = thisBookRunning && visibleTask?.currentChapterTitle == chapter.displayTitle()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenChapter(chapter.index) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        chapter.title.ifBlank { "第 ${chapter.index + 1} 章" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (chapter.read) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        when {
                            chapter.cached -> "已缓存"
                            isCurrent -> "缓存中…"
                            else -> "未缓存"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            chapter.cached -> MaterialTheme.colorScheme.primary
                            isCurrent -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

@Composable
private fun CacheTaskCard(
    task: ChapterCacheTask,
    showBookTitle: Boolean,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    if (showBookTitle) {
                        Text(
                            task.bookTitle.ifBlank { "正在准备缓存…" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        when (task.status) {
                            ChapterCacheStatus.PREPARING -> task.message ?: "正在准备缓存…"
                            ChapterCacheStatus.RUNNING -> "正在缓存章节"
                            ChapterCacheStatus.COMPLETED -> task.message ?: "缓存完成"
                            ChapterCacheStatus.CANCELLED -> task.message ?: "已取消"
                            ChapterCacheStatus.FAILED -> task.message ?: "缓存失败"
                        },
                        style = if (showBookTitle) {
                            MaterialTheme.typography.bodySmall
                        } else {
                            MaterialTheme.typography.titleSmall
                        },
                        color = if (task.status == ChapterCacheStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (task.isRunning) {
                    TextButton(onClick = onCancel) { Text("取消") }
                }
            }
            if (task.isRunning) {
                Spacer(Modifier.height(10.dp))
                if (task.status == ChapterCacheStatus.RUNNING && task.pendingChapters > 0) {
                    LinearProgressIndicator(
                        progress = { task.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "本次 ${task.processedChapters} / ${task.pendingChapters} · 成功 ${task.succeededChapters} · 失败 ${task.failedChapters}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    task.currentChapterTitle?.let { current ->
                        Text(
                            "正在处理：$current",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            } else if (task.totalChapters > 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "已缓存 ${task.cachedChapters} / ${task.totalChapters} 章",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.failures.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                task.failures.forEach { detail ->
                    Text(
                        "· $detail",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun ChapterSummary.displayTitle(): String =
    title.trim().ifBlank { "第 ${index + 1} 章" }.take(40)
