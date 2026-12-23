package worlwindow.app.ui.web

import android.net.Uri
import android.webkit.WebResourceResponse
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
class LocalResourceInterceptor(
    provider: MddResourceProvider?,
    label: String = "",
) {

    /**
     * 当前词典的资源提供者。切换词典时原地更新（不重建 WebView 与拦截器），
     * 由 [shouldInterceptRequest] 的工作线程并发读取，因此用 @Volatile。
     */
    @Volatile
    var provider: MddResourceProvider? = provider

    /**
     * 当前词典名：只用于诊断日志，标明资源请求来自哪个词典的 WebView。
     * 详情页同时渲染多本词典，缺资源时必须能区分是谁缺。
     */
    @Volatile
    var label: String = label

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
        // 图片请求单独记一行入口日志：若只有 REQ 没有后续，说明卡在资源解析。
        if (isImageResourceName(name)) {
            DictionaryDiagnostics.log("res", "REQ $url -> $name")
        }
        val stream = openResource(name)
        if (stream == null) {
            return notFound()
        }
        // 只记录明显慢的资源，用于定位“JS 初始化要等好几秒”到底卡在哪个文件。
        // 图片的耗时由 openResource 内部统一记录，避免重复。
        val elapsed = System.currentTimeMillis() - startedAt
        if (elapsed >= SLOW_RESOURCE_MS && !isImageResourceName(name)) {
            DictionaryDiagnostics.log("res", "SLOW ${elapsed}ms $url -> $name")
        }
        return WebResourceResponse(mimeTypeOf(name), encodingOf(name), stream)
    }
    /** 源 URL 到 MDD 文件名的映射；无法映射（外链等）返回 null。 */
    private fun resolveResourceName(url: String): String? = resolveDictionaryResourceName(url)

    /**
     * 打开资源。
     *
     * 普通资源（脚本/样式/字体/音频）先精确后近似；图片额外做候选名与后缀兜底：
     * 词典脚本常把 `x.png` 改写成 `simplified/x_simplified.png`，而本地资源可能
     * 只存在其中一种，或位于某个子目录、换了扩展名。
     */
    private fun openResource(name: String): InputStream? {
        val current = provider ?: return null
        if (!isImageResourceName(name)) {
            val stream = openTimed(current, name, exact = false)
            if (stream == null) DictionaryDiagnostics.log("res", "MISS $name${labelSuffix()}")
            return stream
        }

        val startedAt = System.currentTimeMillis()
        val rounds = imageCandidateRounds(name)
        // 1. 精确查找：每个来源只打开一次文件（openFirst），在同一句柄内按候选顺序
        //    试完所有名字，不再为每个候选重新打开全部 MDD 分卷。
        rounds.forEachIndexed { index, round ->
            val timeout = if (index == 0) IMAGE_EXACT_TIMEOUT_MS else IMAGE_VARIANT_TIMEOUT_MS
            val hit = openFirstTimed(current, round, timeout) ?: return@forEachIndexed
            logImageHit(name, hit.first, startedAt)
            return hit.second
        }

        // 2. 严格近似匹配：来源已有全量索引时，目录/分隔符/版本号差异都能唯一命中。
        val approximate = runBlocking {
            withTimeoutOrNull(IMAGE_FALLBACK_TIMEOUT_MS) {
                current.openApproximateFirst(rounds.flatten())
            }
        }
        if (approximate != null) {
            logImageHit(name, approximate.first, startedAt)
            return approximate.second
        }

        // 3. 唯一后缀匹配：只试原图名与翻译版名，扫描结果按名字缓存。
        for (suffix in imageSuffixes(name)) {
            val unique = runBlocking {
                withTimeoutOrNull(IMAGE_FALLBACK_TIMEOUT_MS) { current.findUniqueSuffix(suffix) }
            } ?: continue
            val stream = openTimed(current, unique, exact = true) ?: continue
            DictionaryDiagnostics.log(
                "res",
                "图片后缀匹配 $name -> $unique（${System.currentTimeMillis() - startedAt}ms）",
            )
            return stream
        }

        DictionaryDiagnostics.log(
            "res",
            "MISS $name（${System.currentTimeMillis() - startedAt}ms）${labelSuffix()}",
        )
        return null
    }

    /** 日志里的来源后缀：` [词典名]`，没有名字时为空。 */
    private fun labelSuffix(): String =
        label.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()

    /** 一轮候选名的精确查找，整体带超时：避免大 MDD 把 WebView 线程挂住。 */
    private fun openFirstTimed(
        provider: MddResourceProvider,
        names: List<String>,
        timeoutMs: Long,
    ): Pair<String, InputStream>? {
        val startedAt = System.currentTimeMillis()
        val hit = runCatching {
            runBlocking {
                withTimeoutOrNull(timeoutMs) { provider.openFirst(names) }
            }
        }.onFailure { error ->
            DictionaryDiagnostics.log(
                "res",
                "ERROR openFirst ${names.firstOrNull()}: " +
                    (error.message ?: error.javaClass.simpleName),
            )
        }.getOrNull()
        val elapsed = System.currentTimeMillis() - startedAt
        if (hit == null && elapsed >= timeoutMs) {
            DictionaryDiagnostics.log(
                "res",
                "TIMEOUT ${elapsed}ms openFirst ${names.firstOrNull()}",
            )
        }
        return hit
    }

    private fun logImageHit(requested: String, matched: String, startedAt: Long) {
        val elapsed = System.currentTimeMillis() - startedAt
        if (matched == requested && elapsed < SLOW_RESOURCE_MS) return
        DictionaryDiagnostics.log("res", "图片 $requested -> $matched（${elapsed}ms）")
    }

    /**
     * 带超时的资源打开：避免某个 MDD/SAF 请求把 WebView 线程无限挂住。
     * 只对超时和慢请求记日志，保持精简。
     */
    private fun openTimed(
        provider: MddResourceProvider,
        name: String,
        exact: Boolean,
    ): InputStream? {
        val startedAt = System.currentTimeMillis()
        val stream = runCatching {
            runBlocking {
                withTimeoutOrNull(RESOURCE_TIMEOUT_MS) {
                    if (exact) provider.openExact(name) else provider.open(name)
                }
            }
        }.onFailure { error ->
            DictionaryDiagnostics.log(
                "res",
                "ERROR $name: ${error.message ?: error.javaClass.simpleName}",
            )
        }.getOrNull()
        val elapsed = System.currentTimeMillis() - startedAt
        if (stream == null && elapsed >= RESOURCE_TIMEOUT_MS) {
            DictionaryDiagnostics.log("res", "TIMEOUT ${elapsed}ms $name")
        } else if (elapsed >= SLOW_RESOURCE_MS) {
            DictionaryDiagnostics.log("res", "SLOW ${elapsed}ms $name")
        }
        return stream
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

/** 超过该耗时的资源读取才写日志。 */
private const val SLOW_RESOURCE_MS = 80L

/** 单个资源打开的上限：超时返回 404，避免 WebView 线程被无限挂住。 */
private const val RESOURCE_TIMEOUT_MS = 3_000L

/** 图片精确查找第一轮（主候选名）的上限。 */
private const val IMAGE_EXACT_TIMEOUT_MS = 3_000L

/** 图片扩展名变体轮的上限：命中概率较低，不占用太多时间。 */
private const val IMAGE_VARIANT_TIMEOUT_MS = 1_500L

/** 图片兜底（严格近似 / 唯一后缀）的上限。 */
private const val IMAGE_FALLBACK_TIMEOUT_MS = 2_500L
