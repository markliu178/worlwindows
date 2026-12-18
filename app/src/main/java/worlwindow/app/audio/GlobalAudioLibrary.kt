package worlwindow.app.audio

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import worlwindow.app.data.settings.Accent
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import java.util.Locale

/**
 * 全局发音库解析（需求十.5）。
 *
 * 用户选择的是“词典文件夹”，而不是单个 MDD：
 * - 自动读取文件夹内（含子文件夹）全部 .mdd；
 * - 文件名带 uk/br/bre/rp/gb 等标记的归英式，带 us/ame/ga 的归美式；
 * - 无口音标记的 MDD 作为两种口音都可用的通用库；
 * - 同名的 base.mdd、base.1.mdd… 按卷号排序后合并查找；
 * - 仍兼容旧设置中直接保存的单个 MDD 文件 URI。
 */
class GlobalAudioLibrary(context: Context) {

    private val appContext = context.applicationContext

    /** 按文件夹 URI 与口音建立资源提供者；文件夹内没有 MDD 时返回 null。 */
    fun resolve(libraryUri: String, accent: Accent): MddResourceProvider? {
        val uri = runCatching { Uri.parse(libraryUri) }.getOrNull() ?: return null

        val directory = runCatching { DocumentFile.fromTreeUri(appContext, uri) }.getOrNull()
        if (directory != null && directory.isDirectory) {
            val candidates = collectMdds(directory)
            if (candidates.isEmpty()) return null
            val selected = selectForAccent(candidates, accent)
            if (selected.isEmpty()) return null
            return CompositeMddResourceProvider(
                selected.map { candidate ->
                    MddResourceProviderImpl(appContext, candidate.uri)
                },
            )
        }

        // 兼容旧版本：设置里保存的是单个 MDD 文件。
        return MddResourceProviderImpl(appContext, uri)
    }

    private fun collectMdds(root: DocumentFile): List<MddCandidate> {
        val result = ArrayList<MddCandidate>()
        collectRecursive(root, prefix = "", depth = 0, result = result)
        return result.sortedWith(
            compareBy<MddCandidate> { it.base.lowercase(Locale.ROOT) }
                .thenBy { it.volume }
                .thenBy { it.name.lowercase(Locale.ROOT) },
        )
    }

    private fun collectRecursive(
        directory: DocumentFile,
        prefix: String,
        depth: Int,
        result: MutableList<MddCandidate>,
    ) {
        if (depth > MAX_DEPTH) return
        val children = runCatching { directory.listFiles() }.getOrNull() ?: return
        for (child in children) {
            val name = child.name ?: continue
            val relative = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                collectRecursive(child, relative, depth + 1, result)
                continue
            }
            if (!name.endsWith(MDD_SUFFIX, ignoreCase = true)) continue
            val withoutExtension = name.dropLast(MDD_SUFFIX.length)
            val volumeMatch = VOLUME_SUFFIX.matchEntire(withoutExtension)
            val base = volumeMatch?.groupValues?.get(1) ?: withoutExtension
            val volume = volumeMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0
            if (base.isBlank()) continue
            result += MddCandidate(
                name = name,
                relativePath = relative,
                uri = child.uri,
                base = base,
                volume = volume,
            )
        }
    }

    /**
     * 口音筛选：带目标口音标记的 MDD 优先且保留；
     * 带另一口音标记的排除；无标记的作为通用库保留。
     * 若筛选后为空（命名不规范），退回使用文件夹内全部 MDD，避免完全静音。
     */
    private fun selectForAccent(
        candidates: List<MddCandidate>,
        accent: Accent,
    ): List<MddCandidate> {
        val target = markersOf(accent)
        val other = markersOf(accent.other())
        val selected = candidates.filter { candidate ->
            // 先看文件名本身；文件名没有口音标记时，再看所在子文件夹名。
            // 这样“Oxford UK/”这类父文件夹名不会把所有 MDD 都判成英式。
            val nameTokens = tokenize(candidate.name)
            val pathTokens = tokenize(candidate.relativePath)
            when {
                nameTokens.any { it in target } -> true
                nameTokens.any { it in other } -> false
                pathTokens.any { it in target } -> true
                pathTokens.any { it in other } -> false
                else -> true
            }
        }
        return selected.ifEmpty { candidates }
    }

    private fun markersOf(accent: Accent): Set<String> = when (accent) {
        Accent.BRITISH -> UK_MARKERS
        Accent.AMERICAN -> US_MARKERS
    }

    private fun Accent.other(): Accent = when (this) {
        Accent.BRITISH -> Accent.AMERICAN
        Accent.AMERICAN -> Accent.BRITISH
    }

    private fun tokenize(value: String): List<String> =
        value.lowercase(Locale.ROOT).split(WORD_BOUNDARY).filter { it.isNotEmpty() }

    private data class MddCandidate(
        val name: String,
        val relativePath: String,
        val uri: Uri,
        val base: String,
        val volume: Int,
    )

    private companion object {
        const val MDD_SUFFIX = ".mdd"
        const val MAX_DEPTH = 4

        val VOLUME_SUFFIX = Regex("^(.*)\\.(\\d+)$")
        val WORD_BOUNDARY = Regex("[^a-z]+")

        val UK_MARKERS = setOf("uk", "bre", "br", "rp", "gb")
        val US_MARKERS = setOf("us", "ame", "ga")
    }
}
