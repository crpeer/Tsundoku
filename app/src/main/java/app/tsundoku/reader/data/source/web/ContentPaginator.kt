package app.tsundoku.reader.data.source.web

import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * 章节内的「正文分页」抓取。
 *
 * 章节（Chapter）≠ 正文分页（Content Page）：一个章节在站点上可能被拆成
 * `第1页 → 第2页 → 第3页`，必须全部合并后再交给阅读器，翻到末尾才进下一章。
 *
 * 防护：
 * - 只跟随 http/https，且默认要求与起始页同主机（不跨域）
 * - URL 去重（防 A→B→A 死循环）
 * - 最大页数上限
 * - 任一分页步骤失败都会标记为不完整；调用方不得把部分正文当作完整章节缓存
 */
object ContentPaginator {

    const val DEFAULT_MAX_PAGES = 8
    const val MAX_TOTAL_CONTENT_BYTES = 16 * 1024 * 1024

    data class ParsedPage(val html: String, val nextUrl: String?)

    data class Result(
        val html: String,
        val pages: Int,
        val lastUrl: String,
        val errors: List<String> = emptyList(),
        val truncated: Boolean = false,
    )

    /**
     * @param firstUrl 章节首页地址
     * @param fetch 真正的网络请求（便于单测替换）
     * @param parse 把页面 HTML 解析成「正文 HTML + 下一页地址」
     */
    suspend fun collect(
        firstUrl: String,
        maxPages: Int = DEFAULT_MAX_PAGES,
        fetch: suspend (url: String) -> String,
        parse: (html: String, url: String) -> ParsedPage,
        sameHostOnly: Boolean = true,
    ): Result {
        val html = StringBuilder()
        val visited = LinkedHashSet<String>()
        val errors = mutableListOf<String>()
        var current = firstUrl
        var pages = 0
        var totalBytes = 0
        var truncated = false

        while (true) {
            if (pages >= maxPages) {
                truncated = true
                break
            }
            if (!visited.add(current)) {
                errors += "正文分页出现循环地址：$current"
                truncated = true
                break
            }
            if (!isSupportedScheme(current)) {
                errors += "下一页地址不受支持：$current"
                truncated = true
                break
            }
            if (sameHostOnly && pages > 0 && !sameHost(firstUrl, current)) {
                errors += "下一页不在同一站点：$current"
                truncated = true
                break
            }

            val pageHtml = try {
                fetch(current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                errors += "第 ${pages + 1} 页加载失败：${error.message ?: error.javaClass.simpleName}"
                truncated = true
                break
            }
            if (pageHtml.isBlank()) {
                errors += "第 ${pages + 1} 页内容为空"
                truncated = true
                break
            }
            val pageBytes = pageHtml.toByteArray(Charsets.UTF_8).size
            if (pageBytes > MAX_TOTAL_CONTENT_BYTES - totalBytes) {
                errors += "正文分页累计内容超过 ${MAX_TOTAL_CONTENT_BYTES / (1024 * 1024)} MB 上限，已停止加载"
                truncated = true
                break
            }
            totalBytes += pageBytes

            val parsed = try {
                parse(pageHtml, current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                errors += "第 ${pages + 1} 页解析失败：${error.message ?: error.javaClass.simpleName}"
                truncated = true
                break
            }
            if (parsed.html.isBlank()) {
                errors += "第 ${pages + 1} 页未解析出正文内容"
                truncated = true
                break
            }
            html.append(parsed.html)
            pages++

            val next = parsed.nextUrl?.trim().orEmpty()
            if (next.isEmpty()) break
            if (next == current) {
                errors += "正文分页返回了当前页地址：$current"
                truncated = true
                break
            }
            current = next
        }

        return Result(
            html = html.toString(),
            pages = pages,
            lastUrl = current,
            errors = errors,
            truncated = truncated,
        )
    }

    fun sameHost(a: String, b: String): Boolean = runCatching {
        val hostA = URI(a).host?.lowercase()
        val hostB = URI(b).host?.lowercase()
        hostA != null && hostA == hostB
    }.getOrDefault(false)

    private fun isSupportedScheme(url: String): Boolean =
        url.startsWith("http://") || url.startsWith("https://")
}
