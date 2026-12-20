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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import worlwindow.app.WorlWindowApplication
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.model.toSummary
import worlwindow.app.data.session.CachedDictionaryStats
import worlwindow.app.data.session.CachedStudySession
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.SmartFilterSettings
import worlwindow.app.data.settings.toEngineFilter
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyMode
import worlwindow.app.util.TimeUtils
import kotlin.random.Random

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
    val filterStats: List<DictionaryFilterStat> = emptyList(),
    /** 达成每日目标的固定文案弹窗（仅一次）。 */
    val showCompletionDialog: Boolean = false,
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

    /** 进入卡片学习页的一次性导航事件。 */
    // CONFLATED：页面不在前台时最多积压一次导航，返回后不会连续叠加多个卡片页。
    private val navigateEvents = Channel<Unit>(Channel.CONFLATED)

    /** receiveAsFlow 支持每次 collect 重新从 channel 接收（多收集者/重收集场景安全）。 */
    val navigateToCards = navigateEvents.receiveAsFlow()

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

    fun setIntervalFuzzEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setIntervalFuzzEnabled(enabled) }
    }

    fun setFamiliarityFloorEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setFamiliarityFloorEnabled(enabled) }
    }

    fun setReviewLimit(limit: Int) {
        viewModelScope.launch { settingsRepository.setReviewLimit(limit) }
    }

    fun setStudyMixOrder(order: worlwindow.app.data.settings.StudyMixOrder) {
        viewModelScope.launch { settingsRepository.setStudyMixOrder(order) }
    }

    fun setSmartFilter(filter: SmartFilterSettings) {
        viewModelScope.launch { settingsRepository.setSmartFilter(filter) }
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
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val dictionaryId = latestSettings.studyDictionaryId ?: return@launch
            val cached = cache.restore(today, dictionaryId)
            if (cached == null || cached.mode != StudyMode.GOAL) {
                val session = latestSession ?: sessionManager.todaySnapshot(today) ?: return@launch
                cache.save(
                    CachedStudySession(
                        dateEpochDay = today,
                        dictionaryId = dictionaryId,
                        mode = StudyMode.GOAL,
                        queueWords = session.goalWords,
                        currentIndex = 0,
                    ),
                )
            }
            navigateEvents.send(Unit)
        }
    }

    /** 今日内容复习：重放当日目标队列，不改变目标计数（需求 三.6、六.10）。 */
    fun startContentReview() {
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val dictionaryId = latestSettings.studyDictionaryId ?: return@launch
            val session = latestSession ?: return@launch
            if (session.goalWords.isEmpty()) return@launch
            cache.save(
                CachedStudySession(
                    dateEpochDay = today,
                    dictionaryId = dictionaryId,
                    mode = StudyMode.CONTENT_REVIEW,
                    queueWords = session.goalWords,
                    currentIndex = 0,
                ),
            )
            navigateEvents.send(Unit)
        }
    }

    /** 再学一些：生成 N 个补充学习词并进入学习（需求 六.11），可反复点击。 */
    fun startExtraStudy() {
        viewModelScope.launch {
            val today = TimeUtils.todayEpochDay()
            val dictionaryId = latestSettings.studyDictionaryId ?: return@launch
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

    /** 完成弹窗关闭：标记已展示（仅一次）并隐藏。 */
    fun onCompletionDialogDismissed() {
        val session = latestSession ?: return
        _state.value = _state.value.copy(showCompletionDialog = false)
        viewModelScope.launch { latestSession = sessionManager.markCelebrated(session) }
    }

    fun consumeMessage() {
        _message.value = null
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 刷新全页状态：结算 → 当日目标会话 → a/b、x/y、筛选统计。
     *
     * 当日尚未开始学习（无目标缓存且无完成记录）时允许按最新设置重建队列；
     * 已开始的队列保持不变，用于中断恢复（需求 六.8）。
     */
    private suspend fun refresh(settings: AppSettings, dicts: List<DictionarySummary>) {
        latestSettings = settings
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

        val refreshed = session?.let { sessionManager.refreshCompletion(it, today) }
        latestSession = refreshed

        val completed = refreshed?.let { sessionManager.isGoalCompleted(it, today) } ?: false
        // 筛选统计需要对每本词典全量单词 + 进度做过滤，大词典时很慢。
        // 签名（筛选设置 + 词典集合）一致时直接用持久化缓存，不重复计算；
        // 只有改了筛选条目、导入/删除词典或手动“重新统计”才重新过滤。
        val statsSignature = filterStatsSignature(
            settings = settings,
            dicts = dicts,
            progressRevision = sessionManager.progressRevision(),
        )
        val cachedStats = if (forceStatsRefresh) {
            null
        } else {
            filterStatsCache.read()?.takeIf { it.signature == statsSignature }
        }
        val allStats: List<CachedDictionaryStats> = if (cachedStats != null) {
            cachedStats.stats
        } else {
            val fresh = sessionManager.filterStatsForAll(filter).map { (ref, stat) ->
                CachedDictionaryStats(
                    dictionaryId = ref.id,
                    remaining = stat.remainingWords,
                    total = stat.totalWords,
                    everVeryFamiliar = stat.everVeryFamiliarCount,
                    learned = stat.learnedWords,
                    mastered = stat.masteredWords,
                    filteredUnlearned = stat.filteredUnlearnedWords,
                )
            }
            filterStatsCache.save(statsSignature, fresh)
            forceStatsRefresh = false
            fresh
        }
        val selectedStats = studyDictionaryId?.let { id ->
            allStats.firstOrNull { it.dictionaryId == id }
        }
        val filterStats = allStats.mapNotNull { stat ->
            val dictionary = dicts.firstOrNull { it.id == stat.dictionaryId }
                ?: return@mapNotNull null
            DictionaryFilterStat(dictionary.id, dictionary.name, stat.remaining, stat.total)
        }

        val showDialog = completed &&
            refreshed != null &&
            !refreshed.completionCelebrated &&
            refreshed.goalWords.isNotEmpty()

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
            filterStats = filterStats,
            showCompletionDialog = showDialog,
        )
    }

    /** 手动重新统计筛选结果（学习后缓存数字可能过期）。 */
    fun refreshFilterStats() {
        forceStatsRefresh = true
        viewModelScope.launch {
            val dicts = dictionaryRepository.getAll().map { dict -> dict.toSummary() }
            refresh(latestSettings, dicts)
        }
    }

    /** 筛选统计缓存签名：筛选设置 + 词典集合 + 学习进度版本；任一变化即失效。 */
    private fun filterStatsSignature(
        settings: AppSettings,
        dicts: List<DictionarySummary>,
        progressRevision: String,
    ): String = buildString {
        append("v4|")
        append(settings.smartFilter)
        append('|')
        append(progressRevision)
        append('|')
        dicts.forEach { dictionary ->
            append(dictionary.id).append(':')
                .append(dictionary.entryCount).append(':')
                .append(dictionary.status.name).append(',')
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
