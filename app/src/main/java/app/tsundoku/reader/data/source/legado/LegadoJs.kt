package app.tsundoku.reader.data.source.legado

import app.tsundoku.reader.data.net.NetworkClient
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Legado 规则内的 JavaScript 求值器。 */
interface LegadoJs {
    fun evaluate(script: String, variables: Map<String, String?> = emptyMap()): String?
    fun getVariable(name: String): String? = null
    fun putVariable(name: String, value: String) {}

    object Noop : LegadoJs {
        override fun evaluate(script: String, variables: Map<String, String?>): String? = null
    }
}

/**
 * 基于 Rhino 的受限 JS 引擎：
 * - 禁止脚本访问任意 Java 类；
 * - 只提供 ajax/getCookie/编码/哈希等少量安全函数；
 * - 通过指令计数限制死循环执行时间。
 */
class RhinoLegadoJs(private val network: NetworkClient) : LegadoJs {

    private val store = ConcurrentHashMap<String, String>()

    override fun getVariable(name: String): String? = store[name]

    override fun putVariable(name: String, value: String) {
        store[name] = value
    }

    override fun evaluate(script: String, variables: Map<String, String?>): String? {
        val code = script.trim()
        if (code.isEmpty() || code.length > MAX_SCRIPT_CHARS) return null
        // Do not let timed-out scripts accumulate an unbounded number of worker threads.
        // Keep the concrete FutureTask reference: it is both Future and Runnable,
        // which lets ThreadPoolExecutor.remove() remove a timed-out queued task.
        val task = FutureTask<String?> { evaluateInternal(code, variables) }
        try {
            sharedExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            return null
        }
        return try {
            task.get(MAX_EVAL_MILLIS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            task.cancel(true)
            sharedExecutor.remove(task)
            Thread.currentThread().interrupt()
            null
        } catch (_: Throwable) {
            task.cancel(true)
            // Cancellation does not automatically remove a queued task.
            // Free the bounded queue slot immediately instead of waiting for a worker.
            sharedExecutor.remove(task)
            null
        }
    }

    private fun evaluateInternal(code: String, variables: Map<String, String?>): String? {
        val factory = SandboxContextFactory(
            deadlineNanos = System.nanoTime() + MAX_EVAL_NANOS,
        )
        val cx = factory.enterContext()
        return try {
            val scope = cx.initStandardObjects()
            removeUnsafeGlobals(scope)
            installBridge(
                cx,
                scope,
                variables["baseUrl"].orEmpty(),
                variables["source"].orEmpty().ifBlank { variables["baseUrl"].orEmpty() },
            )
            variables.forEach { (key, value) ->
                if (key !in RESERVED_NAMES) putValue(cx, scope, key, value)
            }
            putValue(cx, scope, "result", variables["result"].orEmpty())
            putValue(cx, scope, "baseUrl", variables["baseUrl"].orEmpty())
            putValue(cx, scope, "src", variables["baseUrl"].orEmpty())
            putValue(cx, scope, "key", variables["key"].orEmpty())
            putValue(cx, scope, "searchKey", variables["key"].orEmpty())
            val pageValue = variables["page"]?.toIntOrNull() ?: variables["page"] ?: ""
            ScriptableObject.putProperty(scope, "page", pageValue)

            val hasReturn = RETURN_PATTERN.containsMatchIn(code)
            val evaluatedCode = if (hasReturn) "(function(){\n$code\n})()" else code
            val evaluated = cx.evaluateString(scope, evaluatedCode, "legado.js", 1, null)
            if (hasReturn && (evaluated === Undefined.instance || evaluated === Context.getUndefinedValue())) {
                // Preserve JavaScript's explicit `return undefined` as its string form.
                return "undefined"
            }
            if (evaluated != null && evaluated !== Undefined.instance && evaluated !== Context.getUndefinedValue()) {
                return Context.toString(evaluated).trim()
            }
            val result = ScriptableObject.getProperty(scope, "result")
            if (result == null || result === Scriptable.NOT_FOUND || result === Undefined.instance) return null
            return Context.toString(result).trim()
        } catch (_: Throwable) {
            null
        } finally {
            Context.exit()
        }
    }

    private fun removeUnsafeGlobals(scope: Scriptable) {
        for (name in UNSAFE_GLOBALS) ScriptableObject.deleteProperty(scope, name)
    }

    private fun putValue(cx: Context, scope: Scriptable, name: String, value: String?) {
        ScriptableObject.putProperty(
            scope,
            name,
            if (value == null) Undefined.instance else value,
        )
    }

    private fun installBridge(cx: Context, scope: Scriptable, baseUrl: String, sourceOrigin: String) {
        val javaObject = cx.newObject(scope)
        fun bind(name: String, fn: (Array<out Any?>) -> Any?) {
            val function: BaseFunction = object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any? =
                    fn(args)
            }
            ScriptableObject.putProperty(javaObject, name, function)
        }
        bind("ajax") { args ->
            val raw = args.firstOrNull()?.toString().orEmpty().trim()
            if (raw.isEmpty()) return@bind ""
            val url = absoluteUrl(raw.substringBefore(",{").trim(), baseUrl)
            // Preserve same-site source behavior, but never attach cookies from
            // unrelated logged-in sites to a script-controlled cross-host request.
            runCatching {
                network.requestBlocking(url, includeCookies = sameHost(sourceOrigin, url))
            }.getOrDefault("")
        }
        bind("getCookie") { args ->
            val url = absoluteUrl(args.firstOrNull()?.toString().orEmpty().trim(), baseUrl)
            if (sameHost(sourceOrigin, url)) network.cookieHeader(url) else ""
        }
        bind("put") { args ->
            val key = args.getOrNull(0)?.toString().orEmpty()
            if (key.isNotEmpty()) store[key] = args.getOrNull(1)?.toString().orEmpty()
            Undefined.instance
        }
        bind("get") { args ->
            store[args.firstOrNull()?.toString().orEmpty()]?.let { it.toString() } ?: Undefined.instance
        }
        bind("log") { Undefined.instance }
        bind("toast") { Undefined.instance }
        bind("htmlFormat") { args -> args.firstOrNull()?.toString().orEmpty() }
        bind("base64Encode") { args ->
            Base64.getEncoder().encodeToString(args.firstOrNull()?.toString().orEmpty().toByteArray(Charsets.UTF_8))
        }
        bind("base64Decode") { args ->
            runCatching {
                String(Base64.getDecoder().decode(args.firstOrNull()?.toString().orEmpty()), Charsets.UTF_8)
            }.getOrDefault("")
        }
        bind("md5Encode") { args -> md5(args.firstOrNull()?.toString().orEmpty(), 32) }
        bind("md5Encode16") { args -> md5(args.firstOrNull()?.toString().orEmpty(), 16) }
        ScriptableObject.putProperty(scope, "java", javaObject)
    }

    private fun sameHost(baseUrl: String, targetUrl: String): Boolean = runCatching {
        val source = URI(baseUrl).host?.lowercase()
        val target = URI(targetUrl).host?.lowercase()
        source != null && source == target
    }.getOrDefault(false)

    private fun absoluteUrl(raw: String, baseUrl: String): String {
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return runCatching { URI(baseUrl).resolve(raw).toString() }.getOrDefault(raw)
    }

    private fun md5(value: String, length: Int): String {
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return if (length == 16) hex.substring(8, 24) else hex
    }

    private class SandboxContextFactory(
        private val deadlineNanos: Long,
    ) : ContextFactory() {
        override fun makeContext(): Context {
            val cx = super.makeContext()
            cx.optimizationLevel = -1
            cx.instructionObserverThreshold = 8_000
            cx.languageVersion = Context.VERSION_ES6
            cx.setClassShutter(ClassShutter { false })
            return cx
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            if (System.nanoTime() > deadlineNanos) {
                throw IllegalStateException("JavaScript 执行超时")
            }
        }
    }

    private companion object {
        val sharedExecutor = ThreadPoolExecutor(
            2,
            2,
            0L,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(16),
            { runnable -> Thread(runnable, "legado-js").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
        const val MAX_EVAL_NANOS = 3_000_000_000L
        const val MAX_EVAL_MILLIS = 3_200L
        const val MAX_SCRIPT_CHARS = 32_000

        val UNSAFE_GLOBALS = listOf(
            "Packages", "java", "javax", "org", "com", "edu", "net",
            "JavaAdapter", "importClass", "importPackage", "getClass",
        )
        val RESERVED_NAMES = setOf("result", "baseUrl", "src", "key", "searchKey", "page", "java")
        val RETURN_PATTERN = Regex("""(^|[;{}\s])return(?=\s|;|$)""")
    }
}
