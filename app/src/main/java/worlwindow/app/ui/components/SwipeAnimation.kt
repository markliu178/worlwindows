package worlwindow.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import worlwindow.app.ui.screens.card.CardContent
import worlwindow.app.ui.screens.card.CardGestureClassifier
import worlwindow.app.ui.screens.card.SwipeDirection

/** 卡片切换与滑出动画时长（需求 十四.5、十六.20）。 */
private const val EXIT_ANIMATION_MS = 170

/** 手势已生效但卡片迟迟未切换时，主层回中动画的等待时长。 */
private const val SWIPE_RESET_TIMEOUT_MS = 220L

/** 未构成切换时卡片回中的动画时长。 */
private const val RETURN_ANIMATION_MS = 120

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
 *   显示的卡与 ViewModel 的当前卡也始终一致，不会出现停在旧卡的状态；
 * - [CardContent.presentationId] 是“真正换卡”的序号：同一单词重现、撤回后
 *   回到同一张卡也会变化，保证每次换卡都复位位移；
 * - 手势生效后若卡片因操作排队/失败没有及时变化，主层会在
 *   [SWIPE_RESET_TIMEOUT_MS] 后自动回中，不会停在拖到一半的位置。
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
    /** 手势生效后的兜底回中任务；换卡或再次按下时取消。 */
    var resetJob by remember { mutableStateOf<Job?>(null) }
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val outgoingOffset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(exitDirection) {
        lastExit = exitDirection
    }

    /** 卡片未按时切换时的兜底：把主层动画回中，避免“卡在中间、要滑第二次”。 */
    fun scheduleOffsetReset() {
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(SWIPE_RESET_TIMEOUT_MS)
            offset.animateTo(Offset.Zero, tween(RETURN_ANIMATION_MS))
        }
    }

    // 卡片内容变化：旧卡进入离场层沿 lastExit 飞出，新卡直接就位（无回正/入场动画）。
    // key 用整个 card：占位卡补全为完整释义时也要同步到主层（presentationId 不变，
    // 只更新内容、不触发离场动画）。
    LaunchedEffect(card) {
        val target = card ?: return@LaunchedEffect
        val previous = current
        current = target
        if (previous == null) {
            resetJob?.cancel()
            offset.snapTo(Offset.Zero)
            return@LaunchedEffect
        }
        if (previous.presentationId == target.presentationId) {
            // 只是同一张卡的内容补全：更新主层内容，不动位移与兜底回中任务。
            return@LaunchedEffect
        }

        resetJob?.cancel()
        val exit = lastExit
        val id = ++transitionId
        outgoing = previous
        outgoingOffset.snapTo(offset.value)
        // 新卡直接就位（不做从对侧滑入 / 回正动画）；旧卡沿手势方向飞出。
        offset.snapTo(Offset.Zero)
        val job = scope.launch {
            try {
                outgoingOffset.animateTo(exitOffset(exit, cardSize), tween(EXIT_ANIMATION_MS))
            } finally {
                if (transitionId == id) outgoing = null
            }
        }
        exitJob = job
        job.join()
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
                        resetJob?.cancel()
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
                        scope.launch {
                            offset.animateTo(Offset.Zero, tween(RETURN_ANIMATION_MS))
                        }
                    },
                    onDragEnd = {
                        val fling = velocityTracker.calculateVelocity()
                        val flingBoost = Offset(
                            (fling.x * 0.04f).coerceIn(-160f, 160f),
                            (fling.y * 0.04f).coerceIn(-160f, 160f),
                        )
                        val total = drag + flingBoost

                        // 下滑进详情放宽判定：只要明显向下拖动即触发，
                        // 不必受四方向手势的角度/距离限制（需求：学习卡片下划直接查词详情）。
                        val downAllowed = SwipeDirection.DOWN in allowedDirections
                        val quickDown = downAllowed &&
                            drag.y > size.height.toFloat() * SWIPE_DOWN_MIN_HEIGHT_FRACTION &&
                            drag.y > abs(drag.x)
                        if (quickDown) {
                            resetJob?.cancel()
                            scope.launch {
                                offset.animateTo(Offset.Zero, tween(RETURN_ANIMATION_MS))
                            }
                            onSwipe(SwipeDirection.DOWN)
                            return@detectDragGestures
                        }

                        val direction = CardGestureClassifier.classify(
                            totalDrag = total,
                            angleDegrees = gestureAngleDegrees,
                            minDistancePx = size.width.toFloat() * MIN_DRAG_FRACTION,
                        )
                        when (direction) {
                            null -> scope.launch {
                                offset.animateTo(Offset.Zero, tween(RETURN_ANIMATION_MS))
                            }
                            SwipeDirection.DOWN -> {
                                // 兜底：经分类器识别出的下滑同样进详情。
                                scope.launch {
                                    offset.animateTo(Offset.Zero, tween(RETURN_ANIMATION_MS))
                                }
                                if (SwipeDirection.DOWN in allowedDirections) {
                                    onSwipe(SwipeDirection.DOWN)
                                }
                            }
                            else -> {
                                if (direction !in allowedDirections) {
                                    // 该方向不生效（横屏上下滑，需求 十二.6）：卡片回弹。
                                    scope.launch {
                                        offset.animateTo(Offset.Zero, tween(RETURN_ANIMATION_MS))
                                    }
                                } else {
                                    lastExit = direction
                                    // 不主动把主层卡片飞出；等 ViewModel 切换卡片内容后，
                                    // 由切换 Effect 将旧卡移入离场层并执行飞出动画。
                                    // 这样可避免内容尚未到达时主层已经飞出屏幕导致空白。
                                    onSwipe(direction)
                                    scheduleOffsetReset()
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

/** 下滑查词详情所需的最小垂直位移（卡片高度的比例），明显小于四方向手势阈值。 */
private const val SWIPE_DOWN_MIN_HEIGHT_FRACTION = 0.05f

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
