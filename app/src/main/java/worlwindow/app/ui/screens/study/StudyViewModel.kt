package worlwindow.app.ui.screens.study

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import worlwindow.app.WorlWindowApplication
import worlwindow.app.backup.BackupHtmlCodec
import worlwindow.app.backup.toBackupWord
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.model.toSummary
import worlwindow.app.data.session.CachedDictionaryStats
import worlwindow.app.data.session.CachedStudySession
import worlwindow.app.data.session.TemporaryReviewHolder
import worlwindow.app.data.session.firstUnfinishedIndex
import worlwindow.app.data.session.updatedWords
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.SmartFilterSettings
import worlwindow.app.data.settings.toEngineFilter
import worlwindow.app.data.repository.toSnapshot
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.SmartFilterEvaluator
import worlwindow.app.engine.StudyMode
import worlwindow.app.parser.mdx.DefinitionFilter
import worlwindow.app.util.AppLog
import worlwindow.app.util.TimeUtils
import java.io.File
import kotlin.random.Random

/** 筛选器结构条件收紧后，待用户确认删除进度的单词。 */
data class PrunePrompt(val words: List<String>)

/** 跳转词内容检查进度（当前学习词典）。 */
data class ContentCheckState(
    val running: Boolean = false,
    val checked: Int = 0,
    val total: Int = 0,
)

/** 筛选后的单本词典“剩余 X / 共 Y”统计（需求 五.5）。 */
data class DictionaryFilterStat(
    val id: String,
    val name: String,
    val remaining: Int,
    val total: Int,
)

/** 学习前置页 UI 状态（需求 三 学习 Tab）。 */
data class StudyUiState(
    val loading: Boolean = true,
    val dictionaries: List<DictionarySummary> = emptyList(),
    /** 当前选中的学习词典（仅一本，需求 三.4）。 */
    val selectedDictionary: DictionarySummary? = null,
    /** 词典总词数。 */
    val totalWords: Int = 0,
    /** 有学习进度的不同单词数。 */
    val learnedWords: Int = 0,
    /** 已掌握的不同单词数（熟悉度超过阈值或曾标记很熟悉）。 */
    val masteredWords: Int = 0,
    /** 当前词典经过智能筛选器筛选后的单词数（“未学”显示值）。 */
    val filteredUnlearned: Int = 0,
    /** a：当前队列已完成卡片数（与卡片页顶部进度一致）。 */
    val a: Int = 0,
    /** b：当前队列卡片总数（含动态重现卡）。 */
    val b: Int = 0,
    /** 累计有学习记录的天数（书籍卡“第N天”）。 */
    val studyDay: Int = 0,
    val goalCompleted: Boolean = false,
    val goalWordsEmpty: Boolean = true,
    /** 当前学习词典的筛选统计（筛选器弹窗预览）；未选择词典时为 null。 */
    val currentFilterStat: DictionaryFilterStat? = null,
)

/** 词表排序：字母顺序 / 学习先后（最近学习时间从晚到早）。 */
enum class WordListSort { ALPHABETICAL, RECENT }

private val HTML_TAG_REGEX = Regex("<[^>]+>")

/** 词表一行：全局进度 + 任一词典中的展示词/首条释义。 */
data class WordListRow(
    val wordKey: String,
    val displayWord: String,
    val definition: String,
    val familiarity: Int,
    val dictionaryId: String,
    val lastStudiedAt: Long,
)

/**
 * 学习前置页 ViewModel（第 5 层）。
 *
 * - 结算检查 → 生成/恢复当日目标 → 刷新 a/b、x/y 与筛选统计；
 * - 学习词典选择持久化（改变选择不影响其他学习设置）；
 * - 目标学习、今日内容复习、再学一些入口写入会话缓存；
 * - 达成每日目标弹出一次固定文案；退出补充学习提示“今日多学了 X 个单词，真棒！”。
 */
class StudyViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as WorlWindowApplication).container
    private val settingsRepository = container.settingsRepository
    private val dictionaryRepository = container.dictionaryRepository
    private val sessionManager = container.sessionManager
    private val cache = container.studySessionCache
    private val filterStatsCache = container.filterStatsCache

    /** 手动“重新统计”后强制忽略一次缓存。 */
    private var forceStatsRefresh = false

    /** 用于查询 SAF 文件显示名（自定义音效导入校验）。 */
    private val appContext: Application = application

    /** 最新设置快照，供各入口即时读取。 */
    private var latestSettings: AppSettings = AppSettings()
    private var latestSession: SessionSnapshot? = null

    /** 补充学习本次批次（内存态）：杀进程不提示（需求 六.12）。 */
    private var extraBatchActive = false
    private var extraBatchWords: List<String> = emptyList()

    private val _state = MutableStateFlow(StudyUiState())
    val state: StateFlow<StudyUiState> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** 筛选器结构条件变化后，待用户确认删除进度的单词。 */
    private val _prunePrompt = MutableStateFlow<PrunePrompt?>(null)
    val prunePrompt: StateFlow<PrunePrompt?> = _prunePrompt.asStateFlow()

    /** 用户已选择“保留”的被筛除单词：同一筛选条件下不重复提示。 */
    private val pruneDismissedWords = HashSet<String>()

    /** 打开筛选器弹窗时的筛选条件：关闭时比较净变化，避免逐项调整时反复删除。 */
    private var filterAtDialogOpen: SmartFilterSettings? = null

    /** 最近一次生效的筛选器：设置流是异步的，比较时同步维护。 */
    private var currentFilter: SmartFilterSettings? = null

    /** 跳转词内容检查（当前学习词典）：后台分批检查，标记落库、断点续查。 */
    private val _contentCheck = MutableStateFlow(ContentCheckState())
    val contentCheck: StateFlow<ContentCheckState> = _contentCheck.asStateFlow()
    private var contentCheckJob: kotlinx.coroutines.Job? = null

    /** 进入卡片学习页的一次性导航事件。 */
    // CONFLATED：页面不在前台时最多积压一次导航，返回后不会连续叠加多个卡片页。
    private val navigateEvents = Channel<Unit>(Channel.CONFLATED)

    /** receiveAsFlow 支持每次 collect 重新从 channel 接收（多收集者/重收集场景安全）。 */
    val navigateToCards = navigateEvents.receiveAsFlow()

    // ------------------------------------------------------------ 词表页
    private val _wordRows = MutableStateFlow<List<WordListRow>>(emptyList())
    val wordRows: StateFlow<List<WordListRow>> = _wordRows.asStateFlow()

    private val _wordRowsLoading = MutableStateFlow(false)
    val wordRowsLoading: StateFlow<Boolean> = _wordRowsLoading.asStateFlow()

    private var wordRowsJob: kotlinx.coroutines.Job? = null
    private var wordRowsGeneration = 0

    private val _wordListSort = MutableStateFlow(WordListSort.RECENT)
    val wordListSort: StateFlow<WordListSort> = _wordListSort.asStateFlow()

    /** 按钮 1：true = 单词详情，false = 卡片复习；默认卡片复习，只在本次词表页存活期间保持。 */
    private val _wordDetailMode = MutableStateFlow(false)
    val wordDetailMode: StateFlow<Boolean> = _wordDetailMode.asStateFlow()

    private var rawWordRows: List<WordListRow> = emptyList()

    val dictionaries = dictionaryRepository.observeDictionaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 全部学习设置（分组滚动设置的绑定源）。 */
    val settings: StateFlow<AppSettings> = settingsRepository.observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    init {
        combine(
            settingsRepository.observe(),
            dictionaryRepository.observeDictionaries(),
        ) { settings, dicts -> settings to dicts }
            .onEach { (settings, dicts) -> refresh(settings, dicts) }
            .launchIn(viewModelScope)
    }

    /** 恢复到学习 Tab（含首次进入）时调用：结算检查 + 退出补充学习提示。 */
    fun onScreenResumed() {
        contentCheckPaused = false
        viewModelScope.launch {
            val batch = extraBatchWords
            if (extraBatchActive) {
                extraBatchActive = false
                extraBatchWords = emptyList()
                cache.clear()
                val today = TimeUtils.todayEpochDay()
                val count = sessionManager.countExtraOperated(batch, today)
                _message.value = "今日多学了 $count 个单词，真棒！"
            }
            val dicts = dictionaryRepository.getAll().map { dict -> dict.toSummary() }
            refresh(latestSettings, dicts)
        }
    }

    /** 选择学习词典：只写词典 id，不影响其他学习设置（需求 三.3–3.4）。 */
    fun selectDictionary(id: String) {
        // 立即更新内存快照：弹窗关闭后马上点“开始学习”也不会读到旧词典。
        latestSettings = latestSettings.copy(studyDictionaryId = id)
        viewModelScope.launch { settingsRepository.setStudyDictionaryId(id) }
        if (rawWordRows.isNotEmpty()) refreshWordRows()
    }

    /** 每日新学数量。 */
    fun setDailyNewTarget(target: Int) {
        viewModelScope.launch { settingsRepository.setDailyNewTarget(target) }
    }

    fun setStudyOrder(order: worlwindow.app.data.settings.StudyOrder) {
        viewModelScope.launch { settingsRepository.setStudyOrder(order) }
    }

    fun setMaxIntervalDays(days: Int) {
        viewModelScope.launch { settingsRepository.setMaxIntervalDays(days) }
    }

    fun setReviewLimit(limit: Int) {
        viewModelScope.launch { settingsRepository.setReviewLimit(limit) }
    }

    fun setStudyMixOrder(order: worlwindow.app.data.settings.StudyMixOrder) {
        viewModelScope.launch { settingsRepository.setStudyMixOrder(order) }
    }

    fun setSmartFilter(filter: SmartFilterSettings) {
        currentFilter = filter
        viewModelScope.launch { settingsRepository.setSmartFilter(filter) }
    }

    /** 打开筛选器弹窗：记录基准条件。 */
    fun onFilterDialogOpened() {
        filterAtDialogOpen = currentFilter ?: latestSettings.smartFilter
    }

    /**
     * 筛选器弹窗关闭：结构条件或内容条件发生净变化时，立刻把不合格单词从今日队列移除。
     * 熟悉度区间不参与比较，也不参与队列筛选。
     */
    fun onFilterDialogClosed() {
        val before = filterAtDialogOpen ?: return
        filterAtDialogOpen = null
        val after = currentFilter ?: latestSettings.smartFilter
        val structuralChanged = structuralSignature(before) != structuralSignature(after)
        val contentChanged = before.excludeRedirectWords != after.excludeRedirectWords
        if (!structuralChanged && !contentChanged) return
        if (contentChanged) pruneDismissedWords.clear()
        viewModelScope.launch {
            enforceFilterOnCurrentQueue(after)

            val excluded = LinkedHashSet<String>()
            if (structuralChanged) {
                val engineFilter = after.toEngineFilter()
                withContext(Dispatchers.IO) {
                    container.progressRepository.getAll()
                        .map { it.wordKey }
                        .filterNot { SmartFilterEvaluator.matchesStructure(it, engineFilter) }
                }.forEach { excluded += it }
            }
            if (excluded.isNotEmpty()) {
                val existing = _prunePrompt.value?.words.orEmpty()
                _prunePrompt.value = PrunePrompt((existing + excluded).distinct())
            }
            // 内容条件只提示已检查出的跳转词；检查全部结束后会再次提示。
            if (contentChanged) promptRedirectPrune(after)

            val dicts = dictionaryRepository.getAll().map { it.toSummary() }
            refresh(latestSettings, dicts)
        }
    }

    /** 保留被筛除单词的进度。 */
    fun dismissPrune() {
        pruneDismissedWords += _prunePrompt.value?.words.orEmpty()
        _prunePrompt.value = null
    }

    /** 确认删除被筛除单词的进度：先写快照，再删库并同步会话/缓存/词表。 */
    fun confirmPrune() {
        val prompt = _prunePrompt.value ?: return
        _prunePrompt.value = null
        viewModelScope.launch {
            try {
                val snapshotPath = withContext(Dispatchers.IO) {
                    val entities = container.progressRepository.findByKeys(prompt.words)
                    val json = BackupHtmlCodec.encodeWordProgressSnapshot(
                        entities.map { it.toBackupWord() },
                    )
                    val file = File(
                        getApplication<Application>().filesDir,
                        "progress-prune-${System.currentTimeMillis()}.json",
                    )
                    file.writeText(json)
                    container.progressRepository.deleteByKeys(prompt.words)
                    file.absolutePath
                }
                // 今日队列里可能还有这些词：移出并重算完成数，避免 a/b 不一致。
                val today = TimeUtils.todayEpochDay()
                sessionManager.removeWordsFromToday(today, prompt.words)
                // 只修补缓存中的这些词，保留今天已学位置与其余重现卡，不清空整份队列。
                val dictionaryId = latestSettings.studyDictionaryId
                if (dictionaryId != null) {
                    cache.restore(today, dictionaryId)?.let { cached ->
                        cache.save(cached.updatedWords(removed = prompt.words.toSet()))
                    }
                }
                container.filterStatsCache.clear()
                val dicts = dictionaryRepository.getAll().map { it.toSummary() }
                refresh(latestSettings, dicts)
                refreshWordRows()
                AppLog.i(
                    "StudyViewModel",
                    "筛除进度 ${prompt.words.size} 个，快照=$snapshotPath",
                )
                _message.value = "已删除 ${prompt.words.size} 个单词的进度"
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.e("StudyViewModel", "删除筛除单词进度失败", error)
                _message.value = "删除失败：${error.message ?: "未知错误"}"
            }
        }
    }

    /** 筛选器结构条件签名：不含熟悉度区间与内容条件。 */
    private fun structuralSignature(filter: SmartFilterSettings): String = listOf(
        filter.maxSpaces,
        filter.maxHyphens,
        filter.maxApostrophes,
        filter.maxOtherChars,
        filter.maxDigits,
        filter.minLength,
        filter.maxLength,
        filter.excludedPrefixes,
        filter.excludedSuffixes,
    ).joinToString("|")

    /**
     * 筛选条件变更后立刻生效：把不符合当前筛选结构/跳转词规则的单词从今日目标队列
     * 和学习缓存中移除（熟悉度不参与）。仅处理当前学习词典的当日会话。
     */
    private suspend fun enforceFilterOnCurrentQueue(filter: SmartFilterSettings) {
        val dictionaryId = latestSettings.studyDictionaryId ?: return
        val today = TimeUtils.todayEpochDay()
        val engineFilter = filter.toEngineFilter()
        val session = sessionManager.todaySnapshot(today) ?: latestSession ?: return
        val cached = cache.restore(today, dictionaryId)
        val candidates = LinkedHashSet<String>().apply {
            addAll(session.goalWords)
            cached?.queueWords?.let { addAll(it) }
        }
        if (candidates.isEmpty()) return
        val redirectExcluded = if (filter.excludeRedirectWords) {
            withContext(Dispatchers.IO) { dictionaryRepository.getRedirectOnlyWordKeys(dictionaryId) }
        } else {
            emptySet()
        }
        val toRemove = candidates.filterTo(LinkedHashSet()) { word ->
            !SmartFilterEvaluator.matchesStructure(word, engineFilter) || word in redirectExcluded
        }
        if (toRemove.isEmpty()) return
        sessionManager.removeWordsFromToday(today, toRemove)
        cache.restore(today, dictionaryId)?.let { current ->
            cache.save(current.updatedWords(removed = toRemove))
        }
    }

    // ------------------------------------------------------- 内容检查（跳转词筛选）

    /** 卡片学习期间暂停内容检查（避免与卡片正文读取抢 IO），回到学习页继续。 */
    private var contentCheckPaused = false

    /**
     * 同步内容检查任务：开启“筛除跳转单词”后，在后台分批检查当前学习词典。
     *
     * 已检查的标记落库、断点续查；检查完成后刷新统计并提示删除被筛除词的进度。
     */
    private fun syncContentCheck(enabled: Boolean, dictionaryId: String?) {
        if (!enabled || dictionaryId == null) {
            contentCheckJob?.cancel()
            contentCheckJob = null
            _contentCheck.value = ContentCheckState()
            return
        }
        if (contentCheckPaused) return
        if (contentCheckJob?.isActive == true) return
        contentCheckJob = viewModelScope.launch {
            var worked = false
            try {
                worked = withContext(Dispatchers.IO) {
                    dictionaryRepository.checkEntryContents(dictionaryId) { progress ->
                        _contentCheck.value = ContentCheckState(
                            running = true,
                            checked = progress.checked,
                            total = progress.total,
                        )
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.e("StudyViewModel", "内容检查失败", error)
            } finally {
                _contentCheck.value = _contentCheck.value.copy(running = false)
                contentCheckJob = null
            }
            if (!worked) return@launch
            // 检查出新结论：统计数字与可能被筛除的已学单词都需要刷新。
            val filter = currentFilter ?: latestSettings.smartFilter
            enforceFilterOnCurrentQueue(filter)
            forceStatsRefresh = true
            val dicts = dictionaryRepository.getAll().map { it.toSummary() }
            refresh(latestSettings, dicts)
            promptRedirectPrune(filter)
        }
    }

    /** 卡片学习期间暂停内容检查（回到学习页由 [onScreenResumed] 恢复）。 */
    private fun pauseContentCheck() {
        contentCheckPaused = true
        contentCheckJob?.cancel()
        contentCheckJob = null
    }

    /** 提示删除“被跳转筛选排除且已有进度”的单词（与结构筛选共用同一个确认弹窗）。 */
    private suspend fun promptRedirectPrune(filter: SmartFilterSettings) {
        if (!filter.excludeRedirectWords) return
        val dictionaryId = latestSettings.studyDictionaryId ?: return
        val words = withContext(Dispatchers.IO) {
            val excluded = dictionaryRepository.getRedirectOnlyWordKeys(dictionaryId)
            if (excluded.isEmpty()) {
                emptyList()
            } else {
                container.progressRepository.getAll()
                    .map { it.wordKey }
                    .filter { it in excluded && it !in pruneDismissedWords }
            }
        }
        if (words.isEmpty()) return
        val existing = _prunePrompt.value?.words.orEmpty()
        _prunePrompt.value = PrunePrompt((existing + words).distinct())
    }

    // ------------------------------------------------------------ 例句学习设置

    fun setExampleWordCount(count: Int) {
        viewModelScope.launch { settingsRepository.setExampleWordCount(count) }
    }

    fun setExampleAutoIntervalMs(intervalMs: Int) {
        viewModelScope.launch { settingsRepository.setExampleAutoIntervalMs(intervalMs) }
    }

    fun setExampleDictionaryIds(ids: Set<String>) {
        viewModelScope.launch { settingsRepository.setExampleDictionaryIds(ids) }
    }

    fun setQuickLearnIntervalMs(intervalMs: Int) {
        viewModelScope.launch { settingsRepository.setQuickLearnIntervalMs(intervalMs) }
    }

    fun setAutoPronounceEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoPronounceEnabled(enabled) }
    }

    fun setAccent(accent: worlwindow.app.data.settings.Accent) {
        viewModelScope.launch { settingsRepository.setAccent(accent) }
    }

    fun setSwipeSoundEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSwipeSoundEnabled(enabled) }
    }

    /**
     * 内置滑动音效编号（1–12，需求 十.8“内置几种可选”）。
     * 选择后立即试听，方便在设置里逐个比较。
     */
    fun setBuiltInSwipeSoundId(soundId: Int) {
        viewModelScope.launch { settingsRepository.setBuiltInSwipeSoundId(soundId) }
        viewModelScope.launch {
            try {
                container.audioRepository.playSwipeSound(soundId, customUri = null)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Throwable) {
                // 试听失败静默：不影响选择本身。
            }
        }
    }

    /** 导入自定义滑动音效（SAF 持久化 URI，仅 mp3/ogg/wav）。 */
    fun setSwipeSoundUri(uri: Uri?) {
        if (uri == null) return
        val displayName = queryDisplayName(uri)
        val allowed = listOf(".mp3", ".ogg", ".wav")
        if (allowed.none { displayName.endsWith(it, ignoreCase = true) }) {
            _message.value = "仅支持导入 mp3/ogg/wav 音效文件"
            return
        }
        viewModelScope.launch { settingsRepository.setSwipeSoundUri(uri.toString()) }
    }

    /** 恢复内置音效（清除自定义 URI）。 */
    fun clearSwipeSoundUri() {
        viewModelScope.launch { settingsRepository.setSwipeSoundUri(null) }
    }

    private fun queryDisplayName(uri: Uri): String = runCatching {
        appContext.contentResolver
            .query(uri, null, null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    fun setVibrationEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setVibrationEnabled(enabled) }
    }

    fun setExtraStudyCount(count: Int) {
        viewModelScope.launch { settingsRepository.setExtraStudyCount(count) }
    }

    fun setGestureAngleDegrees(degrees: Int) {
        viewModelScope.launch { settingsRepository.setGestureAngleDegrees(degrees) }
    }

    fun setShakeSensitivity(sensitivity: Float) {
        viewModelScope.launch { settingsRepository.setShakeSensitivity(sensitivity) }
    }

    fun setShakeRecoveryStrategy(strategy: worlwindow.app.data.settings.ShakeRecoveryStrategy) {
        viewModelScope.launch { settingsRepository.setShakeRecoveryStrategy(strategy) }
    }

    fun setShakePauseSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setShakePauseSeconds(seconds) }
    }

    fun setContentOrder(order: worlwindow.app.data.settings.ContentOrder) {
        viewModelScope.launch { settingsRepository.setContentOrder(order) }
    }

    fun setBackscreenSpeechOrder(order: worlwindow.app.data.settings.BackscreenSpeechOrder) {
        viewModelScope.launch { settingsRepository.setBackscreenSpeechOrder(order) }
    }

    // ---------------------------------------------------------------- 外观（第 12 层）

    /** 软件底色；null 恢复默认配色。 */
    fun setAppearanceBaseColor(dark: Boolean, argb: Int?) {
        viewModelScope.launch {
            if (dark) settingsRepository.setAppearanceBaseColorDark(argb)
            else settingsRepository.setAppearanceBaseColorLight(argb)
        }
    }

    /** 图片背景（SAF 持久化 URI，由选择器授予）。 */
    fun setAppearanceBackgroundImage(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch { settingsRepository.setAppearanceBackgroundImageUri(uri.toString()) }
    }

    /** 清除图片背景并释放其持久化权限。 */
    fun clearAppearanceBackgroundImage() {
        val current = latestSettings.appearance.backgroundImageUri ?: return
        viewModelScope.launch {
            settingsRepository.setAppearanceBackgroundImageUri(null)
            if (current !in referencedImageUris()) {
                runCatching {
                    container.storageAccess.releasePersistedPermission(Uri.parse(current))
                }
            }
        }
    }

    /** 可读性遮罩强度（0–90）。 */
    fun setAppearanceMaskOpacity(percent: Int) {
        viewModelScope.launch { settingsRepository.setAppearanceMaskOpacity(percent) }
    }

    /** 学习卡片单词字母间隔（em）。 */
    fun setWordLetterSpacingEm(em: Float) {
        viewModelScope.launch { settingsRepository.setWordLetterSpacingEm(em) }
    }

    fun setWordFontSizeSp(sp: Float) {
        viewModelScope.launch { settingsRepository.setWordFontSizeSp(sp) }
    }

    /** 学习卡片单词颜色（ARGB）；null 跟随主题。 */
    fun setWordColorArgb(argb: Int?) {
        viewModelScope.launch { settingsRepository.setWordColorArgb(argb) }
    }

    private suspend fun referencedImageUris(): Set<String> =
        setOfNotNull(settingsRepository.load().appearance.backgroundImageUri)

    /**
     * 开始每日目标学习：有当日 GOAL 缓存则恢复队列与当前卡，
     * 否则以当日目标队列建立缓存（需求 六.8–6.9）。
     */
    fun startGoalStudy() {
        pauseContentCheck()
        container.temporaryReviewHolder.clear()
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val dictionaryId = latestSettings.studyDictionaryId ?: return@launch
            val cached = cache.restore(today, dictionaryId)
            if (cached == null || cached.mode != StudyMode.GOAL) {
                val session = latestSession ?: sessionManager.todaySnapshot(today) ?: return@launch
                // 缓存确实丢失时，按今日进度定位到第一张未完成的卡，避免从头重来。
                val progress = withContext(Dispatchers.IO) {
                    container.progressRepository.getAll()
                        .associateBy { it.wordKey }
                        .mapValues { (_, entity) -> entity.toSnapshot() }
                }
                val index = firstUnfinishedIndex(session.goalWords, today, progress)
                    .coerceIn(0, (session.goalWords.size - 1).coerceAtLeast(0))
                cache.save(
                    CachedStudySession(
                        dateEpochDay = today,
                        dictionaryId = dictionaryId,
                        mode = StudyMode.GOAL,
                        queueWords = session.goalWords,
                        currentIndex = index,
                    ),
                )
            }
            navigateEvents.send(Unit)
        }
    }

    /**
     * 今日内容复习：重放当日目标队列，不改变目标计数（需求 三.6、六.10）。
     * 新建复习时打乱顺序，避免每轮都按目标队列的固定顺序出现；
     * 有未完成的复习缓存时接着上次继续，不重复已学的卡片。
     */
    fun startContentReview() {
        pauseContentCheck()
        container.temporaryReviewHolder.clear()
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val dictionaryId = latestSettings.studyDictionaryId ?: return@launch
            val cached = cache.restore(today, dictionaryId)
            if (cached == null || cached.mode != StudyMode.CONTENT_REVIEW) {
                val session = latestSession ?: return@launch
                if (session.goalWords.isEmpty()) return@launch
                cache.save(
                    CachedStudySession(
                        dateEpochDay = today,
                        dictionaryId = dictionaryId,
                        mode = StudyMode.CONTENT_REVIEW,
                        queueWords = session.goalWords.shuffled(),
                        currentIndex = 0,
                    ),
                )
            }
            navigateEvents.send(Unit)
        }
    }

    /**
     * 再学一些：生成 N 个补充学习词并进入学习（需求 六.11），可反复点击。
     * 有未完成的补充学习缓存时先继续该批次，完成后再点击才生成新的一批。
     */
    fun startExtraStudy() {
        pauseContentCheck()
        container.temporaryReviewHolder.clear()
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val dictionaryId = latestSettings.studyDictionaryId ?: return@launch
            val cached = cache.restore(today, dictionaryId)
            if (cached != null && cached.mode == StudyMode.EXTRA) {
                navigateEvents.send(Unit)
                return@launch
            }
            val session = latestSession ?: return@launch
            val (updated, batch) = sessionManager.startExtraStudy(
                snapshot = session,
                dictionaryId = dictionaryId,
                count = latestSettings.extraStudyCount,
                filter = latestSettings.smartFilter.toEngineFilter(),
                order = latestSettings.studyOrder.toEngineOrder(),
                random = Random.Default,
            )
            latestSession = updated
            if (batch.isEmpty()) {
                _message.value = "筛选后已无可补充学习的新单词"
                return@launch
            }
            extraBatchActive = true
            extraBatchWords = batch
            cache.save(
                CachedStudySession(
                    dateEpochDay = today,
                    dictionaryId = dictionaryId,
                    mode = StudyMode.EXTRA,
                    queueWords = batch,
                    currentIndex = 0,
                ),
            )
            navigateEvents.send(Unit)
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    // ------------------------------------------------------------ 词表页

    /** 词表页恢复（首次进入与从卡片/例句页返回）时重新读取全局进度。 */
    fun onWordListResumed() {
        refreshWordRows()
    }

    fun setWordListSort(sort: WordListSort) {
        _wordListSort.value = sort
        _wordRows.value = sortRows(rawWordRows)
    }

    fun setWordDetailMode(detail: Boolean) {
        _wordDetailMode.value = detail
    }

    /** 从词表某一行发起临时复习：队列为当前排序后的全部单词。 */
    fun prepareTemporaryReview(wordKey: String) {
        val rows = _wordRows.value
        val index = rows.indexOfFirst { it.wordKey == wordKey }
        if (index < 0) return
        container.temporaryReviewHolder.start(
            TemporaryReviewHolder.Session(
                queue = rows.map { it.wordKey },
                startIndex = index,
                dictionaryByWord = rows
                    .mapNotNull { row ->
                        row.dictionaryId.takeIf { it.isNotBlank() }?.let { row.wordKey to it }
                    }
                    .toMap(),
                displayWords = rows.associate { it.wordKey to it.displayWord },
            ),
        )
    }

    /** 词表喇叭：只查全局发音库（与卡片底部喇叭一致）。 */
    fun pronounceWord(wordKey: String, displayWord: String) {
        viewModelScope.launch {
            val accent = latestSettings.accent
            val libraries = when (accent) {
                Accent.BRITISH -> listOfNotNull(
                    latestSettings.globalBritishAudioLibraryUri,
                    latestSettings.globalBritishAudioLibraryUri2,
                    latestSettings.globalBritishAudioLibraryUri3,
                )
                Accent.AMERICAN -> listOfNotNull(
                    latestSettings.globalAmericanAudioLibraryUri,
                    latestSettings.globalAmericanAudioLibraryUri2,
                    latestSettings.globalAmericanAudioLibraryUri3,
                )
            }
            runCatching {
                container.audioRepository.playGlobalPronunciation(
                    wordKeys = listOf(wordKey, displayWord).distinct(),
                    accent = accent,
                    globalLibraryUris = libraries,
                )
            }
        }
    }

    /** 重新读取全部有进度的单词，并取每词的首条释义（当前学习词典优先）。 */
    fun refreshWordRows() {
        wordRowsJob?.cancel()
        val generation = ++wordRowsGeneration
        wordRowsJob = viewModelScope.launch {
            _wordRowsLoading.value = true
            try {
                val rows = withContext(Dispatchers.IO) {
                    val dictionaries = dictionaryRepository.getReadyDictionaries()
                    if (dictionaries.isEmpty()) return@withContext emptyList()
                    val currentId = latestSettings.studyDictionaryId
                    val ordered = dictionaries.sortedBy {
                        if (it.id == currentId) -1 else it.priority
                    }
                    val progress = container.progressRepository.getAll()
                        .filter {
                            it.lastAction != null || it.familiarity > 0 ||
                                it.everMarkedVeryFamiliar || it.lastActionEpochDay > 0 ||
                                it.intervalDays > 0
                        }
                    if (progress.isEmpty()) return@withContext emptyList()

                    // 逐本词典查找，命中即停止：当前学习词典优先，大词库不会一次全部加载。
                    val chosen = HashMap<String, EntryEntity>()
                    val remaining = progress.mapTo(LinkedHashSet()) { it.wordKey }
                    ordered.forEach { dictionary ->
                        if (remaining.isEmpty()) return@forEach
                        dictionaryRepository.findEntriesWithContent(
                            words = remaining,
                            dictionaryIds = listOf(dictionary.id),
                        ).forEach { entry ->
                            if (chosen[entry.wordFolded] == null) {
                                chosen[entry.wordFolded] = entry
                                remaining.remove(entry.wordFolded)
                            }
                        }
                    }
                    progress.map { item ->
                        val entry = chosen[item.wordKey]
                        WordListRow(
                            wordKey = item.wordKey,
                            displayWord = entry?.word ?: item.displayWord,
                            definition = entry?.let { firstDefinition(it.definitionsJson) }.orEmpty(),
                            familiarity = item.familiarity,
                            dictionaryId = entry?.dictionaryId.orEmpty(),
                            lastStudiedAt = item.lastReviewedAt.takeIf { it > 0 } ?: item.updatedAt,
                        )
                    }
                }
                if (generation != wordRowsGeneration) return@launch
                rawWordRows = rows
                _wordRows.value = sortRows(rows)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.e("StudyViewModel", "读取词表失败", error)
            } finally {
                if (generation == wordRowsGeneration) _wordRowsLoading.value = false
            }
        }
    }

    private fun sortRows(rows: List<WordListRow>): List<WordListRow> = when (_wordListSort.value) {
        WordListSort.ALPHABETICAL -> rows.sortedBy { it.wordKey }
        WordListSort.RECENT -> rows.sortedByDescending { it.lastStudiedAt }
    }

    /** 首条中文释义优先；没有中文时退回第一条。 */
    private fun firstDefinition(json: String): String = runCatching {
        val array = JSONArray(json)
        val values = buildList {
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
        (values.firstOrNull { DefinitionFilter.containsChinese(it) } ?: values.firstOrNull())
            ?.let { HTML_TAG_REGEX.replace(it, "").trim() }
            .orEmpty()
    }.getOrDefault("")

    // ------------------------------------------------------------------ 内部

    /**
     * 刷新全页状态：结算 → 当日目标会话 → a/b、x/y、筛选统计。
     *
     * 当日尚未开始学习（无目标缓存且无完成记录）时允许按最新设置重建队列；
     * 已开始的队列保持不变，用于中断恢复（需求 六.8）。
     */
    private suspend fun refresh(settings: AppSettings, dicts: List<DictionarySummary>) {
        latestSettings = settings
        currentFilter = settings.smartFilter
        val today = TimeUtils.todayEpochDay()

        // 00:00 未完成自动结算（前台到点或下次打开时检查，需求 六.6）。
        sessionManager.settleIfNeeded(today)

        val filter = settings.smartFilter.toEngineFilter()
        val studyDictionaryId = settings.studyDictionaryId
        val selected = dicts.firstOrNull { it.id == studyDictionaryId }
        val ready = selected?.status == ParseStatus.READY && studyDictionaryId != null

        val session: SessionSnapshot? = if (ready && studyDictionaryId != null) {
            val dictionaryId = studyDictionaryId
            val cached = cache.restore(today, dictionaryId)
            val existing = sessionManager.todaySnapshot(today)
            val untouched = existing == null ||
                (
                    existing.completedCount == 0 &&
                        !existing.completionCelebrated &&
                        existing.extraCount == 0
                    )
            val forceRegenerate = untouched && cached?.mode != StudyMode.GOAL
            sessionManager.ensureTodayPlan(
                todayEpochDay = today,
                dictionaryId = dictionaryId,
                newTarget = settings.dailyNewTarget,
                filter = filter,
                order = settings.studyOrder.toEngineOrder(),
                random = Random.Default,
                forceRegenerate = forceRegenerate,
                reviewLimit = settings.reviewLimit,
                mixOrder = settings.studyMixOrder.toEngineMixOrder(),
            )
        } else {
            null
        }

        // 新学数量设置即时生效：调整今天剩余的队列，并同步中断的学习缓存。
        val adjustment = session?.let {
            sessionManager.adjustTodayNewTarget(
                session = it,
                requestedTarget = settings.dailyNewTarget,
                filter = filter,
                order = settings.studyOrder.toEngineOrder(),
                random = Random.Default,
            )
        }
        if (adjustment != null && studyDictionaryId != null) {
            patchGoalCache(
                today = today,
                dictionaryId = studyDictionaryId,
                added = adjustment.added,
                removed = adjustment.removed.toSet(),
            )
        }

        var refreshed = (adjustment?.session ?: session)
            ?.let { sessionManager.refreshCompletion(it, today) }
        if (refreshed != null && studyDictionaryId != null) {
            enforceFilterOnCurrentQueue(settings.smartFilter)
            refreshed = sessionManager.todaySnapshot(today)
                ?.let { sessionManager.refreshCompletion(it, today) }
                ?: refreshed
        }
        latestSession = refreshed

        val completed = refreshed?.let { sessionManager.isGoalCompleted(it, today) } ?: false
        // 筛选统计只针对当前学习词典：其他词典不参与筛选，也不需要预览。
        // 签名（筛选设置 + 当前词典 + 进度/内容检查版本）一致时直接用持久化缓存，
        // 只有改了筛选条目、切换词典或手动“重新统计”才重新过滤。
        val studyDictionary = selected.takeIf { ready }
        val statsSignature = filterStatsSignature(
            settings = settings,
            dictionary = studyDictionary,
            progressRevision = sessionManager.progressRevision(),
            contentRevision = sessionManager.contentRevision(),
        )
        val cachedStats = if (forceStatsRefresh) {
            null
        } else {
            filterStatsCache.read()?.takeIf { it.signature == statsSignature }
        }
        val selectedStats: CachedDictionaryStats? = when {
            studyDictionary == null -> null
            cachedStats != null -> cachedStats.stat
            else -> {
                val stat = sessionManager.studyStats(studyDictionary.id, filter)
                val fresh = CachedDictionaryStats(
                    dictionaryId = studyDictionary.id,
                    remaining = stat.remainingWords,
                    total = stat.totalWords,
                    everVeryFamiliar = stat.everVeryFamiliarCount,
                    learned = stat.learnedWords,
                    mastered = stat.masteredWords,
                    filteredUnlearned = stat.filteredUnlearnedWords,
                )
                filterStatsCache.save(statsSignature, fresh)
                forceStatsRefresh = false
                fresh
            }
        }
        val currentFilterStat = selectedStats?.let { stat ->
            DictionaryFilterStat(
                id = stat.dictionaryId,
                name = studyDictionary?.name.orEmpty(),
                remaining = stat.remaining,
                total = stat.total,
            )
        }

        val studyDay = runCatching {
            container.sessionRepository.allSessions()
                .count { it.completedCount > 0 || it.extraCount > 0 }
        }.getOrDefault(0)

        _state.value = StudyUiState(
            loading = false,
            dictionaries = dicts,
            studyDay = studyDay,
            selectedDictionary = if (ready) selected else null,
            totalWords = selectedStats?.total ?: 0,
            learnedWords = selectedStats?.learned ?: 0,
            masteredWords = selectedStats?.mastered ?: 0,
            filteredUnlearned = selectedStats?.filteredUnlearned ?: 0,
            a = refreshed?.cardDone ?: 0,
            // 已开始学习后使用卡片口径（与卡片页一致）；未开始时退回计划总数。
            b = refreshed?.cardTotal?.takeIf { it > 0 } ?: refreshed?.plannedTotal ?: 0,
            goalCompleted = completed,
            goalWordsEmpty = refreshed?.goalWords?.isEmpty() ?: true,
            currentFilterStat = currentFilterStat,
        )
        syncContentCheck(settings.smartFilter.excludeRedirectWords, studyDictionaryId)
    }

    /**
     * 同步当天 GOAL 学习缓存：新增词追加到队尾；移除词只删当前卡之后的部分，
     * 已学位置不变。复习/补充学习的缓存与目标队列无关，不动。
     */
    private suspend fun patchGoalCache(
        today: Long,
        dictionaryId: String,
        added: List<String>,
        removed: Set<String>,
    ) {
        if (added.isEmpty() && removed.isEmpty()) return
        val cached = cache.restore(today, dictionaryId) ?: return
        if (cached.mode != StudyMode.GOAL) return
        cache.save(cached.updatedWords(removed = removed, added = added))
    }

    /** 手动重新统计筛选结果（学习后缓存数字可能过期）。 */
    fun refreshFilterStats() {
        forceStatsRefresh = true
        viewModelScope.launch {
            val dicts = dictionaryRepository.getAll().map { dict -> dict.toSummary() }
            refresh(latestSettings, dicts)
        }
    }

    /** 筛选统计缓存签名：筛选设置 + 当前学习词典 + 学习进度 / 内容检查版本；任一变化即失效。 */
    private fun filterStatsSignature(
        settings: AppSettings,
        dictionary: DictionarySummary?,
        progressRevision: String,
        contentRevision: String,
    ): String = buildString {
        append("v6|")
        append(settings.smartFilter)
        append('|')
        append(progressRevision)
        append('|')
        append(contentRevision)
        append('|')
        if (dictionary != null) {
            append(dictionary.id).append(':')
                .append(dictionary.entryCount).append(':')
                .append(dictionary.status.name)
        }
    }

    private fun worlwindow.app.data.settings.StudyOrder.toEngineOrder() =
        when (this) {
            worlwindow.app.data.settings.StudyOrder.DICTIONARY_ORDER ->
                worlwindow.app.engine.StudyOrder.DICTIONARY_ORDER
            worlwindow.app.data.settings.StudyOrder.RANDOM ->
                worlwindow.app.engine.StudyOrder.RANDOM
        }

    private fun worlwindow.app.data.settings.StudyMixOrder.toEngineMixOrder() =
        when (this) {
            worlwindow.app.data.settings.StudyMixOrder.REVIEW_FIRST ->
                worlwindow.app.engine.StudyMixOrder.REVIEW_FIRST
            worlwindow.app.data.settings.StudyMixOrder.MIXED ->
                worlwindow.app.engine.StudyMixOrder.MIXED
            worlwindow.app.data.settings.StudyMixOrder.NEW_FIRST ->
                worlwindow.app.engine.StudyMixOrder.NEW_FIRST
        }
}
