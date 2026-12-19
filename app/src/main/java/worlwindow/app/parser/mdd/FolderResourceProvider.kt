package worlwindow.app.parser.mdd

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.util.AppLog
import java.io.InputStream
import java.util.Locale

/**
 * 从词典所在文件夹读取 MDX 引用的散文件（CSS / JS / PNG / 字体等）。
 *
 * 很多 MDX 词典（例如 OALD + OALDPEX）把样式和脚本放在词典文件夹里，
 * 而不是打包进 MDD。详情页通过 [LocalResourceInterceptor] 以
 * `file:///android_asset/xxx` 请求这些资源，本类按相对路径在 SAF 文件夹中查找。
 *
 * - 支持多级子目录（如 CSS 中的 `fonts/Bookerly/...`）；
 * - 查找大小写不敏感，路径分隔符统一为 `/`；
 * - 拒绝 `..` 等越界路径；文件夹内不存在时返回 null，由上层继续查 MDD；
 * - MDX 引用的文件名常与文件夹实际文件名不同（例如引用 `CECSD_01.03.12.css`，
 *   实际文件按词典名命名），此时按同名不同目录 / 同扩展名近似名 / 唯一同类文件兜底。
 */
class FolderResourceProvider(
    context: Context,
    private val treeUri: Uri,
) : MddResourceProvider {

    private val appContext = context.applicationContext
    private val indexMutex = Mutex()

    @Volatile
    private var cachedIndex: Map<String, Entry>? = null

    /** 文件夹文件列表缓存：详情页每次打开都会调用，避免每次重建整个列表。 */
    @Volatile
    private var cachedNames: List<String>? = null

    override suspend fun listFiles(): List<String> {
        cachedNames?.let { return it }
        val names = requireIndex().values.map { it.name }
        cachedNames = names
        return names
    }

    override suspend fun open(name: String): InputStream? {
        val key = normalizeName(name) ?: return null
        val index = requireIndex()
        val entry = index[key] ?: findSimilar(key, index) ?: return null
        return openEntry(entry)
    }

    override suspend fun openExact(name: String): InputStream? {
        val key = normalizeName(name) ?: return null
        val entry = requireIndex()[key] ?: return null
        return openEntry(entry)
    }

    override suspend fun openApproximate(name: String): InputStream? {
        val key = normalizeName(name) ?: return null
        val entry = findSimilar(key, requireIndex()) ?: return null
        return openEntry(entry)
    }

    private suspend fun openEntry(entry: Entry): InputStream? = withContext(Dispatchers.IO) {
        runCatching { appContext.contentResolver.openInputStream(entry.uri) }.getOrNull()
    }

    /**
     * 引用名与实际文件名不一致时的兜底：
     * 1. 找同名但位于子目录的文件（如引用 `style.css`，实际在 `css/style.css`）；
     * 2. 词干前缀相同、后缀只是版本号（`.`/`_`/`-` 与数字组成）的文件，
     *    如引用 `CECSD_01.03.12.css`、实际为 `CECSD.css`；
     * 3. 返回同扩展名的文件：多个时优先目录层级最浅、再按字母序第一个，
     *    使那些引用名和实际文件名完全不同的词典仍能加载到一个合理的 CSS / JS。
     *
     * 注意：第 2 步不再使用“词干互相包含”这种过宽规则——否则请求 `oaldpex_sen.js`
     * 会被文件夹里唯一的 `oaldpex.js` 命中，从而挡住 MDD 里真实存在的
     * `oaldpex_sen.js`（例句脚本），导致例句喇叭/发音失效。
     */
    private fun findSimilar(key: String, index: Map<String, Entry>): Entry? {
        val fileName = key.substringAfterLast('/')
        val stem = fileName.substringBeforeLast('.', fileName)
        val extension = fileName.substringAfterLast('.', "")
            .takeIf { fileName.contains('.') && it.isNotEmpty() }
            ?: return null

        index.entries.firstOrNull { (candidate, _) ->
            candidate.substringAfterLast('/') == fileName
        }?.let { return it.value }

        val candidates = index.entries.filter { (candidate, _) ->
            candidate.substringAfterLast('/').substringAfterLast('.', "") == extension
        }
        candidates.firstOrNull { (candidate, _) ->
            val candidateStem = candidate.substringAfterLast('/').substringBeforeLast('.', "")
            isVersionSuffixOf(shorter = candidateStem, longer = stem) ||
                isVersionSuffixOf(shorter = stem, longer = candidateStem)
        }?.let { return it.value }

        return candidates.minWithOrNull(
            compareBy({ it.key.count { c -> c == '/' } }, { it.key }),
        )?.value
    }

    /** [longer] 是否等于 [shorter] 加上一段纯版本号后缀（数字与 `.`/`_`/`-`）。 */
    private fun isVersionSuffixOf(shorter: String, longer: String): Boolean {
        if (shorter.isEmpty() || longer.length <= shorter.length) return false
        if (!longer.startsWith(shorter, ignoreCase = true)) return false
        val suffix = longer.substring(shorter.length)
        return suffix.all { it.isDigit() || it == '.' || it == '_' || it == '-' }
    }

    private suspend fun requireIndex(): Map<String, Entry> = withContext(Dispatchers.IO) {
        cachedIndex ?: indexMutex.withLock {
            cachedIndex ?: buildIndex().also { cachedIndex = it }
        }
    }

    private fun buildIndex(): Map<String, Entry> {
        val startedAt = System.currentTimeMillis()
        val root = runCatching { DocumentFile.fromTreeUri(appContext, treeUri) }.getOrNull()
            ?: return emptyMap()
        if (!root.isDirectory) return emptyMap()
        val result = LinkedHashMap<String, Entry>()
        collect(root, prefix = "", depth = 0, result = result)
        // 每个文件夹每个进程只建一次：记录耗时，判断首次查词慢是否来自 SAF 遍历。
        AppLog.d(
            "FOLDER",
            "索引 ${treeUri.lastPathSegment}: ${result.size} 个文件, " +
                "${System.currentTimeMillis() - startedAt}ms",
        )
        return result
    }

    private fun collect(
        directory: DocumentFile,
        prefix: String,
        depth: Int,
        result: MutableMap<String, Entry>,
    ) {
        if (depth > MAX_DEPTH) return
        val children = runCatching { directory.listFiles() }.getOrNull() ?: return
        for (child in children) {
            val name = child.name ?: continue
            val relative = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                collect(child, relative, depth + 1, result)
                continue
            }
            // 词典容器自身体积很大且不会被 MDX 当作样式/图片引用，跳过。
            if (name.endsWith(".mdd", ignoreCase = true) ||
                name.endsWith(".mdx", ignoreCase = true)
            ) {
                continue
            }
            val key = normalizeName(relative) ?: continue
            result.putIfAbsent(key, Entry(relative, child.uri))
        }
    }

    /** 统一分隔符、去掉起始 `/` 与 `./`，转小写；拒绝越界路径。 */
    private fun normalizeName(name: String): String? {
        var normalized = name.trim().replace('\\', '/')
        while (normalized.startsWith("./")) normalized = normalized.substring(2)
        normalized = normalized.trimStart('/')
        if (normalized.isEmpty()) return null
        if (normalized.split('/').any { it == ".." }) return null
        return normalized.lowercase(Locale.ROOT)
    }

    private data class Entry(val name: String, val uri: Uri)

    private companion object {
        const val MAX_DEPTH = 6
    }
}
