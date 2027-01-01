package worlwindow.app.ui.screens.search

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import worlwindow.app.WorlWindowApplication
import worlwindow.app.domain.search.SearchEntry
import worlwindow.app.util.AppLog
import worlwindow.app.util.WordKey

/** 确认搜索后要直接打开的精确命中（按词典优先级取第一条）。 */
data class SearchOpenRequest(val dictionaryId: String, val word: String)

/** 查词页状态；[results] 为 null 表示尚未查询（展示历史）。 */
data class SearchUiState(
    val query: String = "",
    val searching: Boolean = false,
    /**
     * 扁平、已去重的结果（不按词典分组）。
     * 联想结果只有词头；确认后的完整结果带释义。
     */
    val results: List<SearchEntry>? = null,
    /**
     * 确认键搜索后待打开的精确命中；UI 导航前调用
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
                // 初始值取外观镜像，避免首帧先显示“跟随系统”图标再切换。
                container.settingsRepository.cachedAppearance().darkMode,
            )

    fun setDarkMode(mode: worlwindow.app.data.settings.DarkMode) {
        viewModelScope.launch { container.settingsRepository.setDarkMode(mode) }
    }

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    /**
     * 输入即查：防抖后自动联想，新输入总是取消旧查询。
     *
     * 联想只走前缀匹配、不写搜索历史；按确认键或点选结果时才写历史。
     */
    fun onQueryChange(value: String) {
        _state.value = _state.value.copy(query = value)
        searchJob?.cancel()
        val word = value.trim()
        if (word.isEmpty()) {
            _state.value = _state.value.copy(searching = false, results = null, pendingOpen = null)
            return
        }
        searchJob = viewModelScope.launch {
            delay(LIVE_SEARCH_DEBOUNCE_MS)
            _state.value = _state.value.copy(searching = true, pendingOpen = null)
            val results = try {
                withContext(Dispatchers.Default) { searchUseCase.suggest(word) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w("SEARCH", "联想失败: $word", error)
                emptyList()
            }
            // 输入已变化：丢弃过期结果，避免旧结果覆盖新输入。
            if (_state.value.query.trim() != word) return@launch
            _state.value = _state.value.copy(searching = false, results = results)
        }
    }

    /** 点选联想结果时补记搜索历史（联想过程本身不写历史）。 */
    fun recordHistory(word: String) {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch { runCatching { historyStore.record(trimmed) } }
    }

    /**
     * 提交查询：先写历史，再在后台线程执行完整匹配（精确 → 前缀 → 包含 → 模糊）。
     *
     * [openFirst] 为 true（确认键 / 搜索图标 / 历史记录）时，只有输入与某条命中
     * 完全一致才由 UI 直接打开该词条；前缀/模糊命中保留列表供用户点选。
     */
    fun submit(rawQuery: String = _state.value.query, openFirst: Boolean = true) {
        val word = rawQuery.trim()
        if (word.isEmpty()) return
        searchJob?.cancel()
        _state.value = _state.value.copy(query = word, searching = true, pendingOpen = null)
        searchJob = viewModelScope.launch {
            runCatching { historyStore.record(word) }
            val results = try {
                withContext(Dispatchers.Default) { searchUseCase.search(word) }
            } catch (error: CancellationException) {
                // 新查询已取消旧查询：不能把旧查询的空结果写回状态。
                throw error
            } catch (error: Throwable) {
                AppLog.w("SEARCH", "查词失败: $word", error)
                emptyList()
            }
            // 只有精确命中才自动打开；前缀/模糊命中保留列表供用户点选。
            val exact = results
                .firstOrNull { entry -> WordKey.of(entry.word) == WordKey.of(word) }
                ?.let { entry -> SearchOpenRequest(entry.dictionaryId, entry.word) }
            _state.value = _state.value.copy(
                searching = false,
                results = results,
                pendingOpen = exact.takeIf { openFirst },
            )
            AppLog.i(
                "SEARCH",
                "查词 '$word' → ${results.size} 条；确认打开=" +
                    (exact?.let { "${it.dictionaryId}/${it.word}" } ?: "无（保留列表）"),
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

    fun removeHistory(word: String) {
        viewModelScope.launch { runCatching { historyStore.remove(word) } }
    }

    fun clearHistory() {
        viewModelScope.launch { runCatching { historyStore.clear() } }
    }

    private companion object {
        /** 输入防抖：连续按键时只查最后一次，避免每个字符都打满磁盘。 */
        const val LIVE_SEARCH_DEBOUNCE_MS = 150L
    }
}
