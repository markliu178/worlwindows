package worlwindow.app.ui.screens.card

import android.app.Application
import android.net.Uri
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import worlwindow.app.WorlWindowApplication
import worlwindow.app.audio.AudioRepository
import worlwindow.app.data.session.CachedStudySession
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.engine.QuickLearnController
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyAction
import worlwindow.app.engine.StudyCard
import worlwindow.app.engine.StudyMode
import worlwindow.app.engine.StudySessionController
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import worlwindow.app.util.AppConstants
import worlwindow.app.util.TimeUtils
import worlwindow.app.util.WordKey
import java.util.concurrent.ConcurrentHashMap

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
    /** 词条 HTML 中 sound:// 音频引用（第 9 层发音优先命中）。 */
    val soundRefs: List<String> = emptyList(),
)

/** 卡片学习页 UI 状态（需求 七 竖屏布局、八、十二 横屏、十六.11/14/17/18）。 */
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
    /** 横屏最右栏竖排按钮顺序（需求 十二.5、七 按钮自定义 3）。 */
    val landscapeButtonOrder: List<QuickButton> = AppSettings.DEFAULT_LANDSCAPE_BUTTON_ORDER,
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
 * 卡片学习页 ViewModel（第 7 层 + 第 8 层 + 第 9 层）。
 *
 * 只调用第 5/6 层 engine 与仓库，不直接计算熟悉度：
 * - 进入时从 StudySessionCache 恢复队列与当前卡（第 5 层写入）；
 * - 手势/按钮操作经 StudySessionController 执行（认识/不认识/很熟悉/撤回）；
 * - 快速学习经 QuickLearnController 调度：右滑动画 + 音效 + 自动发音
 *   （第 9 层接入真实时长）结束后，等待设置间隔自动推进；按住暂停、松开顺延；
 *   目标达成自动停止并关开关；
 * - 第 9 层反馈：滑动音效、操作振动、音标/发音按钮与自动发音（MDD 优先、
 *   全局库回退，无音频静音不提示）；
 * - 第 8 层横屏：竖排按钮顺序持久化、常驻左栏详情 HTML 与 MDD 提供者；
 * - 搜索期间暂停快速学习，退出恢复；
 * - 退出时把队列与当前卡写回缓存并释放播放器（返回键退出立即更新进度）。
 */
class CardViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as WorlWindowApplication).container
    private val settingsRepository = container.settingsRepository
    private val dictionaryRepository = container.dictionaryRepository
    private val progressRepository = container.progressRepository
    private val sessionManager = container.sessionManager
    private val cache = container.studySessionCache
    private val searchUseCase = container.searchUseCase
    private val mdxParser = container.mdxParser

    private val controller: StudySessionController = container.studySessionController
    private var quickLearn: QuickLearnController? = null

    /** 第 9 层：发音/音效与振动反馈。 */
    private val audioRepository: AudioRepository = container.audioRepository
    private val vibrationFeedback = container.vibrationFeedback

    private lateinit var settings: AppSettings
    private var today: Long = 0L
    private var sessionSnapshot: SessionSnapshot? = null
    private var exited = false

    /** 搜索期间被暂停的快速学习开关状态（退出搜索后恢复）。 */
    private var quickLearnBeforeSearch = false

    private var advanceJob: Job? = null

    /** 最近一次自动发音的时长（快速学习反馈计时，需求 八.5）。 */
    private var lastAutoPronounceDurationMs = 0L

    /** 最近展示过的卡（wordKey + 是否重现），自动发音去重。 */
    private var lastShownCard: Pair<String, Boolean>? = null

    private val _state = MutableStateFlow(CardUiState())
    val state: StateFlow<CardUiState> = _state.asStateFlow()

    /** 当前卡内容（随会话推进更新）。 */
    private val _card = MutableStateFlow<CardContent?>(null)
    val card: StateFlow<CardContent?> = _card.asStateFlow()

    /** 下滑进入详情的一次性事件。 */
    private val detailEvents = Channel<CardDetailRequest>(Channel.BUFFERED)

    /** receiveAsFlow 支持每次 collect 重新从 channel 接收。 */
    val openDetail: Flow<CardDetailRequest> = detailEvents.receiveAsFlow()

    /** 词条内容缓存：重现卡不重复读库。 */
    private val contentCache = HashMap<String, CardContent?>()

    /** 横屏常驻详情的 MDD 提供者缓存：dictionaryId → (mddUris, provider)。 */
    private val detailProviders = ConcurrentHashMap<String, Pair<String, MddResourceProvider>>()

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
            // 下滑进详情：导航事件由 UI 消费（横屏已取消下滑，需求 十二.6）。
            SwipeDirection.DOWN -> {
                val current = controller.state.currentCard ?: return
                val dictionaryId = _state.value.dictionaryId
                viewModelScope.launch {
                    detailEvents.send(CardDetailRequest(current.displayWord, dictionaryId))
                }
            }
        }
    }

    /** 底部“不认识”按钮（与右滑/上滑同一状态机入口；按钮点击不播滑动音效）。 */
    fun onUnknown() = perform(StudyAction.UNKNOWN, fromSwipe = false)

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

    /**
     * 发音按钮（第 9 层，需求 十.4）：只使用全局发音库，口音按设置，
     * 不查当前词典；无音频静音，不提示。
     */
    fun onPronounce() {
        val current = _card.value ?: return
        viewModelScope.launch {
            audioRepository.playGlobalPronunciation(
                wordKey = current.wordKey,
                accent = settings.accent,
                globalLibraryUri = globalLibraryUriFor(settings.accent),
            )
        }
    }

    /**
     * 音标点击发音（第 9 层，需求 十.2–十.3）：当前词典对应口音频优先，
     * 缺失回退对应口音的全局发音库。
     */
    fun onPhoneticPronounce(accent: Accent) {
        val current = _card.value ?: return
        viewModelScope.launch {
            audioRepository.playPronunciation(
                wordKey = current.wordKey,
                accent = accent,
                dictionaryId = _state.value.dictionaryId.takeIf { it.isNotEmpty() },
                soundRefs = current.soundRefs,
                globalLibraryUri = globalLibraryUriFor(accent),
            )
        }
    }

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

    /** 横屏竖排按钮顺序持久化（长按拖拽结束，需求 十二.5、七 按钮自定义 3）。 */
    fun onLandscapeButtonOrderChanged(order: List<QuickButton>) {
        viewModelScope.launch {
            settingsRepository.setLandscapeButtonOrder(order)
            settings = settings.copy(landscapeButtonOrder = order)
            _state.value = _state.value.copy(landscapeButtonOrder = order)
        }
    }

    // ------------------------------------------------------- 横屏常驻详情（第 8 层）

    /** 横屏中左栏常驻详情的加载状态（需求 十二.3；固定文案“无”“解析失败”）。 */
    sealed interface LandscapeArticle {
        data object NotFound : LandscapeArticle
        data object ParseFailed : LandscapeArticle
        data class Content(val html: String) : LandscapeArticle
    }

    /**
     * 横屏中左栏完整 MDX 详情（需求 十二.3）：读取词条原文，
     * 优先导入时保存的 rawHtml，缺失时按定位信息回读 MDX。
     */
    suspend fun loadArticle(word: String, dictionaryId: String?): LandscapeArticle =
        withContext(Dispatchers.IO) {
            val targetDictionaryId = dictionaryId?.takeIf { it.isNotBlank() }
                ?: _state.value.dictionaryId.takeIf { it.isNotEmpty() }
                ?: return@withContext LandscapeArticle.NotFound
            val dictionary = dictionaryRepository.findById(targetDictionaryId)
                ?: return@withContext LandscapeArticle.NotFound
            val entry = dictionaryRepository
                .findExactEntries(targetDictionaryId, WordKey.of(word), 1)
                .firstOrNull()
                ?: return@withContext LandscapeArticle.NotFound
            if (entry.rawHtml.isNotBlank()) {
                return@withContext LandscapeArticle.Content(entry.rawHtml)
            }
            val article = runCatching {
                mdxParser.readArticle(
                    Uri.parse(dictionary.mdxUri),
                    entry.articleOffset,
                    entry.articleLength,
                )
            }.getOrNull()
            if (article != null && article.isNotBlank()) {
                LandscapeArticle.Content(article)
            } else {
                // 词条存在但原文读取失败：解析失败（需求 十一.7）。
                LandscapeArticle.ParseFailed
            }
        }

    /** 横屏常驻详情的 MDD 资源提供者（同详情页拦截规则）。 */
    suspend fun mddProviderFor(dictionaryId: String?): MddResourceProvider? {
        val id = dictionaryId?.takeIf { it.isNotBlank() }
            ?: _state.value.dictionaryId.takeIf { it.isNotEmpty() }
            ?: return null
        val dictionary = dictionaryRepository.findById(id) ?: return null
        if (dictionary.mddUris.isBlank()) return null
        val cached = detailProviders[id]
        if (cached != null && cached.first == dictionary.mddUris) {
            return cached.second
        }
        val provider: MddResourceProvider = CompositeMddResourceProvider(
            dictionary.mddUris.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { uri -> MddResourceProviderImpl(getApplication(), Uri.parse(uri)) },
        )
        detailProviders[id] = dictionary.mddUris to provider
        return provider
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
        vibrate()
        viewModelScope.launch {
            val soundMs = playSwipeSound()
            controller.undoLast()
            afterOperation(soundMs)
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

    /** 进入搜索：暂停快速学习（需求 七.1、十二.2）。 */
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

    /** 返回键退出：立即写回队列与当前卡缓存（需求 六.8），释放播放器。 */
    fun onExit() {
        if (exited) return
        exited = true
        advanceJob?.cancel()
        audioRepository.release()
        viewModelScope.launch {
            persistCache()
        }
    }

    fun onCompletionDialogDismissed() {
        _state.value = _state.value.copy(showCompletionDialog = false)
    }

    override fun onCleared() {
        if (!exited) {
            // 进程被杀等非返回键退出路径：同样保存缓存并释放播放器。
            runCatching { kotlinx.coroutines.runBlocking { persistCache() } }
        }
        audioRepository.release()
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
                landscapeButtonOrder = settings.landscapeButtonOrder,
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
            landscapeButtonOrder = settings.landscapeButtonOrder,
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

    /** 执行操作：振动在操作时触发；滑动来源播放滑动音效（第 9 层）。 */
    private fun perform(action: StudyAction, fromSwipe: Boolean = true) {
        vibrate()
        viewModelScope.launch {
            val soundMs = if (fromSwipe) playSwipeSound() else 0L
            controller.perform(action, System.currentTimeMillis())
            afterOperation(soundMs)
        }
    }

    /** 左滑/摇一摇撤回：同样触发振动与滑动音效。 */
    private fun undo() {
        vibrate()
        viewModelScope.launch {
            val soundMs = playSwipeSound()
            controller.undoLast()
            afterOperation(soundMs)
        }
    }

    /** 每次操作/撤回后：刷新 UI、加载新卡内容、处理目标达成与快速学习调度。 */
    private suspend fun afterOperation(soundMs: Long) {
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
            // 推进时机 = 动画 + 音效 + 自动发音时长中最大值 + 间隔（需求 八.5）。
            scheduleQuickLearnAdvance(
                resetFeedback = true,
                soundDurationMs = soundMs,
                pronunciationDurationMs = lastAutoPronounceDurationMs,
            )
        } else {
            advanceJob?.cancel()
        }
    }

    /** 把 engine 会话状态镜像到 UI 状态流；新卡自动发音一次（需求 十.7）。 */
    private suspend fun mirrorSessionState() {
        val sessionState = controller.state
        _state.value = _state.value.copy(
            a = sessionState.completedCount,
            b = sessionState.plannedTotal,
            canUndo = sessionState.canUndo,
            exhausted = sessionState.exhausted,
        )
        val card = sessionState.currentCard
        val content = card?.let { loadCardContent(it) }
        _card.value = content

        val shownKey = card?.let { it.wordKey to it.reappearance }
        if (settings.autoPronounceEnabled && content != null &&
            shownKey != null && shownKey != lastShownCard
        ) {
            lastAutoPronounceDurationMs = audioRepository.playPronunciation(
                wordKey = content.wordKey,
                accent = settings.accent,
                dictionaryId = _state.value.dictionaryId.takeIf { it.isNotEmpty() },
                soundRefs = content.soundRefs,
                globalLibraryUri = globalLibraryUriFor(settings.accent),
            )
        }
        lastShownCard = shownKey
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
                soundRefs = entry?.rawHtml?.let { extractSoundRefs(it) } ?: emptyList(),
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

    /** 提取词条 HTML 中的 sound:// 音频引用（第 9 层发音优先命中）。 */
    private fun extractSoundRefs(rawHtml: String): List<String> = runCatching {
        SOUND_REF_REGEX.findAll(rawHtml)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }.getOrDefault(emptyList())

    // ------------------------------------------------------------ 第 9 层反馈

    /** 滑动音效：独立开关（默认开），自定义 URI 优先、否则内置音效。 */
    private suspend fun playSwipeSound(): Long =
        if (settings.swipeSoundEnabled) {
            audioRepository.playSwipeSound(
                builtInId = settings.builtInSwipeSoundId,
                customUri = settings.swipeSoundUri,
            )
        } else {
            0L
        }

    /** 操作振动：开关默认开（需求 五.9、一.11）。 */
    private fun vibrate() {
        if (settings.vibrationEnabled) {
            vibrationFeedback.vibrate()
        }
    }

    private fun globalLibraryUriFor(accent: Accent): String? = when (accent) {
        Accent.BRITISH -> settings.globalBritishAudioLibraryUri
        Accent.AMERICAN -> settings.globalAmericanAudioLibraryUri
    }

    // ------------------------------------------------------------ 快速学习调度

    /**
     * 安排下一次自动推进（需求 八.5）：当前卡反馈（动画 + 音效 + 自动发音，
     * 第 9 层接入真实时长）结束后，再等待设置间隔。
     */
    private fun scheduleQuickLearnAdvance(
        resetFeedback: Boolean,
        soundDurationMs: Long = 0L,
        pronunciationDurationMs: Long = 0L,
    ) {
        val ql = quickLearn ?: return
        if (!ql.enabled || controller.state.exhausted) return
        advanceJob?.cancel()
        if (resetFeedback) {
            ql.onCardFeedbackStarted(
                nowMillis = System.currentTimeMillis(),
                animationDurationMs = QUICK_LEARN_FEEDBACK_MS,
                soundDurationMs = soundDurationMs,
                pronunciationDurationMs = pronunciationDurationMs,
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
            // 自动推进等同右滑认识：动画 + 音效 + 自动发音（需求 八.2、八.5）。
            vibrate()
            val soundMs = playSwipeSound()
            controller.performQuickLearn(System.currentTimeMillis())
            afterOperation(soundMs)
        }
    }

    private companion object {
        /** 右滑/切换动画时长，作为快速学习推进计时的反馈时长。 */
        const val QUICK_LEARN_FEEDBACK_MS = 380L

        /** 词条 HTML 中 sound:// 引用的匹配（发音优先命中，需求 十.2）。 */
        val SOUND_REF_REGEX = Regex("""sound://([^"'<>\s]+)""")
    }
}
