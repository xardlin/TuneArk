package com.savewave.app.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import java.util.UUID
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val YANDEX_OAUTH_BASE =
    "https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YandexOAuthDialog(
    onDismiss: () -> Unit,
    onTokenCaptured: (String) -> Unit
) {
    val ctx = LocalContext.current
    val expectedState = remember { UUID.randomUUID().toString().replace("-", "").take(16) }
    val webView = remember {
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
            CookieManager.getInstance().setAcceptCookie(true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
    }

    fun isApprovedYandexUri(uri: Uri?): Boolean {
        if (uri == null || !uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase().orEmpty()
        return host == "yandex.ru" || host.endsWith(".yandex.ru") || host.endsWith(".yandex.net") || host.endsWith(".ya.ru")
    }

    fun tryExtractToken(uri: Uri?): Boolean {
        if (!isApprovedYandexUri(uri)) return false
        val frag = uri?.fragment ?: return false
        val gotState = Regex("""(?:^|&)state=([^&]+)""").find(frag)?.groupValues?.getOrNull(1)
        if (gotState != expectedState) return false
        val token = Regex("""(?:^|&)access_token=([^&]+)""").find(frag)?.groupValues?.getOrNull(1)
        if (!token.isNullOrBlank()) {
            onTokenCaptured(token)
            return true
        }
        return false
    }

    DisposableEffect(webView) {
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                if (!isApprovedYandexUri(u)) return true
                if (request.isForMainFrame && tryExtractToken(u)) return true
                return false
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                val uri = url?.let { runCatching { Uri.parse(it) }.getOrNull() }
                tryExtractToken(uri)
            }
        }
        webView.loadUrl("$YANDEX_OAUTH_BASE&state=$expectedState")
        onDispose {
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Вход в Яндекс для Станций", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onDismiss) { Text("Закрыть") }
                }
                AndroidView(factory = { webView }, modifier = Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}
