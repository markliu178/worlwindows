package worlwindow.app.ui.screens.search

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import worlwindow.app.WorlWindowApplication
import worlwindow.app.domain.search.SearchResultGroup
import worlwindow.app.util.AppLog

/** 确认搜索后要直接打开的命中（最高优先级词典的第一条）。 */
data class SearchOpenRequest(val dictionaryId: String, val word: String)

/** 查词页状态；[groups] 为 null 表示尚未查询（展示历史）。 */
data class SearchUiState(
    val query: String = "",
    val searching: Boolean = false,
    val groups: List<SearchResultGroup>? = null,
    val expandedDictionaryIds: Set<String> = emptySet(),
    /**
     * 确认键搜索后待打开的首条命中；UI 导航前调用
     * [SearchViewModel.consumeOpenRequest] 清除，返回查词页时不会重复打开。
     */
    val pendingOpen: SearchOpenRequest? = null,
)

class SearchViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as WorlWindowApplication).container
    private val searchUseCase = container.searchUseCase
    private val historyStore = container.searchHistoryStore

    val history: StateFlow<List<String>> = historyStore.observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 夜间模式（查词 Tab 右上角开关）；跟随系统 / 浅色 / 深色。 */
    val darkMode: StateFlow<worlwindow.app.data.settings.DarkMode> =
        container.settingsRepository.observe()
            .map { settings -> settings.appearance.darkMode }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                worlwindow.app.data.settings.DarkMode.SYSTEM,
            )

    fun setDarkMode(mode: worlwindow.app.data.settings.DarkMode) {
        viewModelScope.launch { container.settingsRepository.setDarkMode(mode) }
    }

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    fun onQueryChange(value: String) {
        _state.value = _state.value.copy(query = value)
    }

    /**
     * 提交查询：先写历史，再在后台线程执行匹配。
     *
     * [openFirst] 为 true（确认键 / 搜索图标 / 历史记录）时，搜索完成后
     * 由 UI 直接打开最高优先级词典的第一条命中，不再要求用户在结果列表里选词典。
     */
    fun submit(rawQuery: String = _state.value.query, openFirst: Boolean = true) {
        val word = rawQuery.trim()
        if (word.isEmpty()) return
        searchJob?.cancel()
        _state.value = _state.value.copy(query = word, searching = true, pendingOpen = null)
        searchJob = viewModelScope.launch {
            runCatching { historyStore.record(word) }
            val groups = try {
                withContext(Dispatchers.Default) { searchUseCase.search(word) }
            } catch (error: CancellationException) {
                // 新查询已取消旧查询：不能把旧查询的空结果写回状态。
                throw error
            } catch (error: Throwable) {
                AppLog.w("SEARCH", "查词失败: $word", error)
                emptyList()
            }
            val first = groups.firstOrNull()?.let { group ->
                group.entries.firstOrNull()?.let { entry ->
                    SearchOpenRequest(group.dictionaryId, entry.word)
                }
            }
            _state.value = _state.value.copy(
                searching = false,
                groups = groups,
                expandedDictionaryIds = groups
                    .take(DEFAULT_EXPANDED_DICTIONARIES)
                    .map { it.dictionaryId }
                    .toSet(),
                pendingOpen = first.takeIf { openFirst },
            )
            AppLog.i(
                "SEARCH",
                "查词 '$word' → ${groups.size} 组；确认打开=" +
                    (first?.let { "${it.dictionaryId}/${it.word}" } ?: "无"),
            )
        }
    }

    /** UI 已处理打开请求：清除，避免返回查词页时重复进入详情。 */
    fun consumeOpenRequest() {
        if (_state.value.pendingOpen != null) {
            _state.value = _state.value.copy(pendingOpen = null)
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
