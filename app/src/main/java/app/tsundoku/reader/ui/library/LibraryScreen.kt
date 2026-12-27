package app.tsundoku.reader.ui.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.domain.model.Book
import app.tsundoku.reader.domain.model.BookFormat
import app.tsundoku.reader.domain.model.ReadingStatus
import app.tsundoku.reader.ui.common.CoverImage
import app.tsundoku.reader.ui.common.EmptyState
import app.tsundoku.reader.ui.common.ProgressLine
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LibraryViewModel(private val container: AppContainer) : ViewModel() {

    private val query = MutableStateFlow("")
    val sort = MutableStateFlow(LibrarySort.RECENT)
    val categoryFilter = MutableStateFlow<String?>(null)
    val statusFilter = MutableStateFlow<ReadingStatus?>(null)
    val importing = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)

    val categories: StateFlow<List<String>> = container.library.libraryBooks()
        .map { list ->
            list.mapNotNull { it.category?.takeIf { category -> category.isNotBlank() } }
                .distinct()
                .sorted()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val books: StateFlow<List<Book>> = combine(
        container.library.libraryBooks(), query, sort, categoryFilter, statusFilter,
    ) { list, keyword, sortMode, category, status ->
        var filtered = list
        if (keyword.isNotBlank()) {
            filtered = filtered.filter { book ->
                book.title.contains(keyword, ignoreCase = true) ||
                    book.author?.contains(keyword, ignoreCase = true) == true ||
                    book.category?.contains(keyword, ignoreCase = true) == true ||
                    book.tags.any { it.contains(keyword, ignoreCase = true) }
            }
        }
        if (category != null) filtered = filtered.filter { it.category == category }
        if (status != null) filtered = filtered.filter { it.readingStatus == status }
        when (sortMode) {
            LibrarySort.RECENT -> filtered.sortedWith(
                compareByDescending<Book> { it.lastReadAt ?: 0L }.thenByDescending { it.updatedAt },
            )
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySort.AUTHOR -> filtered.sortedWith(
                compareBy<Book> { it.author.orEmpty().lowercase() }.thenBy { it.title.lowercase() },
            )
            LibrarySort.PROGRESS -> filtered.sortedByDescending { it.progress }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setQuery(value: String) {
        query.value = value
    }

    fun clearFilters() {
        query.value = ""
        categoryFilter.value = null
        statusFilter.value = null
    }

    fun import(uri: Uri) {
        viewModelScope.launch {
            importing.value = true
            runCatching { container.importer.importUri(uri) }
                .onSuccess { message.value = "已导入到书架" }
                .onFailure { message.value = "导入失败：${it.message}" }
            importing.value = false
        }
    }

    fun remove(book: Book, keepMeta: Boolean) {
        viewModelScope.launch {
            container.cache.cancelAndWait(book.id)
            if (keepMeta) container.meta.keepFor(book) else container.meta.discardFor(book)
            container.library.delete(book.id)
            message.value = if (keepMeta) {
                "已移除《${book.title}》，进度与批注已存成 meta.json"
            } else {
                "已移除《${book.title}》"
            }
        }
    }

    fun setCover(book: Book, uri: Uri) {
        viewModelScope.launch {
            val coverRef = runCatching { container.importer.replaceCover(book, uri) }.getOrNull()
            if (coverRef == null) {
                message.value = "封面更新失败"
                return@launch
            }
            container.library.updateMeta(
                bookId = book.id,
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                coverPath = coverRef,
                description = book.description,
            )
            container.meta.sync(book.id)
            message.value = "已更新封面"
        }
    }

    fun consumeMessage() {
        message.value = null
    }
}

enum class LibrarySort(val label: String) {
    RECENT("最近阅读"),
    TITLE("书名"),
    AUTHOR("作者"),
    PROGRESS("阅读进度"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    onOpenReader: (Long) -> Unit,
    onOpenBook: (Long) -> Unit,
    onImportUrl: () -> Unit,
) {
    val viewModel = appViewModel { LibraryViewModel(it) }
    val books by viewModel.books.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val categoryFilter by viewModel.categoryFilter.collectAsStateWithLifecycle()
    val statusFilter by viewModel.statusFilter.collectAsStateWithLifecycle()
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var keyword by rememberSaveable { mutableStateOf("") }
    var menuBook by remember { mutableStateOf<Book?>(null) }
    var pendingDelete by remember { mutableStateOf<Book?>(null) }
    var coverTarget by remember { mutableStateOf<Book?>(null) }
    var showImportSheet by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri)
    }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = coverTarget
        coverTarget = null
        if (uri != null && target != null) viewModel.setCover(target, uri)
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("书架", fontWeight = FontWeight.SemiBold) },
                    actions = {
                        IconButton(onClick = { showFilters = !showFilters }) {
                            Icon(Icons.Outlined.FilterList, contentDescription = "筛选与排序")
                        }
                        IconButton(onClick = { showSearch = !showSearch }) {
                            Icon(Icons.Outlined.Search, contentDescription = "搜索")
                        }
                        IconButton(
                            onClick = { showImportSheet = true },
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "导入书籍")
                        }
                    },
                )
                if (showSearch) {
                    OutlinedTextField(
                        value = keyword,
                        onValueChange = {
                            keyword = it
                            viewModel.setQuery(it)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        placeholder = { Text("搜索书名或作者") },
                        singleLine = true,
                        trailingIcon = {
                            if (keyword.isNotEmpty()) {
                                IconButton(onClick = {
                                    keyword = ""
                                    viewModel.setQuery("")
                                }) {
                                    Icon(Icons.Outlined.Close, contentDescription = "清除")
                                }
                            }
                        },
                    )
                }
                if (showFilters) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("排序", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LibrarySort.entries.forEach { option ->
                                FilterChip(
                                    selected = sort == option,
                                    onClick = { viewModel.sort.value = option },
                                    label = { Text(option.label) },
                                )
                            }
                        }
                        Text("阅读状态", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = statusFilter == null,
                                onClick = { viewModel.statusFilter.value = null },
                                label = { Text("全部") },
                            )
                            ReadingStatus.entries.forEach { option ->
                                FilterChip(
                                    selected = statusFilter == option,
                                    onClick = { viewModel.statusFilter.value = option },
                                    label = { Text(option.label) },
                                )
                            }
                        }
                        if (categories.isNotEmpty()) {
                            Text("分类", style = MaterialTheme.typography.labelSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = categoryFilter == null,
                                    onClick = { viewModel.categoryFilter.value = null },
                                    label = { Text("全部") },
                                )
                                categories.forEach { option ->
                                    FilterChip(
                                        selected = categoryFilter == option,
                                        onClick = { viewModel.categoryFilter.value = option },
                                        label = { Text(option) },
                                    )
                                }
                            }
                        }
                    }
                }
                if (importing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (books.isEmpty()) {
            val hasFilters = keyword.isNotBlank() || categoryFilter != null || statusFilter != null
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                EmptyState(
                    title = if (hasFilters) "没有符合条件的书籍" else "书架还是空的",
                    hint = if (hasFilters) {
                        "调整搜索词或筛选条件试试"
                    } else {
                        "导入 EPUB / TXT / PDF，或者从「发现」里添加一个来源"
                    },
                    actionLabel = if (hasFilters) "清除筛选" else "导入书籍",
                    onAction = if (hasFilters) {
                        {
                            keyword = ""
                            viewModel.clearFilters()
                        }
                    } else {
                        {
                            showImportSheet = true
                        }
                    },
                )
            }
            return@Scaffold
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            items(books, key = { it.id }) { book ->
                BookCell(
                    book = book,
                    onClick = { onOpenReader(book.id) },
                    onLongClick = { menuBook = book },
                )
            }
        }
    }

    if (showImportSheet) {
        ModalBottomSheet(onDismissRequest = { showImportSheet = false }) {
            Text(
                "导入书籍",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            ListItem(
                leadingContent = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                headlineContent = { Text("从本地文件导入") },
                supportingContent = { Text("选择设备里的 EPUB / TXT / PDF 文件") },
                modifier = Modifier.clickable {
                    showImportSheet = false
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
            ListItem(
                leadingContent = { Icon(Icons.Outlined.Link, contentDescription = null) },
                headlineContent = { Text("从网址导入") },
                supportingContent = { Text("下载 EPUB / TXT / PDF 文件直链并加入书架") },
                modifier = Modifier.clickable {
                    showImportSheet = false
                    onImportUrl()
                },
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    menuBook?.let { book ->
        ModalBottomSheet(onDismissRequest = { menuBook = null }) {
            ListItem(
                headlineContent = {
                    Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Text(
                        listOfNotNull(
                            book.author,
                            book.format.label,
                            if (book.totalChapters > 0) "${book.totalChapters} 章" else null,
                        ).joinToString(" · "),
                    )
                },
            )
            ListItem(
                headlineContent = { Text("查看详情") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.combinedClickable(
                    onClick = {
                        menuBook = null
                        onOpenBook(book.id)
                    },
                    onLongClick = {},
                ),
            )
            ListItem(
                headlineContent = { Text("更换封面") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.combinedClickable(
                    onClick = {
                        coverTarget = book
                        menuBook = null
                        coverPicker.launch(arrayOf("image/*", "application/octet-stream"))
                    },
                    onLongClick = {},
                ),
            )
            ListItem(
                headlineContent = { Text("从书架移除") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.combinedClickable(
                    onClick = {
                        pendingDelete = book
                        menuBook = null
                    },
                    onLongClick = {},
                ),
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    pendingDelete?.let { book ->
        var keepMeta by remember(book.id) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("移除书籍") },
            text = {
                Column {
                    Text("确定要把《${book.title}》从书架移除吗？")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = keepMeta, onCheckedChange = { keepMeta = it })
                        Text("保留阅读进度与批注（存成 meta.json）")
                    }
                    Text(
                        text = "书籍文件与封面会留在 books/ 目录。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(book, keepMeta)
                    pendingDelete = null
                }) { Text("移除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCell(
    book: Book,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Box {
            CoverImage(
                coverPath = book.coverPath,
                coverUrl = book.coverUrl,
                title = book.title,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.7f),
            )
            val badgeText = book.category?.takeIf { it.isNotBlank() }
                ?: book.readingStatus.takeIf { it != ReadingStatus.UNREAD }?.label
            if (badgeText != null) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (book.format == BookFormat.PDF) {
                Text(
                    text = "PDF",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.86f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            text = book.title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        val subtitle = book.author
            ?: when {
                book.format == BookFormat.PDF && book.pageCount > 0 -> "${book.pageCount} 页"
                book.totalChapters > 0 -> "${book.totalChapters} 章"
                else -> null
            }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (book.totalChapters > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                ProgressLine(
                    current = book.readChapters,
                    total = book.totalChapters,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${book.readChapters}/${book.totalChapters}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.size(2.dp))
    }
}
