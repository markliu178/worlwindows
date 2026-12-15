package worlwindow.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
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
 * - 提交手势后旧卡沿手势方向飞出，新卡从对侧滑入（切换动画）；
 * - 无拖拽的内容变化（快速学习自动推进等）按 [exitDirection] 飞出旧卡；
 * - 下滑手势不切换卡片（由调用方进入详情页），卡片回弹。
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
    var shownCard by remember { mutableStateOf<CardContent?>(null) }
    var lastExit by remember { mutableStateOf(exitDirection) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(exitDirection) {
        lastExit = exitDirection
    }

    // 卡片内容变化：旧卡沿 lastExit 飞出，新卡从对侧滑入。
    LaunchedEffect(card?.wordKey, card?.reappearance) {
        val target = card ?: return@LaunchedEffect
        val shown = shownCard
        if (shown == null) {
            shownCard = target
            offset.snapTo(Offset.Zero)
            return@LaunchedEffect
        }
        if (shown.wordKey == target.wordKey && shown.reappearance == target.reappearance) {
            return@LaunchedEffect
        }
        offset.animateTo(exitOffset(lastExit, cardSize), tween(EXIT_ANIMATION_MS))
        shownCard = target
        offset.snapTo(enterOffset(lastExit, cardSize))
        offset.animateTo(Offset.Zero, tween(ENTER_ANIMATION_MS))
    }

    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .onSizeChanged { cardSize = it }
            .pointerInput(gestureAngleDegrees, cardSize) {
                val velocityTracker = VelocityTracker()
                var drag = Offset.Zero
                detectDragGestures(
                    onDragStart = {
                        drag = Offset.Zero
                        velocityTracker.resetTracking()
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
                                    scope.launch {
                                        offset.animateTo(
                                            exitOffset(direction, cardSize),
                                            tween(EXIT_ANIMATION_MS),
                                        )
                                    }
                                    onSwipe(direction)
                                }
                            }
                        }
                    },
                )
            },
    ) {
        shownCard?.let { content(it) }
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
        // 撤回（左滑）后新卡从左侧滑入，其余从右侧滑入。
        SwipeDirection.LEFT -> Offset(-width * 0.9f, 0f)
        else -> Offset(width * 0.9f, 0f)
    }
}
