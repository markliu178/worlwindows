package worlwindow.app.ui.web

import android.net.Uri
import android.webkit.WebResourceResponse
import kotlinx.coroutines.runBlocking
import worlwindow.app.parser.MddResourceProvider
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale

/**
 * 详情页本地资源拦截器（需求 十一.4–十一.6）。
 *
 * 只允许访问 MDD 内的资源；外链 http/https、跨词条链接一律拒绝；
 * 返回 null 表示交给 WebView 默认处理（仅 data:/about: 这类不触网的内联内容）。
 */
class LocalResourceInterceptor(private val provider: MddResourceProvider?) {

    fun intercept(rawUrl: String): WebResourceResponse? {
        val url = rawUrl.trim()
        if (url.isEmpty()) return null
        if (url.startsWith("data:", ignoreCase = true) ||
            url.startsWith("about:", ignoreCase = true)
        ) {
            return null
        }

        val name = resolveResourceName(url) ?: return denied()
        val stream = openResource(name) ?: return notFound()
        return WebResourceResponse(mimeTypeOf(name), encodingOf(name), stream)
    }

    /** 源 URL 到 MDD 文件名的映射；无法映射（外链等）返回 null。 */
    private fun resolveResourceName(url: String): String? {
        val lower = url.lowercase(Locale.ROOT)
        val rawName = when {
            lower.startsWith(BASE_URL) -> url.substring(BASE_URL.length)
            lower.startsWith("sound://") -> url.substring("sound://".length)
            lower.startsWith("mdict://") -> url.substring("mdict://".length)
            else -> return null
        }
        val withoutFragment = rawName.substringBefore('#').substringBefore('?')
        val decoded = Uri.decode(withoutFragment).trim()
        return decoded.takeIf { it.isNotEmpty() }
    }

    /** shouldInterceptRequest 在 WebView 工作线程调用，这里同步等待 IO 完成。 */
    private fun openResource(name: String): InputStream? = provider?.let { current ->
        runBlocking { runCatching { current.open(name) }.getOrNull() }
    }

    private fun mimeTypeOf(name: String): String =
        when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "css" -> "text/css"
            "html", "htm" -> "text/html"
            "js" -> "application/javascript"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "m4a" -> "audio/mp4"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            else -> "application/octet-stream"
        }

    private fun encodingOf(name: String): String? = when (mimeTypeOf(name)) {
        "text/css", "text/html", "application/javascript", "image/svg+xml" -> "utf-8"
        else -> null
    }

    private fun denied(): WebResourceResponse = emptyResponse(403, "Forbidden")

    private fun notFound(): WebResourceResponse = emptyResponse(404, "Not Found")

    private fun emptyResponse(statusCode: Int, reason: String): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            statusCode,
            reason,
            emptyMap(),
            ByteArrayInputStream(ByteArray(0)),
        )

    companion object {
        /** 以 assets 目录作为基准地址，相对路径图片/样式都落在本地，天然不触发网络。 */
        const val BASE_URL = "file:///android_asset/"

        /** 只允许页内锚点跳转，其余导航一律拦截。 */
        fun isSamePageAnchor(url: String): Boolean =
            url.startsWith(BASE_URL) && url.substring(BASE_URL.length).startsWith("#")
    }
}
