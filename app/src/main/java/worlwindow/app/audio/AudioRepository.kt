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
import worlwindow.app.parser.MdxParser
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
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
 * - 音标点击 / 自动发音 / 背屏英文：只用当前学习词典（词条内 sound:// 引用优先，
 *   其次该词典 MDD 内的同名音频）；
 * - 底部发音按钮：只使用全局发音库（需求 十.4），口音按设置，不查当前词典。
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
     * 当前学习词典内发音（音标点击、自动发音、背屏英文朗读）。
     *
     * @param soundRefs 词条 HTML 中 sound:// 引用（可空）；先按口音匹配直接播放。
     * @return 实际播放的时长毫秒；0 表示静音（无音频不提示）。
     */
    suspend fun playPronunciation(
        wordKey: String,
        accent: Accent,
        dictionaryId: String?,
        soundRefs: List<String> = emptyList(),
    ): Long {
        val w = wordKey.trim().lowercase(Locale.ROOT)
        if (w.isEmpty()) return 0L
        val startedAt = System.currentTimeMillis()

        // 1. 词条内 sound:// 引用：带目标口音标记的优先，无标记的其次。
        //    这是详情页发音的同一路径（精确路径，懒查找，毫秒级）。
        if (dictionaryId != null && soundRefs.isNotEmpty()) {
            val provider = dictionaryProvider(dictionaryId)
            if (provider != null) {
                for (ref in soundRefs.filter { AudioAccent.matches(it, accent) }) {
                    val played = playFrom(provider, ref)
                    if (played > 0L) return logPronunciation(w, accent, "soundRef", ref, played, startedAt)
                }
                for (ref in soundRefs.filter { !AudioAccent.hasClassified(it) }) {
                    val played = playFrom(provider, ref)
                    if (played > 0L) return logPronunciation(w, accent, "soundRef", ref, played, startedAt)
                }
            }
        }

        // 2. 当前词典 MDD 的同名音频（候选名逐个懒查找，不建全量索引）。
        if (dictionaryId != null) {
            val provider = dictionaryProvider(dictionaryId)
            if (provider != null) {
                val name = withContext(Dispatchers.IO) { findAudioName(provider, w, accent) }
                if (name != null) {
                    val played = playFrom(provider, name)
                    if (played > 0L) return logPronunciation(w, accent, "词典", name, played, startedAt)
                }
            }
        }
        AppLog.d("AUDIO", "发音 $w ($accent) 未找到音频，耗时 ${System.currentTimeMillis() - startedAt}ms")
        return 0L
    }

    /** 一条发音结果日志：来源、文件、耗时、时长（只记关键信息）。 */
    private fun logPronunciation(
        word: String,
        accent: Accent,
        source: String,
        name: String,
        durationMs: Long,
        startedAt: Long,
    ): Long {
        AppLog.d(
            "AUDIO",
            "发音 $word ($accent) 来源=$source 文件=$name " +
                "耗时=${System.currentTimeMillis() - startedAt}ms 时长=${durationMs}ms",
        )
        return durationMs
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

    /** 等待滑动音效（含合并的补播）播放完：新的单词发音排在音效之后。 */
    suspend fun awaitSwipeSoundFinished() {
        effectPlayer.awaitIdle()
    }

    /**
     * 预热全局发音库（只扫描文件夹与 MDX/MDD 配对，不建索引）。
     * 进入学习页时后台调用，首次点击喇叭不再等待 SAF 扫描。
     */
    suspend fun prewarmGlobalLibrary(libraryUri: String?, accent: Accent) {
        if (libraryUri == null) return
        try {
            globalGroup(libraryUri, accent)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            // 预热失败不影响后续点击时的正常重试。
        }
    }

    /**
     * 底部发音按钮：只用全局发音库（需求 十.4），不查当前词典。
     *
     * 按 [wordKeys] 顺序逐个尝试（头词优先，其次跳转目标词）：在全局库内每本词典
     * 自己的 MDX 中查词条，按词条正文的 sound:// 引用到同名 MDD 取音频；
     * 口音按设置（目标口音优先，缺失时播放另一口音，无标记的通用）。
     */
    suspend fun playGlobalPronunciation(
        wordKeys: List<String>,
        accent: Accent,
        globalLibraryUri: String?,
    ): Long {
        val words = wordKeys
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (words.isEmpty()) return 0L
        if (globalLibraryUri == null) {
            AppLog.d("AUDIO", "全局发音 ${words.first()}：未设置全局发音库")
            return 0L
        }
        val group = globalGroup(globalLibraryUri, accent)
        if (group == null) {
            AppLog.d("AUDIO", "全局发音 ${words.first()}：发音库中没有可用词典")
            return 0L
        }
        val startedAt = System.currentTimeMillis()
        for (word in words) {
            val hit = withContext(Dispatchers.IO) { group.findAudio(word, accent) }
            if (hit == null) {
                AppLog.d(
                    "AUDIO",
                    "全局发音 $word：未找到音频文件（耗时 ${System.currentTimeMillis() - startedAt}ms）",
                )
                continue
            }
            val played = mddPlayer.play(hit.second)
            AppLog.d(
                "AUDIO",
                "全局发音 $word ($accent) 文件=${hit.first} " +
                    "耗时=${System.currentTimeMillis() - startedAt}ms 时长=${played}ms",
            )
            if (played > 0L) return played
            AppLog.d("AUDIO", "全局发音 $word：音频 ${hit.first} 播放失败")
        }
        return 0L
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
     * 全局发音组：扫描词典文件夹并配对 MDX/MDD，按口音筛选；
     * 扫描在 IO 线程执行，避免首次点击发音时阻塞主线程。
     */
    private suspend fun globalGroup(
        libraryUri: String,
        accent: Accent,
    ): GlobalAudioGroup? {
        val key = "$libraryUri|${accent.name}"
        globalGroups[key]?.let { return it }
        val group = withContext(Dispatchers.IO) {
            try {
                globalLibrary.resolve(libraryUri, accent)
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
