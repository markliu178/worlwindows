package worlwindow.app.ui.web

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import worlwindow.app.parser.MddResourceProvider
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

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

    val semaphore = Semaphore(PREFETCH_PARALLELISM)
    coroutineScope {
        names.forEach { name ->
            async {
                semaphore.withPermit {
                    DictionaryPrefetchStats.enter()
                    try {
                        runCatching {
                            if (isImageResourceName(name)) {
                                // 图片按主名候选一次查找：每个来源只打开一次文件。
                                provider.openFirst(imagePrimaryNames(name))?.second?.close()
                            } else {
                                provider.open(name)?.close()
                            }
                        }
                    } finally {
                        DictionaryPrefetchStats.exit()
                    }
                }
            }
        }
    }
}

/**
 * 资源预取的并发统计：不逐次打日志，只在详情退出时汇总一个峰值。
 *
 * 每本词典各有一个预取协程（内部再并行 4 个），多个 WebView 预热时会叠加；
 * 峰值用于判断是否需要限制全局并发。
 */
object DictionaryPrefetchStats {
    private val concurrent = AtomicInteger(0)
    private val peak = AtomicInteger(0)

    fun enter() {
        val now = concurrent.incrementAndGet()
        peak.updateAndGet { previous -> maxOf(previous, now) }
    }

    fun exit() {
        concurrent.decrementAndGet()
    }

    /** 本轮观察到的最大并发资源打开数。 */
    fun peak(): Int = peak.get()

    /** 详情会话结束时清零；当前仍在进行的请求保留为新的起点。 */
    fun resetPeak() {
        peak.set(concurrent.get())
    }
}
