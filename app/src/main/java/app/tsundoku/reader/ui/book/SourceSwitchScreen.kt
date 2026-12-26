package app.tsundoku.reader.ui.book

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.data.source.BookSource
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.domain.model.Book
import app.tsundoku.reader.domain.model.BookDetails
import app.tsundoku.reader.domain.model.BookSourceInfo
import app.tsundoku.reader.domain.model.SearchItem
import app.tsundoku.reader.domain.model.SourceType
import app.tsundoku.reader.ui.common.CoverImage
import app.tsundoku.reader.ui.common.SectionTitle
import app.tsundoku.reader.ui.common.SourceAvatar
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class SourceSwitchViewModel(
    private val container: AppContainer,
    private val bookId: Long,
) : ViewModel() {

    data class Candidate(val source: BookSourceInfo, val item: SearchItem)

    data class State(
        val loading: Boolean = true,
        val book: Book? = null,
        val currentSourceName: String = "",
        val query: String = "",
        val sourceFilter: String = "",
        val sources: List<BookSourceInfo> = emptyList(),
        val sourcesLoading: Boolean = true,
        val candidates: List<Candidate> = emptyList(),
        val searchedSourceCount: Int = 0,
        val searching: Boolean = false,
        val searchingSourceId: Long? = null,
        val bulkSearching: Boolean = false,
        val bulkDone: Int = 0,
        val bulkTotal: Int = 0,
        val switching: Boolean = false,
        val switchingLabel: String? = null,
        val switched: Boolean = false,
        val error: String? = null,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var singleJob: Job? = null
    private var bulkJob: Job? = null

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val book = runCatching { container.library.bookOnce(bookId) }.getOrNull()
            if (book == null) {
                _state.update { it.copy(loading = false, sourcesLoading = false, error = "书籍不存在") }
                return@launch
            }
            if (book.sourceId == Book.LOCAL_SOURCE_ID) {
                _state.update { it.copy(loading = false, sourcesLoading = false, error = "本地书籍不能切换来源") }
                return@launch
            }
            val sourceName = runCatching { container.sources.sourceById(book.sourceId)?.info?.name }.getOrNull().orEmpty()
            _state.update {
                it.copy(
                    book = book,
                    currentSourceName = sourceName,
                    query = book.title,
                    loading = false,
                    error = null,
                )
            }
            val enabled = runCatching { container.sources.enabledSources() }.getOrDefault(emptyList())
            val searchable = withContext(Dispatchers.Default) {
                enabled.asSequence()
                    .filter { info -> info.id != book.sourceId && info.enabled && info.type != SourceType.LOCAL }
                    .mapNotNull { info ->
                        val source = runCatching { container.sources.build(info) }.getOrNull()
                        if (source?.supportsSearch == true) info else null
                    }
                    .toList()
            }
            _state.update { it.copy(sources = searchable, sourcesLoading = false) }
        }
    }

    fun onQueryChange(value: String) = _state.update { it.copy(query = value) }

    fun onSourceFilterChange(value: String) = _state.update { it.copy(sourceFilter = value) }

    fun searchSingle(sourceInfo: BookSourceInfo) {
        if (_state.value.switching) return
        val query = _state.value.query.trim()
        if (query.isEmpty()) {
            _state.update { it.copy(message = "请输入书名或关键词") }
            return
        }
        bulkJob?.cancel()
        singleJob?.cancel()
        singleJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    searching = true,
                    searchingSourceId = sourceInfo.id,
                    bulkSearching = false,
                    error = null,
                )
            }
            val source = withContext(Dispatchers.Default) { container.sources.build(sourceInfo) }
            if (source == null) {
                _state.update { it.copy(searching = false, searchingSourceId = null, message = "来源配置无法解析") }
                return@launch
            }
            val outcome = searchWithTimeout(source, query)
            if (!isActive) return@launch
            outcome.fold(
                onSuccess = { items ->
                    val additions = items.map { Candidate(sourceInfo, it) }
                    _state.update { current ->
                        current.copy(
                            candidates = (current.candidates + additions)
                                .distinctBy { it.source.id to it.item.url },
                            searchedSourceCount = current.searchedSourceCount + 1,
                            searching = false,
                            searchingSourceId = null,
                            message = if (items.isEmpty()) {
                                "「${sourceInfo.name}」没有找到匹配结果"
                            } else {
                                "「${sourceInfo.name}」找到 ${items.size} 条结果"
                            },
                        )
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            searching = false,
                            searchingSourceId = null,
                            message = "搜索失败：${error.message ?: "来源规则可能不匹配"}",
                        )
                    }
                },
            )
        }
    }

    fun searchAll() {
        if (_state.value.switching) return
        val query = _state.value.query.trim()
        if (query.isEmpty()) {
            _state.update { it.copy(message = "请输入书名或关键词") }
            return
        }
        singleJob?.cancel()
        bulkJob?.cancel()
        bulkJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    searching = true,
                    bulkSearching = true,
                    searchingSourceId = null,
                    candidates = emptyList(),
                    searchedSourceCount = 0,
                    bulkDone = 0,
                    bulkTotal = 0,
                    error = null,
                )
            }
            val infos = _state.value.sources
            val prepared = withContext(Dispatchers.Default) {
                infos.mapNotNull { info ->
                    val source = runCatching { container.sources.build(info) }.getOrNull()
                    if (source?.supportsSearch == true) info to source else null
                }
            }
            if (prepared.isEmpty()) {
                _state.update { it.copy(searching = false, bulkSearching = false, message = "没有可用的搜索来源") }
                return@launch
            }
            _state.update { it.copy(bulkTotal = prepared.size) }
            val semaphore = Semaphore(BULK_CONCURRENCY)
            var done = 0
            var successful = 0
            coroutineScope {
                prepared.forEach { (info, source) ->
                    launch {
                        semaphore.withPermit {
                            val items = try {
                                withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                                    withContext(Dispatchers.IO) { source.search(query, 1) }
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Throwable) {
                                null
                            }
                            if (!isActive) return@withPermit
                            done += 1
                            if (items != null) successful += 1
                            val additions = items.orEmpty().map { Candidate(info, it) }
                            _state.update { current ->
                                current.copy(
                                    candidates = if (additions.isEmpty()) {
                                        current.candidates
                                    } else {
                                        (current.candidates + additions)
                                            .distinctBy { it.source.id to it.item.url }
                                    },
                                    searchedSourceCount = successful,
                                    bulkDone = done,
                                )
                            }
                        }
                    }
                }
            }
            if (isActive) {
                _state.update {
                    it.copy(
                        searching = false,
                        bulkSearching = false,
                        message = "已搜索 $done 个可用来源，找到 ${it.candidates.size} 条候选",
                    )
                }
            }
        }
    }

    fun cancelSearch() {
        singleJob?.cancel()
        bulkJob?.cancel()
        _state.update {
            it.copy(
                searching = false,
                searchingSourceId = null,
                bulkSearching = false,
                message = "已停止搜索",
            )
        }
    }

    fun switchTo(candidate: Candidate) {
        if (_state.value.switching) return
        singleJob?.cancel()
        bulkJob?.cancel()
        viewModelScope.launch {
            _state.update {
                it.copy(
                    switching = true,
                    switchingLabel = "正在读取「${candidate.source.name}」的目录…",
                    searching = false,
                    searchingSourceId = null,
                    bulkSearching = false,
                    error = null,
                    message = null,
                )
            }
            val source = withContext(Dispatchers.Default) { container.sources.build(candidate.source) }
            if (source == null) {
                failSwitch("换源失败：来源配置无法解析")
                return@launch
            }
            val details = try {
                withTimeoutOrNull(DETAIL_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) { source.details(candidate.item.url) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            if (!isActive) return@launch
            var chapterFailure: Throwable? = null
            val chapters = try {
                withTimeoutOrNull(CHAPTER_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) { source.chapters(candidate.item.url) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                chapterFailure = error
                null
            }
            if (!isActive) return@launch
            if (chapters.isNullOrEmpty()) {
                failSwitch(
                    when {
                        chapterFailure != null -> "换源失败：${chapterFailure.message ?: "目录解析失败"}"
                        else -> "换源失败：没有解析到目录，该书源可能不匹配当前网页"
                    },
                )
                return@launch
            }
            val safeDetails = details ?: BookDetails(
                title = candidate.item.title,
                author = candidate.item.author,
                cover = candidate.item.cover,
                description = candidate.item.description,
                url = candidate.item.url,
            )
            val mapping = runCatching {
                container.sourceSwitch.switchBook(
                    bookId = bookId,
                    newSourceId = candidate.source.id,
                    details = safeDetails.copy(url = candidate.item.url),
                    remoteChapters = chapters,
                )
            }.getOrNull()
            if (mapping == null) {
                failSwitch("换源失败：无法写入新目录")
                return@launch
            }
            runCatching { container.meta.sync(bookId) }
            if (!isActive) return@launch
            _state.update {
                it.copy(switching = false, switchingLabel = null, switched = true)
            }
        }
    }

    private fun failSwitch(message: String) {
        _state.update {
            it.copy(switching = false, switchingLabel = null, message = message)
        }
    }

    private suspend fun searchWithTimeout(source: BookSource, keyword: String): Result<List<SearchItem>> =
        try {
            val items = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { source.search(keyword, 1) }
            }
                ?: throw IllegalStateException("搜索超时（${SEARCH_TIMEOUT_MS / 1000} 秒）")
            Result.success(items)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(error)
        }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private companion object {
        const val SEARCH_TIMEOUT_MS = 12_000L
        const val DETAIL_TIMEOUT_MS = 12_000L
        const val CHAPTER_TIMEOUT_MS = 18_000L
        const val BULK_CONCURRENCY = 10
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceSwitchScreen(
    bookId: Long,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val viewModel = appViewModel { SourceSwitchViewModel(it, bookId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingCandidate by remember { mutableStateOf<SourceSwitchViewModel.Candidate?>(null) }
    var confirmBulk by remember { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    LaunchedEffect(state.switched) {
        if (state.switched) onDone()
    }

    val visibleSources = remember(state.sources, state.sourceFilter) {
        val filter = state.sourceFilter.trim()
        if (filter.isEmpty()) {
            state.sources
        } else {
            state.sources.filter { it.name.contains(filter, ignoreCase = true) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("换源") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        when {
            state.loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
            }

            state.book == null -> {
                Column(
                    modifier = Modifier.fillMaxSize().padding(padding).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(state.error ?: "书籍不存在", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onBack) { Text("返回") }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(bottom = 32.dp),
                ) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(
                                text = state.book?.title.orEmpty(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "当前来源：${state.currentSourceName.ifBlank { "已失效来源" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = state.query,
                            onValueChange = viewModel::onQueryChange,
                            label = { Text("书名 / 关键词") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }

                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    if (state.sources.size > BULK_CONFIRM_THRESHOLD) {
                                        confirmBulk = true
                                    } else {
                                        viewModel.searchAll()
                                    }
                                },
                                enabled = !state.searching && !state.switching && state.query.isNotBlank() && state.sources.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.SwapHoriz, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("搜索全部来源（${state.sources.size}）")
                            }
                            if (state.searching) {
                                TextButton(onClick = viewModel::cancelSearch) { Text("停止") }
                            }
                        }
                    }

                    if (state.bulkSearching) {
                        item {
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                                LinearProgressIndicator(
                                    progress = {
                                        if (state.bulkTotal > 0) {
                                            state.bulkDone.toFloat() / state.bulkTotal.toFloat()
                                        } else {
                                            0f
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = "已搜索 ${state.bulkDone}/${state.bulkTotal} · 候选 ${state.candidates.size} 条",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                    }

                    if (state.candidates.isNotEmpty()) {
                        item { SectionTitle("候选结果（${state.candidates.size}）", Modifier.padding(horizontal = 16.dp)) }
                        items(state.candidates, key = { "${it.source.id}:${it.item.url}" }) { candidate ->
                            CandidateRow(
                                candidate = candidate,
                                enabled = !state.switching,
                                onClick = { pendingCandidate = candidate },
                            )
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    } else if (!state.bulkSearching && state.searchedSourceCount > 0) {
                        item {
                            Text(
                                text = "还没有找到候选，可以换个关键词或指定一个来源。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }

                    item {
                        SectionTitle("按来源搜索", Modifier.padding(horizontal = 16.dp))
                    }
                    item {
                        OutlinedTextField(
                            value = state.sourceFilter,
                            onValueChange = viewModel::onSourceFilterChange,
                            label = { Text("筛选来源名称") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }

                    if (state.sourcesLoading) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                                Text(
                                    "正在筛选可用来源…",
                                    modifier = Modifier.padding(start = 10.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    } else if (visibleSources.isEmpty()) {
                        item {
                            Text(
                                text = if (state.sources.isEmpty()) {
                                    "没有可用的搜索来源（需要已启用且带搜索规则的来源）"
                                } else {
                                    "没有匹配的来源名称"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    } else {
                        items(visibleSources, key = { it.id }) { source ->
                            SourcePickRow(
                                source = source,
                                searching = state.searchingSourceId == source.id,
                                enabled = !state.searching && !state.switching,
                                onClick = { viewModel.searchSingle(source) },
                            )
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }

                    item {
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }

    pendingCandidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = { pendingCandidate = null },
            title = { Text("切换到「${candidate.source.name}」？") },
            text = {
                Text(
                    "将保留阅读进度、书签和批注，并尽量按章节标题或阅读比例映射到新目录。" +
                        "旧来源已缓存的章节正文会被清除。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingCandidate = null
                    viewModel.switchTo(candidate)
                }) { Text("确认换源") }
            },
            dismissButton = {
                TextButton(onClick = { pendingCandidate = null }) { Text("取消") }
            },
        )
    }

    if (confirmBulk) {
        AlertDialog(
            onDismissRequest = { confirmBulk = false },
            title = { Text("搜索全部来源") },
            text = {
                Text(
                    "将搜索 ${state.sources.size} 个带搜索规则且已启用的来源。来源较多时可能耗时并触发部分站点限制，过程中可随时停止。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmBulk = false
                    viewModel.searchAll()
                }) { Text("开始搜索") }
            },
            dismissButton = {
                TextButton(onClick = { confirmBulk = false }) { Text("取消") }
            },
        )
    }

    if (state.switching) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在换源") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Text(
                        text = state.switchingLabel ?: "正在读取新来源目录…",
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            },
            confirmButton = {},
        )
    }
}

@Composable
private fun CandidateRow(
    candidate: SourceSwitchViewModel.Candidate,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CoverImage(
            coverPath = null,
            coverUrl = candidate.item.cover,
            title = candidate.item.title,
            modifier = Modifier.width(56.dp).aspectRatio(0.7f),
            corner = 8,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = candidate.item.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!candidate.item.author.isNullOrBlank()) {
                Text(
                    text = candidate.item.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = candidate.source.name,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            candidate.item.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun SourcePickRow(
    source: BookSourceInfo,
    searching: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SourceAvatar(source, Modifier.size(38.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = source.type.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (searching) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp))
        } else {
            Text(
                text = "搜索",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private const val BULK_CONFIRM_THRESHOLD = 30
