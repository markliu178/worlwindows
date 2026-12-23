package worlwindow.app.ui.screens.detail

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import worlwindow.app.parser.MdxKeyLocation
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
 */
class DetailViewModel(
    application: Application,
    private val word: String,
    private val preferredDictionaryId: String?,
) : AndroidViewModel(application) {

    private val container = (application as WorlWindowApplication).container
    private val repository = container.dictionaryRepository
    private val mdxParser = container.mdxParser
    private val providers = ConcurrentHashMap<String, MddResourceProvider>()

    private val _state = MutableStateFlow<DetailUiState>(DetailUiState.Loading)
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch { load() }
    }

    fun select(dictionaryId: String) {
        val content = _state.value as? DetailUiState.Content ?: return
        if (content.sections.none { it.dictionaryId == dictionaryId }) return
        _state.value = content.copy(selectedDictionaryId = dictionaryId)
    }

    /** 当前词典的 MDD 合并资源提供者（可能为空实现）。 */
    fun mddProvider(dictionaryId: String): MddResourceProvider? = providers[dictionaryId]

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
        val accent = container.settingsRepository.load().accent
        // 每本词典是独立文件与独立查询：并行加载，多词典时不再串行等待。
        val results = coroutineScope {
            dictionaries.map { dictionary ->
                async(Dispatchers.IO) {
                    val dictionaryStartedAt = System.currentTimeMillis()
                    try {
                        val section = buildSection(dictionary, folded, accent)
                        // 未命中的词典不逐条记录（一次查词十几本，日志太长）；只记命中与失败。
                        if (section != null) {
                            AppLog.d(
                                TAG,
                                "词典“${dictionary.name}” ${System.currentTimeMillis() - dictionaryStartedAt}ms 命中",
                            )
                        }
                        section to false
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        // 单本词典解析失败不应拖垮整个详情页（含 Error，如畸形 HTML 的栈溢出）。
                        AppLog.e(TAG, "词典“${dictionary.name}”解析 $word 失败", error)
                        null to true
                    }
                }
            }.map { it.await() }
        }
        val sections = results.mapNotNull { it.first }
        val anyFailure = results.any { it.second }

        _state.value = when {
            sections.isNotEmpty() -> DetailUiState.Content(
                sections = sections,
                selectedDictionaryId = sections
                    .firstOrNull { it.dictionaryId == preferredDictionaryId }
                    ?.dictionaryId
                    ?: sections.first().dictionaryId,
            )
            anyFailure -> DetailUiState.ParseFailed
            else -> DetailUiState.NotFound
        }
        AppLog.i(
            TAG,
            "详情 $word：${sections.size} 本词典有内容，失败=$anyFailure，" +
                "优先词典=$preferredDictionaryId，总耗时 ${System.currentTimeMillis() - startedAt}ms",
        )
    }

    private suspend fun buildSection(
        dictionary: DictionaryEntity,
        foldedWord: String,
        accent: Accent,
    ): DetailSection? {
        // 含正文：未解析过的词条在此按需回读 MDX；原文按记录位置读取（不再整库保存）。
        val entries = repository.findExactEntriesWithContent(dictionary.id, foldedWord, SECTION_ENTRY_LIMIT)
        if (entries.isEmpty()) return null

        // 一次打开文件、批量按记录位置读取原文：同一条记录块只解压一次，
        // 不再为每个词条单独 open/close SAF 句柄。
        val pending = entries.filter { it.rawHtml.isBlank() }
        val articlesById: Map<Long, String> = if (pending.isEmpty()) {
            emptyMap()
        } else {
            val articles = mdxParser.readArticles(
                Uri.parse(dictionary.mdxUri),
                pending.map { MdxKeyLocation(it.word, it.articleOffset, it.articleLength) },
            )
            pending.mapIndexed { index, entry -> entry.id to articles.getOrNull(index).orEmpty() }
                .toMap()
        }

        val parts = mutableListOf<String>()
        for (entry in entries) {
            val article = if (entry.rawHtml.isBlank()) {
                articlesById[entry.id].orEmpty()
            } else {
                entry.rawHtml
            }
            if (article.isNotBlank()) parts += article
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
            "词典=${dictionary.name} 文件夹=${resourceFolderUri?.substringAfterLast('/')} MDD=[$mddNames]",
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
        // 后台预取脚本/样式：WebView 随后请求时直接命中缓存，不阻塞详情展示。
        viewModelScope.launch(Dispatchers.IO) {
            prefetchDictionaryResources(html, provider)
        }
        return DetailSection(dictionary.id, dictionary.name, html)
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
