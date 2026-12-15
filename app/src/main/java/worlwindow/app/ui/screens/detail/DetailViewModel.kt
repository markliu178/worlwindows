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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import worlwindow.app.WorlWindowApplication
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.parser.MddResourceProvider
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

    private suspend fun load() = withContext(Dispatchers.IO) {
        val folded = WordKey.of(word)
        if (folded.isEmpty()) {
            _state.value = DetailUiState.NotFound
            return@withContext
        }

        var anyFailure = false
        val sections = mutableListOf<DetailSection>()
        val dictionaries = repository.getAll()
            .filter { it.parseStatus == ParseStatus.READY.name }
        for (dictionary in dictionaries) {
            val section = try {
                buildSection(dictionary, folded)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                anyFailure = true
                null
            }
            if (section != null) sections += section
        }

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
    }

    private suspend fun buildSection(
        dictionary: DictionaryEntity,
        foldedWord: String,
    ): DetailSection? {
        // 含正文：未解析过的词条在此按需回读 MDX；原文按记录位置读取（不再整库保存）。
        val entries = repository.findExactEntriesWithContent(dictionary.id, foldedWord, SECTION_ENTRY_LIMIT)
        if (entries.isEmpty()) return null

        val parts = mutableListOf<String>()
        for (entry in entries) {
            val article = if (entry.rawHtml.isBlank()) {
                mdxParser.readArticle(
                    Uri.parse(dictionary.mdxUri),
                    entry.articleOffset,
                    entry.articleLength,
                )
            } else {
                entry.rawHtml
            }
            if (article.isNotBlank()) parts += article
        }
        if (parts.isEmpty()) return null
        val html = parts.joinToString("\n<hr>\n").trim()
        if (html.isEmpty()) return null

        providers[dictionary.id] = container.createMddResourceProvider(dictionary.mddUris)
        return DetailSection(dictionary.id, dictionary.name, html)
    }

    companion object {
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
