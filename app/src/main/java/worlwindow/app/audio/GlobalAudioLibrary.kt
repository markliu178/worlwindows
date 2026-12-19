package worlwindow.app.audio

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import worlwindow.app.data.settings.Accent
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.MdxParser
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.MddPairing
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import worlwindow.app.parser.mdx.MdxArticleParser
import worlwindow.app.util.AppLog
import java.io.InputStream
import java.util.Locale

/**
 * 全局发音库解析（需求十.5）。
 *
 * 用户选择的是“词典文件夹”，而不是单个 MDD：
 * - 递归识别其中每本词典：每个 .mdx 与同目录同名的 .mdd（含 base.1.mdd 分卷）配对；
 * - 点底部喇叭时，用单词在每本词典自己的 MDX 中查词条，再按该词条正文里的
 *   sound:// 引用去同名 MDD 取音频，因此不依赖不同词典之间的音频命名规则是否一致；
 * - MDD 文件名带 uk/br/bre/rp/gb 等标记的归英式，带 us/ame/ga 的归美式，
 *   无口音标记的 MDD 作为两种口音都可用的通用库；
 * - 词条只带另一口音的音频时也播放（目标口音优先，其次无标记，最后另一口音）。
 *
 * 查找全程懒定位：MDX 按词块首尾词二分、MDD 按资源名二分，不建立全量索引。
 */
internal class GlobalAudioLibrary(
    context: Context,
    private val mdxParser: MdxParser,
) {

    private val appContext = context.applicationContext

    /** 按文件夹 URI 与口音解析出全局发音组；文件夹内没有可用词典时返回 null。 */
    fun resolve(libraryUri: String, accent: Accent): GlobalAudioGroup? {
        val uri = runCatching { Uri.parse(libraryUri) }.getOrNull() ?: return null
        val root = runCatching { DocumentFile.fromTreeUri(appContext, uri) }.getOrNull()
            ?: return null
        if (!root.isDirectory) return null
        val scanned = ArrayList<ScannedDictionary>()
        collectDictionaries(root, prefix = "", depth = 0, result = scanned)
        if (scanned.isEmpty()) return null
        val dictionaries = scanned
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .mapNotNull { dictionary ->
                val selected = selectForAccent(dictionary.mdds, accent)
                if (selected.isEmpty()) return@mapNotNull null
                GlobalAudioDictionary(
                    name = dictionary.name,
                    mdxUri = dictionary.mdxUri,
                    provider = CompositeMddResourceProvider(
                        selected.map { MddResourceProviderImpl(appContext, it.uri) },
                    ),
                )
            }
        if (dictionaries.isEmpty()) return null
        return GlobalAudioGroup(mdxParser, dictionaries)
    }

    /** 递归收集每本词典：同一目录内的 MDX 与同名 MDD 配对。 */
    private fun collectDictionaries(
        directory: DocumentFile,
        prefix: String,
        depth: Int,
        result: MutableList<ScannedDictionary>,
    ) {
        if (depth > MAX_DEPTH) return
        val children = runCatching { directory.listFiles() }.getOrNull() ?: return
        val files = children.filter { it.isFile }
        val mdds = files.mapNotNull { file ->
            val name = file.name ?: return@mapNotNull null
            if (!name.endsWith(MDD_SUFFIX, ignoreCase = true)) return@mapNotNull null
            MddFile(
                name = name,
                relativePath = if (prefix.isEmpty()) name else "$prefix/$name",
                uri = file.uri,
            )
        }
        files.forEach { file ->
            val name = file.name ?: return@forEach
            if (!name.endsWith(MDX_SUFFIX, ignoreCase = true)) return@forEach
            val paired = MddPairing.pair(name, mdds) { it.name }
            if (paired.isEmpty()) return@forEach
            result += ScannedDictionary(
                name = name.dropLast(MDX_SUFFIX.length),
                mdxUri = file.uri,
                mdds = paired,
            )
        }
        children.filter { it.isDirectory }.forEach { child ->
            val name = child.name ?: return@forEach
            collectDictionaries(child, if (prefix.isEmpty()) name else "$prefix/$name", depth + 1, result)
        }
    }

    /**
     * 口音筛选：带目标口音标记的 MDD 优先且保留；
     * 带另一口音标记的排除；无标记的作为通用库保留。
     * 若筛选后为空（命名不规范），退回使用该词典的全部 MDD，避免完全静音。
     */
    private fun selectForAccent(candidates: List<MddFile>, accent: Accent): List<MddFile> {
        val target = AudioAccent.markers(accent)
        val other = AudioAccent.markers(AudioAccent.other(accent))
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

    private fun tokenize(value: String): List<String> =
        value.lowercase(Locale.ROOT).split(WORD_BOUNDARY).filter { it.isNotEmpty() }

    private data class MddFile(val name: String, val relativePath: String, val uri: Uri)

    private data class ScannedDictionary(
        val name: String,
        val mdxUri: Uri,
        val mdds: List<MddFile>,
    )

    private companion object {
        const val MDX_SUFFIX = ".mdx"
        const val MDD_SUFFIX = ".mdd"
        const val MAX_DEPTH = 4

        val WORD_BOUNDARY = Regex("[^a-z]+")
    }
}

/**
 * 已解析的全局发音库：一组“用自己 MDX 词条定位、到自己 MDD 取音频”的词典。
 *
 * MDX 查词与 MDD 读取都是懒定位（词块/资源名二分），不建立全量索引。
 */
internal class GlobalAudioGroup internal constructor(
    private val mdxParser: MdxParser,
    private val dictionaries: List<GlobalAudioDictionary>,
) {

    /**
     * 用 [wordKey] 在各词典自己的词条中查出发音引用，并在同名 MDD 中打开。
     * 命中返回 MDD 内文件名与音频流；全部落空返回 null（静音，不提示）。
     */
    suspend fun findAudio(wordKey: String, accent: Accent): Pair<String, InputStream>? {
        val word = wordKey.trim().lowercase(Locale.ROOT)
        if (word.isEmpty()) return null
        for (dictionary in dictionaries) {
            val refs = dictionary.soundRefs(mdxParser, word) ?: continue
            AppLog.d(TAG, "全局发音 $word：词典=${dictionary.name} 引用=${refs.size}")
            for (ref in AudioAccent.order(refs, accent)) {
                val stream = try {
                    dictionary.provider.openExact(ref)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    null
                }
                if (stream == null) {
                    AppLog.d(TAG, "全局发音 $word：词典=${dictionary.name} 打不开 $ref")
                    continue
                }
                AppLog.d(TAG, "全局发音 $word ($accent) 词典=${dictionary.name} 文件=$ref")
                return ref to stream
            }
        }
        return null
    }

    /** 词条正文中的 sound:// 引用；跟随 `@@@LINK=` 重定向，找不到返回 null。 */
    private suspend fun GlobalAudioDictionary.soundRefs(
        mdxParser: MdxParser,
        foldedWord: String,
    ): List<String>? {
        var target = foldedWord
        val visited = HashSet<String>()
        repeat(MAX_REDIRECT_DEPTH) {
            if (!visited.add(target)) return null
            val locations = try {
                mdxParser.findKeyLocations(mdxUri, target)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                return null
            }
            if (locations.isEmpty()) return null
            val articles = try {
                mdxParser.readArticles(mdxUri, locations)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                return null
            }
            var redirect: String? = null
            for (article in articles) {
                val refs = MdxArticleParser.soundRefs(article)
                if (refs.isNotEmpty()) return refs
                if (redirect == null) redirect = MdxArticleParser.redirectTarget(article)
            }
            target = redirect?.trim()?.lowercase(Locale.ROOT) ?: return null
        }
        return null
    }

    private companion object {
        const val TAG = "AUDIO"
        const val MAX_REDIRECT_DEPTH = 5
    }
}

/** 全局发音库中的一本词典：词条与音频资源都来自它自己的 MDX/MDD。 */
internal class GlobalAudioDictionary(
    val name: String,
    val mdxUri: Uri,
    val provider: MddResourceProvider,
)
