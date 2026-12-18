package worlwindow.app.audio

import android.content.Context
import android.net.Uri
import androidx.annotation.RawRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import worlwindow.app.R
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.settings.Accent
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 发音与音效仓库（第 9 层，需求 十 全部、十六.15）。
 *
 * 普通模式绝不调用系统 TTS（需求 一.7）；无音频时静音，不提示、不发音。
 *
 * 发音优先级（需求 十.2–十.4）：
 * - 音标点击（左英右美）：词条内 sound:// 引用优先，其次当前学习词典的
 *   MDD 音频，缺失时回退到对应口音的全局发音库；
 * - 底部发音按钮：只使用全局发音库，口音按设置，不查当前词典；
 * - 全局发音库可选择一个词典文件夹，自动读取其中全部 MDD，并按文件名中的
 *   uk/us 等口音标记区分英音与美音。
 *
 * MDD 音频文件名匹配为启发式（真实词典差异大，真机再校正）：
 * 1. 归一化文件名（去路径、去扩展名、小写）与 wordKey 完全一致；
 * 2. 路径或文件名中的口音标记（us/ame/ga 为美式，uk/bre/br/rp/gb 为英式）
 *    与请求口音一致者优先，无标记的同名文件作为通用回退；
 * 3. 形如 word_key.us、word@us 的后缀标记按口音匹配。
 */
class AudioRepository(
    context: Context,
    private val dictionaryRepository: DictionaryRepository,
) {

    private val appContext = context.applicationContext
    private val mddPlayer = MddAudioPlayer(appContext)
    private val effectPlayer = SoundEffectPlayer(appContext)

    /** 词典 MDD 提供者缓存：dictionaryId → (mddUris, provider)，URI 变化时重建。 */
    private val dictionaryProviders =
        ConcurrentHashMap<String, Pair<String, MddResourceProvider>>()

    /** 全局发音库解析：选择文件夹后自动读取其中全部 MDD，并按口音筛选。 */
    private val globalLibrary = GlobalAudioLibrary(appContext)

    /** 全局发音库提供者缓存：library URI + 口音 → provider。 */
    private val globalProviders = ConcurrentHashMap<String, MddResourceProvider>()

    /** 发音文件名索引缓存（提供者 → 索引），见 [audioNameIndex]。 */
    private val audioIndexes = ConcurrentHashMap<MddResourceProvider, Map<String, List<String>>>()

    // -------------------------------------------------------------- 发音

    /**
     * 音标点击发音：当前词典英式/美式音频优先，缺失回退全局发音库
     * （需求 十.2–十.3）。
     *
     * @param soundRefs 词条 HTML 中 sound:// 引用（可空）；先按口音匹配直接播放。
     * @param globalLibraryUri 该口音的全局发音库 URI；null 表示未配置。
     * @return 实际播放的时长毫秒；0 表示静音（无音频不提示）。
     */
    suspend fun playPronunciation(
        wordKey: String,
        accent: Accent,
        dictionaryId: String?,
        soundRefs: List<String> = emptyList(),
        globalLibraryUri: String? = null,
    ): Long {
        val w = wordKey.trim().lowercase(Locale.ROOT)
        if (w.isEmpty()) return 0L

        // 1. 词条内 sound:// 引用：带目标口音标记的优先，无标记的其次。
        if (dictionaryId != null && soundRefs.isNotEmpty()) {
            val provider = dictionaryProvider(dictionaryId)
            if (provider != null) {
                for (ref in soundRefs.filter { matchesAccent(it, accent) }) {
                    val played = playFrom(provider, ref)
                    if (played > 0L) return played
                }
                for (ref in soundRefs.filter { !hasClassifiedAccent(it) }) {
                    val played = playFrom(provider, ref)
                    if (played > 0L) return played
                }
            }
        }

        // 2. 当前词典 MDD 的同名音频。
        if (dictionaryId != null) {
            val provider = dictionaryProvider(dictionaryId)
            if (provider != null) {
                val name = withContext(Dispatchers.IO) {
                    findAudioName(provider, w, accent)
                }
                if (name != null) {
                    val played = playFrom(provider, name)
                    if (played > 0L) return played
                }
            }
        }

        // 3. 全局发音库回退（选择的是文件夹时，自动读取其中的 MDD）。
        if (globalLibraryUri != null) {
            return playGlobalPronunciation(w, accent, globalLibraryUri)
        }
        return 0L
    }

    /**
     * 直接播放指定资源提供者中的音频（详情页点击 sound:// 音标链接）。
     * 提供者由调用方给出当前词典的 MDD / 文件夹资源读取器，不查全局库。
     */
    suspend fun playResource(provider: MddResourceProvider, name: String): Long =
        playFrom(provider, name)

    /** 等待当前已开始的单词发音自然播放完毕（不打断已开始的播放）。 */
    suspend fun awaitPlaybackFinished() {
        mddPlayer.awaitIdle()
    }

    /** 底部发音按钮：只用全局发音库（需求 十.4），不查当前词典。 */
    suspend fun playGlobalPronunciation(
        wordKey: String,
        accent: Accent,
        globalLibraryUri: String?,
    ): Long {
        val w = wordKey.trim().lowercase(Locale.ROOT)
        if (w.isEmpty() || globalLibraryUri == null) return 0L
        val provider = globalProvider(globalLibraryUri, accent) ?: return 0L
        val name = withContext(Dispatchers.IO) { findAudioName(provider, w, accent) }
        return if (name != null) playFrom(provider, name) else 0L
    }

    // -------------------------------------------------------------- 音效

    /**
     * 滑动音效：自定义 URI 优先，否则播放内置音效（需求 五.8、十.8）。
     * 返回音效时长毫秒，供快速学习推进计时（需求 八.5）。
     */
    suspend fun playSwipeSound(builtInId: Int, customUri: String?): Long {
        val uri = customUri?.takeIf { it.isNotBlank() }
        return if (uri != null) {
            effectPlayer.playUri(Uri.parse(uri))
        } else {
            effectPlayer.playRaw(builtInSwipeSoundResId(builtInId))
        }
    }

    /** 立即停止并释放所有播放器（退出学习时调用，避免泄漏）。 */
    fun release() {
        mddPlayer.release()
        effectPlayer.release()
    }

    // ------------------------------------------------------------------ 内部

    /** 内置滑动音效资源 id（第 9 层新增，随软件分发，GPL-3.0 兼容）。 */
    @RawRes
    fun builtInSwipeSoundResId(builtInId: Int): Int = when (builtInId) {
        2 -> R.raw.swipe_sound_2
        3 -> R.raw.swipe_sound_3
        else -> R.raw.swipe_sound_1
    }

    private suspend fun playFrom(provider: MddResourceProvider, name: String): Long {
        val stream = try {
            provider.open(name)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        } ?: return 0L
        return mddPlayer.play(stream)
    }

    private suspend fun dictionaryProvider(dictionaryId: String): MddResourceProvider? {
        val dictionary = dictionaryRepository.findById(dictionaryId) ?: return null
        if (dictionary.mddUris.isBlank()) return null
        val cached = dictionaryProviders[dictionaryId]
        if (cached != null && cached.first == dictionary.mddUris) {
            return cached.second
        }
        // 同名多卷 MDD 按顺序合并查找（与详情页资源拦截一致）。
        val provider: MddResourceProvider = CompositeMddResourceProvider(
            dictionary.mddUris.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { uri -> MddResourceProviderImpl(appContext, Uri.parse(uri)) },
        )
        dictionaryProviders[dictionaryId] = dictionary.mddUris to provider
        return provider
    }

    /**
     * 全局发音库提供者：文件夹会扫描其中全部 MDD 并按口音筛选；
     * 扫描在 IO 线程执行，避免首次点击发音时阻塞主线程。
     */
    private suspend fun globalProvider(
        libraryUri: String,
        accent: Accent,
    ): MddResourceProvider? {
        val key = "$libraryUri|${accent.name}"
        globalProviders[key]?.let { return it }
        val provider = withContext(Dispatchers.IO) {
            try {
                globalLibrary.resolve(libraryUri, accent)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                null
            }
        } ?: return null
        globalProviders[key] = provider
        return provider
    }

    // -------------------------------------------------------- 音频名匹配启发式

    /** 在词典/发音库的文件列表中找 wordKey 的音频文件名；找不到返回 null。 */
    private suspend fun findAudioName(
        provider: MddResourceProvider,
        wordKey: String,
        accent: Accent,
    ): String? {
        val index = audioNameIndex(provider)
        val candidates = index[wordKey] ?: return null

        val targetMarkers = accentMarkers(accent)
        val otherMarkers = accentMarkers(accent.other())
        var generic: String? = null

        for (file in candidates) {
            val normalized = normalizeAudioName(file) ?: continue
            val segments = normalized.split(FILE_SEPARATOR).filter { it.isNotEmpty() }
            if (segments.isEmpty()) continue
            val baseName = segments.last().substringBeforeLast('.')
            val baseTokens = tokenize(baseName)
            if (baseTokens.isEmpty() || baseTokens.first() != wordKey) continue

            // 文件名后缀与路径段中的口音标记。
            val contextTokens = (baseTokens.drop(1) + segments.dropLast(1))
                .flatMap(::tokenize)
                .distinct()
            val hasTarget = contextTokens.any { it in targetMarkers }
            val hasOther = contextTokens.any { it in otherMarkers }
            when {
                hasTarget -> return file
                hasOther -> Unit // 同名但为另一口音，跳过
                generic == null -> generic = file // 同名且无口音标记：通用回退
            }
        }
        return generic
    }

    /**
     * 发音库文件名索引：文件名首个单词标记 → 候选文件。每个提供者只建一次；
     * 查找从“逐个扫描并分词全部文件”变为一次哈希查询，也不再每次重建合并文件列表。
     */
    private suspend fun audioNameIndex(provider: MddResourceProvider): Map<String, List<String>> {
        audioIndexes[provider]?.let { return it }
        val files = try {
            provider.listFiles()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            return emptyMap()
        }
        val index = HashMap<String, MutableList<String>>()
        for (file in files) {
            val normalized = normalizeAudioName(file) ?: continue
            val fileName = normalized.split(FILE_SEPARATOR, '/').last()
            if (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in NON_AUDIO_EXTENSIONS) {
                continue
            }
            val baseName = fileName.substringBeforeLast('.')
            val firstToken = tokenize(baseName).firstOrNull() ?: continue
            index.getOrPut(firstToken) { ArrayList(1) }.add(file)
        }
        audioIndexes[provider] = index
        return index
    }

    /** sound:// 引用是否带指定口音标记。 */
    private fun matchesAccent(ref: String, accent: Accent): Boolean {
        val normalized = normalizeAudioName(ref) ?: return false
        val tokens = tokenize(normalized.split(FILE_SEPARATOR, '/').last())
        return tokens.drop(1).any { it in accentMarkers(accent) }
    }

    /** sound:// 引用是否完全无法识别口音（通用音频）。 */
    private fun hasClassifiedAccent(ref: String): Boolean {
        val normalized = normalizeAudioName(ref) ?: return false
        val tokens = tokenize(normalized.split(FILE_SEPARATOR, '/').last())
        val rest = tokens.drop(1)
        return rest.any { it in UK_MARKERS || it in US_MARKERS }
    }

    private fun accentMarkers(accent: Accent): Set<String> = when (accent) {
        Accent.BRITISH -> UK_MARKERS
        Accent.AMERICAN -> US_MARKERS
    }

    private fun Accent.other(): Accent = when (this) {
        Accent.BRITISH -> Accent.AMERICAN
        Accent.AMERICAN -> Accent.BRITISH
    }

    private fun normalizeAudioName(name: String): String? =
        name.trim().replace('/', '\\').lowercase(Locale.ROOT)
            .takeIf { it.isNotEmpty() }

    private fun tokenize(value: String): List<String> =
        value.split(WORD_BOUNDARY).filter { it.isNotEmpty() }

    private companion object {
        const val FILE_SEPARATOR = '\\'
        val WORD_BOUNDARY = Regex("[^a-z]+")

        /** 美式口音常见标记。 */
        val US_MARKERS = setOf("us", "ame", "ga")

        /** 英式口音常见标记。 */
        val UK_MARKERS = setOf("uk", "bre", "br", "rp", "gb")

        /** 同名资源中明确不是音频的扩展名，跳过以免把图片当成发音。 */
        val NON_AUDIO_EXTENSIONS = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico",
            "css", "js", "html", "htm", "xml", "json", "txt",
            "woff", "woff2", "ttf", "otf", "eot",
        )
    }
}
