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
 * 只允许访问当前词典文件夹或 MDD 内的资源；外链 http/https、跨词条链接一律拒绝；
 * 返回 null 表示交给 WebView 默认处理（仅 data:/about: 这类不触网的内联内容）。
 *
 * 文件夹资源用于 MDX 引用的 CSS / JS / PNG / 字体等散文件（如 OALDPEX），
 * 由 FolderResourceProvider 按相对路径查找，找不到时继续查 MDD。
 */
class LocalResourceInterceptor(provider: MddResourceProvider?) {

    /**
     * 当前词典的资源提供者。切换词典时原地更新（不重建 WebView 与拦截器），
     * 由 [shouldInterceptRequest] 的工作线程并发读取，因此用 @Volatile。
     */
    @Volatile
    var provider: MddResourceProvider? = provider

    fun intercept(rawUrl: String): WebResourceResponse? {
        val url = rawUrl.trim()
        if (url.isEmpty()) return null
        if (url.startsWith("data:", ignoreCase = true) ||
            url.startsWith("about:", ignoreCase = true)
        ) {
            return null
        }

        val startedAt = System.currentTimeMillis()
        val name = resolveResourceName(url)
        if (name == null) {
            DictionaryDiagnostics.log("res", "DENY（外链/不可映射） $url")
            return denied()
        }
        // 请求开始就记一行：若只有 REQ 没有 HIT/MISS，说明卡在资源解析而不是资源不存在。
        if (isImageResource(name)) {
            DictionaryDiagnostics.log("res", "REQ $url -> $name")
        }
        val stream = openResource(name)
        if (stream == null) {
            DictionaryDiagnostics.log("res", "MISS $url -> $name")
            return notFound()
        }
        // 命中不逐条写日志：一本词典加载会命中成百上千个资源。
        // 图片是喇叭问题的关键证据，单独记录 MIME、字节数与来源。
        if (isImageResource(name)) {
            val size = runCatching { stream.available() }.getOrDefault(-1)
            DictionaryDiagnostics.log(
                "res",
                "HIT ${mimeTypeOf(name)} ${if (size >= 0) "$size bytes " else ""}$url -> $name",
            )
        }
        // 只记录明显慢的资源，用于定位“JS 初始化要等好几秒”到底卡在哪个文件。
        val elapsed = System.currentTimeMillis() - startedAt
        if (elapsed >= SLOW_RESOURCE_MS) {
            DictionaryDiagnostics.log("res", "SLOW ${elapsed}ms $url -> $name")
        }
        return WebResourceResponse(mimeTypeOf(name), encodingOf(name), stream)
    }

    /** 源 URL 到 MDD 文件名的映射；无法映射（外链等）返回 null。 */
    private fun resolveResourceName(url: String): String? = resolveDictionaryResourceName(url)

    /** shouldInterceptRequest 在 WebView 工作线程调用，这里同步等待 IO 完成。 */
    private fun openResource(name: String): InputStream? = provider?.let { current ->
        runCatching { runBlocking { current.open(name) } }
            .onFailure { error ->
                // 以前异常被静默吞掉，裂图只能看到 MISS；保留真实原因便于定位。
                DictionaryDiagnostics.log(
                    "res",
                    "ERROR $name: ${error.message ?: error.javaClass.simpleName}",
                )
            }
            .getOrNull()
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
            "json" -> "application/json"
            "xml" -> "application/xml"
            "txt" -> "text/plain"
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
        "text/css", "text/html", "application/javascript", "application/json",
        "application/xml", "text/plain", "image/svg+xml" -> "utf-8"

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

/**
 * 把词典 HTML 中的资源引用（sound://、mdict://、以 BASE_URL 为基准的相对路径）
 * 解析为可在 MDD / 词典文件夹中查找的资源名。JS 发音桥接与页面拦截器共用此规则。
 */
fun resolveDictionaryResourceName(url: String): String? {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return null
    val lower = trimmed.lowercase(Locale.ROOT)
    val rawName = when {
        lower.startsWith(LocalResourceInterceptor.BASE_URL) ->
            trimmed.substring(LocalResourceInterceptor.BASE_URL.length)
        lower.startsWith("mdict://sound://") -> trimmed.substring("mdict://sound://".length)
        lower.startsWith("gdau://sound://") -> trimmed.substring("gdau://sound://".length)
        lower.startsWith("sound://") -> trimmed.substring("sound://".length)
        lower.startsWith("sound:") -> trimmed.substring("sound:".length)
        lower.startsWith("mdict://") -> trimmed.substring("mdict://".length)
        lower.startsWith("gdau://") -> trimmed.substring("gdau://".length)
        // 词典脚本/例句常直接给出相对资源名（如 media/word.mp3、./uk/xxx.wav）：
        // 无协议头时视作当前词典资源；外链 http(s)/其他协议仍拒绝。
        !SCHEME_PREFIX.containsMatchIn(trimmed) && !trimmed.startsWith("//") -> trimmed
        else -> return null
    }
    val withoutFragment = rawName.substringBefore('#').substringBefore('?')
    val decoded = Uri.decode(withoutFragment).trim().replace('\\', '/')
    if (decoded.isEmpty()) return null
    val normalized = decoded.trimStart('/').removePrefix("./")
    if (normalized.isEmpty() || normalized.split('/').any { it == ".." }) return null
    return normalized
}

private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp")

private fun isImageResource(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

/** 超过该耗时的资源读取才写日志。 */
private const val SLOW_RESOURCE_MS = 80L
