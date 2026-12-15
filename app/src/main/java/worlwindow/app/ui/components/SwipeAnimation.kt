package worlwindow.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import worlwindow.app.ui.screens.card.CardContent
import worlwindow.app.ui.screens.card.CardGestureClassifier
import worlwindow.app.ui.screens.card.SwipeDirection

/** 卡片切换与滑出动画时长（需求 十四.5、十六.20）。 */
private const val EXIT_ANIMATION_MS = 170
private const val ENTER_ANIMATION_MS = 210

/**
 * 可滑动的学习卡片容器（第 7 层竖屏、第 8 层横屏共用，需求 七 手势、十二.6、十四.5）。
 *
 * - 拖拽超过阈值并按设置角度落入方向区间即触发 [onSwipe]；
 * - [allowedDirections] 限制生效方向（横屏四栏传 LEFT/RIGHT：上下滑不生效，需求 十二.6）；
 * - 下滑手势不切换卡片（由调用方进入详情页），卡片回弹。
 *
 * 渲染模型（修复“读音已切换但卡片未切换 / 需滑两次”）：
 * - 主层始终渲染 ViewModel 的当前卡 [card]，手指拖拽只作用于主层；
 * - 卡片变化时，旧卡被移到独立的“离场层”沿手势方向飞出，新卡从对侧滑入；
 *   离场动画运行在组合作用域而非切换 Effect 内，因此拖拽打断入场动画时，
 *   显示的卡与 ViewModel 的当前卡也始终一致，不会出现停在旧卡的状态。
 */
@Composable
fun SwipeableStudyCard(
    card: CardContent?,
    gestureAngleDegrees: Int,
    exitDirection: SwipeDirection,
    onSwipe: (SwipeDirection) -> Unit,
    modifier: Modifier = Modifier,
    allowedDirections: Set<SwipeDirection> = SwipeDirection.entries.toSet(),
    content: @Composable (CardContent) -> Unit,
) {
    /** 主层正在显示的卡；为与 [card] 同步之前短暂落后一帧，渲染时以 card 兜底。 */
    var current by remember { mutableStateOf<CardContent?>(null) }
    /** 离场层正在飞出的旧卡；null 表示没有切换在进行。 */
    var outgoing by remember { mutableStateOf<CardContent?>(null) }
    var lastExit by remember { mutableStateOf(exitDirection) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    /** 切换代数：新切换开始后，旧离场动画结束时不得清掉新的离场卡。 */
    var transitionId by remember { mutableIntStateOf(0) }
    var exitJob by remember { mutableStateOf<Job?>(null) }
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val outgoingOffset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(exitDirection) {
        lastExit = exitDirection
    }

    // 卡片内容变化：旧卡进入离场层沿 lastExit 飞出，新卡从对侧滑入。
    LaunchedEffect(card?.wordKey, card?.reappearance) {
        val target = card ?: return@LaunchedEffect
        val previous = current
        current = target
        if (previous == null) {
            offset.snapTo(Offset.Zero)
            return@LaunchedEffect
        }
        if (previous.wordKey == target.wordKey && previous.reappearance == target.reappearance) {
            return@LaunchedEffect
        }

        val exit = lastExit
        val id = ++transitionId
        outgoing = previous
        outgoingOffset.snapTo(offset.value)
        offset.snapTo(enterOffset(exit, cardSize))
        val job = scope.launch {
            try {
                outgoingOffset.animateTo(exitOffset(exit, cardSize), tween(EXIT_ANIMATION_MS))
            } finally {
                if (transitionId == id) outgoing = null
            }
        }
        exitJob = job
        job.join()
        // 到这里旧卡已飞出；入场动画即使被拖拽打断，主层显示的也已经是新卡。
        offset.animateTo(Offset.Zero, tween(ENTER_ANIMATION_MS))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { cardSize = it }
            .pointerInput(gestureAngleDegrees, cardSize) {
                val velocityTracker = VelocityTracker()
                var drag = Offset.Zero
                detectDragGestures(
                    onDragStart = {
                        drag = Offset.Zero
                        velocityTracker.resetTracking()
                        if (outgoing != null) {
                            // 切换尚未完成时又开始拖拽：立即结束离场动画，主层新卡跟手。
                            transitionId++
                            exitJob?.cancel()
                            outgoing = null
                        }
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        drag += amount
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        scope.launch { offset.snapTo(drag) }
                    },
                    onDragCancel = {
                        scope.launch { offset.animateTo(Offset.Zero, spring()) }
                    },
                    onDragEnd = {
                        val fling = velocityTracker.calculateVelocity()
                        val flingBoost = Offset(
                            (fling.x * 0.04f).coerceIn(-160f, 160f),
                            (fling.y * 0.04f).coerceIn(-160f, 160f),
                        )
                        val total = drag + flingBoost
                        val direction = CardGestureClassifier.classify(
                            totalDrag = total,
                            angleDegrees = gestureAngleDegrees,
                            minDistancePx = size.width.toFloat() * MIN_DRAG_FRACTION,
                        )
                        when (direction) {
                            null -> scope.launch { offset.animateTo(Offset.Zero, spring()) }
                            SwipeDirection.DOWN -> {
                                // 下滑进详情：卡片回弹，不切换内容。
                                scope.launch { offset.animateTo(Offset.Zero, spring()) }
                                if (SwipeDirection.DOWN in allowedDirections) {
                                    onSwipe(SwipeDirection.DOWN)
                                }
                            }
                            else -> {
                                if (direction !in allowedDirections) {
                                    // 该方向不生效（横屏上下滑，需求 十二.6）：卡片回弹。
                                    scope.launch { offset.animateTo(Offset.Zero, spring()) }
                                } else {
                                    lastExit = direction
                                    // 先沿手势方向飞出；ViewModel 切换卡片后由切换 Effect 接管离场层。
                                    scope.launch {
                                        offset.animateTo(exitOffset(direction, cardSize), tween(EXIT_ANIMATION_MS))
                                    }
                                    onSwipe(direction)
                                }
                            }
                        }
                    },
                )
            },
    ) {
        val shown = current ?: card
        if (shown != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = offset.value.x
                        translationY = offset.value.y
                    },
            ) {
                content(shown)
            }
        }
        val leaving = outgoing
        if (leaving != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = outgoingOffset.value.x
                        translationY = outgoingOffset.value.y
                    },
            ) {
                content(leaving)
            }
        }
    }
}

/** 判定一次滑动手势所需的最小拖动距离（卡片宽度的比例）。 */
private const val MIN_DRAG_FRACTION = 0.2f

private fun exitOffset(direction: SwipeDirection, size: IntSize): Offset {
    val width = size.width.toFloat().takeIf { it > 0f } ?: 1080f
    val height = size.height.toFloat().takeIf { it > 0f } ?: 1920f
    return when (direction) {
        SwipeDirection.RIGHT -> Offset(width * 1.2f, 0f)
        SwipeDirection.LEFT -> Offset(-width * 1.2f, 0f)
        SwipeDirection.UP -> Offset(0f, -height * 1.2f)
        // 下滑不用于飞出；兜底回中。
        SwipeDirection.DOWN -> Offset.Zero
    }
}

private fun enterOffset(direction: SwipeDirection, size: IntSize): Offset {
    val width = size.width.toFloat().takeIf { it > 0f } ?: 1080f
    return when (direction) {
        // 撤回（左滑）后新卡从左侧滑入，其余从右侧滑入；停在屏幕外，避免露出边缘。
        SwipeDirection.LEFT -> Offset(-width * 1.1f, 0f)
        else -> Offset(width * 1.1f, 0f)
    }
}
