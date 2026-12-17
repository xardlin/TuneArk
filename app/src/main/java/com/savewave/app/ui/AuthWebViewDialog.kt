package com.savewave.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.savewave.app.importer.VkPlaylistImporter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AuthWebViewImportDialog(
    hintLoggedOut: String,
    hintLoggedIn: String,
    libraryButtonLabel: String,
    extractingText: String,
    loginEntryUrl: String,
    libraryUrl: String,
    cookieHosts: List<String>,
    hasAuthCookie: (String?) -> Boolean,
    isAllowedHost: (String?) -> Boolean,
    blockedSchemeHint: String?,
    onPageFinishedJs: ((String?, Boolean) -> String?)? = null,
    startExtractJs: String,
    pollExtractJs: String,
    onDismiss: () -> Unit,
    onExtractedJson: (String) -> Unit,
    onExtractedWithCookie: ((String, String) -> Unit)? = null
) {
    val context = LocalContext.current
    val cookieManager = remember { CookieManager.getInstance() }
    val checkCookies = { cookieHosts.any { h -> hasAuthCookie(cookieManager.getCookie(h)) } }
    var isLoggedIn by remember { mutableStateOf(checkCookies()) }
    var redirectedToLibrary by remember { mutableStateOf(isLoggedIn) }
    var isExtracting by remember { mutableStateOf(false) }
    var statusHint by remember { mutableStateOf<String?>(null) }

    val webView = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.TRANSPARENT)
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(true)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            isFocusable = true
            isFocusableInTouchMode = true
        }
    }

    BackHandler(enabled = !isExtracting) {
        if (webView.canGoBack()) webView.goBack() else onDismiss()
    }

    fun checkAuthCookie() {
        val authed = checkCookies()
        isLoggedIn = authed
        if (authed && !redirectedToLibrary) {
            redirectedToLibrary = true
            cookieManager.flush()
            webView.loadUrl(libraryUrl)
        }
    }

    DisposableEffect(webView) {
        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val temp = WebView(context)
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        val u = req?.url
                        if (u?.scheme == "https" && isAllowedHost(u.host)) {
                            webView.loadUrl(u.toString())
                        }
                        v?.destroy()
                        return true
                    }
                }
                transport.webView = temp
                resultMsg.sendToTarget()
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase()
                if (scheme != "https") {
                    if (scheme != "http" && !blockedSchemeHint.isNullOrBlank()) {
                        statusHint = blockedSchemeHint
                    } else if (scheme == "http" && isAllowedHost(uri.host)) {
                        view?.loadUrl(uri.buildUpon().scheme("https").build().toString())
                    }
                    return true
                }
                return !isAllowedHost(uri.host)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                checkAuthCookie()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(VkPlaylistImporter.WEBVIEW_VIEWPORT_HEIGHT_GUARD_JS, null)
                onPageFinishedJs?.invoke(url, isLoggedIn)?.let { js ->
                    view?.evaluateJavascript(js, null)
                }
                checkAuthCookie()
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    statusHint = "Ошибка загрузки: ${error?.description ?: "сеть недоступна"}"
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 500) {
                    statusHint = "Сервер ответил HTTP ${errorResponse?.statusCode}"
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                statusHint = "WebView перезапущен — нажмите Сброс или Закрыть"
                return true
            }
        }
        webView.loadUrl(if (isLoggedIn) libraryUrl else loginEntryUrl)
        onDispose { webView.destroy() }
    }

    LaunchedEffect(isLoggedIn) {
        while (!isLoggedIn) {
            delay(1000L)
            checkAuthCookie()
        }
    }

    LaunchedEffect(isExtracting) {
        if (!isExtracting) return@LaunchedEffect
        val trigger = CompletableDeferred<Unit>()
        webView.evaluateJavascript(startExtractJs) { trigger.complete(Unit) }
        withTimeoutOrNull(3000L) { trigger.await() }
        var handled = false
        val deadlineMs = System.currentTimeMillis() + 36_000L
        while (System.currentTimeMillis() < deadlineMs) {
            delay(350L)
            val pollDef = CompletableDeferred<String?>()
            webView.evaluateJavascript(pollExtractJs) { raw -> pollDef.complete(raw) }
            val raw = withTimeoutOrNull(2500L) { pollDef.await() } ?: continue
            val decoded = runCatching { Json.decodeFromString<String>(raw) }.getOrElse { raw }
            val obj = runCatching { org.json.JSONObject(decoded) }.getOrNull() ?: continue
            if (!obj.optBoolean("done", false)) continue
            val err = obj.optString("error", "").takeIf { it.isNotBlank() && it != "null" }
            val extracted = obj.optString("json", "").takeIf { it.isNotBlank() && it != "null" }
            isExtracting = false
            handled = true
            if (extracted != null) {
                val mergedCookie = LinkedHashMap<String, String>()
                (cookieHosts + libraryUrl).distinct().forEach { hostUrl ->
                    cookieManager.getCookie(hostUrl).orEmpty().split(";").forEach { part ->
                        val eq = part.indexOf('=')
                        if (eq > 0) {
                            val k = part.substring(0, eq).trim()
                            val v = part.substring(eq + 1).trim()
                            if (k.isNotBlank() && v.isNotBlank() && !v.equals("deleted", ignoreCase = true)) {
                                mergedCookie[k] = v
                            }
                        }
                    }
                }
                val cookie = mergedCookie.entries.joinToString("; ") { "${it.key}=${it.value}" }
                if (onExtractedWithCookie != null) {
                    onExtractedWithCookie(extracted, cookie)
                } else {
                    onExtractedJson(extracted)
                }
            } else {
                statusHint = err ?: "Не удалось собрать треки со страницы."
            }
            break
        }
        if (!handled) {
            isExtracting = false
            statusHint = "Таймаут сбора треков. Прокрутите список и повторите."
        }
    }

    Surface(modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = statusHint ?: if (isLoggedIn) hintLoggedIn else hintLoggedOut,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(enabled = !isExtracting, onClick = {
                    statusHint = null
                    webView.loadUrl(libraryUrl)
                }) { Text(libraryButtonLabel) }
                TextButton(enabled = !isExtracting, onClick = {
                    cookieManager.removeAllCookies {
                        cookieManager.flush()
                        isLoggedIn = false
                        redirectedToLibrary = false
                        statusHint = null
                        webView.loadUrl(loginEntryUrl)
                    }
                }) { Text("Сброс") }
            }
            if (isExtracting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(extractingText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
            AndroidView(factory = { webView }, modifier = Modifier.fillMaxWidth().weight(1f))
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(enabled = !isExtracting, onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Закрыть") }
                Button(
                    enabled = isLoggedIn && !isExtracting,
                    onClick = { statusHint = null; isExtracting = true },
                    modifier = Modifier.weight(1f)
                ) { Text("Забрать треки") }
            }
        }
    }
}
