package worlwindow.app.ui.screens.card

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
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
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.session.CachedStudySession
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.BackscreenSpeechOrder
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.engine.QuickLearnController
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyAction
import worlwindow.app.engine.StudyCard
import worlwindow.app.engine.StudyMode
import worlwindow.app.engine.StudySessionController
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.mdx.DefinitionFilter
import worlwindow.app.parser.mdx.MdxArticleParser
import worlwindow.app.ui.web.enhanceDictionaryArticle
import worlwindow.app.ui.web.resolveDictionaryResourceName
import worlwindow.app.util.AppConstants
import worlwindow.app.util.AppLog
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
    /** 占位卡：切卡瞬间先显示单词，完整释义/例句后台补全（避免切卡等待解析卡顿）。 */
    val placeholder: Boolean = false,
    /**
     * 展示序号：每次真正换卡时自增（占位卡补全为完整内容时不变）。
     * 滑动容器据此复位位移，同一单词重现或撤回时也能正确切换。
     */
    val presentationId: Long = 0L,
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
    /** 学习卡片单词字母间隔（em，可在设置中调整）。 */
    val wordLetterSpacingEm: Float = AppSettings.DEFAULT_WORD_LETTER_SPACING_EM,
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

    /** 串行化卡片操作：快速连续滑动/快速学习/摇一摇不得并发改写会话状态与播放器。 */
    private val actionMutex = Mutex()

    /** 当前卡内容补全任务（占位卡先展示，完整词条解析完再回填）。 */
    private var cardDisplayJob: Job? = null
    private var cardDisplayGeneration = 0

    /** 当前卡自动发音任务：与切卡解耦，不阻塞划动与操作锁。 */
    private var autoPronounceJob: Job? = null
    private var autoPronounceGeneration = 0

    /** 后续卡片正文预取任务：提前解析下一批词条，降低首次切词卡顿。 */
    private var prefetchJob: Job? = null

    /** 最近一次自动发音的时长（快速学习反馈计时，需求 八.5）。 */
    private var lastAutoPronounceDurationMs = 0L

    /** 最近展示过的卡（wordKey + 是否重现），自动发音去重。 */
    private var lastShownCard: Pair<String, Boolean>? = null

    /** 展示序号：每次真正换卡自增；同一张卡被重复镜像时保持不变。 */
    private var presentationCounter = 0L
    private var lastPresentationId = 0L

    private val _state = MutableStateFlow(CardUiState())
    val state: StateFlow<CardUiState> = _state.asStateFlow()

    /** 当前卡内容（随会话推进更新）。 */
    private val _card = MutableStateFlow<CardContent?>(null)
    val card: StateFlow<CardContent?> = _card.asStateFlow()

    /** 是否正在播放发音（需求 14.8：播放中图标填充并显示声波）。 */
    private val _pronouncing = MutableStateFlow(false)
    val pronouncing: StateFlow<Boolean> = _pronouncing.asStateFlow()

    // ------------------------------------------------------- 背屏学习（第 10 层）

    private val backScreen = container.backScreenController
    private val ttsSpeaker = container.systemTtsSpeaker

    /** 是否处于背屏学习模式（由 BackScreenController.active 驱动）。 */
    private var backScreenActive = false

    /** 背屏学习循环：每张卡中英文各读一次，快速学习开启时按间隔自动推进。 */
    private var backScreenJob: Job? = null

    /** 快速学习关闭时的等待唤醒信号（音量键、摇一摇、退出背屏模式）。 */
    private val backScreenWake = Channel<Unit>(Channel.CONFLATED)

    /**
     * 下滑进入详情的一次性事件。
     *
     * CONFLATED：页面不在前台时最多积压一条，返回后不会连续弹出多个详情页。
     */
    private val detailEvents = Channel<CardDetailRequest>(Channel.CONFLATED)

    /** receiveAsFlow 支持每次 collect 重新从 channel 接收。 */
    val openDetail: Flow<CardDetailRequest> = detailEvents.receiveAsFlow()

    /** 卡片页离开组合时清掉未消费的下滑事件，返回后不会再次自动进入详情。 */
    fun drainDetailEvents() {
        while (detailEvents.tryReceive().isSuccess) Unit
    }

    /** 词条内容缓存：重现卡不重复读库；容量有上限，长时间学习不会无限增长。 */
    private val contentCache = object : LinkedHashMap<String, CardContent?>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CardContent?>?): Boolean =
            size > MAX_CACHED_CARDS
    }

    /** 横屏常驻详情的 MDD 提供者缓存：dictionaryId → (mddUris, provider)。 */
    private val detailProviders = ConcurrentHashMap<String, Pair<String, MddResourceProvider>>()

    init {
        viewModelScope.launch {
            try {
                setup()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.e(TAG, "setup failed", error)
                _state.value = CardUiState(loading = false, emptyQueue = true)
            }
        }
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
                AppLog.d(TAG, "下滑查看详情 ${current.displayWord}（词典 $dictionaryId）")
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
        cancelAutoPronounce()
        viewModelScope.launch {
            try {
                playTracked {
                    audioRepository.playGlobalPronunciation(
                        wordKey = current.wordKey,
                        accent = settings.accent,
                        globalLibraryUri = globalLibraryUriFor(settings.accent),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _pronouncing.value = false
                AppLog.w(TAG, "pronounce failed", error)
            }
        }
    }

    /**
     * 音标点击发音（第 9 层，需求 十.2–十.3）：当前词典对应口音频优先，
     * 缺失回退对应口音的全局发音库。
     */
    fun onPhoneticPronounce(accent: Accent) {
        val current = _card.value ?: return
        cancelAutoPronounce()
        viewModelScope.launch {
            try {
                playTracked {
                    audioRepository.playPronunciation(
                        wordKey = current.wordKey,
                        accent = accent,
                        dictionaryId = _state.value.dictionaryId.takeIf { it.isNotEmpty() },
                        soundRefs = current.soundRefs,
                        globalLibraryUri = globalLibraryUriFor(accent),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _pronouncing.value = false
                AppLog.w(TAG, "phonetic pronounce failed", error)
            }
        }
    }

    /** 快速学习开关切换（需求 八.10：图标状态由 UI 读取）。 */
    fun onToggleQuickLearn() {
        val ql = quickLearn ?: return
        val enable = !ql.enabled
        ql.setEnabled(enable)
        backScreen.quickLearnEnabled = enable
        _state.value = _state.value.copy(quickLearnEnabled = enable)
        if (enable) {
            if (backScreenActive) restartBackScreenLoop() else scheduleQuickLearnAdvance(resetFeedback = true)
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
     * 横屏中左栏完整 MDX 详情（需求 十二.3）：读取词条原文。
     * 原文按记录位置回读 MDX（索引导入不再整库保存原文）；旧版本导入且已保存原文的直接使用。
     */
    suspend fun loadArticle(word: String, dictionaryId: String?): LandscapeArticle =
        withContext(Dispatchers.IO) {
            val targetDictionaryId = dictionaryId?.takeIf { it.isNotBlank() }
                ?: _state.value.dictionaryId.takeIf { it.isNotEmpty() }
                ?: return@withContext LandscapeArticle.NotFound
            val dictionary = dictionaryRepository.findById(targetDictionaryId)
                ?: return@withContext LandscapeArticle.NotFound
            val entry = dictionaryRepository
                .findExactEntriesWithContent(targetDictionaryId, WordKey.of(word), 1)
                .firstOrNull()
                ?: return@withContext LandscapeArticle.NotFound
            val rawArticle = if (entry.rawHtml.isNotBlank()) {
                entry.rawHtml
            } else {
                runCatching {
                    mdxParser.readArticle(
                        Uri.parse(dictionary.mdxUri),
                        entry.articleOffset,
                        entry.articleLength,
                    )
                }.getOrNull()
            }
            if (rawArticle.isNullOrBlank()) {
                // 词条存在但原文读取失败：解析失败（需求 十一.7）。
                return@withContext LandscapeArticle.ParseFailed
            }
            val resourceFolderUri = container.resolveResourceFolderUri(dictionary)
            val folderFiles = container.dictionaryFolderFiles(resourceFolderUri)
            LandscapeArticle.Content(
                enhanceDictionaryArticle(
                    html = rawArticle,
                    dictionaryName = dictionary.name,
                    mddUris = dictionary.mddUris,
                    folderFiles = folderFiles,
                ),
            )
        }

    /** 横屏常驻详情的 MDD 资源提供者（同详情页拦截规则）。 */
    suspend fun mddProviderFor(dictionaryId: String?): MddResourceProvider? {
        val id = dictionaryId?.takeIf { it.isNotBlank() }
            ?: _state.value.dictionaryId.takeIf { it.isNotEmpty() }
            ?: return null
        val dictionary = dictionaryRepository.findById(id) ?: return null
        val resourceFolderUri = container.resolveResourceFolderUri(dictionary)
        if (dictionary.mddUris.isBlank() && resourceFolderUri.isBlank()) return null
        val cacheKey = dictionary.mddUris + "\n" + resourceFolderUri
        val cached = detailProviders[id]
        if (cached != null && cached.first == cacheKey) {
            return cached.second
        }
        val provider: MddResourceProvider = container.createDictionaryResourceProvider(
            mddUris = dictionary.mddUris,
            resourceFolderUri = resourceFolderUri,
        )
        detailProviders[id] = cacheKey to provider
        return provider
    }

    /** 横屏常驻详情点击 sound:// 音标链接时，从当前词典资源播放音频。 */
    fun playArticleSound(url: String, dictionaryId: String?) {
        viewModelScope.launch {
            try {
                val name = resolveDictionaryResourceName(url) ?: return@launch
                val provider = mddProviderFor(dictionaryId) ?: return@launch
                audioRepository.playResource(provider, name)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w(TAG, "播放详情发音失败: $url", error)
            }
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

    /** 摇一摇：等同左滑撤回，恢复策略由第 6 层策略决定（需求 八.7–8；背屏模式沿用，需求 九.5）。 */
    fun onShake() {
        val ql = quickLearn ?: return
        val now = System.currentTimeMillis()
        val decision = ql.onShake(now)
        backScreen.quickLearnEnabled = ql.enabled
        vibrate()
        playSwipeSoundNonBlocking()
        launchAction {
            controller.undoLast()
            afterOperation(0L)
            // 背屏模式：回到上一张后重新朗读该卡（需求 九.7）。
            if (backScreenActive) restartBackScreenLoop()
        }
        if (decision.closeQuickLearn) {
            _state.value = _state.value.copy(quickLearnEnabled = false)
        } else {
            val resumeAt = decision.pausedUntilMillis
            if (resumeAt != null && !backScreenActive) {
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

    /** 卡片页内搜索（复用第 4 层查词用例，只读；匹配在后台线程执行）。 */
    fun search(query: String, onResult: (List<worlwindow.app.domain.search.SearchResultGroup>) -> Unit) {
        viewModelScope.launch {
            val results = try {
                withContext(Dispatchers.Default) { searchUseCase.search(query) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w(TAG, "搜索失败: $query", error)
                emptyList()
            }
            onResult(results)
        }
    }

    // ------------------------------------------------------------------ 退出

    /** 返回键退出：立即写回队列与当前卡缓存（需求 六.8），释放播放器，结束背屏会话。 */
    fun onExit() {
        if (exited) return
        exited = true
        backScreen.onStudySessionActive(false)
        // 背屏循环可能正在朗读：先停掉再释放播放器，避免释放与播放并发。
        backScreenJob?.cancel()
        backScreenJob = null
        ttsSpeaker.stop()
        advanceJob?.cancel()
        autoPronounceJob?.cancel()
        cardDisplayJob?.cancel()
        prefetchJob?.cancel()
        persistCacheAsync()
        audioRepository.release()
    }

    fun onCompletionDialogDismissed() {
        _state.value = _state.value.copy(showCompletionDialog = false)
    }

    override fun onCleared() {
        if (!exited) {
            backScreen.onStudySessionActive(false)
            // 进程被杀等非返回键退出路径：同样保存缓存并释放播放器。
            persistCacheAsync()
        }
        audioRepository.release()
        super.onCleared()
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 保存学习缓存到应用级后台作用域。
     *
     * 不在主线程 runBlocking：DataStore 写入与主线程其他写入互相等待时会造成卡死/ANR；
     * 也不能用 viewModelScope——导航退出后它立即被取消，根本写不完。
     * 会话快照在主线程同步取出，避免写入期间新会话开始导致串数据。
     */
    private fun persistCacheAsync() {
        val dictionaryId = _state.value.dictionaryId
        if (dictionaryId.isEmpty()) return
        val sessionState = controller.state
        if (sessionState.exhausted) {
            container.appScope.launch { cache.clear() }
            return
        }
        val (queue, index) = controller.cacheState()
        val snapshot = CachedStudySession(
            dateEpochDay = today,
            dictionaryId = dictionaryId,
            mode = sessionState.mode,
            queueWords = queue,
            currentIndex = index,
        )
        container.appScope.launch { cache.save(snapshot) }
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
                wordLetterSpacingEm = settings.wordLetterSpacingEm,
            )
            return
        }

        AppLog.i(
            TAG,
            "开始学习 词典=${dictionary.name} 队列=${queue.size} 模式=$mode " +
                "恢复缓存=${cached != null} 起始下标=${cached?.currentIndex ?: 0}",
        )
        val displayWords = loadDisplayWords(dictionaryId, queue)
        controller.start(
            session = session,
            mode = mode,
            queueWords = queue,
            currentIndex = cached?.currentIndex ?: 0,
            displayWords = displayWords,
        )
        quickLearn = container.createQuickLearnController(settings)
        backScreen.quickLearnEnabled = false

        // 背屏学习模式（第 10 层，需求 九）：会话进行中才允许锁屏进入；由控制器状态驱动循环。
        observeBackScreen()
        backScreen.onStudySessionActive(true)

        _state.value = CardUiState(
            loading = false,
            dictionaryId = dictionaryId,
            dictionaryName = dictionary.name,
            mode = mode,
            contentOrder = settings.contentOrder,
            buttonOrder = settings.portraitButtonOrder,
            landscapeButtonOrder = settings.landscapeButtonOrder,
            wordLetterSpacingEm = settings.wordLetterSpacingEm,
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

   /**
     * 串行执行学习操作。任何异常都在协程内降级处理并尽量刷新界面，
     * 避免 viewModelScope 的未捕获异常直接导致应用闪退。
     */
    private fun launchAction(block: suspend () -> Unit) {
        viewModelScope.launch {
            actionMutex.withLock {
                if (exited) return@withLock
                try {
                    block()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLog.e(TAG, "study action failed", error)
                    safeMirrorAfterFailure()
                }
            }
        }
    }

    /** 执行操作：振动在操作时触发；滑动音效异步播放，不阻塞切卡。 */
    private fun perform(action: StudyAction, fromSwipe: Boolean = true) {
        vibrate()
        if (fromSwipe) playSwipeSoundNonBlocking()
        launchAction {
            AppLog.d(TAG, "操作 $action 当前=${controller.state.currentCard?.wordKey}")
            controller.perform(action, System.currentTimeMillis())
            logSessionPosition(action.name)
            afterOperation(0L)
        }
    }

    /** 左滑/摇一摇撤回：同样触发振动与滑动音效（音效异步，不阻塞切卡）。 */
    private fun undo() {
        vibrate()
        playSwipeSoundNonBlocking()
        launchAction {
            AppLog.d(TAG, "撤回 当前=${controller.state.currentCard?.wordKey}")
            controller.undoLast()
            logSessionPosition("UNDO")
            afterOperation(0L)
        }
    }

    /** 记录操作后的会话位置，便于从日志还原“卡在哪一步”。 */
    private fun logSessionPosition(action: String) {
        val session = controller.state
        AppLog.d(
            TAG,
            "$action 完成 index=${session.currentIndex}/${session.cards.size} " +
                "current=${session.currentCard?.wordKey} exhausted=${session.exhausted}",
        )
    }

    /** 每次操作/撤回后：刷新 UI、加载新卡内容、处理目标达成与快速学习调度。 */
    private suspend fun afterOperation(soundMs: Long) {
        mirrorSessionState()
        if (controller.state.goalJustCompleted) {
            quickLearn?.onGoalCompleted()
            backScreen.quickLearnEnabled = false
            if (backScreenActive) {
                // 背屏模式：目标完成静默停止，不显示弹窗（需求 六.5、九.9）。
                _state.value = _state.value.copy(quickLearnEnabled = false, showCompletionDialog = false)
                sessionSnapshot?.let { sessionManager.markCelebrated(it) }
            } else {
                _state.value = _state.value.copy(
                    quickLearnEnabled = false,
                    showCompletionDialog = true,
                )
                sessionSnapshot?.let { sessionManager.markCelebrated(it) }
            }
        }
        if (backScreenActive) return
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

    /** 把 engine 会话状态镜像到 UI 状态流；切卡立即展示，内容/发音后台异步处理。 */
    private fun mirrorSessionState() {
        val sessionState = controller.state
        _state.value = _state.value.copy(
            a = sessionState.completedCount,
            b = sessionState.plannedTotal,
            canUndo = sessionState.canUndo,
            exhausted = sessionState.exhausted,
        )
        showCard(sessionState.currentCard)
    }

    /**
     * 立即切换显示的卡片：
     * - 有缓存直接展示；无缓存先展示占位卡（单词即刻可见），完整词条后台解析后回填；
     * - 同时取消上一张卡尚未开始播放的发音任务（已开始播放的音频不打断，新卡发音等其播完再开始）；
     * - 预取后续卡片正文，减少首次切新词卡顿。
     */
    private fun showCard(card: StudyCard?) {
        val displayGeneration = ++cardDisplayGeneration
        cardDisplayJob?.cancel()
        prefetchJob?.cancel()
        cancelAutoPronounce()
        lastAutoPronounceDurationMs = 0L
        if (card == null) {
            _card.value = null
            return
        }
        val isNewCard = (card.wordKey to card.reappearance) != lastShownCard
        val presentationId = presentationIdFor(card)
        val cached = if (contentCache.containsKey(card.wordKey)) contentCache[card.wordKey] else null
        _card.value = cached?.copy(
            presentationId = presentationId,
            reappearance = card.reappearance,
        ) ?: CardContent(
            wordKey = card.wordKey,
            displayWord = card.displayWord,
            reappearance = card.reappearance,
            placeholder = true,
            presentationId = presentationId,
        )
        if (isNewCard) {
            AppLog.d(
                TAG,
                "换卡 #$presentationId ${card.wordKey} reappearance=${card.reappearance} " +
                    "cached=${cached != null}",
            )
        }

        if (cached != null) {
            if (isNewCard && !backScreenActive && settings.autoPronounceEnabled) {
                startAutoPronounce(cached, displayGeneration)
            }
            schedulePrefetch()
            return
        }
        cardDisplayJob = viewModelScope.launch {
            val content = try {
                loadCardContent(card)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w(TAG, "display card failed: ${card.wordKey}", error)
                null
            } ?: return@launch
            if (exited || displayGeneration != cardDisplayGeneration) return@launch
            _card.value = content.copy(
                presentationId = presentationId,
                reappearance = card.reappearance,
            )
            if (isNewCard && !backScreenActive && settings.autoPronounceEnabled) {
                startAutoPronounce(content, displayGeneration)
            }
            schedulePrefetch()
        }
    }

    /**
     * 当前卡片的展示序号：只有真正换卡（含同一单词重现、撤回后回到同一张卡）才自增；
     * 占位卡补全内容、同一张卡被重复镜像时保持不变，滑动容器据此复位位移。
     */
    private fun presentationIdFor(card: StudyCard): Long {
        val shownKey = card.wordKey to card.reappearance
        if (shownKey != lastShownCard) {
            lastShownCard = shownKey
            lastPresentationId = ++presentationCounter
        }
        return lastPresentationId
    }

    /** 取消尚未开始播放的自动发音任务；已开始播放的音频由 MddAudioPlayer 自然播完。 */
    private fun cancelAutoPronounce() {
        autoPronounceGeneration++
        autoPronounceJob?.cancel()
        autoPronounceJob = null
    }

    /**
     * 异步自动发音：
     * 1. 若上一段已开始的发音还在播放，等它自然结束（不打断）；
     * 2. 期间若再次切卡则本任务被取消，连发音调取/解码也一并取消；
     * 3. 轮到自己时调取当前卡发音并播放。
     */
    private fun startAutoPronounce(content: CardContent, displayGeneration: Int) {
        if (exited || backScreenActive || !settings.autoPronounceEnabled) return
        cancelAutoPronounce()
        val jobGeneration = autoPronounceGeneration
        autoPronounceJob = viewModelScope.launch {
            try {
                audioRepository.awaitPlaybackFinished()
                if (exited || displayGeneration != cardDisplayGeneration ||
                    jobGeneration != autoPronounceGeneration
                ) {
                    return@launch
                }
                val duration = withTimeoutOrNull(AUTO_PRONOUNCE_TIMEOUT_MS) {
                    playTracked {
                        audioRepository.playPronunciation(
                            wordKey = content.wordKey,
                            accent = settings.accent,
                            dictionaryId = _state.value.dictionaryId.takeIf { it.isNotEmpty() },
                            soundRefs = content.soundRefs,
                            globalLibraryUri = globalLibraryUriFor(settings.accent),
                        )
                    }
                }
                lastAutoPronounceDurationMs = duration ?: 0L
                if (duration == null) _pronouncing.value = false
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _pronouncing.value = false
                AppLog.w(TAG, "auto pronounce failed", error)
            }
        }
    }

    /** 后台预取当前卡之后若干张卡的正文，避免首次切到新词时现场解析 MDX 造成卡顿。 */
    private fun schedulePrefetch() {
        prefetchJob?.cancel()
        if (exited) return
        val state = controller.state
        if (state.exhausted) return
        val targets = state.cards
            .drop(state.currentIndex)
            .distinctBy { it.wordKey }
            .filterNot { contentCache.containsKey(it.wordKey) }
            .take(PREFETCH_CARD_COUNT)
        if (targets.isEmpty()) return
        prefetchJob = viewModelScope.launch {
            for (target in targets) {
                if (exited) return@launch
                try {
                    loadCardContent(target)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLog.w(TAG, "prefetch failed: ${target.wordKey}", error)
                }
            }
        }
    }

    private suspend fun loadCardContent(card: StudyCard): CardContent? {
        if (contentCache.containsKey(card.wordKey)) return contentCache[card.wordKey]
        val loaded = withContext(Dispatchers.IO) {
            try {
                val dictionaryId = _state.value.dictionaryId
                // 含正文：索引导入的词条在此首次回读 MDX 并解析，之后直接读库。
                val entry = dictionaryRepository
                    .findExactEntriesWithContent(dictionaryId, card.wordKey, 1)
                    .firstOrNull()
                val familiarity = progressRepository.findProgress(card.wordKey)?.familiarity ?: 0
                // 卡片只列出中文意思；旧版本导入的数据在此同样过滤纯英文释义行。
                val definitions = DefinitionFilter.chineseOnly(
                    entry?.let { parseJsonArray(it.definitionsJson) }.orEmpty(),
                )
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
                    soundRefs = entry?.let(::soundRefsOf) ?: emptyList(),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // 词条解析/读取异常时降级只显示单词，保证能继续切卡而不是卡住/闪退。
                AppLog.w(TAG, "load card content failed: ${card.wordKey}", error)
                CardContent(
                    wordKey = card.wordKey,
                    displayWord = card.displayWord,
                    reappearance = card.reappearance,
                )
            }
        }
        contentCache[card.wordKey] = loaded
        return loaded
    }

    /** 异常后的兜底刷新：把当前会话状态与当前卡尽力同步到界面。 */
    private fun safeMirrorAfterFailure() {
        try {
            mirrorSessionState()
        } catch (error: Throwable) {
            AppLog.e(TAG, "mirror after failure failed", error)
        }
    }

    /** sound:// 引用：优先按需解析时保存的列表；旧版本数据未保存时从原文即时提取。 */
    private fun soundRefsOf(entry: EntryEntity): List<String> {
        parseJsonArray(entry.soundRefsJson).takeIf { it.isNotEmpty() }?.let { return it }
        return entry.rawHtml.takeIf { it.isNotBlank() }?.let(MdxArticleParser::soundRefs) ?: emptyList()
    }

    /** JSON 数组字符串 → 非空字符串列表；格式异常返回空列表。 */
    private fun parseJsonArray(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        buildList {
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }.getOrDefault(emptyList())

    // ------------------------------------------------------------ 第 10 层 背屏学习

    /** 观察背屏模式状态与音量键事件（需求 九.2–九.5）。 */
    private fun observeBackScreen() {
        viewModelScope.launch {
            backScreen.active.collect { active ->
                if (active) startBackScreen() else stopBackScreen()
            }
        }
        viewModelScope.launch {
            backScreen.volumeDownEvents.collect { onBackScreenVolumeDown() }
        }
    }

    /**
     * 进入背屏学习：接管快速学习调度（取消普通模式计时），启动背屏循环。
     * 每张卡中英文各自动读一次；快速学习开启时等待间隔后自动推进；
     * 关闭时完全静默、不推进（需求 九.6–九.7）。
     */
    private fun startBackScreen() {
        if (quickLearn == null || backScreenJob?.isActive == true) return
        backScreenActive = true
        advanceJob?.cancel()
        cancelAutoPronounce()
        ttsSpeaker.stop()
        backScreenWake.tryReceive()
        backScreenJob = viewModelScope.launch { backScreenLoop() }
    }

    /** 退出背屏学习：停止朗读与循环，恢复普通模式调度（需求 九.3）。 */
    private fun stopBackScreen() {
        if (!backScreenActive) return
        backScreenActive = false
        backScreenJob?.cancel()
        backScreenJob = null
        ttsSpeaker.stop()
        audioRepository.release()
        backScreenWake.trySend(Unit)
        viewModelScope.launch {
            mirrorSessionState()
            if (quickLearn?.enabled == true && !controller.state.exhausted) {
                scheduleQuickLearnAdvance(resetFeedback = true)
            }
        }
    }

    /** 摇一摇/音量键后重新从当前卡开始朗读。 */
    private fun restartBackScreenLoop() {
        if (!backScreenActive) return
        backScreenJob?.cancel()
        ttsSpeaker.stop()
        backScreenJob = viewModelScope.launch { backScreenLoop() }
    }

    /** 循环代数：重启循环后，旧循环的 finally 不得误触发退出。 */
    private var backScreenGeneration = 0

    private suspend fun backScreenLoop() {
        val generation = ++backScreenGeneration
        try {
            while (backScreenActive) {
                val sessionState = controller.state
                val card = sessionState.currentCard ?: break
                if (sessionState.goalJustCompleted) break

                // 每张卡切换时中英文各读一次（需求 九.7）。
                val content = loadCardContent(card)
                _card.value = content?.copy(presentationId = presentationIdFor(card))
                mirrorSessionNumbers()
                if (content != null) {
                    try {
                        speakBackScreenCard(content)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        AppLog.w(TAG, "背屏朗读失败", error)
                    }
                }

                val ql = quickLearn ?: break
                if (!ql.enabled) {
                    // 快速学习关闭：完全静默、不推进，等待音量键/摇一摇等事件（需求 九.6）。
                    backScreenWake.receive()
                    continue
                }

                // 摇一摇“暂停 x 秒后自动继续”：暂停窗口内不推进（需求 九.5）。
                while (backScreenActive && ql.enabled && ql.isShakePaused(System.currentTimeMillis())) {
                    delay(SHAKE_PAUSE_POLL_MS)
                }
                if (!backScreenActive) break

                delay(settings.quickLearnIntervalMs.toLong())
                if (!backScreenActive) break
                if (!ql.enabled) continue

                // 自动推进等同右滑认识（需求 八.2、八.8）。
                playSwipeSoundNonBlocking()
                actionMutex.withLock {
                    if (!exited && backScreenActive) {
                        try {
                            controller.performQuickLearn(System.currentTimeMillis())
                            afterOperation(0L)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            AppLog.e(TAG, "back screen advance failed", error)
                            safeMirrorAfterFailure()
                        }
                    }
                }
                if (!backScreenActive) break
            }
        } finally {
            // 队列走完或目标达成：静默停止背屏模式（需求 九.9）。
            // 仅当前（最新一代）循环负责退出，避免被重启取消的旧循环误退出。
            if (backScreenActive && generation == backScreenGeneration) {
                ttsSpeaker.stop()
                backScreen.onUnlocked()
            }
        }
    }

    /** 按设置的顺序朗读当前卡：英文用 MDD（优先级同普通模式），中文用系统 TTS 读第一个中文翻译。 */
    private suspend fun speakBackScreenCard(content: CardContent) {
        val english: suspend () -> Unit = {
            val durationMs = playTracked {
                audioRepository.playPronunciation(
                    wordKey = content.wordKey,
                    accent = settings.accent,
                    dictionaryId = _state.value.dictionaryId.takeIf { it.isNotEmpty() },
                    soundRefs = content.soundRefs,
                    globalLibraryUri = globalLibraryUriFor(settings.accent),
                )
            }
            // 无英文音频时静音（durationMs = 0）。
            if (durationMs > 0L) delay(durationMs)
        }
        val chinese: suspend () -> Unit = {
            val text = firstChineseTranslation(content)
            // 无可用中文 TTS 或语音包时静音，不提示（需求 九.7）。
            if (text != null) ttsSpeaker.speak(text)
        }
        if (settings.backscreenSpeechOrder == BackscreenSpeechOrder.ENGLISH_FIRST) {
            english()
            chinese()
        } else {
            chinese()
            english()
        }
    }

    /** 第一个中文翻译：去掉 HTML 标签与词性标记后的首条非空释义。 */
    private fun firstChineseTranslation(content: CardContent): String? =
        content.definitions.asSequence()
            .map { definition -> HTML_TAG_REGEX.replace(definition, "").trim() }
            .firstOrNull { it.isNotEmpty() }

    /** 音量下键：仅当快速学习开启时标记“不认识”（规则同普通模式），然后朗读新卡（需求 九.5）。 */
    private fun onBackScreenVolumeDown() {
        val ql = quickLearn ?: return
        if (!backScreenActive || !ql.enabled) return
        launchAction {
            vibrate()
            controller.perform(StudyAction.UNKNOWN, System.currentTimeMillis())
            afterOperation(0L)
            if (backScreenActive) restartBackScreenLoop()
        }
    }

    /** 只刷新 a/b、可撤回与完成状态，不触发自动发音。 */
    private fun mirrorSessionNumbers() {
        val sessionState = controller.state
        _state.value = _state.value.copy(
            a = sessionState.completedCount,
            b = sessionState.plannedTotal,
            canUndo = sessionState.canUndo,
            exhausted = sessionState.exhausted,
        )
    }

    /** 发音图标“播放中”状态的收尾计时（不阻塞调用方；需求 14.8）。 */
    private var pronouncingJob: Job? = null

    /** 播放发音：返回时长，并在播放期间维持“发音中”状态（图标填充显示声波）。 */
    private suspend fun playTracked(block: suspend () -> Long): Long {
        _pronouncing.value = true
        pronouncingJob?.cancel()
        val durationMs = try {
            block()
        } catch (error: Throwable) {
            _pronouncing.value = false
            throw error
        }
        if (durationMs <= 0L) {
            _pronouncing.value = false
        } else {
            pronouncingJob = viewModelScope.launch {
                delay(durationMs + 50L)
                _pronouncing.value = false
            }
        }
        return durationMs
    }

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

    /** 滑动音效加超时：音效解码异常时静音继续切卡，不能卡住学习流程。 */
    private suspend fun playSwipeSoundSafe(): Long =
        withTimeoutOrNull(SWIPE_SOUND_TIMEOUT_MS) { playSwipeSound() } ?: 0L

    /** 滑动音效独立协程播放：不阻塞卡片状态推进与界面切换。 */
    private fun playSwipeSoundNonBlocking() {
        if (!settings.swipeSoundEnabled) return
        viewModelScope.launch {
            try {
                playSwipeSoundSafe()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w(TAG, "swipe sound failed", error)
            }
        }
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
            playSwipeSoundNonBlocking()
            actionMutex.withLock {
                if (exited) return@withLock
                try {
                    controller.performQuickLearn(System.currentTimeMillis())
                    afterOperation(0L)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLog.e(TAG, "quick learn advance failed", error)
                    safeMirrorAfterFailure()
                }
            }
        }
    }

    private companion object {
        const val TAG = "CardViewModel"

        /** 滑动音效最长等待时间：超时静音继续推进。 */
        const val SWIPE_SOUND_TIMEOUT_MS = 600L

        /** 单卡自动发音最长等待时间：避免 MDD/音频异常拖住切卡。 */
        const val AUTO_PRONOUNCE_TIMEOUT_MS = 1500L
        /** 后台预取的后续卡片数量。 */
        const val PREFETCH_CARD_COUNT = 3
        /** 右滑/切换动画时长，作为快速学习推进计时的反馈时长。 */
        const val QUICK_LEARN_FEEDBACK_MS = 380L

        /** 背屏模式摇一摇暂停窗口的轮询间隔。 */
        const val SHAKE_PAUSE_POLL_MS = 200L

        /** 词条内容缓存上限（张）。 */
        const val MAX_CACHED_CARDS = 64

        /** 释义中的 HTML 标签（背屏 TTS 朗读前去除）。 */
        val HTML_TAG_REGEX = Regex("<[^>]+>")
    }
}
