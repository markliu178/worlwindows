package worlwindow.app.audio

import android.content.Context
import android.net.Uri
import androidx.annotation.RawRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import worlwindow.app.R
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.settings.Accent
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.MdxParser
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.FolderResourceProvider
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import worlwindow.app.util.AppLog
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 发音与音效仓库（第 9 层，需求 十 全部、十六.15）。
 *
 * 普通模式绝不调用系统 TTS（需求 一.7）；无音频时静音，不提示、不发音。
 *
 * 发音规则：
 * - 音标点击：当前学习词典对应口音的音频优先（词条内 sound:// 引用优先，其次该词典
 *   MDD 内的同名音频），词典内找不到时回退到全局发音库（三个库按顺序尝试）；
 * - 自动发音与底部发音按钮：统一按全局发音库 1→2→3 顺延（当前口音优先，再另一口音）。
 *   若当前学习词典本身就在某个发音库里，顺延到它时直接用卡片已预加载的 sound:// 引用
 *   和本辞典 MDD 取音频，既不重复检索词条，也不必等所有库轮空后再兜底；
 * - 背屏英文朗读：与音标点击同一路径（当前词典优先，缺失时回退全局库）。
 *   全局库是用户选择的词典文件夹：用单词在库内词典自己的 MDX 词条中查出发音
 *   引用，再到同名 MDD 取音频，不依赖不同词典之间的音频命名规则是否一致。
 *
 * 当前词典内按单词猜 MDD 文件名为兜底启发式（真实词典差异大）：
 * 1. 归一化文件名（去路径、去扩展名、小写）与 wordKey 完全一致；
 * 2. 路径或文件名中的口音标记（us/ame/ga 为美式，uk/bre/br/rp/gb 为英式）
 *    与请求口音一致者优先，无标记的同名文件作为通用回退；
 * 3. 形如 word_key.us、word@us 的后缀标记按口音匹配。
 */
class AudioRepository(
    context: Context,
    private val dictionaryRepository: DictionaryRepository,
    mdxParser: MdxParser,
) {

    private val appContext = context.applicationContext
    private val mddPlayer = MddAudioPlayer(appContext)
    private val effectPlayer = SoundEffectPlayer(appContext)

    /** 词典 MDD 提供者缓存：dictionaryId → (mddUris, provider)，URI 变化时重建。 */
    private val dictionaryProviders =
        ConcurrentHashMap<String, Pair<String, MddResourceProvider>>()

    /** 全局发音库解析：词典文件夹内的 MDX 查词 + 同名 MDD 取音频，按口音筛选。 */
    private val globalLibrary = GlobalAudioLibrary(appContext, mdxParser)

    /** 全局发音库缓存：library URI + 口音 → 已解析的发音组。 */
    private val globalGroups = ConcurrentHashMap<String, GlobalAudioGroup>()

    // -------------------------------------------------------------- 发音

    /**
     * 解析当前学习词典内的发音音频（不播放）。
     *
     * 词典内优先用词条 sound:// 引用，其次词典 MDD 同名音频。
     * 命中时返回已打开的音频流；调用方负责播放或关闭。
     */
    suspend fun resolvePronunciation(
        wordKey: String,
        accent: Accent,
        dictionaryId: String?,
        soundRefs: List<String> = emptyList(),
    ): ResolvedPronunciation? {
        val w = wordKey.trim().lowercase(Locale.ROOT)
        if (w.isEmpty()) return null

        val provider = dictionaryId?.let { dictionaryProvider(it) } ?: return null
        if (soundRefs.isNotEmpty()) {
            val ordered = soundRefs.filter { AudioAccent.matches(it, accent) } +
                soundRefs.filter { !AudioAccent.hasClassified(it) }
            for (ref in ordered) {
                val stream = openFrom(provider, ref) ?: continue
                return ResolvedPronunciation("soundRef", ref, stream)
            }
        }
        val name = withContext(Dispatchers.IO) { findAudioName(provider, w, accent) }
        if (name != null) {
            val stream = openFrom(provider, name)
            if (stream != null) return ResolvedPronunciation("词典", name, stream)
        }
        return null
    }

    /** 播放已解析的发音音频并返回时长（毫秒）。 */
    suspend fun playResolved(hit: ResolvedPronunciation): Long = mddPlayer.play(hit.stream)

    /**
     * 播放某本词典中的例句音频（例句页）：资源名来自该词条例句节点的 sound:// 引用。
     * [speed] 同时作为后续音频的默认速度。
     */
    suspend fun playExampleAudio(dictionaryId: String, soundRef: String, speed: Float): Long {
        mddPlayer.setSpeed(speed)
        val provider = dictionaryProvider(dictionaryId) ?: return 0L
        // 例句音频必须精确命中：文件夹的近似名兜底不能把别的 mp3 当成这条例句。
        val stream = try {
            withContext(Dispatchers.IO) { provider.openExact(soundRef) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        } ?: return 0L
        return mddPlayer.play(stream)
    }

    /** 例句页：暂停 / 继续 / 倍速 / 停止当前音频。 */
    fun pausePlayback() = mddPlayer.pause()

    fun resumePlayback() = mddPlayer.resume()

    fun setPlaybackSpeed(speed: Float) = mddPlayer.setSpeed(speed)

    fun stopPlayback() = mddPlayer.stop()

    /** 按当前口音排序同一例句的多个音频引用。 */
    fun orderSoundRefs(refs: List<String>, accent: Accent): List<String> =
        AudioAccent.order(refs, accent)

    /**
     * 同一音频的候选名，目标口音优先。
     * 只识别预生成 TTS 与 OALDPE 例句命名，其它词典原样返回。
     */
    fun preferAccent(name: String, accent: Accent): List<String> =
        AudioAccent.prefer(name, accent)

    /**
     * 依次尝试多个资源名并播放第一个存在的（英音优先、缺失回退美音）。
     * 返回实际播放的资源名与时长；全部不存在时返回 null。
     */
    suspend fun playFirstResource(
        provider: MddResourceProvider,
        names: List<String>,
    ): Pair<String, Long>? {
        if (names.isEmpty()) return null
        val hit = try {
            withContext(Dispatchers.IO) { provider.openFirst(names) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        } ?: return null
        return hit.first to mddPlayer.play(hit.second)
    }

    /** 等待当前已开始的单词发音自然播放完毕（不打断已开始的播放）。 */
    suspend fun awaitPlaybackFinished() {
        mddPlayer.awaitIdle()
    }

    /** 等待滑动音效（含合并的补播）播放完：新的单词发音排在音效之后。 */
    suspend fun awaitSwipeSoundFinished() {
        effectPlayer.awaitIdle()
    }

    /**
     * 预热全局发音库（只扫描文件夹与 MDX/MDD 配对，不建索引）。
     * 进入学习页时后台调用，首次点击喇叭不再等待 SAF 扫描。
     */
    suspend fun prewarmGlobalLibrary(
        libraryUris: List<String>,
        accent: Accent,
        currentDictionaryId: String? = null,
    ) {
        if (libraryUris.isEmpty()) return
        try {
            globalGroup(libraryUris, accent, currentDictionaryOverride(currentDictionaryId))
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            // 预热失败不影响后续点击时的正常重试。
        }
    }

    /** 扫描发音库文件夹内的全部词典（设置弹窗展示与排序用）。 */
    suspend fun scanGlobalDictionaries(
        libraryUris: List<String>,
    ): List<GlobalAudioDictionaryInfo> =
        withContext(Dispatchers.IO) { globalLibrary.scan(libraryUris) }

    /**
     * 自动发音 / 底部发音按钮：按全局发音库 1→2→3 顺延（当前口音优先，再另一口音）。
     *
     * 按 [wordKeys] 顺序逐个尝试（头词优先，其次跳转目标词）：在全局库内每本词典
     * 自己的 MDX 中查词条，按词条正文的 sound:// 引用到同名 MDD 取音频；
     * 顺延到当前学习词典时改用 [currentSoundRefs]（卡片已预加载），不重复检索词条。
     * 口音按设置（目标口音优先，缺失时播放另一口音，无标记的通用）。
     */
    suspend fun playGlobalPronunciation(
        wordKeys: List<String>,
        accent: Accent,
        globalLibraryUris: List<String>,
        currentDictionaryId: String? = null,
        currentWord: String? = null,
        currentSoundRefs: List<String> = emptyList(),
    ): Long {
        val lookup = prepareGlobalLookup(
            wordKeys, accent, globalLibraryUris,
            currentDictionaryId, currentWord, currentSoundRefs, "全局发音",
        ) ?: return 0L
        val startedAt = System.currentTimeMillis()
        for (word in lookup.words) {
            val hit = withContext(Dispatchers.IO) {
                lookup.group.findAudio(word, accent, lookup.hint)
            }
            if (hit == null) {
                AppLog.d(
                    "AUDIO",
                    "${lookup.label} $word：未找到音频文件（耗时 ${System.currentTimeMillis() - startedAt}ms）",
                )
                continue
            }
            val played = mddPlayer.play(hit.second)
            AppLog.d(
                "AUDIO",
                "${lookup.label} $word ($accent) 文件=${hit.first} " +
                    "耗时=${System.currentTimeMillis() - startedAt}ms 时长=${played}ms",
            )
            if (played > 0L) return played
            AppLog.d("AUDIO", "${lookup.label} $word：音频 ${hit.first} 播放失败")
        }
        return 0L
    }

    /**
     * 解析全局发音库中的发音音频（不播放）。
     *
     * 逻辑与 [playGlobalPronunciation] 一致：按词典顺序查找，返回第一个可打开的音频流。
     */
    suspend fun resolveGlobalPronunciation(
        wordKeys: List<String>,
        accent: Accent,
        globalLibraryUris: List<String>,
        currentDictionaryId: String? = null,
        currentWord: String? = null,
        currentSoundRefs: List<String> = emptyList(),
    ): ResolvedPronunciation? {
        val lookup = prepareGlobalLookup(
            wordKeys, accent, globalLibraryUris,
            currentDictionaryId, currentWord, currentSoundRefs, "自动发音",
        ) ?: return null
        val startedAt = System.currentTimeMillis()
        for (word in lookup.words) {
            val hit = withContext(Dispatchers.IO) {
                lookup.group.findAudio(word, accent, lookup.hint)
            }
            if (hit == null) {
                AppLog.d(
                    "AUDIO",
                    "${lookup.label} $word：未找到音频文件（耗时 ${System.currentTimeMillis() - startedAt}ms）",
                )
                continue
            }
            AppLog.d(
                "AUDIO",
                "${lookup.label} $word ($accent) 文件=${hit.first} " +
                    "耗时=${System.currentTimeMillis() - startedAt}ms",
            )
            return ResolvedPronunciation("global", hit.first, hit.second)
        }
        return null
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

    /** 预热滑动音效（进入学习页调用）：首次滑动不再等待 SoundPool 解码。 */
    suspend fun preloadSwipeSound(builtInId: Int, customUri: String?) {
        val uri = customUri?.takeIf { it.isNotBlank() }
        if (uri != null) {
            effectPlayer.preloadUri(Uri.parse(uri))
        } else {
            effectPlayer.preloadRaw(builtInSwipeSoundResId(builtInId))
        }
    }

    /** 立即停止并释放所有播放器（退出学习时调用，避免泄漏）。 */
    fun release() {
        mddPlayer.release()
        effectPlayer.release()
    }

    /**
     * 内存紧张时释放可重建的缓存（发音文件名索引、提供者缓存）。
     * 正在播放的音频不受影响，下次发音时按需重建。
     */
    fun clearCaches() {
        globalGroups.clear()
        dictionaryProviders.clear()
    }

    // ------------------------------------------------------------------ 内部

    /** 内置滑动音效资源 id（第 9 层新增，随软件分发，GPL-3.0 兼容）。 */
    @RawRes
    fun builtInSwipeSoundResId(builtInId: Int): Int = when (builtInId) {
        2 -> R.raw.swipe_tick
        3 -> R.raw.swipe_flip
        4 -> R.raw.swipe_glock
        5 -> R.raw.swipe_bell
        6 -> R.raw.swipe_soft_bell
        7 -> R.raw.swipe_glass
        8 -> R.raw.swipe_fifth_bell
        9 -> R.raw.swipe_tock
        10 -> R.raw.swipe_ping
        11 -> R.raw.swipe_tick_hi
        12 -> R.raw.swipe_chime
        13 -> R.raw.swipe_glide_up
        14 -> R.raw.swipe_glide_down
        15 -> R.raw.swipe_breathy
        16 -> R.raw.swipe_fourth_up
        17 -> R.raw.swipe_crystal
        18 -> R.raw.swipe_crackle
        else -> R.raw.swipe_paper
    }

    private suspend fun openFrom(provider: MddResourceProvider, name: String): java.io.InputStream? =
        try {
            withContext(Dispatchers.IO) { provider.open(name) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        }

    private suspend fun dictionaryProvider(dictionaryId: String): MddResourceProvider? {
        val dictionary = dictionaryRepository.findById(dictionaryId) ?: return null
        return dictionaryProvider(dictionary)
    }

    private suspend fun dictionaryProvider(dictionary: DictionaryEntity): MddResourceProvider? {
        val cacheKey = dictionary.mddUris + "\n" + dictionary.resourceFolderUri
        val cached = dictionaryProviders[dictionary.id]
        if (cached != null && cached.first == cacheKey) {
            return cached.second
        }
        // 与详情页一致：词典文件夹散文件优先，其次同名多卷 MDD 按顺序合并。
        val providers = buildList {
            dictionary.resourceFolderUri
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { uri -> add(FolderResourceProvider(appContext, Uri.parse(uri))) }
            addAll(
                dictionary.mddUris.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { uri -> MddResourceProviderImpl(appContext, Uri.parse(uri)) },
            )
        }
        if (providers.isEmpty()) return null
        val provider: MddResourceProvider = CompositeMddResourceProvider(providers)
        dictionaryProviders[dictionary.id] = cacheKey to provider
        return provider
    }

    /** 当前学习词典的资源覆盖：全局库扫描时复用本辞典已配置的 MDX/MDD 资源。 */
    private suspend fun currentDictionaryOverride(
        dictionaryId: String?,
    ): CurrentDictionaryOverride? {
        val id = dictionaryId?.takeIf { it.isNotEmpty() } ?: return null
        val dictionary = dictionaryRepository.findById(id) ?: return null
        val mdxUri = dictionary.mdxUri.takeIf { it.isNotEmpty() } ?: return null
        val provider = dictionaryProvider(dictionary) ?: return null
        return CurrentDictionaryOverride(
            mdxUri = mdxUri,
            provider = provider,
            providerCacheKey = dictionary.mddUris + "\n" + dictionary.resourceFolderUri,
        )
    }

    /** 卡片已预加载的发音线索：只对该卡片主词生效，避免误用别的词条的引用。 */
    private fun cardAudioHint(
        override: CurrentDictionaryOverride?,
        word: String?,
        soundRefs: List<String>,
        accent: Accent,
    ): CardAudioHint? {
        val key = word?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        return override?.let {
            CardAudioHint(
                word = key,
                soundRefs = soundRefs,
                candidates = candidateAudioNames(key, accent),
            )
        }
    }

    /** 自动发音 / 底部喇叭共用的查找准备：归一化词表、解析发音组与卡片预加载线索。 */
    private suspend fun prepareGlobalLookup(
        wordKeys: List<String>,
        accent: Accent,
        globalLibraryUris: List<String>,
        currentDictionaryId: String?,
        currentWord: String?,
        currentSoundRefs: List<String>,
        label: String,
    ): GlobalLookup? {
        val words = wordKeys
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (words.isEmpty()) return null
        if (globalLibraryUris.isEmpty()) {
            AppLog.d("AUDIO", "$label ${words.first()}：未设置全局发音库")
            return null
        }
        val override = currentDictionaryOverride(currentDictionaryId)
        val group = globalGroup(globalLibraryUris, accent, override)
        if (group == null) {
            AppLog.d("AUDIO", "$label ${words.first()}：发音库中没有可用词典")
            return null
        }
        return GlobalLookup(
            group = group,
            hint = cardAudioHint(override, currentWord, currentSoundRefs, accent),
            words = words,
            label = label,
        )
    }

    private data class GlobalLookup(
        val group: GlobalAudioGroup,
        val hint: CardAudioHint?,
        val words: List<String>,
        val label: String,
    )

    /**
     * 全局发音组：扫描词典文件夹并配对 MDX/MDD，按口音筛选；
     * 扫描在 IO 线程执行，避免首次点击发音时阻塞主线程。
     * 词典顺序与当前学习词典资源都参与缓存 key：调整顺序或切换词典后不会命中旧组。
     */
    private suspend fun globalGroup(
        libraryUris: List<String>,
        accent: Accent,
        override: CurrentDictionaryOverride? = null,
    ): GlobalAudioGroup? {
        val overrideKey = override?.let { "${it.mdxUri}|${it.providerCacheKey}" }.orEmpty()
        val key = "${libraryUris.joinToString("|")}|${accent.name}|$overrideKey"
        globalGroups[key]?.let { return it }
        val group = withContext(Dispatchers.IO) {
            try {
                globalLibrary.resolve(libraryUris, accent, override)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                null
            }
        } ?: return null
        globalGroups[key] = group
        return group
    }

    // -------------------------------------------------------- 音频名匹配

    /**
     * 在当前词典 MDD 中找 [wordKey] 的音频文件名；找不到返回 null。
     *
     * 不建立全量文件索引：按“常见目录 + 文件名 + 口音标记”生成候选名，
     * 交给 [MddResourceProvider.openFirst] 在词块索引上逐个懒查找
     * （与普通查词完全相同的检索方式，通常只解压 1–2 个词块）。
     */
    private suspend fun findAudioName(
        provider: MddResourceProvider,
        wordKey: String,
        accent: Accent,
    ): String? {
        val candidates = candidateAudioNames(wordKey, accent)
        if (candidates.isEmpty()) return null
        val startedAt = System.currentTimeMillis()
        val hit = try {
            provider.openFirst(candidates)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        }
        val name = hit?.let { (matched, stream) ->
            runCatching { stream.close() }
            matched
        }
        val elapsed = System.currentTimeMillis() - startedAt
        if (name != null || elapsed >= SLOW_AUDIO_LOOKUP_MS) {
            AppLog.d(
                "AUDIO",
                "查找 $wordKey ($accent) → ${name ?: "无"}，候选 ${candidates.size} 个，${elapsed}ms",
            )
        }
        return name
    }

    /**
     * 候选音频名：常见目录 × 文件名（含口音标记）× 扩展名，按命中概率排序。
     * 只是“猜路径”，猜不中不会建索引，代价很小。
     */
    private fun candidateAudioNames(word: String, accent: Accent): List<String> {
        val extensions = listOf("mp3", "wav")
        val markers = AudioAccent.markers(accent).toList()
        val directories = buildList {
            add("")
            add("sound/")
            add("audio/")
            add("media/")
            markers.forEach { add("$it/") }
            markers.forEach { add("sound/$it/") }
        }
        val stems = buildList {
            add(word)
            markers.forEach { add("${word}_$it") }
            markers.forEach { add("$word.$it") }
        }
        val result = LinkedHashSet<String>()
        directories.forEach { directory ->
            stems.forEach { stem ->
                extensions.forEach { extension -> result += "$directory$stem.$extension" }
            }
        }
        return result.take(MAX_AUDIO_CANDIDATES)
    }

    private companion object {
        /** 单次发音最多尝试的候选文件名数量。 */
        const val MAX_AUDIO_CANDIDATES = 30

        /** 超过该耗时的发音查找才写日志。 */
        const val SLOW_AUDIO_LOOKUP_MS = 80L
    }
}
