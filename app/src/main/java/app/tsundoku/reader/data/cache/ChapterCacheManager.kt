package app.tsundoku.reader.data.cache

import app.tsundoku.reader.data.repo.LibraryRepository
import app.tsundoku.reader.data.source.SourceManager
import app.tsundoku.reader.domain.model.ChapterSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

enum class ChapterCacheStatus {
    PREPARING,
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED,
}

/** 一本远端书的离线缓存任务快照。 */
data class ChapterCacheTask(
    val bookId: Long,
    val bookTitle: String = "",
    val status: ChapterCacheStatus = ChapterCacheStatus.PREPARING,
    val totalChapters: Int = 0,
    val cachedChapters: Int = 0,
    val pendingChapters: Int = 0,
    val processedChapters: Int = 0,
    val succeededChapters: Int = 0,
    val failedChapters: Int = 0,
    val currentChapterTitle: String? = null,
    val failures: List<String> = emptyList(),
    val message: String? = null,
) {
    val isRunning: Boolean
        get() = status == ChapterCacheStatus.PREPARING || status == ChapterCacheStatus.RUNNING

    val progress: Float
        get() = when {
            pendingChapters > 0 -> processedChapters.toFloat() / pendingChapters
            status == ChapterCacheStatus.COMPLETED -> 1f
            else -> 0f
        }.coerceIn(0f, 1f)
}

/**
 * 应用级章节缓存调度器。
 *
 * 任务不依赖页面 ViewModel，退出缓存页或切换页面后仍可在后台完成；同一时间只跑一本书，
 * 每本书重启任务时会自动跳过已缓存章节，失败章节可再次点击继续重试。
 */
class ChapterCacheManager(
    private val library: LibraryRepository,
    private val sources: SourceManager,
    private val scope: CoroutineScope,
    private val concurrency: Int = DEFAULT_CONCURRENCY,
    private val chapterTimeoutMs: Long = DEFAULT_CHAPTER_TIMEOUT_MS,
) {
    private val lock = Any()
    private val _state = MutableStateFlow<ChapterCacheTask?>(null)
    val state: StateFlow<ChapterCacheTask?> = _state.asStateFlow()

    private var generation = 0L
    private var job: Job? = null

    fun isRunningFor(bookId: Long): Boolean = synchronized(lock) {
        val current = _state.value
        current?.bookId == bookId && current.isRunning
    }

    /** 启动或继续缓存；已有任务运行时返回 false。 */
    fun start(bookId: Long): Boolean {
        var startedGeneration = 0L
        synchronized(lock) {
            if (_state.value?.isRunning == true) return false
            generation += 1
            startedGeneration = generation
            job?.cancel()
            _state.value = ChapterCacheTask(
                bookId = bookId,
                status = ChapterCacheStatus.PREPARING,
                message = "正在准备缓存…",
            )
            job = scope.launch { runTask(bookId, startedGeneration) }
        }
        return true
    }

    /** 取消当前任务（或指定书的当前任务）。任务状态会立刻变为已取消。 */
    fun cancel(bookId: Long? = null): Boolean = cancelInternal(bookId) != null

    suspend fun cancelAndWait(bookId: Long? = null) {
        cancelInternal(bookId)?.join()
    }

    /** 取消该书正在执行的任务并清空其已缓存正文，不影响书架记录、进度和批注。 */
    suspend fun clearBook(bookId: Long) {
        cancelInternal(bookId)?.join()
        library.clearCachedContent(bookId)
        synchronized(lock) {
            if (_state.value?.bookId == bookId && _state.value?.isRunning != true) {
                _state.value = null
            }
        }
    }

    private fun cancelInternal(bookId: Long?): Job? = synchronized(lock) {
        val current = _state.value ?: return null
        if (bookId != null && current.bookId != bookId) return null
        val target = job
        if (!current.isRunning) {
            // 已标记取消但底层阻塞调用可能还在收尾；返回它，让清空/删除操作等待彻底停下。
            return target?.takeIf { it.isActive }
        }
        generation += 1
        _state.value = current.copy(
            status = ChapterCacheStatus.CANCELLED,
            currentChapterTitle = null,
            message = cancelMessage(current),
        )
        target?.cancel()
        target
    }

    private suspend fun runTask(bookId: Long, taskGeneration: Long) {
        try {
            val book = library.bookOnce(bookId) ?: run {
                failTask(taskGeneration, bookId, "书籍不存在，可能已从书架移除")
                return
            }
            if (book.isLocal) {
                failTask(taskGeneration, bookId, "本地书籍无需缓存")
                return
            }
            updateTask(taskGeneration, bookId) {
                it.copy(bookTitle = book.title, message = "正在读取章节目录…")
            }
            val chapters = library.chapterSummariesOnce(bookId)
            if (chapters.isEmpty()) {
                failTask(taskGeneration, bookId, "这本书没有可缓存的章节")
                return
            }
            val source = runCatching { sources.sourceById(book.sourceId) }.getOrNull() ?: run {
                failTask(taskGeneration, bookId, "来源不存在或已停用，无法缓存正文")
                return
            }
            val cachedAtStart = chapters.count { it.cached }
            val pendingCount = chapters.count { !it.cached }
            updateTask(taskGeneration, bookId) {
                it.copy(
                    bookTitle = book.title,
                    status = ChapterCacheStatus.RUNNING,
                    totalChapters = chapters.size,
                    cachedChapters = cachedAtStart,
                    pendingChapters = pendingCount,
                    message = null,
                )
            }
            if (pendingCount == 0) {
                updateTask(taskGeneration, bookId) {
                    it.copy(status = ChapterCacheStatus.COMPLETED, message = "所有章节都已缓存")
                }
                return
            }

            ChapterCacheRunner.run(
                items = chapters,
                concurrency = concurrency,
                timeoutMs = chapterTimeoutMs,
                fetch = { chapter ->
                    if (chapter.url.isBlank()) throw IOException("章节缺少地址")
                    val html = source.content(chapter.url)
                    if (html.isBlank()) throw IOException("正文为空")
                    val changed = library.cacheContent(bookId, chapter.index, html)
                    if (changed == 0) throw IOException("章节已不存在")
                },
                onStarted = { chapter ->
                    updateTask(taskGeneration, bookId) {
                        it.copy(currentChapterTitle = chapter.displayTitle())
                    }
                },
                onSucceeded = {
                    updateTask(taskGeneration, bookId) {
                        it.copy(
                            cachedChapters = it.cachedChapters + 1,
                            processedChapters = it.processedChapters + 1,
                            succeededChapters = it.succeededChapters + 1,
                        )
                    }
                },
                onFailed = { chapter, error ->
                    val detail = "${chapter.displayTitle()}：${error.userMessage()}"
                    updateTask(taskGeneration, bookId) {
                        it.copy(
                            processedChapters = it.processedChapters + 1,
                            failedChapters = it.failedChapters + 1,
                            failures = (it.failures + detail).takeLast(MAX_FAILURE_DETAILS),
                        )
                    }
                },
            )

            updateTask(taskGeneration, bookId) { current ->
                val message = when {
                    current.failedChapters > 0 ->
                        "缓存结束：新增 ${current.succeededChapters} 章，失败 ${current.failedChapters} 章"
                    else -> "缓存完成：新增 ${current.succeededChapters} 章"
                }
                current.copy(
                    status = ChapterCacheStatus.COMPLETED,
                    currentChapterTitle = null,
                    message = message,
                )
            }
        } catch (_: CancellationException) {
            // cancelInternal 已写入取消状态；若任务被外部 scope 取消，则在下面补写一次。
            synchronized(lock) {
                val current = _state.value
                if (generation == taskGeneration && current?.bookId == bookId && current.isRunning) {
                    _state.value = current.copy(
                        status = ChapterCacheStatus.CANCELLED,
                        currentChapterTitle = null,
                        message = cancelMessage(current),
                    )
                }
            }
        } catch (error: Throwable) {
            failTask(taskGeneration, bookId, "缓存失败：${error.userMessage()}")
        }
    }

    private fun updateTask(
        taskGeneration: Long,
        bookId: Long,
        transform: (ChapterCacheTask) -> ChapterCacheTask,
    ) {
        synchronized(lock) {
            val current = _state.value ?: return
            if (generation != taskGeneration || current.bookId != bookId) return
            _state.value = transform(current)
        }
    }

    private fun failTask(taskGeneration: Long, bookId: Long, message: String) {
        updateTask(taskGeneration, bookId) {
            it.copy(
                status = ChapterCacheStatus.FAILED,
                currentChapterTitle = null,
                message = message,
            )
        }
    }

    private fun cancelMessage(task: ChapterCacheTask): String = when {
        task.succeededChapters > 0 && task.failedChapters > 0 ->
            "已取消：新增 ${task.succeededChapters} 章，失败 ${task.failedChapters} 章"
        task.succeededChapters > 0 -> "已取消：新增 ${task.succeededChapters} 章"
        else -> "已取消缓存"
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 2
        const val DEFAULT_CHAPTER_TIMEOUT_MS = 30_000L
        private const val MAX_FAILURE_DETAILS = 6
    }
}

internal data class CacheRunResult(val succeeded: Int, val failed: Int)

/** 纯协程调度核心：固定并发窗口、逐章超时、跳过已缓存项并支持整体取消。 */
internal object ChapterCacheRunner {
    suspend fun run(
        items: List<ChapterSummary>,
        concurrency: Int,
        timeoutMs: Long,
        fetch: suspend (ChapterSummary) -> Unit,
        onStarted: (ChapterSummary) -> Unit = {},
        onSucceeded: (ChapterSummary) -> Unit = {},
        onFailed: (ChapterSummary, Throwable) -> Unit = { _, _ -> },
    ): CacheRunResult = coroutineScope {
        val pending = items.filterNot { it.cached }
        if (pending.isEmpty()) return@coroutineScope CacheRunResult(0, 0)
        val cursor = AtomicInteger(0)
        val succeeded = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val workerCount = minOf(concurrency.coerceAtLeast(1), pending.size)
        val workers = List(workerCount) {
            launch {
                while (isActive) {
                    val position = cursor.getAndIncrement()
                    if (position >= pending.size) break
                    val chapter = pending[position]
                    onStarted(chapter)
                    val failure = try {
                        val done = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { fetch(chapter) }
                        if (done == null) IOException("章节加载超时（${timeoutMs / 1000} 秒）") else null
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        error
                    }
                    if (failure == null) {
                        succeeded.incrementAndGet()
                        onSucceeded(chapter)
                    } else {
                        failed.incrementAndGet()
                        onFailed(chapter, failure)
                    }
                }
            }
        }
        workers.joinAll()
        CacheRunResult(succeeded.get(), failed.get())
    }
}

private fun ChapterSummary.displayTitle(): String =
    title.trim().ifBlank { "第 ${index + 1} 章" }.take(40)

private fun Throwable.userMessage(): String =
    message?.trim()?.takeIf { it.isNotEmpty() } ?: this::class.simpleName ?: "未知错误"
