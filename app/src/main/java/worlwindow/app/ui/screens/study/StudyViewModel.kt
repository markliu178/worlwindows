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
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import worlwindow.app.WorlWindowApplication
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.session.CachedDictionaryStats
import worlwindow.app.data.session.CachedStudySession
import worlwindow.app.data.session.StudyTabSnapshot
import worlwindow.app.data.session.TemporaryReviewHolder
import worlwindow.app.data.session.firstUnfinishedIndex
import worlwindow.app.data.session.updatedWords
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.DictationAccent
import worlwindow.app.data.settings.DictationQueueMode
import worlwindow.app.data.settings.SmartFilterSettings
import worlwindow.app.data.settings.globalAudioLibraries
import worlwindow.app.data.settings.toEngineFilter
import worlwindow.app.data.repository.toSnapshot
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.SmartFilterEvaluator
import worlwindow.app.engine.StudyMode
import worlwindow.app.parser.mdx.DefinitionFilter
import worlwindow.app.util.AppLog
import worlwindow.app.util.TimeUtils
import kotlin.random.Random

/** 学习词典无释义检查预处理状态（就绪前置条件，一次性完成）。 */
data class ContentCheckState(
    val running: Boolean = false,
    val checked: Int = 0,
    val total: Int = 0,
    /** 仍有未完成的无释义判定；完成前不允许进入学习。 */
    val pending: Boolean = false,
    /** 词典正文读取失败，需要重试。 */
    val failed: Boolean = false,
) {
    val blockingLearning: Boolean get() = running || pending
}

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

/** 词表页按钮 1 的三种状态：卡片复习 → 单词详情 → 听写练习。 */
enum class WordListMode {
    CARD_REVIEW,
    DETAIL,
    DICTATION,
    ;

    fun next(): WordListMode = when (this) {
        CARD_REVIEW -> DETAIL
        DETAIL -> DICTATION
        DICTATION -> CARD_REVIEW
    }
}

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
    private val snapshotStore = container.studyTabSnapshotStore

    /** 手动“重新统计”后强制忽略一次缓存。 */
    @Volatile
    private var forceStatsRefresh = false

    /** 用于查询 SAF 文件显示名（自定义音效导入校验）。 */
    private val appContext: Application = application

    /** 最新设置快照，供各入口即时读取（后台刷新线程也会更新）。 */
    @Volatile
    private var latestSettings: AppSettings = AppSettings()
    @Volatile
    private var latestSession: SessionSnapshot? = null

    /** 设置流是否已发出过首帧；未发出前入口方法按需直接读取设置，避免用默认值误判。 */
    @Volatile
    private var dataReady = false

    /** 补充学习本次批次（内存态）：杀进程不提示（需求 六.12）。 */
    private var extraBatchActive = false
    private var extraBatchWords: List<String> = emptyList()

    private val _state = MutableStateFlow(StudyUiState())
    val state: StateFlow<StudyUiState> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** 最近一次生效的筛选器：设置流是异步的，比较时同步维护（刷新在后台线程，需可见性）。 */
    @Volatile
    private var currentFilter: SmartFilterSettings? = null

    /** 最近一次生效的筛选签名；变化时按新条件重建当日队列与缓存。 */
    private var lastFilterSignature: String? = null

    /** 预处理结论变化后需要刷新词表。 */
    @Volatile
    private var filterChangePending = false

    /** 学习词典就绪前置预处理状态（一次性完成，无后台常驻任务）。 */
    private val _contentCheck = MutableStateFlow(ContentCheckState())
    val contentCheck: StateFlow<ContentCheckState> = _contentCheck.asStateFlow()

    /** 设置、词典与手动刷新信号合并后的触发源：任意一路变化都排队一次串行刷新。 */
    private val refreshTick = MutableStateFlow(0)

    /** 首次 ON_RESUME 由初始化刷新覆盖，不重复触发第二次刷新。 */
    private var resumedBefore = false

    /** 最近一次生效的当日计划签名；设置未变时冷启动直接复用当日会话，不重建队列。 */
    private var lastPlanSignature: String? = null

    /** 上次写入/读出的首屏快照：避免每次刷新重复写 DataStore。 */
    private var lastSavedSnapshot: StudyTabSnapshot? = null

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

    /** 按钮 1 状态：默认卡片复习，只在本次词表页存活期间保持。 */
    private val _wordListMode = MutableStateFlow(WordListMode.CARD_REVIEW)
    val wordListMode: StateFlow<WordListMode> = _wordListMode.asStateFlow()

    private var rawWordRows: List<WordListRow> = emptyList()

    val dictionaries = dictionaryRepository.observeDictionaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 全部学习设置（分组滚动设置的绑定源）。 */
    val settings: StateFlow<AppSettings> = settingsRepository.observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    init {
        viewModelScope.launch {
            // 首屏先读上次快照并直接渲染书籍卡，不等数据库查询、统计与内容检查。
            val snapshot = runCatching { snapshotStore.read() }.getOrNull()
            if (snapshot != null && _state.value.loading && _state.value.selectedDictionary == null) {
                lastPlanSignature = snapshot.planSignature.takeIf { it.isNotBlank() }
                lastSavedSnapshot = snapshot
                _state.value = snapshot.toUiState(TimeUtils.todayEpochDay())
            }
            // 设置、词典与手动刷新信号合并后串行刷新；刷新期间的中间变化自动合并为最新一份。
            combine(
                settingsRepository.observe(),
                dictionaryRepository.observeDictionaries(),
                refreshTick,
            ) { settings, dicts, _ -> settings to dicts }
                .conflate()
                .collect { (settings, dicts) ->
                    latestSettings = settings
                    dataReady = true
                    refresh(settings, dicts)
                }
        }
    }

    /** 恢复到学习 Tab（含首次进入）时调用：结算检查 + 退出补充学习提示。 */
    fun onScreenResumed() {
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
            // 首次进入由初始化刷新覆盖；之后每次回到前台或从卡片页返回再串行刷新一次。
            if (resumedBefore && dataReady) {
                requestRefresh()
            } else {
                resumedBefore = true
            }
        }
    }

    /** 请求一次串行刷新（多次请求在刷新进行中会自动合并为一次）。 */
    private fun requestRefresh() {
        refreshTick.value = refreshTick.value + 1
    }

    /** 取最新设置：首帧设置流尚未发出时直接读库，避免使用默认值误判学习词典。 */
    private suspend fun currentSettings(): AppSettings {
        if (dataReady) return latestSettings
        return settingsRepository.load().also { latestSettings = it }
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
        if (currentFilter != null && currentFilter != filter) filterChangePending = true
        currentFilter = filter
        viewModelScope.launch { settingsRepository.setSmartFilter(filter) }
    }

    /** 筛选签名：任一条件变化即按新条件重建当日队列与缓存。 */
    private fun filterSignature(filter: SmartFilterSettings): String = listOf(
        filter.maxSpaces,
        filter.maxHyphens,
        filter.maxApostrophes,
        filter.maxOtherChars,
        filter.maxDigits,
        filter.minLength,
        filter.maxLength,
        filter.minFamiliarity,
        filter.maxFamiliarity,
        filter.excludedPrefixes,
        filter.excludedSuffixes,
        filter.excludeNoDefinitionWords,
        filter.excludeAllCaps,
    ).joinToString("|")

    // ------------------------------------------------------- 学习词典就绪预处理（无释义）

    /**
     * 学习词典就绪时一次性完成无释义判定，结论落库到 contentFlags（可断点续跑）。
     *
     * 完成后排除集合与结构条件一样是确定值，队列从源头按该集合生成，不再事后删除。
     * 返回 true 表示预处理已完成，可以生成学习队列。
     */
    private suspend fun ensureStudyDictionaryPreprocessed(dictionaryId: String): Boolean {
        if (!dictionaryRepository.hasPendingContentCheck(dictionaryId)) {
            if (_contentCheck.value != ContentCheckState()) _contentCheck.value = ContentCheckState()
            return true
        }
        _contentCheck.value = ContentCheckState(running = true, pending = true)
        val worked = runCatching {
            withContext(Dispatchers.IO) {
                dictionaryRepository.checkEntryContents(dictionaryId) { progress ->
                    _contentCheck.value = ContentCheckState(
                        running = true,
                        checked = progress.checked,
                        total = progress.total,
                        pending = true,
                    )
                }
            }
        }.getOrElse { error ->
            AppLog.e("StudyViewModel", "学习词典预处理失败", error)
            false
        }
        val stillPending = withContext(Dispatchers.IO) {
            dictionaryRepository.hasPendingContentCheck(dictionaryId)
        }
        _contentCheck.value = ContentCheckState(
            running = false,
            checked = _contentCheck.value.checked,
            total = _contentCheck.value.total,
            pending = stillPending,
            failed = stillPending,
        )
        if (worked && !stillPending) filterChangePending = true
        return !stillPending
    }

    /** 预处理失败时手动重试（学习词典就绪前置条件）。 */
    fun retryContentPreprocess() {
        requestRefresh()
    }

    /** 预处理未完成时禁止一切学习入口。 */
    private fun blockedByPreprocess(): Boolean {
        if (!_contentCheck.value.blockingLearning) return false
        _message.value = "正在预处理学习词典，完成后再开始学习"
        return true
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

    fun setDictationQueueMode(mode: DictationQueueMode) {
        viewModelScope.launch { settingsRepository.setDictationQueueMode(mode) }
    }

    fun setDictationRandomCount(count: Int) {
        viewModelScope.launch { settingsRepository.setDictationRandomCount(count) }
    }

    fun setDictationQuickLearnIntervalMs(intervalMs: Int) {
        viewModelScope.launch { settingsRepository.setDictationQuickLearnIntervalMs(intervalMs) }
    }

    fun setDictationAccent(accent: DictationAccent) {
        viewModelScope.launch { settingsRepository.setDictationAccent(accent) }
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
        if (blockedByPreprocess()) return
        container.temporaryReviewHolder.clear()
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val settings = currentSettings()
            val dictionaryId = settings.studyDictionaryId ?: return@launch
            val cached = cache.restore(today, dictionaryId)
            if (cached == null || cached.mode != StudyMode.GOAL) {
                val session = latestSession
                    ?: sessionManager.todaySnapshot(today)
                    ?: return@launch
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
        if (blockedByPreprocess()) return
        container.temporaryReviewHolder.clear()
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val settings = currentSettings()
            val dictionaryId = settings.studyDictionaryId ?: return@launch
            val cached = cache.restore(today, dictionaryId)
            if (cached == null || cached.mode != StudyMode.CONTENT_REVIEW) {
                val session = latestSession
                    ?: sessionManager.todaySnapshot(today)
                    ?: return@launch
                if (session.goalWords.isEmpty()) return@launch
                val engineFilter = settings.smartFilter.toEngineFilter()
                val progressByWord = container.progressRepository.progressFor(session.goalWords)
                    .associateBy { it.wordKey }
                val queueWords = session.goalWords.filter { word ->
                    SmartFilterEvaluator.matches(
                        word,
                        progressByWord[word]?.familiarity,
                        engineFilter,
                    )
                }
                if (queueWords.isEmpty()) {
                    _message.value = "筛选后没有可复习的单词"
                    return@launch
                }
                cache.save(
                    CachedStudySession(
                        dateEpochDay = today,
                        dictionaryId = dictionaryId,
                        mode = StudyMode.CONTENT_REVIEW,
                        queueWords = queueWords.shuffled(),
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
        if (blockedByPreprocess()) return
        container.temporaryReviewHolder.clear()
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val settings = currentSettings()
            val dictionaryId = settings.studyDictionaryId ?: return@launch
            val cached = cache.restore(today, dictionaryId)
            if (cached != null && cached.mode == StudyMode.EXTRA) {
                navigateEvents.send(Unit)
                return@launch
            }
            val session = latestSession
                ?: sessionManager.todaySnapshot(today)
                ?: return@launch
            val (updated, batch) = sessionManager.startExtraStudy(
                snapshot = session,
                dictionaryId = dictionaryId,
                count = settings.extraStudyCount,
                filter = settings.smartFilter.toEngineFilter(),
                order = settings.studyOrder.toEngineOrder(),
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

    fun setWordListMode(mode: WordListMode) {
        _wordListMode.value = mode
    }

    fun cycleWordListMode() {
        _wordListMode.value = _wordListMode.value.next()
    }

    /** 从词表某一行发起临时复习：队列为当前排序后的全部单词。 */
    fun prepareTemporaryReview(wordKey: String): Boolean {
        if (blockedByPreprocess()) return false
        val rows = _wordRows.value
        val index = rows.indexOfFirst { it.wordKey == wordKey }
        if (index < 0) return false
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
        return true
    }

    /** 从词表发起听写练习：词表队列从点击词开始，随机队列每次进入重新打乱。 */
    fun prepareDictation(wordKey: String): Boolean {
        if (blockedByPreprocess()) return false
        val rows = _wordRows.value
        val index = rows.indexOfFirst { it.wordKey == wordKey }
        if (index < 0) return false
        val settings = latestSettings
        val random = settings.dictationQueueMode == DictationQueueMode.RANDOM
        val picked = if (random) {
            rows.shuffled(Random.Default).take(settings.dictationRandomCount)
        } else {
            rows
        }
        container.temporaryReviewHolder.start(
            TemporaryReviewHolder.Session(
                queue = picked.map { it.wordKey },
                startIndex = if (random) 0 else index,
                dictionaryByWord = rows
                    .mapNotNull { row ->
                        row.dictionaryId.takeIf { it.isNotBlank() }?.let { row.wordKey to it }
                    }
                    .toMap(),
                displayWords = rows.associate { it.wordKey to it.displayWord },
                dictation = true,
            ),
        )
        return true
    }

    /** 词表喇叭：使用全局发音库（当前口音 1-2-3，顺延另一口音 1-2-3）。 */
    fun pronounceWord(wordKey: String, displayWord: String) {
        viewModelScope.launch {
            val settings = currentSettings()
            val accent = settings.accent
            val primary = settings.globalAudioLibraries(accent)
            val secondary = settings.globalAudioLibraries(
                if (accent == Accent.BRITISH) Accent.AMERICAN else Accent.BRITISH,
            )
            runCatching {
                container.audioRepository.playGlobalPronunciation(
                    wordKeys = listOf(wordKey, displayWord).distinct(),
                    accent = accent,
                    globalLibraryUris = primary + secondary,
                )
            }
        }
    }

    /** 重新读取通过当前筛选的全部有进度的单词，并取每词的首条释义（当前学习词典优先）。 */
    fun refreshWordRows() {
        wordRowsJob?.cancel()
        val generation = ++wordRowsGeneration
        wordRowsJob = viewModelScope.launch {
            _wordRowsLoading.value = true
            try {
                val settings = currentSettings()
                val rows = withContext(Dispatchers.IO) {
                    val dictionaries = dictionaryRepository.getReadyDictionaries()
                    if (dictionaries.isEmpty()) return@withContext emptyList()
                    val currentId = settings.studyDictionaryId
                    val ordered = dictionaries.sortedBy {
                        if (it.id == currentId) -1 else it.priority
                    }
                    val engineFilter = settings.smartFilter.toEngineFilter()
                    val noDefinitionExcluded = if (
                        engineFilter.excludeNoDefinitionWords && currentId != null
                    ) {
                        dictionaryRepository.getNoDefinitionWordKeys(currentId)
                    } else {
                        emptySet()
                    }
                    val progress = container.progressRepository.getAll()
                        .filter {
                            it.lastAction != null || it.familiarity > 0 ||
                                it.everMarkedVeryFamiliar || it.lastActionEpochDay > 0 ||
                                it.intervalDays > 0
                        }
                        .filter {
                            it.wordKey !in noDefinitionExcluded &&
                                SmartFilterEvaluator.matches(
                                    it.wordKey,
                                    it.familiarity,
                                    engineFilter,
                                )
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
     * 当日尚未开始学习（无目标缓存且无完成记录）或筛选条件变化时按最新设置重建队列；
     * 其余情况已开始的队列保持不变，用于中断恢复（需求 六.8）。
     */
    private suspend fun refresh(settings: AppSettings, dicts: List<DictionarySummary>) {
        // 队列构建、统计过滤与进度聚合等 CPU/IO 工作统一在后台线程，主线程只做状态写入。
        withContext(Dispatchers.Default) {
            refreshInternal(settings, dicts)
        }
    }

    private suspend fun refreshInternal(settings: AppSettings, dicts: List<DictionarySummary>) {
        currentFilter = settings.smartFilter
        val today = TimeUtils.todayEpochDay()

        // 卡片会话进行中（可能跨 00:00）：结算与次日计划生成统一延后到退出卡片页。
        if (container.activeStudySession.isActive) return

        // 00:00 未完成自动结算（前台到点或下次打开时检查，需求 六.6）。
        sessionManager.settleIfNeeded(today)

        // 筛选条件变化：先清缓存、强制重建当日队列，不合格词从一开始就不入队。
        val signature = filterSignature(settings.smartFilter)
        val filterChanged = lastFilterSignature != null && lastFilterSignature != signature
        lastFilterSignature = signature
        if (filterChanged) {
            cache.clear()
            filterChangePending = true
        }

        val filter = settings.smartFilter.toEngineFilter()
        val studyDictionaryId = settings.studyDictionaryId
        val selected = dicts.firstOrNull { it.id == studyDictionaryId }
        val ready = selected?.status == ParseStatus.READY && studyDictionaryId != null

        // 学习词典就绪前置条件：一次性完成无释义检查，完成后才生成队列与统计。
        val preprocessed = if (ready && studyDictionaryId != null) {
            ensureStudyDictionaryPreprocessed(studyDictionaryId)
        } else {
            if (_contentCheck.value != ContentCheckState()) _contentCheck.value = ContentCheckState()
            true
        }

        val planSig = studyDictionaryId?.let { planSignature(settings, it) }
        val session: SessionSnapshot? = if (ready && preprocessed && studyDictionaryId != null) {
            val dictionaryId = studyDictionaryId
            val cached = cache.restore(today, dictionaryId)
            val existing = sessionManager.todaySnapshot(today)
            val untouched = existing == null ||
                (
                    existing.completedCount == 0 &&
                        !existing.completionCelebrated &&
                        existing.extraCount == 0
                    )
            // 冷启动快照已带上次的计划签名：设置没变时直接复用当日会话，不再每次进入
            // 都重建整日队列（全词典过滤 + 随机洗牌）；设置变化或首次运行才强制重建。
            val planChanged = lastPlanSignature != null && lastPlanSignature != planSig
            val forceRegenerate = filterChanged || (
                untouched && cached?.mode != StudyMode.GOAL &&
                    (lastPlanSignature == null || planChanged)
                )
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
            ).also { lastPlanSignature = planSig }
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

        // 一次读取进度同时得到 a（并落库）与今日目标完成状态，避免两次全量读取进度表。
        val completion = (adjustment?.session ?: session)
            ?.let { sessionManager.refreshCompletionState(it, today) }
        val refreshed = completion?.first
        latestSession = refreshed

        val completed = completion?.second ?: false
        // 筛选统计只针对当前学习词典：其他词典不参与筛选，也不需要预览。
        // 未选词典/词典未就绪时直接跳过版本查询与缓存读取。
        val studyDictionary = selected.takeIf { ready && preprocessed }
        val selectedStats: CachedDictionaryStats? = if (studyDictionary == null) {
            null
        } else {
            // 签名（筛选设置 + 当前词典 + 进度/内容检查版本）一致时直接用持久化缓存，
            // 只有改了筛选条目、切换词典或手动“重新统计”才重新过滤。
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
            cachedStats?.stat ?: run {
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
        saveSnapshotIfNeeded(_state.value, today)
        if (filterChangePending) {
            filterChangePending = false
            refreshWordRows()
        }
    }

    /**
     * 把当前完整状态写入首屏快照；字段没变化时不重复写。
     * 未选词典时清空快照，避免下次冷启动先闪出旧词典卡。
     */
    private suspend fun saveSnapshotIfNeeded(ui: StudyUiState, today: Long) {
        val selected = ui.selectedDictionary
        if (selected == null) {
            if (lastSavedSnapshot != null) {
                runCatching { snapshotStore.clear() }
                lastSavedSnapshot = null
            }
            return
        }
        val stat = ui.currentFilterStat
        val snapshot = StudyTabSnapshot(
            dateEpochDay = today,
            dictionaryId = selected.id,
            dictionaryName = selected.name,
            mdxUri = selected.mdxUri,
            resourceFolderUri = selected.resourceFolderUri,
            priority = selected.priority,
            entryCount = selected.entryCount,
            totalWords = ui.totalWords,
            learnedWords = ui.learnedWords,
            masteredWords = ui.masteredWords,
            filteredUnlearned = ui.filteredUnlearned,
            a = ui.a,
            b = ui.b,
            studyDay = ui.studyDay,
            goalCompleted = ui.goalCompleted,
            goalWordsEmpty = ui.goalWordsEmpty,
            filterRemaining = stat?.remaining ?: -1,
            filterTotal = stat?.total ?: -1,
            planSignature = lastPlanSignature.orEmpty(),
        )
        if (snapshot == lastSavedSnapshot) return
        runCatching { snapshotStore.save(snapshot) }
            .onSuccess { lastSavedSnapshot = snapshot }
    }

    /** 快照 → 首屏 UI 状态：跨天时只保留词典与长期统计，当日进度等字段归零等后台刷新校准。 */
    private fun StudyTabSnapshot.toUiState(today: Long): StudyUiState {
        val sameDay = dateEpochDay == today
        return StudyUiState(
            loading = false,
            dictionaries = emptyList(),
            selectedDictionary = DictionarySummary(
                id = dictionaryId,
                name = dictionaryName,
                priority = priority,
                status = ParseStatus.READY,
                entryCount = entryCount,
                resourceFolderUri = resourceFolderUri,
                mdxUri = mdxUri,
            ),
            totalWords = totalWords,
            learnedWords = learnedWords,
            masteredWords = masteredWords,
            filteredUnlearned = filteredUnlearned,
            a = if (sameDay) a else 0,
            b = if (sameDay) b else 0,
            studyDay = studyDay,
            goalCompleted = sameDay && goalCompleted,
            goalWordsEmpty = if (sameDay) goalWordsEmpty else false,
            currentFilterStat = if (filterTotal >= 0) {
                DictionaryFilterStat(
                    id = dictionaryId,
                    name = dictionaryName,
                    remaining = filterRemaining.coerceAtLeast(0),
                    total = filterTotal,
                )
            } else {
                null
            },
        )
    }

    /** 当日计划签名：学习计划相关设置 + 学习词典；任一变化才需要重建当日队列。 */
    private fun planSignature(settings: AppSettings, dictionaryId: String): String = listOf(
        "v1",
        dictionaryId,
        settings.dailyNewTarget,
        settings.studyOrder.name,
        settings.studyMixOrder.name,
        settings.reviewLimit,
        filterSignature(settings.smartFilter),
    ).joinToString("|")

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
        requestRefresh()
    }

    /** 筛选统计缓存签名：筛选设置 + 当前学习词典 + 学习进度 / 内容检查版本；任一变化即失效。 */
    private fun filterStatsSignature(
        settings: AppSettings,
        dictionary: DictionarySummary?,
        progressRevision: String,
        contentRevision: String,
    ): String = buildString {
        append("v7|")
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
