package worlwindow.app.ui.screens.detail

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import worlwindow.app.R
import worlwindow.app.WorlWindowApplication
import worlwindow.app.engine.StudyAction
import worlwindow.app.util.AppLog
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.ArticleTitleBar
import worlwindow.app.ui.components.TitleBarDictionary
import worlwindow.app.ui.screens.card.CardGestureClassifier
import worlwindow.app.ui.screens.card.SwipeDirection
import worlwindow.app.ui.web.DEFAULT_MAX_WARM
import worlwindow.app.ui.web.DictionaryPrefetchStats
import worlwindow.app.ui.web.WarmArticleHost
import worlwindow.app.ui.web.WarmArticleSection
import worlwindow.app.ui.web.rememberTrimTick
import worlwindow.app.util.MemoryProbe

/**
 * 单词详情页（需求 十一、十六.16）。
 *
 * 顶部固定 Title 栏（返回按钮 + 当前词典名 + 命中词典切换条）：该区域由应用独占，
 * 正文 WebView 永远不绘制到这里，也不随正文滚动。
 * 正文 WebView 只渲染本地 MDX 内容并从 MDD 读取图片/音频（断网，允许词典自带 JS）。
 *
 * 滑动手势按入口区分（需求 七.5）：
 * - 从学习卡片下滑进入（origin = study）：左右滑仍生效（右滑认识、左滑撤回），
 *   上下滑不生效；
 * - 从查词进入（缺省）：上下左右都不生效。
 */
@Composable
fun DetailScreen(
    word: String,
    dictionaryId: String?,
    origin: String = worlwindow.app.ui.navigation.Routes.ORIGIN_NONE,
    onBack: () -> Unit,
    /** 词条内 entry:// 链接：打开目标单词（由导航层决定是替换还是压栈）。 */
    onOpenWord: (String) -> Unit = {},
    viewModel: DetailViewModel = viewModel(
        key = "detail:$word:${dictionaryId.orEmpty()}",
        factory = DetailViewModel.factory(word, dictionaryId),
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val content = state as? DetailUiState.Content
    val selectedSection = content?.sections
        ?.firstOrNull { it.dictionaryId == content.selectedDictionaryId }

    // 从学习卡进入的详情：左右滑生效（经第 6 层会话控制器，只调用不改规则）。
    val studyGestures = origin == worlwindow.app.ui.navigation.Routes.ORIGIN_STUDY
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appContainer = remember(context) {
        (context.applicationContext as? WorlWindowApplication)?.container
    }
    // WebView 预热池在系统内存紧张时收缩（见 WorlWindowApplication.onTrimMemory）。
    val trimTick = rememberTrimTick(appContainer?.memoryPressure)

    // 查词会话很短：只在详情打开期间采样，退出时汇总一行峰值，
    // 用来判断“并发预热 6 本”是否真的需要收缩。学习页不采样，避免长期占用。
    val memoryProbe = remember(context) { MemoryProbe(context) }
    DisposableEffect(memoryProbe) {
        memoryProbe.start()
        onDispose {
            val prefetchPeak = DictionaryPrefetchStats.peak()
            DictionaryPrefetchStats.resetPeak()
            memoryProbe.stopAndLog(
                "查词详情",
                "预热上限=$DEFAULT_MAX_WARM, 预取并发峰值=$prefetchPeak",
            )
        }
    }
    val gestureModifier = if (studyGestures) {
        Modifier.swipeFromStudyGesture(
            onSwipeLeft = {
                scope.launch {
                    try {
                        val container = (context.applicationContext as? WorlWindowApplication)?.container
                            ?: return@launch
                        container.studySessionController.undoLast()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        AppLog.e("DetailScreen", "左滑撤回失败", error)
                    }
                }
            },
            onSwipeRight = {
                scope.launch {
                    try {
                        val container = (context.applicationContext as? WorlWindowApplication)?.container
                            ?: return@launch
                        container.studySessionController
                            .perform(StudyAction.KNOWN, System.currentTimeMillis())
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        AppLog.e("DetailScreen", "右滑标记认识失败", error)
                    }
                }
            },
        )
    } else {
        Modifier
    }

    // 回调必须稳定：每个预热 WebView 都持有自己的词典 id，切换选中不重建。
    val onPlaySound: (String, String) -> Unit = remember(viewModel) {
        { url: String, dictionaryId: String ->
            scope.launch {
                try {
                    viewModel.playSound(url, dictionaryId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLog.e("DetailScreen", "播放词条发音失败 $url", error)
                }
            }
            Unit
        }
    }

    // 词典切换回调保持稳定：Title 栏不随正文状态变化而重建。
    val selectDictionary = remember(viewModel) { viewModel::select }
    // 预热队列按优先级回调：只为真正开始加载的词典预取资源。
    val prefetchSection = remember(viewModel) { viewModel::prefetch }

    // 诊断：Title 栏数据变化时记录一次（复现问题时对照日志用）。
    LaunchedEffect(content?.sections?.size, content?.selectedDictionaryId) {
        AppLog.v(
            "DetailScreen",
            "TitleBar 数据 sections=${content?.sections?.size ?: 0} " +
                "selected=${content?.selectedDictionaryId} " +
                "title=${selectedSection?.dictionaryName ?: word}",
        )
    }
    // 诊断：栏尺寸只在变化时记录，避免 onGloballyPositioned 每次布局都刷日志。
    val lastTitleBarSize = remember { intArrayOf(-1, -1) }

    Column(modifier = Modifier.fillMaxSize().then(gestureModifier)) {
        // 固定 Title 栏：由应用独占，正文 WebView 永远不绘制到这里，也不随正文滚动。
        // 词典切换条按当前单词实际命中的词典动态生成（DetailViewModel 只返回命中的词典）。
        ArticleTitleBar(
            title = selectedSection?.dictionaryName ?: word,
            dictionaries = content?.sections
                ?.map { TitleBarDictionary(it.dictionaryId, it.dictionaryName) }
                .orEmpty(),
            selectedDictionaryId = content?.selectedDictionaryId,
            onSelectDictionary = selectDictionary,
            modifier = Modifier.onGloballyPositioned { coordinates ->
                val size = coordinates.size
                if (size.width != lastTitleBarSize[0] || size.height != lastTitleBarSize[1]) {
                    lastTitleBarSize[0] = size.width
                    lastTitleBarSize[1] = size.height
                    AppLog.v(
                        "DetailScreen",
                        "TitleBar 布局 ${size.width}x${size.height}px " +
                            "pos=${coordinates.positionInWindow()}",
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        AppIcons.Back,
                        contentDescription = stringResource(R.string.back),
                    )
                }
            },
        )

        // 正文区独立裁剪：即使 WebView 的绘制层位置异常，也不可能覆盖到 Title 栏。
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
        ) {
            when (val current = state) {
                DetailUiState.Loading -> CenteredBox(Modifier.fillMaxSize()) {
                    CircularProgressIndicator()
                }
                DetailUiState.NotFound -> CenteredBox(Modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(R.string.search_no_result),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                DetailUiState.ParseFailed -> CenteredBox(Modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(R.string.search_parse_failed),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                is DetailUiState.Content -> WarmArticleHost(
                    sections = current.sections.map { section ->
                        WarmArticleSection(
                            dictionaryId = section.dictionaryId,
                            html = section.html,
                            provider = viewModel.mddProvider(section.dictionaryId),
                            dictionaryName = section.dictionaryName,
                        )
                    },
                    selectedDictionaryId = current.selectedDictionaryId,
                    maxWarm = DEFAULT_MAX_WARM,
                    trimTick = trimTick,
                    onPlaySound = onPlaySound,
                    onOpenWord = onOpenWord,
                    onSectionWarm = prefetchSection,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * 学习卡来源详情的左右滑手势（上下滑不生效，需求 七.5）。
 *
 * 只识别水平方向拖动：使用 [detectHorizontalDragGestures]，它要等水平方向超过
 * touch slop 才消费事件，垂直滑动不会被拦截，可正常交给 WebView 上下滚动。
 */
private fun Modifier.swipeFromStudyGesture(
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
): Modifier = this.pointerInput(onSwipeLeft, onSwipeRight) {
    var dragX = 0f
    detectHorizontalDragGestures(
        onDragStart = { dragX = 0f },
        onHorizontalDrag = { change, amount ->
            change.consume()
            dragX += amount
        },
        onDragCancel = { dragX = 0f },
        onDragEnd = {
            val direction = CardGestureClassifier.classify(
                totalDrag = Offset(dragX, 0f),
                angleDegrees = 36,
                minDistancePx = size.width.toFloat() * 0.3f,
            )
            when (direction) {
                SwipeDirection.LEFT -> onSwipeLeft()
                SwipeDirection.RIGHT -> onSwipeRight()
                else -> Unit // 上下滑与无效拖动不处理
            }
            dragX = 0f
        },
    )
}

@Composable
private fun CenteredBox(
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
