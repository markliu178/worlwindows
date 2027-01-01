package worlwindow.app.ui.screens.detail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import worlwindow.app.WorlWindowApplication
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.settings.Accent
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.ui.web.DictionaryDiagnostics
import worlwindow.app.util.AppLog
import worlwindow.app.ui.web.enhanceDictionaryArticle
import worlwindow.app.ui.web.prefetchDictionaryResources
import worlwindow.app.ui.web.resolveDictionaryResourceName
import worlwindow.app.ui.web.selectDictionaryScriptsToInject
import worlwindow.app.util.WordKey
import java.util.concurrent.ConcurrentHashMap

/** 单本词典的详情内容。 */
data class DetailSection(
    val dictionaryId: String,
    val dictionaryName: String,
    val html: String,
)

sealed interface DetailUiState {
    data object Loading : DetailUiState

    /** 所有已导入词典都没有该单词。 */
    data object NotFound : DetailUiState

    /** 原文读取失败，按需求提示“解析失败”。 */
    data object ParseFailed : DetailUiState

    data class Content(
        val sections: List<DetailSection>,
        val selectedDictionaryId: String,
    ) : DetailUiState
}

/**
 * 详情页（需求 十一）。
 *
 * 只读取解析完成词典中的精确匹配词条，按 priority 排序；
 * 完整原文按记录位置回读 MDX（旧版本导入且已保存原文的直接使用）。
 *
 * 详情只需要原文渲染：这里走 [worlwindow.app.data.repository.DictionaryRepository.findExactEntriesForDisplay]
 * 的轻量路径，不做释义/例句等学习字段提取；每本词典完成即上屏，不等最慢的一本。
 */
class DetailViewModel(
    application: Application,
    private val word: String,
    private val preferredDictionaryId: String?,
) : AndroidViewModel(application) {

    private val container = (application as WorlWindowApplication).container
    private val repository = container.dictionaryRepository
    private val providers = ConcurrentHashMap<String, MddResourceProvider>()
    /** 每本词典最终注入的 HTML，供按优先级预取资源。 */
    private val sectionHtml = ConcurrentHashMap<String, String>()
    private val prefetchStarted = ConcurrentHashMap.newKeySet<String>()

    private val _state = MutableStateFlow<DetailUiState>(DetailUiState.Loading)
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    /** 当前选中的词典；用户切换后，后续到达的词典不再改变选择。 */
    @Volatile
    private var selectedDictionaryId: String? = null

    /** 本页是否播放过词条发音：退出时只停止自己启动的音频。 */
    @Volatile
    private var soundPlayed = false

    init {
        viewModelScope.launch { load() }
    }

    override fun onCleared() {
        // 离开详情页立即停止发音，避免回到搜索页后音频还在响。
        if (soundPlayed) container.audioRepository.stopPlayback()
        super.onCleared()
    }

    fun select(dictionaryId: String) {
        val content = _state.value as? DetailUiState.Content ?: return
        if (content.sections.none { it.dictionaryId == dictionaryId }) return
        selectedDictionaryId = dictionaryId
        _state.value = content.copy(selectedDictionaryId = dictionaryId)
    }

    /** 当前词典的 MDD 合并资源提供者（可能为空实现）。 */
    fun mddProvider(dictionaryId: String): MddResourceProvider? = providers[dictionaryId]

    /**
     * 预取某本词典的脚本/样式/字体。
     *
     * 由 [worlwindow.app.ui.web.WarmArticleHost] 在真正开始预热这本时调用：
     * 当前词典先取，其余排在后面，不再让 6 本同时抢 I/O。同一本只做一次。
     */
    fun prefetch(dictionaryId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            prefetchAwait(dictionaryId)
        }
    }

    /** 预取并等待完成：首屏发布前使用，减少 CSS/JS 晚到造成的布局跳变。 */
    private suspend fun prefetchAwait(dictionaryId: String) {
        val html = sectionHtml[dictionaryId] ?: return
        val provider = providers[dictionaryId] ?: return
        if (!prefetchStarted.add(dictionaryId)) return
        withContext(Dispatchers.IO) {
            prefetchDictionaryResources(html, provider)
        }
    }

    /**
     * 详情页点击音标/喇叭（sound:// 链接）时发音：从当前词典的 MDD / 文件夹
     * 读取对应音频资源。无资源时静音返回 0。
     */
    suspend fun playSound(url: String, dictionaryId: String): Long {
        val name = resolveDictionaryResourceName(url)
        if (name == null) {
            DictionaryDiagnostics.log("sound", "无法解析 URL: $url")
            return 0L
        }
        val provider = providers[dictionaryId] ?: run {
            DictionaryDiagnostics.log("sound", "无资源提供者: $name")
            return 0L
        }
        // 英音优先、缺失回退美音；只对 TTS / OALDPE 例句命名生效，
        // 其它词典的真人录音候选只有原名，行为不变。
        val accent = container.settingsRepository.load().accent
        val candidates = container.audioRepository.preferAccent(name, accent)
        val played = container.audioRepository.playFirstResource(provider, candidates)
        if (played == null) {
            DictionaryDiagnostics.log("sound", "找不到音频: $name")
            return 0L
        }
        soundPlayed = true
        DictionaryDiagnostics.log("sound", "播放 ${played.first} -> 时长 ${played.second}ms")
        return played.second
    }

    private suspend fun load() = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val folded = WordKey.of(word)
        if (folded.isEmpty()) {
            _state.value = DetailUiState.NotFound
            return@withContext
        }

        val dictionaries = repository.getAll()
            .filter { it.parseStatus == ParseStatus.READY.name }
        if (dictionaries.isEmpty()) {
            _state.value = DetailUiState.NotFound
            return@withContext
        }
        val accent = container.settingsRepository.load().accent
        val order = dictionaries.map { it.id }
        val preferred = preferredDictionaryId?.takeIf { it in order }
        val sectionsById = LinkedHashMap<String, DetailSection>()
        var anyFailure = false

        // 每本词典是独立文件与独立查询：并行加载，完成一本显示一本。
        coroutineScope {
            val results = Channel<Pair<DetailSection?, Boolean>>(Channel.UNLIMITED)
            dictionaries.forEach { dictionary ->
                launch(Dispatchers.IO) {
                    val dictionaryStartedAt = System.currentTimeMillis()
                    val result = try {
                        buildSection(dictionary, folded, accent) to false
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        // 单本词典解析失败不应拖垮整个详情页（含 Error，如畸形 HTML 的栈溢出）。
                        AppLog.e(TAG, "词典“${dictionary.name}”解析 $word 失败", error)
                        null to true
                    }
                    // 未命中的词典不逐条记录（一次查词十几本，日志太长）；只记命中与失败。
                    if (result.first != null) {
                        AppLog.v(
                            TAG,
                            "词典“${dictionary.name}” " +
                                "${System.currentTimeMillis() - dictionaryStartedAt}ms 命中",
                        )
                    }
                    results.send(result)
                }
            }
            repeat(dictionaries.size) {
                val (section, failed) = results.receive()
                anyFailure = anyFailure || failed
                if (section != null) {
                    sectionsById[section.dictionaryId] = section
                    val current = selectedDictionaryId?.takeIf { sectionsById.containsKey(it) }
                    when {
                        current != null -> publishSections(sectionsById, order, current)
                        // 从指定词典进入时等它到达再上屏，保持“打开的就是这本”的语义；
                        // 其余词典同时在后台读取，不会造成额外等待。
                        preferred == null -> {
                            selectedDictionaryId = section.dictionaryId
                            publishSections(sectionsById, order, section.dictionaryId)
                        }
                        sectionsById.containsKey(preferred) -> {
                            selectedDictionaryId = preferred
                            publishSections(sectionsById, order, preferred)
                        }
                    }
                }
            }
        }

        when {
            sectionsById.isEmpty() ->
                _state.value = if (anyFailure) DetailUiState.ParseFailed else DetailUiState.NotFound
            // 指定词典没有该词：全部读完后回到第一本有内容的词典。
            _state.value !is DetailUiState.Content -> {
                val chosen = preferred?.takeIf { sectionsById.containsKey(it) }
                    ?: sectionsById.keys.first()
                selectedDictionaryId = chosen
                publishSections(sectionsById, order, chosen)
            }
        }
        AppLog.i(
            TAG,
            "详情 $word：${sectionsById.size} 本词典有内容，失败=$anyFailure，" +
                "优先词典=$preferredDictionaryId，总耗时 ${System.currentTimeMillis() - startedAt}ms",
        )
    }

    private suspend fun buildSection(
        dictionary: DictionaryEntity,
        foldedWord: String,
        accent: Accent,
    ): DetailSection? {
        // 轻量路径：只读原文并跟随 @@@LINK=，不做学习字段解析，不写回数据库。
        val entries = repository.findExactEntriesForDisplay(
            dictionary.id,
            foldedWord,
            SECTION_ENTRY_LIMIT,
        )
        if (entries.isEmpty()) return null

        val parts = entries.mapNotNull { entry ->
            entry.rawHtml.takeIf { it.isNotBlank() }
        }
        if (parts.isEmpty()) return null
        val rawHtml = parts.joinToString("\n<hr>\n").trim()
        if (rawHtml.isEmpty()) return null

        val resourceFolderUri = container.resolveResourceFolderUri(dictionary)
        val provider = container.createDictionaryResourceProvider(
            mddUris = dictionary.mddUris,
            resourceFolderUri = resourceFolderUri,
        )
        providers[dictionary.id] = provider
        // 预置 oaldpex.js 运行环境，并读取词典文件夹自带的 JS 注入词条 HTML 执行其交互功能。
        val folderFiles = container.dictionaryFolderFiles(resourceFolderUri)
        val injectable = selectDictionaryScriptsToInject(folderFiles, dictionary.name, rawHtml)
        val mddNames = dictionary.mddUris.lines()
            .filter { it.isNotBlank() }
            .joinToString(", ") { it.substringAfterLast('/') }
        DictionaryDiagnostics.log(
            "setup",
            "词典=${dictionary.name} 文件夹=${resourceFolderUri.substringAfterLast('/')} MDD=[$mddNames]",
        )
        DictionaryDiagnostics.log(
            "setup",
            "待注入脚本=$injectable 词条内已有<script>=${if (rawHtml.contains("<script", ignoreCase = true)) "是" else "否"}",
        )
        val html = enhanceDictionaryArticle(
            html = rawHtml,
            dictionaryName = dictionary.name,
            mddUris = dictionary.mddUris,
            folderFiles = folderFiles,
            preferBritishExamples = accent == Accent.BRITISH,
        )
        sectionHtml[dictionary.id] = html
        return DetailSection(dictionary.id, dictionary.name, html)
    }

    private suspend fun publishSections(
        sectionsById: Map<String, DetailSection>,
        order: List<String>,
        selected: String,
    ) {
        // 当前词典先预取并等待：尽量在首屏 WebView 加载前把 CSS/JS 放进缓存。
        prefetchAwait(selected)
        _state.value = DetailUiState.Content(
            sections = order.mapNotNull { sectionsById[it] },
            selectedDictionaryId = selected,
        )
    }

    companion object {
        private const val TAG = "DetailViewModel"
        private const val SECTION_ENTRY_LIMIT = 5

        fun factory(word: String, dictionaryId: String?): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val application = checkNotNull(this[APPLICATION_KEY])
                    DetailViewModel(application, word, dictionaryId)
                }
            }
    }
}
