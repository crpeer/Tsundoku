package app.tsundoku.reader.data.cache

import app.tsundoku.reader.domain.model.ChapterSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ChapterCacheRunnerTest {

    @Test
    fun skipsAlreadyCachedChapters() = runBlocking {
        val fetched = mutableListOf<Int>()
        val result = ChapterCacheRunner.run(
            items = listOf(summary(0, cached = false), summary(1, cached = true), summary(2, cached = false)),
            concurrency = 2,
            timeoutMs = 1_000,
            fetch = { fetched += it.index },
        )

        assertEquals(listOf(0, 2), fetched.sorted())
        assertEquals(2, result.succeeded)
        assertEquals(0, result.failed)
    }

    @Test
    fun concurrencyNeverExceedsConfiguredWindow() = runBlocking {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val result = ChapterCacheRunner.run(
            items = (0 until 6).map { summary(it, cached = false) },
            concurrency = 2,
            timeoutMs = 2_000,
            fetch = {
                val now = active.incrementAndGet()
                peak.accumulateAndGet(now) { current, candidate -> maxOf(current, candidate) }
                delay(40)
                active.decrementAndGet()
            },
        )

        assertEquals(2, peak.get())
        assertEquals(6, result.succeeded)
        assertEquals(0, active.get())
    }

    @Test
    fun timeoutAndFailureDoNotStopOtherChapters() = runBlocking {
        val failures = mutableListOf<Int>()
        val result = ChapterCacheRunner.run(
            items = (0 until 3).map { summary(it, cached = false) },
            concurrency = 3,
            timeoutMs = 60,
            fetch = { chapter ->
                when (chapter.index) {
                    0 -> delay(500)
                    1 -> throw IOException("规则不匹配")
                    else -> Unit
                }
            },
            onFailed = { chapter, _ -> synchronized(failures) { failures += chapter.index } },
        )

        assertEquals(1, result.succeeded)
        assertEquals(2, result.failed)
        assertEquals(listOf(0, 1), failures.sorted())
    }

    @Test
    fun cancellingTaskStopsWorkers() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val job = launch {
            try {
                ChapterCacheRunner.run(
                    items = listOf(summary(0, cached = false)),
                    concurrency = 1,
                    timeoutMs = 5_000,
                    fetch = {
                        started.complete(Unit)
                        delay(10_000)
                    },
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
        }

        withTimeout(1_000) { started.await() }
        job.cancel()
        withTimeout(1_000) { job.join() }
        assertTrue(cancelled)
    }

    private fun summary(index: Int, cached: Boolean): ChapterSummary = ChapterSummary(
        id = index.toLong() + 1,
        index = index,
        title = "第 ${index + 1} 章",
        url = "https://example.com/$index",
        cached = cached,
        read = false,
    )
}
