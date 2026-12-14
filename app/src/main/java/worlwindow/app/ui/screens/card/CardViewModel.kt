package worlwindow.app.ui.screens.card

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import worlwindow.app.WorlWindowApplication
import worlwindow.app.data.session.CachedStudySession
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.engine.QuickLearnController
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyAction
import worlwindow.app.engine.StudyCard
import worlwindow.app.engine.StudyMode
import worlwindow.app.engine.StudySessionController
import worlwindow.app.util.AppConstants
import worlwindow.app.util.TimeUtils

/** 当前学习卡展示内容（UI 直接渲染）。 */
data class CardContent(
    val wordKey: String,
    val displayWord: String,
    val familiarity: Int = 0,
    val phoneticUk: String? = null,
    val phoneticUs: String? = null,
    val definitions: List<String> = emptyList(),
    val hasMoreDefinitions: Boolean = false,
    val example: String? = null,
    val reappearance: Boolean = false,
)

/** 卡片学习页 UI 状态（需求 七 竖屏布局、八、十六.11/14/18）。 */
data class CardUiState(
    val loading: Boolean = true,
    val dictionaryId: String = "",
    val dictionaryName: String = "",
    val mode: StudyMode = StudyMode.GOAL,
    /** 顶部 a：当日目标队列中已完成的不同单词数。 */
    val a: Int = 0,
    /** 顶部 b = 每日新学目标 + 当天到期复习总数。 */
    val b: Int = 0,
    val canUndo: Boolean = false,
    val exhausted: Boolean = false,
    val quickLearnEnabled: Boolean = false,
    val contentOrder: ContentOrder = ContentOrder.TITLE_FIRST,
    val buttonOrder: List<QuickButton> = AppSettings.DEFAULT_PORTRAIT_BUTTON_ORDER,
    /** 滑动手势角度（需求 五.11，决定四个方向区间）。 */
    val gestureAngleDegrees: Int = AppSettings.DEFAULT_GESTURE_ANGLE_DEGREES,
    /** 摇一摇灵敏度（需求 五.12）。 */
    val shakeSensitivity: Float = AppSettings.DEFAULT_SHAKE_SENSITIVITY,
    /** 达成每日目标的即时弹窗（固定文案，仅一次）。 */
    val showCompletionDialog: Boolean = false,
    /** 队列无卡可学（未选词典或当日队列为空）。 */
    val emptyQueue: Boolean = false,
)

/** 详情导航事件：单词 + 学习词典 id（下滑手势）。 */
data class CardDetailRequest(val word: String, val dictionaryId: String?)

/**
 * 卡片学习页 ViewModel（第 7 层）。
 *
 * 只调用第 5/6 层 engine 与仓库，不直接计算熟悉度：
 * - 进入时从 StudySessionCache 恢复队列与当前卡（第 5 层写入）；
 * - 手势/按钮操作经 StudySessionController 执行（认识/不认识/很熟悉/撤回）；
 * - 快速学习经 QuickLearnController 调度：反馈（动画，音效/发音属第 9 层按 0 计）
 *   结束后等待设置间隔自动推进；按住屏幕暂停、松开顺延；目标达成自动停止并关开关；
 * - 搜索期间暂停快速学习，退出搜索恢复；
 * - 退出时把队列与当前卡写回缓存（返回键退出立即更新进度并缓存，需求 六.8）。
 */
class CardViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as WorlWindowApplication).container
    private val settingsRepository = container.settingsRepository
    private val dictionaryRepository = container.dictionaryRepository
    private val progressRepository = container.progressRepository
    private val sessionManager = container.sessionManager
    private val cache = container.studySessionCache
    private val searchUseCase = container.searchUseCase

    private val controller: StudySessionController = container.studySessionController
    private var quickLearn: QuickLearnController? = null

    private lateinit var settings: AppSettings
    private var today: Long = 0L
    private var sessionSnapshot: SessionSnapshot? = null
    private var exited = false

    /** 搜索期间被暂停的快速学习开关状态（退出搜索后恢复）。 */
    private var quickLearnBeforeSearch = false

    private var advanceJob: Job? = null

    private val _state = MutableStateFlow(CardUiState())
    val state: StateFlow<CardUiState> = _state.asStateFlow()

    /** 当前卡内容（随会话推进更新）。 */
    private val _card = MutableStateFlow<CardContent?>(null)
    val card: StateFlow<CardContent?> = _card.asStateFlow()

    /** 下滑进入详情的一次性事件。 */
    private val detailEvents = Channel<CardDetailRequest>(Channel.BUFFERED)
    val openDetail: Flow<CardDetailRequest> = detailEvents.receiveAsFlow()

    /** 词条内容缓存：重现卡不重复读库。 */
    private val contentCache = HashMap<String, CardContent?>()

    init {
        viewModelScope.launch { setup() }
    }

    // ------------------------------------------------------------------ 手势

    /** 右滑认识 / 上滑很熟悉；左滑撤回在 [undo]。 */
    fun onSwipe(direction: SwipeDirection) {
        when (direction) {
            SwipeDirection.RIGHT -> perform(StudyAction.KNOWN)
            SwipeDirection.UP -> perform(StudyAction.VERY_FAMILIAR)
            SwipeDirection.LEFT -> undo()
            // 下滑进详情：导航事件由 UI 消费。
            SwipeDirection.DOWN -> {
                val current = controller.state.currentCard ?: return
                val dictionaryId = _state.value.dictionaryId
                viewModelScope.launch {
                    detailEvents.send(CardDetailRequest(current.displayWord, dictionaryId))
                }
            }
        }
    }

    /** 底部“不认识”按钮（与右滑/上滑同一状态机入口）。 */
    fun onUnknown() = perform(StudyAction.UNKNOWN)

    // ------------------------------------------------------------------ 按钮

    /** 交换：切换标题/主体顺序，持久化（需求 五.14）。 */
    fun onExchange() {
        val target = if (settings.contentOrder == ContentOrder.TITLE_FIRST) {
            ContentOrder.BODY_FIRST
        } else {
            ContentOrder.TITLE_FIRST
        }
        viewModelScope.launch {
            settingsRepository.setContentOrder(target)
            settings = settings.copy(contentOrder = target)
            _state.value = _state.value.copy(contentOrder = target)
        }
    }

    /** 发音按钮：真实音频播放属第 9 层，本层仅保留入口（无音频时静音不提示）。 */
    fun onPronounce() = Unit

    /** 音标点击发音：同属第 9 层实现，本层占位。 */
    fun onPhoneticPronounce(@Suppress("unused") accent: worlwindow.app.data.settings.Accent) = Unit

    /** 快速学习开关切换（需求 八.10：图标状态由 UI 读取）。 */
    fun onToggleQuickLearn() {
        val ql = quickLearn ?: return
        val enable = !ql.enabled
        ql.setEnabled(enable)
        _state.value = _state.value.copy(quickLearnEnabled = enable)
        if (enable) {
            scheduleQuickLearnAdvance(resetFeedback = true)
        } else {
            advanceJob?.cancel()
        }
    }

    /** 竖屏按钮顺序持久化（长按拖拽结束，需求 七 按钮自定义）。 */
    fun onButtonOrderChanged(order: List<QuickButton>) {
        viewModelScope.launch {
            settingsRepository.setPortraitButtonOrder(order)
            settings = settings.copy(portraitButtonOrder = order)
            _state.value = _state.value.copy(buttonOrder = order)
        }
    }

    // ------------------------------------------------------------ 快速学习

    /** 手指按住屏幕：暂停快速学习（需求 八.9）。 */
    fun onHoldPress() {
        quickLearn?.onPress(System.currentTimeMillis())
        advanceJob?.cancel()
    }

    /** 手指松开：推进时刻按按住时长顺延，继续自动快速学习。 */
    fun onHoldRelease() {
        quickLearn?.onRelease(System.currentTimeMillis())
        restartQuickLearnTicker()
    }

    /** 摇一摇：等同左滑撤回，恢复策略由第 6 层策略决定（需求 八.7–8）。 */
    fun onShake() {
        val ql = quickLearn ?: return
        val now = System.currentTimeMillis()
        val decision = ql.onShake(now)
        viewModelScope.launch {
            controller.undoLast()
            afterOperation()
        }
        if (decision.closeQuickLearn) {
            _state.value = _state.value.copy(quickLearnEnabled = false)
        } else {
            val resumeAt = decision.pausedUntilMillis
            if (resumeAt != null) {
                viewModelScope.launch {
                    delay((resumeAt - now).coerceAtLeast(0L))
                    restartQuickLearnTicker()
                }
            }
        }
    }

    // ------------------------------------------------------------------ 搜索

    /** 进入搜索：暂停快速学习（需求 七.1）。 */
    fun onSearchActive() {
        val ql = quickLearn ?: return
        quickLearnBeforeSearch = ql.enabled
        if (ql.enabled) {
            ql.setEnabled(false)
            advanceJob?.cancel()
            _state.value = _state.value.copy(quickLearnEnabled = false)
        }
    }

    /** 退出搜索：恢复快速学习状态。 */
    fun onSearchInactive() {
        val ql = quickLearn ?: return
        if (quickLearnBeforeSearch && !ql.enabled) {
            ql.setEnabled(true)
            _state.value = _state.value.copy(quickLearnEnabled = true)
            scheduleQuickLearnAdvance(resetFeedback = true)
        }
        quickLearnBeforeSearch = false
    }

    /** 卡片页内搜索（复用第 4 层查词用例，只读）。 */
    fun search(query: String, onResult: (List<worlwindow.app.domain.search.SearchResultGroup>) -> Unit) {
        viewModelScope.launch {
            onResult(searchUseCase.search(query))
        }
    }

    // ------------------------------------------------------------------ 退出

    /** 返回键退出：立即写回队列与当前卡缓存（需求 六.8）。 */
    fun onExit() {
        if (exited) return
        exited = true
        advanceJob?.cancel()
        viewModelScope.launch {
            persistCache()
        }
    }

    fun onCompletionDialogDismissed() {
        _state.value = _state.value.copy(showCompletionDialog = false)
    }

    override fun onCleared() {
        if (!exited) {
            // 进程被杀等非返回键退出路径：同样保存缓存。
            runCatching { kotlinx.coroutines.runBlocking { persistCache() } }
        }
        super.onCleared()
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun persistCache() {
        val dictionaryId = _state.value.dictionaryId
        if (dictionaryId.isEmpty()) return
        val sessionState = controller.state
        if (sessionState.exhausted) {
            cache.clear()
            return
        }
        val (queue, index) = controller.cacheState()
        cache.save(
            CachedStudySession(
                dateEpochDay = today,
                dictionaryId = dictionaryId,
                mode = sessionState.mode,
                queueWords = queue,
                currentIndex = index,
            ),
        )
    }

    private suspend fun setup() {
        settings = settingsRepository.load()
        today = TimeUtils.todayEpochDay()
        sessionManager.settleIfNeeded(today)

        val dictionaryId = settings.studyDictionaryId
        val dictionary = dictionaryId?.let { dictionaryRepository.findById(it) }
        if (dictionaryId == null || dictionary == null) {
            _state.value = CardUiState(loading = false, emptyQueue = true)
            return
        }

        val cached = cache.restore(today, dictionaryId)
        val session = sessionManager.todaySnapshot(today)
            ?: SessionSnapshot(
                dateEpochDay = today,
                sourceDictionaryId = dictionaryId,
            )
        sessionSnapshot = session
        val mode = cached?.mode ?: StudyMode.GOAL
        val queue = cached?.queueWords ?: session.goalWords
        if (queue.isEmpty()) {
            _state.value = CardUiState(
                loading = false,
                dictionaryId = dictionaryId,
                dictionaryName = dictionary.name,
                mode = mode,
                emptyQueue = true,
                contentOrder = settings.contentOrder,
                buttonOrder = settings.portraitButtonOrder,
            )
            return
        }

        val displayWords = loadDisplayWords(dictionaryId, queue)
        controller.start(
            session = session,
            mode = mode,
            queueWords = queue,
            currentIndex = cached?.currentIndex ?: 0,
            displayWords = displayWords,
        )
        quickLearn = container.createQuickLearnController(settings)

        _state.value = CardUiState(
            loading = false,
            dictionaryId = dictionaryId,
            dictionaryName = dictionary.name,
            mode = mode,
            contentOrder = settings.contentOrder,
            buttonOrder = settings.portraitButtonOrder,
            gestureAngleDegrees = settings.gestureAngleDegrees,
            shakeSensitivity = settings.shakeSensitivity,
        )
        mirrorSessionState()
    }

    private suspend fun loadDisplayWords(
        dictionaryId: String,
        queue: List<String>,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        queue.distinct().mapNotNull { wordKey ->
            val entry = dictionaryRepository
                .findExactEntries(dictionaryId, wordKey, 1)
                .firstOrNull()
            if (entry != null) wordKey to entry.word else null
        }.toMap()
    }

    private fun perform(action: StudyAction) {
        viewModelScope.launch {
            controller.perform(action, System.currentTimeMillis())
            afterOperation()
        }
    }

    private fun undo() {
        viewModelScope.launch {
            controller.undoLast()
            afterOperation()
        }
    }

    /** 每次操作/撤回后：刷新 UI、加载新卡内容、处理目标达成与快速学习调度。 */
    private suspend fun afterOperation() {
        mirrorSessionState()
        if (controller.state.goalJustCompleted) {
            quickLearn?.onGoalCompleted()
            _state.value = _state.value.copy(
                quickLearnEnabled = false,
                showCompletionDialog = true,
            )
            sessionSnapshot?.let { sessionManager.markCelebrated(it) }
        }
        if (quickLearn?.enabled == true && !controller.state.exhausted) {
            scheduleQuickLearnAdvance(resetFeedback = true)
        } else {
            advanceJob?.cancel()
        }
    }

    /** 把 engine 会话状态镜像到 UI 状态流。 */
    private suspend fun mirrorSessionState() {
        val sessionState = controller.state
        _state.value = _state.value.copy(
            a = sessionState.completedCount,
            b = sessionState.plannedTotal,
            canUndo = sessionState.canUndo,
            exhausted = sessionState.exhausted,
        )
        _card.value = sessionState.currentCard?.let { loadCardContent(it) }
    }

    private suspend fun loadCardContent(card: StudyCard): CardContent? {
        contentCache[card.wordKey]?.let { return it }
        val loaded = withContext(Dispatchers.IO) {
            val dictionaryId = _state.value.dictionaryId
            val entry = dictionaryRepository
                .findExactEntries(dictionaryId, card.wordKey, 1)
                .firstOrNull()
            val familiarity = progressRepository.findProgress(card.wordKey)?.familiarity ?: 0
            val definitions = entry?.let { parseJsonArray(it.definitionsJson) }.orEmpty()
            val examples = entry?.let { parseJsonArray(it.examplesJson) }.orEmpty()
            CardContent(
                wordKey = card.wordKey,
                displayWord = entry?.word ?: card.displayWord,
                familiarity = familiarity,
                phoneticUk = entry?.phoneticUk,
                phoneticUs = entry?.phoneticUs,
                definitions = definitions.take(AppConstants.MAX_DEFINITION_LINES_ON_CARD),
                hasMoreDefinitions = definitions.size > AppConstants.MAX_DEFINITION_LINES_ON_CARD,
                example = examples.firstOrNull { it.isNotBlank() },
                reappearance = card.reappearance,
            )
        }
        contentCache[card.wordKey] = loaded
        return loaded
    }

    private fun parseJsonArray(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        buildList {
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }.getOrDefault(emptyList())

    /**
     * 安排下一次自动推进（需求 八.5）：
     * 当前卡反馈（动画；音效与自动发音属第 9 层，按 0 计）结束后，再等待设置间隔。
     */
    private fun scheduleQuickLearnAdvance(resetFeedback: Boolean) {
        val ql = quickLearn ?: return
        if (!ql.enabled || controller.state.exhausted) return
        advanceJob?.cancel()
        if (resetFeedback) {
            ql.onCardFeedbackStarted(
                nowMillis = System.currentTimeMillis(),
                animationDurationMs = QUICK_LEARN_FEEDBACK_MS,
            )
        }
        advanceJob = viewModelScope.launch { quickLearnTickerLoop() }
    }

    /** 按住屏幕暂停后松开：不重置反馈时长，仅重启计时循环。 */
    private fun restartQuickLearnTicker() {
        val ql = quickLearn ?: return
        if (!ql.enabled || controller.state.exhausted) return
        advanceJob?.cancel()
        advanceJob = viewModelScope.launch { quickLearnTickerLoop() }
    }

    private suspend fun quickLearnTickerLoop() {
        val ql = quickLearn ?: return
        while (true) {
            val now = System.currentTimeMillis()
            val wait = ql.nextAdvanceDelayMillis(now) ?: return
            if (wait > 0L) {
                delay(wait)
                continue
            }
            controller.performQuickLearn(System.currentTimeMillis())
            afterOperation()
        }
    }

    private companion object {
        /** 右滑/切换动画时长，作为快速学习推进计时的反馈时长（音效/发音第 9 层接入后补充）。 */
        const val QUICK_LEARN_FEEDBACK_MS = 380L
    }
}
