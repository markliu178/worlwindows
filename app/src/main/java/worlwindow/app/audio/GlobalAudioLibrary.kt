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
 * 当前学习词典的资源覆盖：全局库扫描时直接复用本辞典已配置的 MDX/MDD 资源，
 * 避免 MDX 与 MDD 不同名时被配对规则跳过。
 */
internal data class CurrentDictionaryOverride(
    val mdxUri: String,
    val provider: MddResourceProvider,
    val providerCacheKey: String,
) {
    /**
     * 词典导入用 ACTION_OPEN_DOCUMENT，发音库用 ACTION_OPEN_DOCUMENT_TREE：
     * 两者给出的 SAF URI 形式不同（后者带 /tree/ 段），统一取 decode 后的
     * 文档路径与文件名匹配，避免同一本 MDX 被判成两本。
     */
    private val documentId: String =
        Uri.decode(mdxUri.substringAfterLast('/')).substringAfter(':')

    private val fileName: String = documentId.substringAfterLast('/')

    fun matches(file: DocumentFile): Boolean {
        val fileId = Uri.decode(file.uri.toString().substringAfterLast('/')).substringAfter(':')
        if (fileId.equals(documentId, ignoreCase = true)) return true
        val name = file.name ?: return false
        return name.equals(fileName, ignoreCase = true)
    }
}

/**
 * 当前卡片已预加载的发音线索：顺延到本辞典时直接打开音频，不再检索 MDX 词条。
 *
 * [soundRefs] 来自卡片词条已解析的 sound:// 引用；[candidates] 是 MDD 同名候选名。
 */
internal data class CardAudioHint(
    val word: String,
    val soundRefs: List<String>,
    val candidates: List<String>,
)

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

    /**
     * 按发音库文件夹列表与口音解析出全局发音组；没有任何可用词典时返回 null。
     * 第一发音库的词典整体排在第二发音库之前。
     */
    fun resolve(
        libraryUris: List<String>,
        accent: Accent,
        override: CurrentDictionaryOverride? = null,
    ): GlobalAudioGroup? {
        val scanned = scanFolders(libraryUris, override)
        if (scanned.isEmpty()) return null
        val dictionaries = scanned.mapNotNull { dictionary ->
            val provider: MddResourceProvider = when {
                dictionary.isCurrent && override != null -> override.provider
                else -> {
                    val selected = selectForAccent(dictionary.mdds, accent)
                    if (selected.isEmpty()) return@mapNotNull null
                    CompositeMddResourceProvider(
                        selected.map { MddResourceProviderImpl(appContext, it.uri) },
                    )
                }
            }
            GlobalAudioDictionary(
                name = dictionary.name,
                mdxUri = dictionary.mdxUri,
                provider = provider,
                isCurrent = dictionary.isCurrent,
            )
        }
        if (dictionaries.isEmpty()) return null
        AppLog.d(
            TAG,
            "全局发音库已加载：${dictionaries.joinToString(" → ") { "${it.name}${if (it.isCurrent) "(当前)" else ""}" }}",
        )
        return GlobalAudioGroup(mdxParser, dictionaries)
    }

    /** 扫描全部发音库文件夹内的词典（不按口音筛选），供设置弹窗展示与排序。 */
    fun scan(libraryUris: List<String>): List<GlobalAudioDictionaryInfo> {
        val result = ArrayList<GlobalAudioDictionaryInfo>()
        libraryUris.filter { it.isNotBlank() }.distinct().forEach { libraryUri ->
            val root = treeRoot(libraryUri) ?: return@forEach
            val scanned = ArrayList<ScannedDictionary>()
            collectDictionaries(root, prefix = "", depth = 0, result = scanned)
            scanned.forEach { result += it.info.copy(libraryUri = libraryUri) }
        }
        // 同一本词典出现在多个文件夹时只保留一次（按 MDX URI 去重）。
        return result.distinctBy { it.key }.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    /** 逐个文件夹收集词典；同一本词典出现在多个文件夹时只保留一次（按 MDX URI 去重）。 */
    private fun scanFolders(
        libraryUris: List<String>,
        override: CurrentDictionaryOverride?,
    ): List<ScannedDictionary> {
        val scanned = ArrayList<ScannedDictionary>()
        libraryUris.filter { it.isNotBlank() }.distinct().forEach { libraryUri ->
            val root = treeRoot(libraryUri) ?: return@forEach
            val local = ArrayList<ScannedDictionary>()
            collectDictionaries(root, prefix = "", depth = 0, local, override)
            // 库内按名称排序，库与库之间保持“第一 → 第二”的优先级。
            scanned += local.sortedBy { it.name.lowercase(Locale.ROOT) }
        }
        return scanned.distinctBy { it.key }
    }

    private fun treeRoot(libraryUri: String): DocumentFile? {
        val uri = runCatching { Uri.parse(libraryUri) }.getOrNull() ?: return null
        val root = runCatching { DocumentFile.fromTreeUri(appContext, uri) }.getOrNull()
            ?: return null
        return root.takeIf { it.isDirectory }
    }

    /** 递归收集每本词典：同一目录内的 MDX 与同名 MDD 配对。 */
    private fun collectDictionaries(
        directory: DocumentFile,
        prefix: String,
        depth: Int,
        result: MutableList<ScannedDictionary>,
        override: CurrentDictionaryOverride? = null,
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
            val isCurrent = override != null && override.matches(file)
            val paired = MddPairing.pair(name, mdds) { it.name }
            if (paired.isEmpty() && !isCurrent) return@forEach
            result += ScannedDictionary(
                key = file.uri.toString(),
                name = name.dropLast(MDX_SUFFIX.length),
                mdxUri = file.uri,
                mdds = paired,
                isCurrent = isCurrent,
            )
        }
        children.filter { it.isDirectory }.forEach { child ->
            val name = child.name ?: return@forEach
            collectDictionaries(
                child,
                if (prefix.isEmpty()) name else "$prefix/$name",
                depth + 1,
                result,
                override,
            )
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
        /** MDX 文档 URI：跨文件夹唯一。 */
        val key: String,
        val name: String,
        val mdxUri: Uri,
        val mdds: List<MddFile>,
        val isCurrent: Boolean,
    ) {
        val info: GlobalAudioDictionaryInfo get() = GlobalAudioDictionaryInfo(key, name)
    }

    private companion object {
        const val TAG = "AUDIO"
        const val MDX_SUFFIX = ".mdx"
        const val MDD_SUFFIX = ".mdd"
        const val MAX_DEPTH = 4

        val WORD_BOUNDARY = Regex("[^a-z]+")
    }
}

/** 全局发音库中的一本词典（设置弹窗展示用）。 */
data class GlobalAudioDictionaryInfo(
    /** MDX 文档 URI，用于与“百家词典”匹配显示名和去重。 */
    val key: String,
    val name: String,
    /** 该词典来自哪个发音库文件夹（弹窗按库分组显示名称）。 */
    val libraryUri: String = "",
)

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
     *
     * 跨库排序：明确属于本词的音频 > 无法判断的直接词条 > 无法判断的跳转词条 >
     * 明确属于别的词的音频；同档保持“第一发音库优先”。第一本词典把 fornicate
     * 的音频挂在 fornication 下时，不能盖过第二本词典真正的 fornication。
     */
    suspend fun findAudio(
        wordKey: String,
        accent: Accent,
        hint: CardAudioHint? = null,
    ): Pair<String, InputStream>? {
        val word = wordKey.trim().lowercase(Locale.ROOT)
        if (word.isEmpty()) return null
        val currentHint = hint?.takeIf { it.word == word }
        val owned = ArrayList<Pair<GlobalAudioDictionary, List<String>>>()
        val direct = ArrayList<Pair<GlobalAudioDictionary, List<String>>>()
        val redirected = ArrayList<Pair<GlobalAudioDictionary, List<String>>>()
        val other = ArrayList<Pair<GlobalAudioDictionary, List<String>>>()
        for (dictionary in dictionaries) {
            if (currentHint != null && dictionary.isCurrent) {
                // 当前学习词典按所在顺位加入候选，不提前返回：排在前面的发音库仍优先，
                // 只有前面轮空才用卡片预加载引用就地发声，不检索 MDX。
                owned += dictionary to currentHint.soundRefs
                continue
            }
            val found = dictionary.soundRefs(mdxParser, word) ?: continue
            AppLog.d(
                TAG,
                "全局发音 $word：词典=${dictionary.name} 引用=${found.refs.size} " +
                    "归属=${found.ownership} 跳转=${found.redirected}",
            )
            when {
                found.ownership == MdxArticleParser.SoundOwnership.OWN ->
                    owned += dictionary to found.refs

                found.ownership == MdxArticleParser.SoundOwnership.OTHER ->
                    other += dictionary to found.refs

                found.redirected -> redirected += dictionary to found.refs
                else -> direct += dictionary to found.refs
            }
        }
        for (group in listOf(owned, direct, redirected, other)) {
            for ((dictionary, refs) in group) {
                val hit = if (currentHint != null && dictionary.isCurrent) {
                    openPreloaded(dictionary, refs, word, accent, currentHint.candidates)
                } else {
                    openFirst(dictionary, refs, word, accent)
                }
                if (hit != null) return hit
            }
        }
        return null
    }

    /**
     * 用卡片预加载的 sound:// 引用打开音频，缺失时退回 MDD 同名候选名。
     * 全程不查 MDX，只做 MDD 资源名二分定位。
     */
    private suspend fun openPreloaded(
        dictionary: GlobalAudioDictionary,
        refs: List<String>,
        word: String,
        accent: Accent,
        candidates: List<String>,
    ): Pair<String, InputStream>? {
        openFirst(dictionary, refs, word, accent, "（预加载）")?.let { return it }
        if (candidates.isEmpty()) return null
        // 候选名已按目标口音排好序，保持原顺序逐个精确查找。
        val hit = try {
            dictionary.provider.openFirst(candidates)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        }
        if (hit != null) {
            AppLog.d(
                TAG,
                "全局发音 $word ($accent) 词典=${dictionary.name} " +
                    "文件=${hit.first}（同名音频）",
            )
        } else {
            AppLog.d(TAG, "全局发音 $word：词典=${dictionary.name} 预加载与同名候选均未命中")
        }
        return hit
    }

    /** 按口音顺序逐个尝试引用，命中返回文件名与音频流。 */
    private suspend fun openFirst(
        dictionary: GlobalAudioDictionary,
        refs: List<String>,
        word: String,
        accent: Accent,
        source: String = "",
    ): Pair<String, InputStream>? {
        for (ref in AudioAccent.order(refs, accent)) {
            val stream = tryOpen(dictionary.provider, ref)
            if (stream == null) {
                AppLog.d(TAG, "全局发音 $word：词典=${dictionary.name} 打不开$source $ref")
                continue
            }
            AppLog.d(TAG, "全局发音 $word ($accent) 词典=${dictionary.name} 文件=$ref$source")
            return ref to stream
        }
        return null
    }

    private suspend fun tryOpen(provider: MddResourceProvider, name: String): InputStream? =
        try {
            provider.openExact(name)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        }

    /** 词条取到的音频引用、归属判定与是否经过跳转。 */
    private data class SoundRefs(
        val refs: List<String>,
        val ownership: MdxArticleParser.SoundOwnership,
        val redirected: Boolean,
    )

    /**
     * 词条正文中的 sound:// 引用；跟随 `@@@LINK=` 重定向，找不到返回 null。
     *
     * 同一词条里主词与派生词的音频混排时，只取查询词自己的（见
     * [MdxArticleParser.soundRefsForWord]）；归属不明的跳转引用作为兜底。
     */
    private suspend fun GlobalAudioDictionary.soundRefs(
        mdxParser: MdxParser,
        foldedWord: String,
    ): SoundRefs? {
        var target = foldedWord
        var redirected = false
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
                val refs = MdxArticleParser.soundRefsForWord(article, foldedWord)
                if (refs.isNotEmpty()) {
                    return SoundRefs(
                        refs = refs,
                        ownership = MdxArticleParser.soundOwnership(article, foldedWord),
                        redirected = redirected,
                    )
                }
                if (redirect == null) redirect = MdxArticleParser.redirectTarget(article)
            }
            target = redirect?.trim()?.lowercase(Locale.ROOT) ?: return null
            redirected = true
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
    val isCurrent: Boolean,
)
