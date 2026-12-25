package worlwindow.app.ui.web

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.util.AppLog
import java.util.Locale

/** HTML 中引用资源的 URL（script/link/img/source 等的 src/href）。 */
private val RESOURCE_URL = Regex(
    """(?:src|href)\s*=\s*["']([^"']+)["']""",
    RegexOption.IGNORE_CASE,
)

/** 只预取初始化阶段就要用的资源类型；脚本/样式/字体优先，图片随后。 */
private val PREFETCH_EXTENSIONS = setOf(
    "js", "css", "json", "woff", "woff2", "ttf", "otf",
    "png", "jpg", "jpeg", "gif", "webp", "svg",
)

private const val MAX_PREFETCH = 32
private const val PREFETCH_PARALLELISM = 4

/**
 * 预取词条 HTML 引用的本地脚本/样式/字体/图片。
 *
 * 在 WebView 开始请求前并发打开一次，内容进入 MDD 资源缓存；随后 WebView 的拦截器
 * 直接命中缓存，实现“进入详情页 JS 功能即可用”。只读当前词典的本地资源（不联网），
 * 单个失败忽略，不影响页面。
 */
suspend fun prefetchDictionaryResources(html: String, provider: MddResourceProvider) {
    val names = RESOURCE_URL.findAll(html)
        .mapNotNull { match -> resolveDictionaryResourceName(match.groupValues[1]) }
        .filter { name ->
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            extension in PREFETCH_EXTENSIONS
        }
        .distinct()
        // 稳定排序：脚本/样式/字体先取，图片不挤占初始化资源。
        .sortedBy { name ->
            if (isImageResourceName(name)) 1 else 0
        }
        .take(MAX_PREFETCH)
        .toList()
    if (names.isEmpty()) return

    val startedAt = System.currentTimeMillis()
    val semaphore = Semaphore(PREFETCH_PARALLELISM)
    coroutineScope {
        names.forEach { name ->
            async {
                semaphore.withPermit {
                    runCatching {
                        if (isImageResourceName(name)) {
                            // 图片按主名候选一次查找：每个来源只打开一次文件。
                            provider.openFirst(imagePrimaryNames(name))?.second?.close()
                        } else {
                            provider.open(name)?.close()
                        }
                    }
                }
            }
        }
    }
    val elapsed = System.currentTimeMillis() - startedAt
    if (elapsed >= 80L) {
        AppLog.d("DICT/prefetch", "${names.size} 个资源 ${elapsed}ms")
    }
}
