package worlwindow.app.ui.screens.card

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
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
import org.json.JSONObject
import worlwindow.app.WorlWindowApplication
import worlwindow.app.audio.AudioAccent
import worlwindow.app.audio.AudioRepository
import worlwindow.app.audio.ResolvedPronunciation
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.session.CachedStudySession
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.BackscreenSpeechOrder
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.data.settings.DictationAccent
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.data.settings.globalAudioLibraries
import worlwindow.app.data.settings.toSrsConfig
import worlwindow.app.domain.search.SearchEntry
import worlwindow.app.engine.QuickLearnController
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyAction
import worlwindow.app.engine.StudyCard
import worlwindow.app.engine.StudyMode
import worlwindow.app.engine.StudySessionController
import worlwindow.app.engine.StudySessionState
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
    /** 本卡内容来自哪本词典（全局词表临时复习时逐词不同）。 */
    val dictionaryId: String? = null,
    val familiarity: Int = 0,
    /** 当前复习间隔（天），0 表示尚未排期。 */
    val intervalDays: Int = 0,
    /** 累计遗忘次数，达到阈值显示“难词”徽标。 */
    val errorCount: Int = 0,
    val phoneticUk: String? = null,
    val phoneticUs: String? = null,
    val definitions: List<String> = emptyList(),
    val hasMoreDefinitions: Boolean = false,
    val example: String? = null,
    val reappearance: Boolean = false,
    /** 词条 HTML 中 sound:// 音频引用（第 9 层发音优先命中）。 */
    val soundRefs: List<String> = emptyList(),
    /**
     * 发音查询用的词：跟随跳转关联（Refer to X / @@@LINK=X）时为最终目标词，
     * 否则同 [wordKey]。学习进度始终记在 [wordKey] 上。
     */
    val pronounceWord: String = wordKey,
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
    /** 顶部进度 a：当前队列中已完成的卡片数（currentIndex）。 */
    val a: Int = 0,
    /** 顶部进度 b：今日卡片总数（含动态插入的重现卡）。 */
    val b: Int = 0,
    /** 队列已学完：最后一张卡抛出后不再回中（完成弹窗同时出现）。 */
    val queueFinished: Boolean = false,
    val canUndo: Boolean = false,
    val quickLearnEnabled: Boolean = false,
    val contentOrder: ContentOrder = ContentOrder.TITLE_FIRST,
    val buttonOrder: List<QuickButton> = AppSettings.DEFAULT_PORTRAIT_BUTTON_ORDER,
    /** 横屏最右栏竖排按钮顺序（需求 十二.5、七 按钮自定义 3）。 */
    val landscapeButtonOrder: List<QuickButton> = AppSettings.DEFAULT_LANDSCAPE_BUTTON_ORDER,
    /** 学习卡片单词字母间隔（em，可在设置中调整）。 */
    val wordLetterSpacingEm: Float = AppSettings.DEFAULT_WORD_LETTER_SPACING_EM,
    /** 学习卡片单词字号（sp，可在设置中调整）。 */
    val wordFontSizeSp: Float = AppSettings.DEFAULT_WORD_FONT_SIZE_SP,
    /** 学习卡片单词颜色（ARGB）；null 跟随主题。 */
    val wordColorArgb: Int? = null,
    /** 滑动手势角度（需求 五.11，决定四个方向区间）。 */
    val gestureAngleDegrees: Int = AppSettings.DEFAULT_GESTURE_ANGLE_DEGREES,
    /** 摇一摇灵敏度（需求 五.12）。 */
    val shakeSensitivity: Float = AppSettings.DEFAULT_SHAKE_SENSITIVITY,
    /** 学完队列时的完成提示；null 表示无需提示。 */
    val completion: StudyCompletion? = null,
)

/** 完成提示类型：决定弹窗文案。 */
enum class StudyCompletionKind {
    /** 第一次达成每日目标。 */
    GOAL,

    /** 今日内容复习学完。 */
    REVIEW,

    /** 补充学习学完。 */
    EXTRA,
}

/** 学完队列时的完成提示。 */
data class StudyCompletion(
    val kind: StudyCompletionKind,
    /** 本次涉及的单词数（补充学习文案使用）。 */
    val wordCount: Int = 0,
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
    private var exited = false

    /** 从词表发起的临时复习：不读写每日会话缓存，进程内有效。 */
    private var temporaryReview = false
    private var dictationMode = false
    private var tempDictionaryByWord: Map<String, String> = emptyMap()

    /** 搜索期间被暂停的快速学习开关状态（退出搜索后恢复）。 */
    private var quickLearnBeforeSearch = false

    /** 进入详情期间暂停的快速学习：返回卡片页后重新计时恢复。 */
    private var quickLearnPausedForDetail = false

    private var advanceJob: Job? = null

    /** 串行化卡片操作：快速连续滑动/快速学习/摇一摇不得并发改写会话状态与播放器。 */
    private val actionMutex = Mutex()

    /**
     * 尚未完成的学习操作数。大于 0 时不做乐观预览：
     * 此时会话状态还在推进中，预览可能与最终换卡结果不一致（会闪出一张错卡）。
     */
    private var pendingActions = 0

    /** 当前卡内容补全任务（占位卡先展示，完整词条解析完再回填）。 */
    private var cardDisplayJob: Job? = null
    private var cardDisplayGeneration = 0

    /** 当前卡自动发音任务：与切卡解耦，不阻塞划动与操作锁。 */
    private var autoPronounceJob: Job? = null
    private var autoPronounceGeneration = 0

    /** 后续卡片正文预取任务：提前解析下一批词条，降低首次切词卡顿。 */
    private var prefetchJob: Job? = null

    /** 预取队列：换卡时整体替换为目标，但不取消正在进行的读取（避免快速滑动永远预取不完）。 */
    private val prefetchQueue = ArrayDeque<StudyCard>()

    /** 最近一次自动发音的时长（快速学习反馈计时，需求 八.5）。 */
    private var lastAutoPronounceDurationMs = 0L

    /** 最近展示过的卡（wordKey + 是否重现），自动发音去重。 */
    private var lastShownCard: Pair<String, Boolean>? = null

    /**
     * 展示序号：按“队列位置 + 单词 + 是否重现”判断是否换卡。
     * 必须包含队列位置：同一个单词的连续重现卡 wordKey/reappearance 完全相同，
     * 只用单词判断会导致换卡后界面不切换（第一次滑动“无效”，要再滑一次）。
     */
    private var presentationCounter = 0L
    private var lastPresentationKey: PresentationKey? = null

    /** 当前已展示的展示序号；重复镜像同一张卡时据此跳过重启动画/加载。 */
    private var shownPresentationId = 0L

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

    /**
     * 返回学习页的一次性事件：队列为空、学完或背屏完成时由 ViewModel 发起。
     *
     * CONFLATED：界面不在前台时最多积压一次，不会连续返回多个页面。
     */
    private val exitEvents = Channel<Unit>(Channel.CONFLATED)

    /** receiveAsFlow 支持每次 collect 重新接收。 */
    val exitToStudy: Flow<Unit> = exitEvents.receiveAsFlow()

    /** 请求界面返回学习页：一次性事件，[requestExit] 已保证只发一次。 */
    private fun sendExitEvent() {
        exitEvents.trySend(Unit)
    }

    /** 没有可学内容（未选词典、词典不可用或队列为空）：结束加载并返回学习页。 */
    private fun exitWithNothingToStudy() {
        _state.value = CardUiState(loading = false)
        requestExit()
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
                exitWithNothingToStudy()
            }
        }
    }

    // ------------------------------------------------------------------ 手势

    /** 右滑认识 / 上滑很熟悉；左滑撤回在 [undo]。临时复习中左右滑只切换卡片。 */
    fun onSwipe(direction: SwipeDirection) {
        if (temporaryReview) {
            when (direction) {
                SwipeDirection.RIGHT -> {
                    playSwipeSoundNonBlocking()
                    vibrate()
                    // 最后一张再右滑：没有下一张，直接结束临时复习。
                    if (controller.state.currentIndex >= controller.state.cards.lastIndex) {
                        requestExit()
                    } else {
                        navigateTemp(1)
                    }
                }
                SwipeDirection.LEFT -> {
                    playSwipeSoundNonBlocking()
                    vibrate()
                    navigateTemp(-1)
                }
                SwipeDirection.UP -> perform(StudyAction.VERY_FAMILIAR)
                SwipeDirection.DOWN -> openCurrentDetail()
            }
            return
        }
        when (direction) {
            SwipeDirection.RIGHT -> perform(StudyAction.KNOWN)
            SwipeDirection.UP -> perform(StudyAction.VERY_FAMILIAR)
            SwipeDirection.LEFT -> undo()
            SwipeDirection.DOWN -> openCurrentDetail()
        }
    }

    /** 临时复习的左右导航：只移动下标，不改写单词进度。 */
    private fun navigateTemp(delta: Int) {
        controller.moveTo(controller.state.currentIndex + delta)
        mirrorSessionState()
    }

    /** 下滑进详情：导航事件由 UI 消费（横屏已取消下滑，需求 十二.6）。 */
    private fun openCurrentDetail() {
        val current = controller.state.currentCard ?: return
        val dictionaryId = _card.value?.dictionaryId ?: _state.value.dictionaryId
        AppLog.d(TAG, "下滑查看详情 ${current.displayWord}（词典 $dictionaryId）")
        viewModelScope.launch {
            detailEvents.send(CardDetailRequest(current.displayWord, dictionaryId))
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
     * 底部喇叭按钮：使用全局发音库（当前口音 1-2-3，顺延另一口音 1-2-3）。
     */
    fun onPronounce() {
        val current = _card.value ?: return
        cancelAutoPronounce()
        viewModelScope.launch {
            try {
                playTracked {
                    if (dictationMode) {
                        playDictationAccents(current)
                    } else {
                        audioRepository.playGlobalPronunciation(
                            wordKeys = AudioAccent.globalWordCandidates(
                                current.wordKey,
                                current.pronounceWord,
                            ),
                            accent = settings.accent,
                            globalLibraryUris = preferredGlobalLibraryUris(settings.accent),
                            currentDictionaryId = current.dictionaryId ?: _state.value.dictionaryId,
                            currentWord = current.wordKey,
                            currentSoundRefs = current.soundRefs,
                        )
                    }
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
     * 音标点击发音（第 9 层）：当前学习词典对应口音的音频优先，
     * 词典内没有可用音频时回退到全局发音库（三个库按顺序尝试）。
     */
    fun onPhoneticPronounce(accent: Accent) {
        val current = _card.value ?: return
        cancelAutoPronounce()
        viewModelScope.launch {
            try {
                playTracked { playCardPronunciation(current, accent) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _pronouncing.value = false
                AppLog.w(TAG, "phonetic pronounce failed", error)
            }
        }
    }

    /**
     * 卡片发音：先当前学习词典，再全局发音库（解析后立即播放）。
     */
    private suspend fun playCardPronunciation(
        content: CardContent,
        accent: Accent = settings.accent,
    ): Long {
        val resolved = resolveCardPronunciation(content, accent) ?: return 0L
        return audioRepository.playResolved(resolved)
    }

    /**
     * 卡片发音解析（不播放）：当前学习词典优先，词典内没有可用音频时回退全局发音库。
     *
     * 用于音标点击等词典内发音场景。
     */
    private suspend fun resolveCardPronunciation(
        content: CardContent,
        accent: Accent = settings.accent,
    ): ResolvedPronunciation? {
        val dictionaryId = (content.dictionaryId ?: _state.value.dictionaryId)
            .takeIf { it.isNotEmpty() }
        audioRepository.resolvePronunciation(
            wordKey = content.wordKey,
            accent = accent,
            dictionaryId = dictionaryId,
            soundRefs = content.soundRefs,
        )?.let { return it }
        if (content.pronounceWord != content.wordKey) {
            audioRepository.resolvePronunciation(
                wordKey = content.pronounceWord,
                accent = accent,
                dictionaryId = dictionaryId,
            )?.let { return it }
        }
        val libraries = preferredGlobalLibraryUris(accent)
        audioRepository.resolveGlobalPronunciation(
            wordKeys = listOf(content.wordKey),
            accent = accent,
            globalLibraryUris = libraries,
        )?.let { return it }
        if (content.pronounceWord == content.wordKey) return null
        return audioRepository.resolveGlobalPronunciation(
            wordKeys = listOf(content.pronounceWord),
            accent = accent,
            globalLibraryUris = libraries,
        )
    }

    /** 自动发音与底部发音按钮共用：按设置口音优先，顺延到另一口音（1-2-3）。 */
    private fun preferredGlobalLibraryUris(accent: Accent): List<String> {
        val other = if (accent == Accent.BRITISH) Accent.AMERICAN else Accent.BRITISH
        return settings.globalAudioLibraries(accent) + settings.globalAudioLibraries(other)
    }

    private suspend fun resolveGlobalCardPronunciation(
        content: CardContent,
        accent: Accent = settings.accent,
    ): ResolvedPronunciation? {
        val libraries = preferredGlobalLibraryUris(accent)
        if (libraries.isEmpty()) return null
        return audioRepository.resolveGlobalPronunciation(
            wordKeys = AudioAccent.globalWordCandidates(content.wordKey, content.pronounceWord),
            accent = accent,
            globalLibraryUris = libraries,
            currentDictionaryId = content.dictionaryId ?: _state.value.dictionaryId,
            currentWord = content.wordKey,
            currentSoundRefs = content.soundRefs,
        )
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

    /** 横屏常驻详情中一本词典的内容。 */
    data class ArticleSection(
        val dictionaryId: String,
        val dictionaryName: String,
        val html: String,
        /** 该词典的 MDD/文件夹资源提供者；各词典的 WebView 独立使用。 */
        val provider: MddResourceProvider?,
    )

    /** 横屏中左栏常驻详情的加载状态（需求 十二.3；固定文案“无”“解析失败”）。 */
    sealed interface LandscapeArticle {
        data object NotFound : LandscapeArticle
        data object ParseFailed : LandscapeArticle
        data class Content(val sections: List<ArticleSection>) : LandscapeArticle
    }

    /** 横屏常驻详情缓存：词 → 各词典 section；容量有上限，长时间学习不会无限增长。 */
    private val landscapeArticleCache = object : LinkedHashMap<String, LandscapeArticle>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LandscapeArticle>?): Boolean =
            size > MAX_CACHED_ARTICLES
    }

    /**
     * 横屏中左栏完整 MDX 详情（需求 十二.3）：读取所有命中词典的词条原文。
     *
     * 与详情页同一套规则：只查解析完成的词典、并行读取、按词典 priority 顺序返回；
     * 原文按记录位置回读 MDX（索引导入不再整库保存原文）。
     * 单本词典失败不拖垮整体；无内容且全部失败时返回解析失败。
     */
    suspend fun loadArticle(word: String): LandscapeArticle = withContext(Dispatchers.IO) {
        val folded = WordKey.of(word)
        if (folded.isEmpty()) return@withContext LandscapeArticle.NotFound
        synchronized(landscapeArticleCache) {
            landscapeArticleCache[folded]
        }?.let { return@withContext it }

        val dictionaries = dictionaryRepository.getAll()
            .filter { it.parseStatus == ParseStatus.READY.name }
        val results = coroutineScope {
            dictionaries.map { dictionary ->
                async(Dispatchers.IO) {
                    try {
                        buildArticleSection(dictionary, folded) to false
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        // 单本词典解析失败不应拖垮整个详情（含 Error，如畸形 HTML 的栈溢出）。
                        AppLog.e(TAG, "横屏详情“${dictionary.name}”解析 $word 失败", error)
                        null to true
                    }
                }
            }.map { it.await() }
        }
        val sections = results.mapNotNull { it.first }
        val anyFailure = results.any { it.second }
        val article: LandscapeArticle = when {
            sections.isNotEmpty() -> LandscapeArticle.Content(sections)
            anyFailure -> LandscapeArticle.ParseFailed
            else -> LandscapeArticle.NotFound
        }
        synchronized(landscapeArticleCache) { landscapeArticleCache[folded] = article }
        article
    }

    /** 单本词典的横屏详情内容；未命中返回 null。 */
    private suspend fun buildArticleSection(
        dictionary: DictionaryEntity,
        foldedWord: String,
    ): ArticleSection? {
        val entries = dictionaryRepository
            .findExactEntriesWithContent(dictionary.id, foldedWord, SECTION_ENTRY_LIMIT)
        if (entries.isEmpty()) return null

        val parts = mutableListOf<String>()
        for (entry in entries) {
            val article = if (entry.rawHtml.isNotBlank()) {
                entry.rawHtml
            } else {
                mdxParser.readArticle(
                    Uri.parse(dictionary.mdxUri),
                    entry.articleOffset,
                    entry.articleLength,
                )
            }
            if (article.isNotBlank()) parts += article
        }
        if (parts.isEmpty()) return null
        val rawHtml = parts.joinToString("\n<hr>\n").trim()
        if (rawHtml.isEmpty()) return null

        val resourceFolderUri = container.resolveResourceFolderUri(dictionary)
        val folderFiles = container.dictionaryFolderFiles(resourceFolderUri)
        val html = enhanceDictionaryArticle(
            html = rawHtml,
            dictionaryName = dictionary.name,
            mddUris = dictionary.mddUris,
            folderFiles = folderFiles,
            preferBritishExamples = settings.accent == Accent.BRITISH,
        )
        val provider = container.createDictionaryResourceProvider(
            mddUris = dictionary.mddUris,
            resourceFolderUri = resourceFolderUri,
        )
        return ArticleSection(dictionary.id, dictionary.name, html, provider)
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
                // 英音优先、缺失回退美音；非 TTS/OALDPE 命名保持原样。
                val candidates = audioRepository.preferAccent(name, settings.accent)
                audioRepository.playFirstResource(provider, candidates)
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
        if (temporaryReview) {
            playSwipeSoundNonBlocking()
            vibrate()
            navigateTemp(-1)
            return
        }
        val ql = quickLearn ?: return
        val now = System.currentTimeMillis()
        val decision = ql.onShake(now)
        backScreen.quickLearnEnabled = ql.enabled
        playSwipeSoundNonBlocking()
        vibrate()
        launchAction {
            controller.undoLast(earlyMirror())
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
        if (restoreQuickLearnAfterSearch()) {
            scheduleQuickLearnAdvance(resetFeedback = true)
        }
    }

    /**
     * 卡片页离开组合（下划或搜索候选进入详情等）：快速学习暂停，开关状态保持不变。
     * 返回卡片页时由 [onCardScreenShown] 重新计时恢复。
     */
    fun onCardScreenHidden() {
        val ql = quickLearn ?: return
        if (exited || backScreenActive || quickLearnPausedForDetail || !ql.enabled) return
        quickLearnPausedForDetail = true
        advanceJob?.cancel()
        advanceJob = null
    }

    /**
     * 返回卡片页：恢复离开前的快速学习并重新计时（避免返回瞬间跳卡）。
     * 搜索层不跨页面保留，搜索造成的暂停也在这里一并还原。
     */
    fun onCardScreenShown() {
        if (exited) return
        val ql = quickLearn ?: return
        val searchPaused = restoreQuickLearnAfterSearch()
        val detailPaused = quickLearnPausedForDetail
        quickLearnPausedForDetail = false
        if ((searchPaused || detailPaused) && !backScreenActive && ql.enabled) {
            scheduleQuickLearnAdvance(resetFeedback = true)
        }
    }

    /** 背屏学习模式是否进行中（锁屏时摇一摇只在背屏模式下生效）。 */
    fun isBackScreenMode(): Boolean = backScreen.active.value

    /**
     * 还原搜索期间的快速学习暂停（只改开关、不启动计时）。
     *
     * @return 是否确实还原了一次暂停（开关本来就开着时返回 false，不重复计时）
     */
    private fun restoreQuickLearnAfterSearch(): Boolean {
        if (!quickLearnBeforeSearch) return false
        quickLearnBeforeSearch = false
        val ql = quickLearn ?: return false
        if (ql.enabled) return false
        ql.setEnabled(true)
        _state.value = _state.value.copy(quickLearnEnabled = true)
        return true
    }

    /** 卡片页内查词任务：新输入总是取消旧查询，保证 g → go → good 逐键即时响应。 */
    private var searchJob: Job? = null

    /**
     * 卡片页内即时查词：全部 READY 词典并行做前缀联想，
     * 结果按词典 priority 汇总、按单词去重（保留优先级最高的一本）。
     */
    fun search(query: String, onResult: (List<SearchEntry>) -> Unit) {
        searchJob?.cancel()
        val word = query.trim()
        if (word.isEmpty()) {
            onResult(emptyList())
            return
        }
        searchJob = viewModelScope.launch {
            // 轻微防抖：连续按键只查最后一次，输入依旧跟手。
            delay(SEARCH_DEBOUNCE_MS)
            val results = try {
                withContext(Dispatchers.Default) { searchUseCase.suggest(word) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w(TAG, "搜索失败: $query", error)
                emptyList()
            }
            onResult(results.take(MAX_SEARCH_SUGGESTIONS))
        }
    }

    // ------------------------------------------------------------------ 退出

    /** 已请求退出：重复的返回键/自动返回不再触发。 */
    private var exitRequested = false

    /**
     * 请求退出学习（返回键、学完返回、队列为空）。
     *
     * 先停止后续操作与反馈，等手上未落库的操作写完（有超时兜底），
     * 再保存队列位置、释放播放器，最后通知界面弹栈（需求 六.8）。
     */
    fun requestExit() {
        if (exitRequested) return
        exitRequested = true
        // 标记已退出：排队中的操作不再执行，界面的暂停/恢复逻辑也不再参与。
        exited = true
        if (temporaryReview) container.temporaryReviewHolder.clear()
        backScreen.onStudySessionActive(false)
        // 背屏循环可能正在朗读：先停掉再释放播放器，避免释放与播放并发。
        backScreenJob?.cancel()
        backScreenJob = null
        ttsSpeaker.stop()
        advanceJob?.cancel()
        autoPronounceJob?.cancel()
        cardDisplayJob?.cancel()
        prefetchJob?.cancel()
        viewModelScope.launch {
            // 等在途的学习操作落库：否则返回后 ViewModel 被清理，最后一次写入会被取消。
            withTimeoutOrNull(EXIT_DRAIN_TIMEOUT_MS) { actionMutex.withLock { } }
            persistCacheAsync()
            settleOnExit()
            audioRepository.release()
            sendExitEvent()
        }
    }

    /**
     * 退出卡片学习界面时结算跨日会话（计划 n）。
     *
     * 结算后清除活跃标记，学习页恢复时 [worlwindow.app.ui.screens.study.StudyViewModel.refresh]
     * 会在已结算的基础上生成次日计划，保证「先结算、后建计划」的顺序。
     * 幂等：同日退出时 unsettledBefore 为空；异常清理路径也可能再次调用。
     */
    private suspend fun settleOnExit() {
        val sessionDay = container.activeStudySession.sessionEpochDay ?: return
        try {
            val exitDay = TimeUtils.todayEpochDay()
            sessionManager.settleIfNeeded(exitDay)
            // 会话跨日时，会话日缓存不再适用于退出当天。
            if (exitDay > sessionDay) cache.clear()
        } finally {
            container.activeStudySession.end()
        }
    }

    /** 关闭完成提示：清除提示并返回学习页（用户点击或 7 秒自动关闭）。 */
    fun onCompletionDismissed() {
        if (_state.value.completion == null) return
        _state.value = _state.value.copy(completion = null)
        requestExit()
    }

    override fun onCleared() {
        if (temporaryReview) container.temporaryReviewHolder.clear()
        if (!exited) {
            backScreen.onStudySessionActive(false)
            // 进程被杀等非返回键退出路径：同样保存缓存并释放播放器。
            persistCacheAsync()
        }
        // 非正常退出路径（ViewModel 被清理）同样结算并解除冻结，用 appScope 避免协程取消。
        container.appScope.launch { settleOnExit() }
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
        if (temporaryReview) return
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
        // SM-2 参数：进入会话时应用一次，设置变化时在下面的观察者中实时同步。
        controller.configureSrs(settings.toSrsConfig())
        today = TimeUtils.todayEpochDay()
        // 锁定会话日：跨 00:00 仍归属该日，结算与次日计划延后到退出卡片页。
        container.activeStudySession.start(today)

        val temp = container.temporaryReviewHolder.session
        temporaryReview = temp != null
        dictationMode = temp?.dictation == true
        tempDictionaryByWord = temp?.dictionaryByWord.orEmpty()
        val dictionaryId = temp?.dictionaryByWord?.values?.firstOrNull()
            ?: settings.studyDictionaryId
        val dictionary = dictionaryId?.let { dictionaryRepository.findById(it) }
        if (!temporaryReview && dictionary == null) {
            exitWithNothingToStudy()
            return
        }

        if (temp != null) {
            // 临时复习：队列来自词表，复用“今日内容复习”的计数语义，
            // 不读写每日会话缓存；固定队列、每张卡只记第一次操作。
            val queue = temp.queue
            if (queue.isEmpty()) {
                exitWithNothingToStudy()
                return
            }
            val startIndex = temp.startIndex.coerceIn(0, queue.lastIndex)
            val session = sessionManager.todaySnapshot(today)
                ?: SessionSnapshot(dateEpochDay = today, sourceDictionaryId = dictionaryId)
            AppLog.i(
                TAG,
                "开始临时复习 队列=${queue.size} 起始=$startIndex 词典=${dictionaryId.orEmpty()} " +
                    "听写=$dictationMode",
            )
            controller.start(
                session = session,
                mode = StudyMode.CONTENT_REVIEW,
                queueWords = queue,
                currentIndex = startIndex,
                displayWords = temp.displayWords,
                allowReappearance = false,
                rateOnce = !dictationMode,
                dictationMode = dictationMode,
            )
        } else {
            val cached = cache.restore(today, dictionaryId!!)
            val session = sessionManager.todaySnapshot(today)
                ?: SessionSnapshot(
                    dateEpochDay = today,
                    sourceDictionaryId = dictionaryId,
                )
            val mode = cached?.mode ?: StudyMode.GOAL
            val queue = cached?.queueWords ?: session.goalWords
            if (queue.isEmpty()) {
                exitWithNothingToStudy()
                return
            }
            val startIndex = (cached?.currentIndex ?: 0).coerceIn(0, queue.lastIndex)

            AppLog.i(
                TAG,
                "开始学习 词典=${dictionary?.name} 队列=${queue.size} 模式=$mode " +
                    "恢复缓存=${cached != null} 起始下标=$startIndex",
            )
            val displayWords = loadDisplayWords(dictionaryId, queue)
            controller.start(
                session = session,
                mode = mode,
                queueWords = queue,
                currentIndex = startIndex,
                displayWords = displayWords,
            )
        }
        quickLearn = container.createQuickLearnController(settings, dictation = dictationMode)
        // 预热全局发音库（只解析文件夹与 MDD 列表），按统一回退顺序预热。
        viewModelScope.launch {
            val accent = settings.accent
            val libraries = if (dictationMode) {
                preferredGlobalLibraryUris(Accent.BRITISH) +
                    preferredGlobalLibraryUris(Accent.AMERICAN)
            } else {
                preferredGlobalLibraryUris(accent)
            }
            audioRepository.prewarmGlobalLibrary(
                libraryUris = libraries.distinct(),
                accent = accent,
                currentDictionaryId = _state.value.dictionaryId,
            )
        }
        // 预热滑动音效：首次滑动不再等 SoundPool 解码，音效与动画同时开始。
        if (settings.swipeSoundEnabled) {
            viewModelScope.launch {
                audioRepository.preloadSwipeSound(
                    builtInId = settings.builtInSwipeSoundId,
                    customUri = settings.swipeSoundUri,
                )
            }
        }
        // 设置可能在卡片页存活期间被修改（学习 Tab 的滑块）：实时同步手感相关项，
        // 摇一摇灵敏度与手势角度不需要退出重进卡片页。
        viewModelScope.launch {
            settingsRepository.observe().collect { latest ->
                settings = latest
                controller.configureSrs(latest.toSrsConfig())
                _state.value = _state.value.copy(
                    shakeSensitivity = latest.shakeSensitivity,
                    gestureAngleDegrees = latest.gestureAngleDegrees,
                    wordFontSizeSp = latest.wordFontSizeSp,
                )
            }
        }
        backScreen.quickLearnEnabled = false

        // 背屏学习模式（第 10 层，需求 九）：会话进行中才允许锁屏进入；由控制器状态驱动循环。
        observeBackScreen()
        backScreen.onStudySessionActive(true)

        _state.value = CardUiState(
            loading = false,
            dictionaryId = dictionaryId.orEmpty(),
            dictionaryName = dictionary?.name ?: "临时复习",
            contentOrder = settings.contentOrder,
            buttonOrder = settings.portraitButtonOrder,
            landscapeButtonOrder = settings.landscapeButtonOrder,
            wordLetterSpacingEm = settings.wordLetterSpacingEm,
            wordFontSizeSp = settings.wordFontSizeSp,
            wordColorArgb = settings.wordColorArgb,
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
        pendingActions++
        viewModelScope.launch {
            try {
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
            } finally {
                pendingActions--
            }
        }
    }

    /**
     * 内存状态更新后立即切卡的镜像回调：滑动动画不必等数据库写入。
     *
     * 只把相邻卡放到卡片位置（预览），不启动正文加载/发音/预取：
     * 这些都等落库后的正式镜像再做，避免读到尚未写入的进度。
     * 背屏模式由背屏循环自己刷新卡片，不提前镜像，避免与朗读循环互相打断。
     */
    private fun earlyMirror(): ((StudySessionState) -> Unit)? {
        if (backScreenActive) return null
        return { state ->
            mirrorSessionNumbers(state)
            state.currentCard?.let { previewCard(it, state.currentIndex) }
        }
    }

    /** 相邻卡的即时内容（缓存或单词占位）；纯内存读取，不碰加载/发音状态。 */
    private fun cardPreview(card: StudyCard, index: Int): CardContent {
        val presentationId = presentationIdFor(card, index)
        val cached = contentCache[card.wordKey]
        return cached?.copy(
            presentationId = presentationId,
            reappearance = card.reappearance,
        ) ?: CardContent(
            wordKey = card.wordKey,
            displayWord = card.displayWord,
            dictionaryId = if (temporaryReview) {
                tempDictionaryByWord[card.wordKey] ?: _state.value.dictionaryId
            } else {
                _state.value.dictionaryId
            },
            reappearance = card.reappearance,
            placeholder = true,
            presentationId = presentationId,
        )
    }

    /**
     * 拖动/松手时的同步预览（不查数据库）：
     * 右滑/上滑是下一张，左滑在可撤回时是上一张；下滑只进详情，不预览。
     */
    fun peekCard(direction: SwipeDirection): CardContent? {
        // 还有操作在推进会话时，队列下标不可靠：交给镜像路径，不做预览。
        if (pendingActions > 0) return null
        val session = controller.state
        val delta = when (direction) {
            SwipeDirection.RIGHT, SwipeDirection.UP -> 1
            SwipeDirection.LEFT -> if (temporaryReview || session.canUndo) -1 else return null
            SwipeDirection.DOWN -> return null
        }
        val index = session.currentIndex + delta
        val card = session.cards.getOrNull(index) ?: return null
        return cardPreview(card, index)
    }

    /**
     * 乐观预览：立即在卡片位置显示某张卡（内容取自缓存，未命中则先显示单词占位）。
     * 不更新 [shownPresentationId] 与 [lastShownCard]，随后的正式镜像会补齐正文与发音。
     */
    private fun previewCard(card: StudyCard, index: Int) {
        val preview = cardPreview(card, index)
        if (_card.value != preview) {
            publishCard(preview)
        }
    }

    /** 执行操作：音效先触发（异步），振动随后；都不阻塞切卡。 */
    private fun perform(action: StudyAction, fromSwipe: Boolean = true) {
        val sound = if (fromSwipe) playSwipeSoundNonBlocking() else null
        vibrate()
        launchAction {
            val operated = controller.state.currentCard?.wordKey
            controller.perform(action, System.currentTimeMillis(), earlyMirror())
            // 立刻同步缓存卡的记忆数据：重现卡不再显示操作前的熟悉度/间隔。
            operated?.let { refreshCachedMemory(it) }
            logSessionPosition(action.name)
            afterOperation(soundDuration(sound))
        }
    }

    /** 左滑/摇一摇撤回：同样触发音效与振动（音效异步，不阻塞切卡）。 */
    private fun undo() {
        val sound = playSwipeSoundNonBlocking()
        vibrate()
        launchAction {
            AppLog.d(TAG, "撤回 当前=${controller.state.currentCard?.wordKey}")
            // 先回滚数据库，再刷新缓存并镜像：撤回是低频操作，
            // 避免“先显示旧缓存、再纠正”导致徽标/熟悉度闪回或停留在旧值。
            controller.undoLast()
            controller.state.currentCard?.wordKey?.let { refreshCachedMemory(it) }
            logSessionPosition("UNDO")
            afterOperation(soundDuration(sound))
        }
    }

    /**
     * 把某个单词最新的记忆数据回写到卡片内容缓存（不存在则跳过）。
     *
     * 撤回可能把单词恢复成“从未学过”（进度行被删除），此时必须把缓存
     * 重置为初始值，否则卡片会继续显示操作后的熟悉度/间隔/难词徽标。
     */
    private suspend fun refreshCachedMemory(wordKey: String) {
        val cached = contentCache[wordKey] ?: return
        val progress = progressRepository.findProgress(wordKey)
        val refreshed = cached.copy(
            familiarity = progress?.familiarity ?: 0,
            intervalDays = progress?.intervalDays ?: 0,
            errorCount = progress?.errorCount ?: 0,
        )
        contentCache[wordKey] = refreshed
        val shown = _card.value
        if (shown != null && shown.wordKey == wordKey) {
            publishCard(
                refreshed.copy(
                    presentationId = shown.presentationId,
                    reappearance = shown.reappearance,
                ),
            )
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
            _state.value = _state.value.copy(quickLearnEnabled = false)
            sessionManager.markCelebrated(today)
        }
        if (controller.state.exhausted) {
            // 队列学完：收尾快速学习，再按模式给出完成提示或直接返回。
            finishQuickLearn()
            onQueueFinished()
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

    /**
     * 队列学完：按模式给出完成提示（弹窗关闭后返回学习页）。
     *
     * 背屏模式下界面在锁屏之后、弹窗无法显示：不提示，等背屏循环收尾后直接返回学习页。
     */
    private fun onQueueFinished() {
        if (temporaryReview) {
            requestExit()
            return
        }
        if (backScreenActive) {
            // 背屏在锁屏后，提示无法显示：直接走退出流程，解锁时已回到学习页。
            requestExit()
            return
        }
        val kind = when {
            controller.state.goalJustCompleted -> StudyCompletionKind.GOAL
            controller.state.mode == StudyMode.CONTENT_REVIEW -> StudyCompletionKind.REVIEW
            controller.state.mode == StudyMode.EXTRA -> StudyCompletionKind.EXTRA
            else -> return
        }
        val wordCount = if (kind == StudyCompletionKind.EXTRA) {
            // 实际学过的不同单词数（重现卡不重复计数）。
            controller.state.cards.mapTo(HashSet()) { it.wordKey }.size
        } else {
            0
        }
        _state.value = _state.value.copy(completion = StudyCompletion(kind, wordCount))
    }

    /** 把 engine 会话状态镜像到 UI 状态流；切卡立即展示，内容/发音后台异步处理。 */
    private fun mirrorSessionState() {
        val sessionState = controller.state
        mirrorSessionNumbers(sessionState)
        showCard(sessionState.currentCard, sessionState.currentIndex)
    }

    /**
     * 当前卡内容的唯一写入口：展示序号只增不减。
     *
     * 预览、正式镜像、占位卡补全、撤回、背屏循环都是异步任务，任何一次过期写入
     * 都会让旧卡重新出现在界面上（慢放视频里能看到旧卡闪回一帧）。序号更旧的
     * 写入一律丢弃并记日志，日志里能直接看到是谁试图写回旧卡。
     */
    private fun publishCard(content: CardContent?) {
        val current = _card.value
        if (content != null && current != null && content.presentationId < current.presentationId) {
            AppLog.w(
                TAG,
                "丢弃过期卡片 #${content.presentationId} ${content.wordKey} " +
                    "当前=#${current.presentationId} ${current.wordKey}",
            )
            return
        }
        _card.value = content
    }

    /**
     * 立即切换显示的卡片：
     * - 有缓存直接展示；无缓存先展示占位卡（单词即刻可见），完整词条后台解析后回填；
     * - 同时取消上一张卡尚未开始播放的发音任务（已开始播放的音频不打断，新卡发音等其播完再开始）；
     * - 预取后续卡片正文，减少首次切新词卡顿。
     */
    private fun showCard(card: StudyCard?, index: Int) {
        if (card == null) {
            cardDisplayGeneration += 1
            cardDisplayJob?.cancel()
            cancelAutoPronounce()
            lastAutoPronounceDurationMs = 0L
            shownPresentationId = 0L
            publishCard(null)
            return
        }
        val presentationId = presentationIdFor(card, index)
        // 同一张卡的重复镜像（先切卡、落库完成后各镜像一次）：不重启动画与内容加载。
        if (presentationId == shownPresentationId) {
            val current = _card.value
            if (current != null) {
                if (current.reappearance != card.reappearance) {
                    publishCard(current.copy(reappearance = card.reappearance))
                }
                if (!current.placeholder || cardDisplayJob?.isActive == true) {
                    return
                }
            }
        }
        shownPresentationId = presentationId

        val displayGeneration = ++cardDisplayGeneration
        cardDisplayJob?.cancel()
        cancelAutoPronounce()
        lastAutoPronounceDurationMs = 0L
        val shownKey = card.wordKey to card.reappearance
        val isNewCard = shownKey != lastShownCard
        lastShownCard = shownKey
        val cached = if (contentCache.containsKey(card.wordKey)) contentCache[card.wordKey] else null
        publishCard(
            cached?.copy(
                presentationId = presentationId,
                reappearance = card.reappearance,
            ) ?: CardContent(
                wordKey = card.wordKey,
                displayWord = card.displayWord,
                dictionaryId = if (temporaryReview) {
                    tempDictionaryByWord[card.wordKey] ?: _state.value.dictionaryId
                } else {
                    _state.value.dictionaryId
                },
                reappearance = card.reappearance,
                placeholder = true,
                presentationId = presentationId,
            ),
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
            publishCard(
                content.copy(
                    presentationId = presentationId,
                    reappearance = card.reappearance,
                ),
            )
            if (isNewCard && !backScreenActive && settings.autoPronounceEnabled) {
                startAutoPronounce(content, displayGeneration)
            }
            schedulePrefetch()
        }
    }

    /**
     * 当前卡片的展示序号：只有真正换卡才自增。
     *
     * 队列位置是关键：同一单词的多张连续重现卡 wordKey/reappearance 相同，
     * 但 index 不同，必须视为换卡；占位卡补全内容、同一张卡被重复镜像时 index 不变，
     * 序号保持不变，滑动容器据此复位位移。
     */
    private fun presentationIdFor(card: StudyCard, index: Int): Long {
        val key = PresentationKey(index, card.wordKey, card.reappearance)
        if (key != lastPresentationKey) {
            lastPresentationKey = key
            presentationCounter += 1
        }
        return presentationCounter
    }

    /** 换卡判定键：队列位置 + 单词 + 是否重现。 */
    private data class PresentationKey(
        val index: Int,
        val wordKey: String,
        val reappearance: Boolean,
    )

    /** 取消尚未开始播放的自动发音任务；已开始播放的音频由 MddAudioPlayer 自然播完。 */
    private fun cancelAutoPronounce() {
        autoPronounceGeneration++
        autoPronounceJob?.cancel()
        autoPronounceJob = null
    }

    /**
     * 异步自动发音：
     * 1. 发音解析与等待并行：切卡动画/上一段发音期间就把音频找好；
     * 2. 若上一段已开始的发音还在播放，等它自然结束（不打断）；
     * 3. 期间若再次切卡则本任务被取消，未播放的音频流一并释放；
     * 4. 轮到自己时播放已解析的发音。
     */
    private fun startAutoPronounce(content: CardContent, displayGeneration: Int) {
        if (exited || backScreenActive || !settings.autoPronounceEnabled) return
        cancelAutoPronounce()
        val jobGeneration = autoPronounceGeneration
        autoPronounceJob = viewModelScope.launch {
            // 超时只限制解析阶段，避免首次 SAF 扫描把已找到的音频掐断；
            // 解析结果同时留在局部变量里：取消时（未播放）在 finally 中释放音频流。
            var resolved: ResolvedPronunciation? = null
            val prepared = async {
                withTimeoutOrNull(AUTO_PRONOUNCE_TIMEOUT_MS) {
                    if (dictationMode) null
                    else resolveGlobalCardPronunciation(content).also { resolved = it }
                }
            }
            try {
                audioRepository.awaitPlaybackFinished()
                // 滑动音效先响完，再开始单词发音：两套音频引擎不并发。
                audioRepository.awaitSwipeSoundFinished()
                if (exited || displayGeneration != cardDisplayGeneration ||
                    jobGeneration != autoPronounceGeneration
                ) {
                    return@launch
                }
                val duration = playTracked {
                    if (dictationMode) {
                        playDictationAccents(content)
                    } else {
                        val hit = prepared.await() ?: return@playTracked 0L
                        resolved = null // 音频流已交给播放器，不再由本任务关闭
                        audioRepository.playResolved(hit)
                    }
                }
                lastAutoPronounceDurationMs = duration
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _pronouncing.value = false
                AppLog.w(TAG, "auto pronounce failed", error)
            } finally {
                // 换卡/退出：停掉还在进行的查找，并释放已解析但未播放的音频流。
                prepared.cancel()
                resolved?.close()
            }
        }
    }

    /**
     * 后台预取当前卡之后若干张卡的正文，避免首次切到新词时现场解析 MDX 造成卡顿。
     *
     * 只替换队列、不取消正在进行的读取：快速连续滑动时旧任务做完手头这张后，
     * 立即接着做最新队列，而不是每次换卡都从头再来、永远预取不到。
     */
    private fun schedulePrefetch() {
        if (exited) return
        val state = controller.state
        if (state.exhausted) return
        val targets = state.cards
            .drop(state.currentIndex + 1)
            .distinctBy { it.wordKey }
            .filterNot { contentCache.containsKey(it.wordKey) }
            .take(PREFETCH_CARD_COUNT)
        prefetchQueue.clear()
        prefetchQueue.addAll(targets)
        if (prefetchJob?.isActive == true) return
        prefetchJob = viewModelScope.launch {
            while (true) {
                val target = prefetchQueue.removeFirstOrNull() ?: break
                if (exited) break
                if (contentCache.containsKey(target.wordKey)) continue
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
                val dictionaryId = if (temporaryReview) {
                    tempDictionaryByWord[card.wordKey] ?: _state.value.dictionaryId
                } else {
                    _state.value.dictionaryId
                }
                // 含正文：索引导入的词条在此首次回读 MDX 并解析，之后直接读库。
                // 取全部候选（默认上限）：同一词头可能既有普通词条又有纯跳转词条，
                // 只取第一条会永远读不到有内容/有发音的那个（见 pickCardEntry）。
                val entry = pickCardEntry(
                    dictionaryRepository.findExactEntriesWithContent(
                        dictionaryId,
                        card.wordKey,
                        CARD_ENTRY_CANDIDATES,
                    ),
                    card.wordKey,
                )
                val progress = progressRepository.findProgress(card.wordKey)
                // 卡片只列出中文意思；旧版本导入的数据在此同样过滤纯英文释义行。
                val definitions = DefinitionFilter.chineseOnly(
                    entry?.let { parseJsonArray(it.definitionsJson) }.orEmpty(),
                )
                val examples = entry?.let { parseJsonArray(it.examplesJson) }.orEmpty()
                // 跳转卡的正文属于目标词：优先显示卡片词自己的音标（runon 区块内）。
                val ownPhonetic = entry?.let {
                    phoneticsOfWord(it.phoneticsByWordJson, card.wordKey)
                }
                CardContent(
                    wordKey = card.wordKey,
                    displayWord = entry?.word ?: card.displayWord,
                    dictionaryId = entry?.dictionaryId ?: dictionaryId,
                    familiarity = progress?.familiarity ?: 0,
                    intervalDays = progress?.intervalDays ?: 0,
                    errorCount = progress?.errorCount ?: 0,
                    phoneticUk = if (ownPhonetic != null) ownPhonetic.first else entry?.phoneticUk,
                    phoneticUs = if (ownPhonetic != null) ownPhonetic.second else entry?.phoneticUs,
                    definitions = definitions.take(AppConstants.MAX_DEFINITION_LINES_ON_CARD),
                    hasMoreDefinitions = definitions.size > AppConstants.MAX_DEFINITION_LINES_ON_CARD,
                    // 优先纯英文例句（词典常把英文例句与其中文翻译放在同一块），没有再退回第一条。
                    example = examples.firstOrNull {
                        it.isNotBlank() && !DefinitionFilter.containsChinese(it)
                    } ?: examples.firstOrNull { it.isNotBlank() },
                    reappearance = card.reappearance,
                    soundRefs = entry?.let { soundRefsOf(it, card.wordKey) } ?: emptyList(),
                    pronounceWord = entry?.redirectTarget?.takeIf { it.isNotBlank() }
                        ?: card.wordKey,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // 词条解析/读取异常时降级只显示单词，保证能继续切卡而不是卡住/闪退。
                AppLog.w(TAG, "load card content failed: ${card.wordKey}", error)
                CardContent(
                    wordKey = card.wordKey,
                    displayWord = card.displayWord,
                    dictionaryId = tempDictionaryByWord[card.wordKey] ?: _state.value.dictionaryId,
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

    /**
     * 同一词头的多条候选词条中选最适合卡片的一条（见 [selectCardEntryIndex]）。
     *
     * 典型场景：同一词头既有不带音频的语法长文，又有带 uk/us 发音的单词释义。
     * 只取第一条会拿到没有发音的那条，自动发音便回退到全局发音库。
     */
    private fun pickCardEntry(candidates: List<EntryEntity>, cardWord: String): EntryEntity? {
        if (candidates.size <= 1) return candidates.firstOrNull()
        val index = selectCardEntryIndex(
            candidates.map { candidate ->
                CardEntrySignals(
                    ownSoundRefs = soundRefsOfWord(candidate.soundRefsByWordJson, cardWord).size,
                    soundRefs = parseJsonArray(candidate.soundRefsJson).size,
                    ownPhonetic = phoneticsOfWord(candidate.phoneticsByWordJson, cardWord) != null,
                    phonetic = candidate.phoneticUk != null || candidate.phoneticUs != null,
                    definitions = parseJsonArray(candidate.definitionsJson).size,
                    redirect = !candidate.redirectTarget.isNullOrBlank(),
                )
            },
        )
        return candidates.getOrNull(index) ?: candidates.first()
    }

    /**
     * sound:// 引用：优先按需解析时保存的列表；旧版本数据未保存时从原文即时提取。
     *
     * 卡片词自己的音频（跳转别名或派生词，词条 HTML 中按 title 归属）排在最前，
     * 避免读到同一词条里主词的音频。
     */
    private fun soundRefsOf(entry: EntryEntity, cardWord: String): List<String> {
        val all = parseJsonArray(entry.soundRefsJson).takeIf { it.isNotEmpty() }
            ?: entry.rawHtml.takeIf { it.isNotBlank() }?.let(MdxArticleParser::soundRefs)
            ?: return emptyList()
        val own = soundRefsOfWord(entry.soundRefsByWordJson, cardWord)
        return if (own.isEmpty()) all else own + all.filterNot { it in own }
    }

    /** soundRefsByWordJson 中某个单词的音频引用；缺失或格式异常返回空列表。 */
    private fun soundRefsOfWord(json: String, word: String): List<String> = runCatching {
        val refs = JSONObject(json).optJSONArray(WordKey.of(word)) ?: return emptyList()
        buildList {
            for (index in 0 until refs.length()) {
                refs.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }.getOrDefault(emptyList())

    /** phoneticsByWordJson 中某个单词的音标（英, 美）；缺失或格式异常返回 null。 */
    private fun phoneticsOfWord(json: String, word: String): Pair<String?, String?>? =
        runCatching {
            val phonetic = JSONObject(json).optJSONObject(WordKey.of(word)) ?: return null
            val uk = phonetic.optString("uk").takeIf { it.isNotBlank() }
            val us = phonetic.optString("us").takeIf { it.isNotBlank() }
            if (uk == null && us == null) null else uk to us
        }.getOrNull()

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
                publishCard(
                    content?.copy(
                        presentationId = presentationIdFor(card, sessionState.currentIndex),
                    ),
                )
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

                delay(
                    (if (dictationMode) {
                        settings.dictationQuickLearnIntervalMs
                    } else {
                        settings.quickLearnIntervalMs
                    }).toLong(),
                )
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

    /** 按设置的顺序朗读当前卡：听写模式只读英文单词；普通模式英文 MDD + 中文 TTS。 */
    private suspend fun speakBackScreenCard(content: CardContent) {
        if (dictationMode) {
            speakDictationCard(content)
            return
        }
        val english: suspend () -> Unit = {
            val durationMs = playTracked { playCardPronunciation(content) }
            // 无英文音频时静音（durationMs = 0）。
            if (durationMs > 0L) delay(durationMs)
        }
        val chinese: suspend () -> Unit = {
            val text = firstChineseSpeech(content)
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

    /** 听写背屏朗读：不读中文释义，只朗读英文单词。 */
    private suspend fun speakDictationCard(content: CardContent) {
        playTracked { playDictationAccents(content) }
    }

    /**
     * 听写英文读音（普通自动发音与背屏共用）：
     * 单选口音沿用完整顺延（当前口音 1-2-3 → 另一口音 1-2-3）；
     * 英美式/美英式分别沿本口音 1-2-3 顺延取一次音频，无间隔连播，缺一档只发一次音。
     */
    private suspend fun playDictationAccents(content: CardContent): Long {
        val wordKeys = AudioAccent.globalWordCandidates(content.wordKey, content.pronounceWord)
        suspend fun play(accent: Accent, libraries: List<String>): Long {
            if (libraries.isEmpty()) return 0L
            return audioRepository.playGlobalPronunciation(
                wordKeys = wordKeys,
                accent = accent,
                globalLibraryUris = libraries,
                currentDictionaryId = content.dictionaryId ?: _state.value.dictionaryId,
                currentWord = content.wordKey,
                currentSoundRefs = content.soundRefs,
            )
        }
        val (first, second) = when (settings.dictationAccent) {
            DictationAccent.BRITISH -> Accent.BRITISH to null
            DictationAccent.AMERICAN -> Accent.AMERICAN to null
            DictationAccent.BRITISH_THEN_AMERICAN -> Accent.BRITISH to Accent.AMERICAN
            DictationAccent.AMERICAN_THEN_BRITISH -> Accent.AMERICAN to Accent.BRITISH
        }
        val firstDuration = play(
            first,
            if (second == null) preferredGlobalLibraryUris(first)
            else settings.globalAudioLibraries(first),
        )
        if (second == null || firstDuration <= 0L) return firstDuration
        // MddAudioPlayer.play 只等起播，下一次 play 会打断前一段；
        // 双口音须等前一口音自然播完再立即接播，不额外留间隔。
        audioRepository.awaitPlaybackFinished()
        return firstDuration + play(second, settings.globalAudioLibraries(second))
    }

    /** 背屏中文朗读文本：所有释义行中第一个括号外的连续中文串。 */
    private fun firstChineseSpeech(content: CardContent): String? =
        content.definitions.asSequence()
            .map { definition -> HTML_TAG_REGEX.replace(definition, "") }
            .mapNotNull(::firstChineseRun)
            .firstOrNull()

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

    /** 只刷新顶部进度、可撤回与完成状态，不触发自动发音。 */
    private fun mirrorSessionNumbers(sessionState: StudySessionState = controller.state) {
        val dictionaryId = if (temporaryReview) {
            sessionState.currentCard?.let { tempDictionaryByWord[it.wordKey] }
                ?: _state.value.dictionaryId
        } else {
            _state.value.dictionaryId
        }
        _state.value = _state.value.copy(
            dictionaryId = dictionaryId,
            // 顶部搜索框即进度条：已完成卡片数 / 今日卡片总数。
            // b 随重现卡增减动态变化，每滑一张卡 a 都会前进。
            a = sessionState.currentIndex,
            b = sessionState.cards.size,
            queueFinished = sessionState.exhausted,
            canUndo = sessionState.canUndo,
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
    private fun playSwipeSoundNonBlocking(): Deferred<Long>? {
        if (!settings.swipeSoundEnabled) return null
        return viewModelScope.async {
            try {
                playSwipeSoundSafe()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w(TAG, "swipe sound failed", error)
                0L
            }
        }
    }

    /** 已完成的音效时长；未完成时按 0 计（读它只为计时，绝不阻塞切卡）。 */
    private suspend fun soundDuration(sound: Deferred<Long>?): Long {
        if (sound == null || !sound.isCompleted) return 0L
        return runCatching { sound.await() }.getOrDefault(0L)
    }

    /** 操作振动：开关默认开（需求 五.9、一.11）。 */
    private fun vibrate() {
        if (settings.vibrationEnabled) {
            vibrationFeedback.vibrate()
        }
    }

    // ------------------------------------------------------------ 快速学习调度

    /**
     * 安排下一次自动推进（需求 八.5）：当前卡反馈（动画 + 音效 + 自动发音，
     * 第 9 层接入真实时长）结束后，再等待设置间隔。
     *
     * 卡片页已离开（详情页）时不再安排：正在进行的一次推进落库后也会走到这里，
     * 不拦的话会重新拉起计时循环，导致详情页期间继续自动切卡。
     */
    private fun scheduleQuickLearnAdvance(
        resetFeedback: Boolean,
        soundDurationMs: Long = 0L,
        pronunciationDurationMs: Long = 0L,
    ) {
        val ql = quickLearn ?: return
        if (exited || !ql.enabled || quickLearnPausedForDetail || controller.state.exhausted) return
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

    /** 按住屏幕松开 / 摇一摇暂停结束：不重置反馈时长，仅重启计时循环。 */
    private fun restartQuickLearnTicker() = scheduleQuickLearnAdvance(resetFeedback = false)

    /** 队列学完：关闭快速学习（没有可推进的卡），背屏模式同步退出。 */
    private fun finishQuickLearn() {
        val ql = quickLearn ?: return
        if (!ql.enabled) return
        ql.setEnabled(false)
        backScreen.quickLearnEnabled = false
        _state.value = _state.value.copy(quickLearnEnabled = false)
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
            val sound = playSwipeSoundNonBlocking()
            vibrate()
            actionMutex.withLock {
                if (exited) return@withLock
                try {
                    controller.performQuickLearn(System.currentTimeMillis(), earlyMirror())
                    afterOperation(soundDuration(sound))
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

        /** 单卡自动发音解析最长等待时间：覆盖首次 SAF 扫描，又不让异常拖住切卡。 */
        const val AUTO_PRONOUNCE_TIMEOUT_MS = 3000L
        /** 后台预取的后续卡片数量。 */
        const val PREFETCH_CARD_COUNT = 3
        /** 右滑/切换动画时长，作为快速学习推进计时的反馈时长。 */
        const val QUICK_LEARN_FEEDBACK_MS = 380L

        /** 背屏模式摇一摇暂停窗口的轮询间隔。 */
        const val SHAKE_PAUSE_POLL_MS = 200L

        /** 退出前等待在途操作落库的最长时间：正常只需几毫秒。 */
        const val EXIT_DRAIN_TIMEOUT_MS = 500L

        /** 词条内容缓存上限（张）。 */
        const val MAX_CACHED_CARDS = 64

        /** 横屏详情缓存上限（词）。 */
        const val MAX_CACHED_ARTICLES = 8

        /** 单本词典最多拼接的词条记录数（与详情页一致）。 */
        const val SECTION_ENTRY_LIMIT = 5

        /**
         * 学习卡精确取词时最多解析的候选词条数。
         * 同一词头可能同时有普通词条和纯跳转词条，只取 1 条会永远读不到有内容的那个。
         */
        const val CARD_ENTRY_CANDIDATES = 7

        /** 卡片页即时查词最多展示的候选项。 */
        const val MAX_SEARCH_SUGGESTIONS = 50

        /** 卡片页即时查词防抖：连续按键只查最后一次。 */
        const val SEARCH_DEBOUNCE_MS = 120L

        /** 释义中的 HTML 标签（背屏 TTS 朗读前去除）。 */
        val HTML_TAG_REGEX = Regex("<[^>]+>")
    }
}
