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
import worlwindow.app.parser.mdd.FolderResourceProvider
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import worlwindow.app.util.AppLog
import java.io.Closeable
import java.io.InputStream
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
     * 当前学习词典内发音（音标点击、自动发音、背屏英文朗读）：找到第一段可打开的音频，
     * 不播放。
     *
     * 优先级与播放路径一致：
     * 1. 词条 HTML 中 sound:// 引用（目标口音优先，无标记其次）；
     * 2. 当前词典 MDD 内的同名音频。
     *
     * @param soundRefs 词条 HTML 中 sound:// 引用（可空）。
     * @return null 表示没有音频（静音，不提示）。
     */
    suspend fun resolvePronunciation(
        wordKey: String,
        accent: Accent,
        dictionaryId: String?,
        soundRefs: List<String> = emptyList(),
    ): ResolvedPronunciation? {
        val w = wordKey.trim().lowercase(Locale.ROOT)
        if (w.isEmpty()) return null
        val startedAt = System.currentTimeMillis()

        // 1. 词条内 sound:// 引用：带目标口音标记的优先，无标记的其次。
        //    这是详情页发音的同一路径（精确路径，懒查找，毫秒级）。
        if (dictionaryId != null && soundRefs.isNotEmpty()) {
            val provider = dictionaryProvider(dictionaryId)
            if (provider != null) {
                for (ref in soundRefs.filter { AudioAccent.matches(it, accent) }) {
                    openFrom(provider, ref)?.let { stream ->
                        return ResolvedPronunciation(
                            w, accent, "soundRef", ref,
                            System.currentTimeMillis() - startedAt, stream,
                        )
                    }
                }
                for (ref in soundRefs.filter { !AudioAccent.hasClassified(it) }) {
                    openFrom(provider, ref)?.let { stream ->
                        return ResolvedPronunciation(
                            w, accent, "soundRef", ref,
                            System.currentTimeMillis() - startedAt, stream,
                        )
                    }
                }
            }
        }

        // 2. 当前词典 MDD 的同名音频（候选名逐个懒查找，不建全量索引）。
        if (dictionaryId != null) {
            val provider = dictionaryProvider(dictionaryId)
            if (provider != null) {
                val name = withContext(Dispatchers.IO) { findAudioName(provider, w, accent) }
                if (name != null) {
                    openFrom(provider, name)?.let { stream ->
                        return ResolvedPronunciation(
                            w, accent, "词典", name,
                            System.currentTimeMillis() - startedAt, stream,
                        )
                    }
                }
            }
        }
        return null
    }

    /**
     * 播放已解析的发音并释放音频流，返回时长毫秒；0 表示播放失败。
     * 解析（[resolvePronunciation]）可提前与切卡动画/上一段发音并行。
     */
    suspend fun playResolved(resolved: ResolvedPronunciation): Long {
        val duration = try {
            mddPlayer.play(resolved.openStream())
        } finally {
            resolved.close()
        }
        return if (duration > 0L) {
            logPronunciation(
                resolved.word,
                resolved.accent,
                resolved.source,
                resolved.name,
                duration,
                resolved.lookupMs,
            )
        } else {
            duration
        }
    }

    /**
     * 当前学习词典内发音（音标点击、自动发音、背屏英文朗读）：解析后播放。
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
        val resolved = resolvePronunciation(wordKey, accent, dictionaryId, soundRefs)
        if (resolved == null) {
            AppLog.d("AUDIO", "发音 $w ($accent) 未找到音频，耗时 ${System.currentTimeMillis() - startedAt}ms")
            return 0L
        }
        return playResolved(resolved)
    }

    /** 一条发音结果日志：来源、文件、查找耗时、时长（只记关键信息）。 */
    private fun logPronunciation(
        word: String,
        accent: Accent,
        source: String,
        name: String,
        durationMs: Long,
        lookupMs: Long,
    ): Long {
        AppLog.d(
            "AUDIO",
            "发音 $word ($accent) 来源=$source 文件=$name " +
                "查找=${lookupMs}ms 时长=${durationMs}ms",
        )
        return durationMs
    }

    /**
     * 直接播放指定资源提供者中的音频（详情页点击 sound:// 音标链接）。
     * 提供者由调用方给出当前词典的 MDD / 文件夹资源读取器，不查全局库。
     */
    suspend fun playResource(provider: MddResourceProvider, name: String): Long =
        playFrom(provider, name)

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
    ) {
        if (libraryUris.isEmpty()) return
        try {
            globalGroup(libraryUris, accent)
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
     * 全局发音库解析（不播放）：按 [wordKeys] 顺序逐个尝试（头词优先，其次跳转目标词）。
     *
     * 在全局库内每本词典自己的 MDX 中查词条，按词条正文的 sound:// 引用到同名 MDD
     * 取音频；口音按设置（目标口音优先，缺失时播放另一口音，无标记的通用）。
     * 未配置发音库或没有可用词典时返回 null。
     */
    suspend fun resolveGlobalPronunciation(
        wordKeys: List<String>,
        accent: Accent,
        globalLibraryUris: List<String>,
    ): ResolvedPronunciation? {
        val words = wordKeys
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (words.isEmpty()) return null
        if (globalLibraryUris.isEmpty()) {
            AppLog.d("AUDIO", "全局发音 ${words.first()}：未设置全局发音库")
            return null
        }
        val group = globalGroup(globalLibraryUris, accent) ?: run {
            AppLog.d("AUDIO", "全局发音 ${words.first()}：发音库中没有可用词典")
            return null
        }
        val startedAt = System.currentTimeMillis()
        for (word in words) {
            val hit = withContext(Dispatchers.IO) { group.findAudio(word, accent) } ?: continue
            return ResolvedPronunciation(
                word, accent, "全局", hit.first,
                System.currentTimeMillis() - startedAt, hit.second,
            )
        }
        return null
    }

    /**
     * 底部发音按钮：只用全局发音库（需求 十.4），不查当前词典。
     */
    suspend fun playGlobalPronunciation(
        wordKeys: List<String>,
        accent: Accent,
        globalLibraryUris: List<String>,
    ): Long {
        val resolved = resolveGlobalPronunciation(wordKeys, accent, globalLibraryUris)
            ?: return 0L
        return playResolved(resolved)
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

    /** 停止当前发音但保留播放器（离开详情页等场景，下次播放无需重建）。 */
    fun stop() {
        mddPlayer.stop()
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

    private suspend fun openFrom(provider: MddResourceProvider, name: String): InputStream? =
        try {
            withContext(Dispatchers.IO) { provider.open(name) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        }

    private suspend fun playFrom(provider: MddResourceProvider, name: String): Long {
        val stream = openFrom(provider, name) ?: return 0L
        return mddPlayer.play(stream)
    }

    private suspend fun dictionaryProvider(dictionaryId: String): MddResourceProvider? {
        val dictionary = dictionaryRepository.findById(dictionaryId) ?: return null
        val cacheKey = dictionary.mddUris + "\n" + dictionary.resourceFolderUri
        val cached = dictionaryProviders[dictionaryId]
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
        dictionaryProviders[dictionaryId] = cacheKey to provider
        return provider
    }

    /**
     * 全局发音组：扫描词典文件夹并配对 MDX/MDD，按口音筛选；
     * 扫描在 IO 线程执行，避免首次点击发音时阻塞主线程。
     * 词典顺序参与缓存 key：调整顺序后不会命中旧的发音组。
     */
    private suspend fun globalGroup(
        libraryUris: List<String>,
        accent: Accent,
    ): GlobalAudioGroup? {
        val key = "${libraryUris.joinToString("|")}|${accent.name}"
        globalGroups[key]?.let { return it }
        val group = withContext(Dispatchers.IO) {
            try {
                globalLibrary.resolve(libraryUris, accent)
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

/**
 * 已解析、待播放的发音：来源（soundRef/词典/全局）、资源名与已打开的音频流。
 *
 * 解析与播放分离，是为了让“找音频”（冷缓存时可达数百毫秒）与切卡动画、
 * 上一段发音并行。调用方必须用 [AudioRepository.playResolved] 播放，
 * 或自行 [close] 释放音频流。
 */
class ResolvedPronunciation internal constructor(
    internal val word: String,
    internal val accent: Accent,
    internal val source: String,
    internal val name: String,
    /** 解析耗时：从开始查找到拿到音频流。 */
    internal val lookupMs: Long,
    private val stream: InputStream,
) : Closeable {

    internal fun openStream(): InputStream = stream

    override fun close() {
        runCatching { stream.close() }
    }
}
