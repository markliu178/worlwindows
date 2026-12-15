package worlwindow.app.ui.web

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import worlwindow.app.parser.MddResourceProvider
import java.util.Locale

/**
 * MDX 详情 WebView（需求 十一）。
 *
 * 禁用 JavaScript 与网络，只渲染传入的 MDX HTML；图片/音频/CSS 经
 * [LocalResourceInterceptor] 从当前词典的 MDD 读取。
 */
@Composable
fun ArticleWebView(
    html: String,
    provider: MddResourceProvider?,
    modifier: Modifier = Modifier,
    // 第 12 层：详情配色跟随主题（自定义底色与亮暗模式）。
    backgroundColor: Color = MaterialTheme.colorScheme.background,
    textColor: Color = MaterialTheme.colorScheme.onBackground,
    linkColor: Color = MaterialTheme.colorScheme.primary,
) {
    val document = remember(html, backgroundColor, textColor, linkColor) {
        buildArticleDocument(html, backgroundColor, textColor, linkColor)
    }
    val interceptor = remember(provider) { LocalResourceInterceptor(provider) }

    // provider 变化（切换词典）时重建 WebView，保证资源拦截器同步更新。
    key(provider) {
        AndroidView(
            modifier = modifier,
            factory = { context -> createWebView(context, interceptor).also { it.loadDocument(document) } },
            update = { webView ->
                if (webView.tag != document) {
                    webView.loadDocument(document)
                }
            },
            onRelease = { webView ->
                // WebView 生命周期管理（需求 14.5）：离开组合即停止加载并销毁，避免泄漏。
                webView.stopLoading()
                webView.destroy()
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
private fun createWebView(
    context: android.content.Context,
    interceptor: LocalResourceInterceptor,
): WebView = WebView(context).apply {
    settings.javaScriptEnabled = false
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.domStorageEnabled = false
    settings.allowContentAccess = false
    settings.allowFileAccess = true
    settings.blockNetworkLoads = true
    settings.blockNetworkImage = true
    settings.loadsImagesAutomatically = true
    settings.loadWithOverviewMode = true
    settings.useWideViewPort = true
    settings.builtInZoomControls = true
    settings.displayZoomControls = false
    settings.setSupportZoom(true)
    settings.mediaPlaybackRequiresUserGesture = true
    // 横屏常驻详情每次切卡都会重新加载；不走缓存可减少 WebView 侧的内存驻留。
    settings.cacheMode = WebSettings.LOAD_NO_CACHE
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    webViewClient = LocalOnlyWebViewClient(interceptor)
}

private fun WebView.loadDocument(document: String) {
    tag = document
    loadDataWithBaseURL(
        LocalResourceInterceptor.BASE_URL,
        document,
        "text/html",
        "utf-8",
        null,
    )
}

/** 所有子资源交给本地拦截器；主框架导航只允许页内锚点。 */
private class LocalOnlyWebViewClient(
    private val interceptor: LocalResourceInterceptor,
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = interceptor.intercept(request.url.toString())

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean = !LocalResourceInterceptor.isSamePageAnchor(request.url.toString())
}

/** MDX 片段补全为完整文档并注入基础可读性样式（配色跟随主题）；已是完整文档则原样渲染。 */
private fun buildArticleDocument(rawHtml: String, background: Color, foreground: Color, link: Color): String {
    val head = rawHtml.trimStart().take(64).lowercase(Locale.ROOT)
    if (head.startsWith("<!doctype") || "<html" in rawHtml.lowercase(Locale.ROOT)) {
        return rawHtml
    }

    return """
        <!DOCTYPE html>
        <html lang="zh-CN">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=3">
        <style>
        html, body { background: ${background.toCssHex()}; color: ${foreground.toCssHex()}; }
        body {
            margin: 0; padding: 12px 14px 24px;
            font-size: 16px; line-height: 1.65;
            font-family: system-ui, -apple-system, "Noto Sans CJK SC", sans-serif;
            word-wrap: break-word;
        }
        img, video, audio { max-width: 100%; height: auto; }
        table { max-width: 100%; border-collapse: collapse; }
        td, th { border: 1px solid rgba(128, 128, 128, 0.35); padding: 4px 6px; }
        a { color: ${link.toCssHex()}; }
        </style>
        </head>
        <body>$rawHtml</body>
        </html>
    """.trimIndent()
}

private fun Color.toCssHex(): String =
    "#%06X".format(this.toArgb() and 0xFFFFFF)
