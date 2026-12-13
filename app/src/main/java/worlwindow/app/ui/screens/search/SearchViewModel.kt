package worlwindow.app.ui.screens.search

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import worlwindow.app.WorlWindowApplication
import worlwindow.app.domain.search.SearchResultGroup

/** 查词页状态；[groups] 为 null 表示尚未查询（展示历史）。 */
data class SearchUiState(
    val query: String = "",
    val searching: Boolean = false,
    val groups: List<SearchResultGroup>? = null,
    val expandedDictionaryIds: Set<String> = emptySet(),
)

class SearchViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as WorlWindowApplication).container
    private val searchUseCase = container.searchUseCase
    private val historyStore = container.searchHistoryStore

    val history: StateFlow<List<String>> = historyStore.observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    fun onQueryChange(value: String) {
        _state.value = _state.value.copy(query = value)
    }

    /** 提交查询：先写历史，再在 IO 上执行匹配。 */
    fun submit(rawQuery: String = _state.value.query) {
        val word = rawQuery.trim()
        if (word.isEmpty()) return
        searchJob?.cancel()
        _state.value = _state.value.copy(query = word, searching = true)
        searchJob = viewModelScope.launch {
            runCatching { historyStore.record(word) }
            val groups = runCatching { searchUseCase.search(word) }.getOrDefault(emptyList())
            _state.value = _state.value.copy(
                searching = false,
                groups = groups,
                expandedDictionaryIds = groups
                    .take(DEFAULT_EXPANDED_DICTIONARIES)
                    .map { it.dictionaryId }
                    .toSet(),
            )
        }
    }

    /** 清空输入并回到搜索历史，不删除历史记录。 */
    fun reset() {
        searchJob?.cancel()
        _state.value = SearchUiState()
    }

    fun toggleGroup(dictionaryId: String) {
        val current = _state.value
        val expanded = current.expandedDictionaryIds
        _state.value = current.copy(
            expandedDictionaryIds = if (dictionaryId in expanded) {
                expanded - dictionaryId
            } else {
                expanded + dictionaryId
            },
        )
    }

    fun removeHistory(word: String) {
        viewModelScope.launch { runCatching { historyStore.remove(word) } }
    }

    fun clearHistory() {
        viewModelScope.launch { runCatching { historyStore.clear() } }
    }

    private companion object {
        const val DEFAULT_EXPANDED_DICTIONARIES = 3
    }
}
