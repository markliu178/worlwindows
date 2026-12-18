package worlwindow.app.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import worlwindow.app.R
import worlwindow.app.WorlWindowApplication
import worlwindow.app.engine.StudyAction
import worlwindow.app.util.AppLog
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.screens.card.CardGestureClassifier
import worlwindow.app.ui.screens.card.SwipeDirection
import worlwindow.app.ui.web.ArticleWebView

/**
 * 单词详情页（需求 十一、十六.16）。
 *
 * 顶部返回按钮 + 当前词典名；正文 WebView 禁 JavaScript、禁网络，
 * 只渲染本地 MDX 内容并从 MDD 读取图片/音频。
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

    // 回调必须稳定：ArticleWebView 用它作为 key，重建 WebView 会导致页面闪动。
    val onPlaySound = remember(viewModel, selectedSection?.dictionaryId) {
        val soundDictionaryId = selectedSection?.dictionaryId
        { url: String ->
            if (soundDictionaryId != null) {
                scope.launch {
                    try {
                        viewModel.playSound(url, soundDictionaryId)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        AppLog.e("DetailScreen", "播放词条发音失败 $url", error)
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().then(gestureModifier)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    AppIcons.Back,
                    contentDescription = stringResource(R.string.back),
                )
            }
            Text(
                text = selectedSection?.dictionaryName ?: word,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            )
        }

        when (val current = state) {
            DetailUiState.Loading -> CenteredBox(Modifier.weight(1f)) {
                CircularProgressIndicator()
            }
            DetailUiState.NotFound -> CenteredBox(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.search_no_result),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            DetailUiState.ParseFailed -> CenteredBox(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.search_parse_failed),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            is DetailUiState.Content -> {
                if (current.sections.size > 1) {
                    DictionarySelector(
                        sections = current.sections,
                        selectedDictionaryId = current.selectedDictionaryId,
                        onSelect = viewModel::select,
                    )
                }
                val section = current.sections.firstOrNull {
                    it.dictionaryId == current.selectedDictionaryId
                } ?: current.sections.first()
                ArticleWebView(
                    html = section.html,
                    provider = viewModel.mddProvider(section.dictionaryId),
                    onPlaySound = onPlaySound,
                    onOpenWord = onOpenWord,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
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

/** 多词典命中时的词典切换条；默认选中 priority 最高的一本。 */
@Composable
private fun DictionarySelector(
    sections: List<DetailSection>,
    selectedDictionaryId: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        sections.forEach { section ->
            val selected = section.dictionaryId == selectedDictionaryId
            Text(
                text = section.dictionaryName,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (selected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        },
                    )
                    .clickable { onSelect(section.dictionaryId) }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }
}
