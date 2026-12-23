package worlwindow.app.ui.web

import android.graphics.Color
import android.webkit.WebView
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * 常驻的最小 WebView：只负责让 WebView 渲染进程保持热状态。
 *
 * 首次创建 WebView 时渲染进程要做初始化，是详情页首屏慢的一部分。这里在应用
 * 启动后空闲时挂一个 1dp 的空白页，之后详情页直接复用同一个渲染进程；
 * 不加载任何网络内容，也不启用 JavaScript。
 *
 * 必须挂在 NavHost 之外：如果跟随搜索页销毁，进入详情时渲染进程反而被回收。
 */
@Composable
fun WebViewWarmer(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier.size(1.dp),
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.apply {
                    javaScriptEnabled = false
                    blockNetworkLoads = true
                    allowFileAccess = true
                    allowContentAccess = false
                }
                // 与详情页同一个基准地址：共享同一个渲染进程/来源，
                // 用 about:blank 可能落到别的进程里，起不到预热作用。
                loadDataWithBaseURL(
                    LocalResourceInterceptor.BASE_URL,
                    "<!DOCTYPE html><html><body></body></html>",
                    "text/html",
                    "utf-8",
                    null,
                )
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.destroy()
        },
    )
}
