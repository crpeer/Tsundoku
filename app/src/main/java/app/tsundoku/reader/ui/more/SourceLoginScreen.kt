package app.tsundoku.reader.ui.more

import android.webkit.CookieManager
import android.graphics.Color
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tsundoku.reader.data.source.SourceLoginInfo
import app.tsundoku.reader.di.AppContainer
import app.tsundoku.reader.ui.common.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SourceLoginViewModel(
    private val container: AppContainer,
    private val sourceId: Long,
) : ViewModel() {

    private val sourceNetwork = container.network.forSource(sourceId)

    data class State(
        val loading: Boolean = true,
        val sourceName: String = "",
        val url: String = "",
        val headers: Map<String, String> = emptyMap(),
        val cookieCount: Int = 0,
        val allowedCookieHosts: Set<String> = emptySet(),
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val info = runCatching {
                container.sources.sourcesOnce().firstOrNull { it.id == sourceId }
            }.getOrNull()
            if (info == null) {
                _state.update { it.copy(loading = false, error = "来源不存在") }
                return@launch
            }
            val page = SourceLoginInfo.resolve(info)
            if (page.url.isNullOrBlank()) {
                _state.update {
                    it.copy(loading = false, sourceName = info.name, error = "该来源没有可用的登录地址")
                }
                return@launch
            }
            _state.update {
                it.copy(
                    loading = false,
                    sourceName = info.name,
                    url = page.url,
                    headers = page.headers,
                    allowedCookieHosts = page.allowedCookieHosts,
                    cookieCount = sourceNetwork.cookiesFor(page.url).size,
                )
            }
        }
    }

    fun setUrl(value: String) {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return
        val normalized = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val host = runCatching { java.net.URI(normalized).host?.lowercase() }.getOrNull()
        _state.update {
            it.copy(
                url = normalized,
                // Editing the login URL is an explicit trust decision for that host.
                allowedCookieHosts = if (host == null) it.allowedCookieHosts else it.allowedCookieHosts + host,
                cookieCount = sourceNetwork.cookiesFor(normalized).size,
            )
        }
    }

    fun onPageCookies(url: String, cookieHeader: String) {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull()
        val allowed = _state.value.allowedCookieHosts
        // Login pages can redirect to external identity providers. Do not import
        // their cookies into this source unless the user explicitly added that host.
        if (host == null || host !in allowed) return
        if (cookieHeader.isNotBlank()) sourceNetwork.importCookies(url, cookieHeader)
        val count = sourceNetwork.cookiesFor(url).size
        _state.update { it.copy(cookieCount = count) }
    }

    fun clearCookies() {
        sourceNetwork.clearCookies()
        _state.update { it.copy(cookieCount = 0) }
    }
}


/**
 * CookieManager does not expose a per-WebView or per-source store. Expire cookies
 * visible to the current URL instead of globally clearing every WebView session.
 */
private fun clearVisibleCookiesForUrl(url: String) {
    val manager = CookieManager.getInstance()
    val uri = android.net.Uri.parse(url)
    if (uri.host.isNullOrBlank()) return
    val names = manager.getCookie(url).orEmpty()
        .split(';')
        .map { it.trim().substringBefore('=').trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    val path = uri.path.orEmpty()
    val paths = buildList {
        add("/")
        if (path.isNotBlank()) {
            add(path)
            var current = path.substringBeforeLast('/', "").ifBlank { "/" }
            while (current != "/") {
                add(current)
                current = current.substringBeforeLast('/', "").ifBlank { "/" }
            }
        }
    }.distinct()
    for (name in names) {
        for (cookiePath in paths) {
            manager.setCookie(url, "$name=; Max-Age=0; Path=$cookiePath")
        }
    }
    manager.flush()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceLoginScreen(
    sourceId: Long,
    onBack: () -> Unit,
) {
    val viewModel = appViewModel { SourceLoginViewModel(it, sourceId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var requestedUrl by remember { mutableStateOf<String?>(null) }
    var showAddress by remember { mutableStateOf(false) }
    var showClear by remember { mutableStateOf(false) }
    var urlDraft by remember(state.url) { mutableStateOf(state.url) }

    BackHandler {
        val web = webViewRef
        if (web != null && web.canGoBack()) web.goBack() else onBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { webViewRef?.destroy() }
            webViewRef = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "登录 · ${state.sourceName.ifBlank { "书源" }}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "在页面填写账号密码，登录后自动保存 Cookie",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        urlDraft = state.url
                        showAddress = true
                    }) {
                        Icon(Icons.Outlined.Edit, contentDescription = "修改登录地址")
                    }
                    TextButton(onClick = {
                        val web = webViewRef
                        if (web != null) {
                            val current = web.url ?: state.url
                            val header = CookieManager.getInstance().getCookie(current).orEmpty()
                            viewModel.onPageCookies(current, header)
                        }
                        onBack()
                    }) { Text("完成") }
                },
            )
        },
    ) { padding ->
        when {
            state.loading -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            state.error != null -> Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(state.error.orEmpty(), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onBack) { Text("返回") }
            }

            else -> Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        factory = { context ->
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.loadsImagesAutomatically = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                setBackgroundColor(Color.WHITE)
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView,
                                        request: WebResourceRequest,
                                    ): Boolean {
                                        val scheme = request.url.scheme?.lowercase()
                                        return scheme != "http" && scheme != "https"
                                    }

                                    override fun onPageFinished(view: WebView, url: String) {
                                        super.onPageFinished(view, url)
                                        val header = CookieManager.getInstance().getCookie(url).orEmpty()
                                        viewModel.onPageCookies(url, header)
                                    }

                                    override fun onReceivedError(
                                        view: WebView,
                                        request: WebResourceRequest,
                                        error: WebResourceError,
                                    ) {
                                        super.onReceivedError(view, request, error)
                                    }
                                }
                                webViewRef = this
                            }
                        },
                        update = { webView ->
                            if (state.url.isNotBlank() && requestedUrl != state.url) {
                                requestedUrl = state.url
                                webView.loadUrl(state.url)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "已同步 ${state.cookieCount} 个 Cookie",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showClear = true }) { Text("清除登录状态") }
                }
            }
        }
    }

    if (showAddress) {
        AlertDialog(
            onDismissRequest = { showAddress = false },
            title = { Text("登录页地址") },
            text = {
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showAddress = false
                    viewModel.setUrl(urlDraft)
                }) { Text("打开") }
            },
            dismissButton = {
                TextButton(onClick = { showAddress = false }) { Text("取消") }
            },
        )
    }

    if (showClear) {
        AlertDialog(
            onDismissRequest = { showClear = false },
            title = { Text("清除登录状态") },
            text = { Text("将清除当前书源隔离保存的 Cookie，并清理当前登录页可见的站点 Cookie。") },
            confirmButton = {
                TextButton(onClick = {
                    showClear = false
                    // WebView's CookieManager is process-wide. Avoid removeAllCookies(),
                    // which would erase sessions belonging to every other site/source.
                    clearVisibleCookiesForUrl(webViewRef?.url ?: state.url)
                    viewModel.clearCookies()
                }) { Text("清除") }
            },
            dismissButton = {
                TextButton(onClick = { showClear = false }) { Text("取消") }
            },
        )
    }
}
