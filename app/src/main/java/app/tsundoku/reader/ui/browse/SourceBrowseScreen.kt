package app.tsundoku.reader.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.data.source.BookSource
import app.tsundoku.reader.data.source.BrowseCategory
import app.tsundoku.reader.data.source.SourceException
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.SearchItem
import app.tsundoku.reader.domain.model.SourceType
import app.tsundoku.reader.ui.common.CoverImage
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class SourceBrowseViewModel(
    private val container: AppContainer,
    private val sourceId: Long,
) : ViewModel() {

    data class State(
        val source: BookSourceInfo? = null,
        val items: List<SearchItem> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        val query: String = "",
        val isSearch: Boolean = false,
        val endReached: Boolean = false,
        val folderUrl: String? = null,
        val folderTitle: String? = null,
        val categories: List<BrowseCategory> = emptyList(),
        val canSearch: Boolean = false,
    ) {
        val needsSearch: Boolean
            get() = source?.type == SourceType.LEGADO && categories.isEmpty() && canSearch

        val unsupportedLegado: Boolean
            get() = source?.type == SourceType.LEGADO && categories.isEmpty() && !canSearch

        val isCategorySelected: Boolean
            get() = folderUrl != null && categories.any { it.url == folderUrl }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var source: BookSource? = null
    private var page = 1
    private var job: Job? = null

    init {
        viewModelScope.launch {
            val info = runCatching { container.sources.sourceById(sourceId) }.getOrNull()
            source = info
            if (info == null) {
                _state.update {
                    it.copy(loading = false, error = "来源不存在或配置无法解析")
                }
                return@launch
            }
            val categories = withContext(Dispatchers.Default) { info.categories() }
            val firstCategory = categories.firstOrNull()
            val shouldAutoLoad = firstCategory != null || info.info.type != SourceType.LEGADO
            _state.update {
                it.copy(
                    source = info.info,
                    categories = categories,
                    canSearch = info.supportsSearch,
                    folderUrl = firstCategory?.url,
                    folderTitle = firstCategory?.name,
                    loading = shouldAutoLoad,
                )
            }
            if (shouldAutoLoad) {
                reload()
            } else {
                _state.update { it.copy(loading = false, endReached = true) }
            }
        }
    }

    fun reload() {
        page = 1
        job?.cancel()
        job = viewModelScope.launch {
            val current = _state.value
            if (!current.isSearch && current.folderUrl == null && current.needsSearch) {
                _state.update { it.copy(loading = false, items = emptyList(), error = null, endReached = true) }
                return@launch
            }
            _state.update { it.copy(loading = true, error = null, items = emptyList(), endReached = false) }
            try {
                val items = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                    if (current.isSearch) {
                        source?.search(current.query, 1).orEmpty()
                    } else {
                        source?.browse(current.folderUrl, 1).orEmpty()
                    }
                } ?: throw SourceException("加载超时（${LOAD_TIMEOUT_MS / 1000} 秒），站点可能无法访问或被网络拦截")
                if (!isActive) return@launch
                val singlePage = current.source?.type == SourceType.OPDS || current.source?.type == SourceType.RSS
                _state.update {
                    it.copy(items = items, loading = false, error = null, endReached = items.isEmpty() || singlePage)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.update {
                    it.copy(
                        items = emptyList(),
                        loading = false,
                        error = error.message?.takeIf { message -> message.isNotBlank() } ?: "加载失败",
                    )
                }
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.endReached) return
        if (job?.isActive == true) return
        if (!current.isSearch && current.folderUrl == null) return
        if (current.isSearch && current.query.isBlank()) return
        val targetPage = page + 1
        job = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val items = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                    if (current.isSearch) {
                        source?.search(current.query, targetPage).orEmpty()
                    } else {
                        source?.browse(current.folderUrl, targetPage).orEmpty()
                    }
                } ?: throw SourceException("加载超时（${LOAD_TIMEOUT_MS / 1000} 秒），请稍后重试")
                if (!isActive) return@launch
                page = targetPage
                _state.update {
                    it.copy(
                        items = it.items + items,
                        loading = false,
                        error = null,
                        endReached = items.isEmpty(),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.update {
                    it.copy(
                        loading = false,
                        error = error.message?.takeIf { message -> message.isNotBlank() } ?: "加载更多失败",
                    )
                }
            }
        }
    }

    fun retryLoadMore() = loadMore()

    fun search(query: String) {
        val keyword = query.trim()
        if (keyword.isEmpty()) return
        _state.update {
            it.copy(query = keyword, isSearch = true, folderUrl = null, folderTitle = null)
        }
        reload()
    }

    fun clearSearch() {
        val first = _state.value.categories.firstOrNull()
        _state.update {
            it.copy(
                query = "",
                isSearch = false,
                folderUrl = first?.url,
                folderTitle = first?.name,
            )
        }
        reload()
    }

    fun openFolder(item: SearchItem) {
        _state.update { it.copy(folderUrl = item.url, folderTitle = item.title, isSearch = false) }
        reload()
    }

    /** 点分类入口：用分类地址重新加载。 */
    fun openCategory(category: BrowseCategory) {
        _state.update {
            it.copy(folderUrl = category.url, folderTitle = category.name, isSearch = false)
        }
        reload()
    }

    fun closeFolder() {
        _state.update { it.copy(folderUrl = null, folderTitle = null, isSearch = false) }
        reload()
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 15_000L
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceBrowseScreen(
    sourceId: Long,
    onBack: () -> Unit,
    onOpenRemote: (BookSourceInfo, SearchItem) -> Unit,
    onDiagnose: (BookSourceInfo) -> Unit = {},
    onLogin: (BookSourceInfo) -> Unit = {},
) {
    val viewModel = appViewModel { SourceBrowseViewModel(it, sourceId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val keyboard = LocalSoftwareKeyboardController.current

    var showSearch by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(state.source?.id, state.needsSearch) {
        if (state.needsSearch) showSearch = true
    }

    LaunchedEffect(state.query) {
        if (state.query != query) query = state.query
    }

    LaunchedEffect(gridState, state.items.size, state.endReached) {
        val itemCount = state.items.size
        if (itemCount == 0 || state.endReached) return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible >= itemCount - 6) viewModel.loadMore()
            }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            state.folderTitle ?: if (state.isSearch) {
                                "搜索 · ${state.source?.name ?: "来源"}"
                            } else {
                                state.source?.name ?: "来源"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                when {
                                    state.folderUrl != null && !state.isCategorySelected -> viewModel.closeFolder()
                                    state.isSearch && state.categories.isNotEmpty() -> {
                                        query = ""
                                        viewModel.clearSearch()
                                    }
                                    else -> onBack()
                                }
                            },
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = {
                        IconButton(onClick = { showSearch = !showSearch }) {
                            Icon(Icons.Outlined.Search, contentDescription = "搜索")
                        }
                    },
                )
                if (showSearch) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        placeholder = { Text("搜索书籍") },
                        singleLine = true,
                        trailingIcon = {
                            if (state.isSearch) {
                                IconButton(onClick = {
                                    query = ""
                                    keyboard?.hide()
                                    viewModel.clearSearch()
                                }) {
                                    Icon(Icons.Outlined.Close, contentDescription = "清除")
                                }
                            }
                        },
                    )
                    TextButton(
                        onClick = {
                            keyboard?.hide()
                            viewModel.search(query)
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    ) { Text("搜索") }
                }
                if (state.categories.isNotEmpty() && !state.isSearch) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.categories, key = { it.name + it.url }) { category ->
                            FilterChip(
                                selected = state.folderUrl == category.url,
                                onClick = { viewModel.openCategory(category) },
                                label = { Text(category.name) },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.items.isEmpty() && state.loading -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator()
                        Text(
                            "正在加载…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }

                state.error != null && state.items.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("加载失败", style = MaterialTheme.typography.titleMedium)
                        Text(
                            state.error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Row {
                            TextButton(onClick = viewModel::reload) { Text("重试") }
                            if (state.needsSearch) {
                                TextButton(onClick = { showSearch = true }) { Text("搜索") }
                            }
                            TextButton(onClick = { state.source?.let(onDiagnose) }) { Text("诊断书源") }
                            TextButton(onClick = { state.source?.let(onLogin) }) { Text("登录") }
                        }
                    }
                }

                state.items.isEmpty() && !state.loading -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            when {
                                state.needsSearch -> "这个书源没有发现分类"
                                state.unsupportedLegado -> "这个来源没有可用的发现或搜索规则"
                                state.isSearch -> "没有找到匹配的书籍"
                                else -> "这个分类暂时没有内容"
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            when {
                                state.needsSearch -> "在已导入的 Legado 书源中，部分来源只提供搜索接口。输入书名即可查找。"
                                state.unsupportedLegado -> "它可能使用了当前版本不支持的 JS 规则，或书源规则已经失效。可以运行诊断查看详情。"
                                state.isSearch -> "可以换个关键词，或检查来源规则是否匹配当前网页结构。"
                                else -> "可以切换上方其他分类，或重试加载。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Row(modifier = Modifier.padding(top = 8.dp)) {
                            if (state.needsSearch && !showSearch) {
                                TextButton(onClick = { showSearch = true }) { Text("搜索") }
                            }
                            if (!state.isSearch && !state.unsupportedLegado && !state.needsSearch) {
                                TextButton(onClick = viewModel::reload) { Text("重试") }
                            }
                            TextButton(onClick = { state.source?.let(onDiagnose) }) { Text("诊断书源") }
                            TextButton(onClick = { state.source?.let(onLogin) }) { Text("登录") }
                        }
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(104.dp),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.items, key = { it.url + it.title }) { item ->
                            BrowseCell(item) {
                                val info = state.source
                                if (item.isFolder) {
                                    viewModel.openFolder(item)
                                } else if (info != null) {
                                    onOpenRemote(info, item)
                                }
                            }
                        }
                        if (state.error != null) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        "加载更多失败：${state.error}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    TextButton(onClick = viewModel::retryLoadMore) {
                                        Text("重试加载更多")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.loading && state.items.isNotEmpty()) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .size(28.dp),
                )
            }
        }
    }
}

@Composable
private fun BrowseCell(item: SearchItem, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box {
            CoverImage(
                coverPath = null,
                coverUrl = item.cover,
                title = item.title,
                modifier = Modifier.fillMaxWidth().aspectRatio(0.7f),
            )
            if (item.isFolder) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Folder, contentDescription = null)
                }
            }
        }
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (!item.author.isNullOrBlank()) {
            Text(
                text = item.author,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
