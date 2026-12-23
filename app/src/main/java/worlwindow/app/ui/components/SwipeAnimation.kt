package worlwindow.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import worlwindow.app.ui.screens.card.CardContent
import worlwindow.app.ui.screens.card.CardGestureClassifier
import worlwindow.app.ui.screens.card.SwipeDirection
import worlwindow.app.util.AppLog

/** 手势成立但卡片未切换时的兜底回中等待时长（只在无预览卡的异常路径）。 */
private const val SWIPE_RESET_TIMEOUT_MS = 700L

/** 短促快滑的判定速度（px/s）：位移不足时按速度方向生效。 */
private const val MIN_FLING_VELOCITY = 900f

/** 抛出离场卡的弹簧：临界阻尼不过冲，刚度高、带松手速度，约 100–150ms 离开屏幕。 */
private val ExitSpring = spring<Offset>(dampingRatio = 1f, stiffness = 1500f)

/** 未构成切换时卡片回中的弹簧。 */
private val ReturnSpring = spring<Offset>(dampingRatio = 1f, stiffness = 700f)

/**
 * 可滑动的学习卡片容器（第 7 层竖屏、第 8 层横屏共用，需求 七 手势、十二.6、十四.5）。
 *
 * - 拖拽超过阈值并按设置角度落入方向区间即触发 [onSwipe]；
 * - [allowedDirections] 限制生效方向（横屏四栏传 LEFT/RIGHT：上下滑不生效，需求 十二.6）；
 * - 下滑手势不切换卡片（由调用方进入详情页），卡片回弹。
 *
 * 渲染模型（两张不透明的纸叠放，参考欧路词典）：
 * - 屏幕上最多只有两张纸：底层是 [peekCard] 同步给出的下一张（纯内存，不查数据库），
 *   上层是当前卡，拖动时跟着手指移动，下一张随之露出；
 * - 松手成立时下一张当场接管主层，当前卡同一帧消失：**没有任何离场层**，
 *   不存在“旧卡再出现一帧”的可能；
 * - 每层以展示序号作 key：换卡时整棵子树（含布局图层）重建，绝不复用到下一张卡上
 *   （原地复用旧图层曾在 120Hz 设备上复现“旧卡闪回一帧”）；
 * - 主卡由 [card] 与预览接管卡按展示序号直接推导，不经过 LaunchedEffect；
 * - 同一个单词再次出现时不叠第二张纸，只原地更新内容；
 * - 队列学完（[queueFinished]）时兜底回中不再执行：最后一张卡抛出后不会飞回来；
 * - 容器裁切到自身范围，卡片不会画到卡片区域之外。
 */
@Composable
fun SwipeableStudyCard(
    card: CardContent?,
    gestureAngleDegrees: Int,
    onSwipe: (SwipeDirection) -> Unit,
    modifier: Modifier = Modifier,
    allowedDirections: Set<SwipeDirection> = SwipeDirection.entries.toSet(),
    peekCard: ((SwipeDirection) -> CardContent?)? = null,
    queueFinished: Boolean = false,
    content: @Composable (CardContent) -> Unit,
) {
    /** 预览卡接管后的主卡；正式镜像到达前优先显示它。 */
    var committed by remember { mutableStateOf<CardContent?>(null) }
    /** 拖动中预演在底层的下一张纸。 */
    var peeked by remember { mutableStateOf<CardContent?>(null) }
    /** 当前预览方向：同一方向不重复取卡。 */
    var peekDirection by remember { mutableStateOf<SwipeDirection?>(null) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }

    /** 主层位移（拖动 / 抛出共用；同步状态，每个触摸事件只写一次）。 */
    var mainOffset by remember { mutableStateOf(Offset.Zero) }
    /** [mainOffset] 属于哪张卡（展示序号）：换卡后旧位移立即失效。 */
    var offsetOwner by remember { mutableStateOf(0L) }

    var motionJob by remember { mutableStateOf<Job?>(null) }
    var resetJob by remember { mutableStateOf<Job?>(null) }

    val scope = rememberCoroutineScope()

    // 展示序号单调递增：取较大者就是最新的一张。
    // 直接由组合参数推导，状态流一更新就生效，不经过 LaunchedEffect（那是“上一张闪一帧”的根源）。
    val committedCard = committed
    val shown = when {
        card == null -> committedCard
        committedCard == null -> card
        card.presentationId >= committedCard.presentationId -> card
        else -> committedCard
    }
    val ownerMatches = shown != null && shown.presentationId == offsetOwner

    // pointerInput 不会因 shown 变化而重启：手势处理器必须读最新值，
    // 否则第二次滑动起会把第一张卡当成“当前卡”（旧卡重现 / 主卡不跟手）。
    val latestShown by rememberUpdatedState(shown)
    // 兜底回中在 700ms 后才执行：届时读最新值，队列已学完就不再拉回卡片。
    val latestQueueFinished by rememberUpdatedState(queueFinished)

    LaunchedEffect(shown?.presentationId) {
        val target = shown ?: return@LaunchedEffect
        val offset = if (ownerMatches) mainOffset else Offset.Zero
        // source 区分“主卡来自正式镜像”还是“来自预览接管”：
        // 旧卡再次被画出来时，日志里能直接看到展示序号回退到哪一张。
        val source = if (target.presentationId == card?.presentationId) "card" else "committed"
        AppLog.d(
            "SWIPE",
            "show #${target.presentationId} ${target.wordKey} source=$source " +
                "offset=(${offset.x.toInt()},${offset.y.toInt()})",
        )
    }

    /** 清掉底层预览（松开手指后不再需要）。 */
    fun clearPeek() {
        peeked = null
        peekDirection = null
    }

    /** 主层动画：从当前位移弹到 [target]（无预览卡时的抛出与回中共用）。 */
    fun animateMain(target: Offset, velocity: Offset, spec: AnimationSpec<Offset>) {
        motionJob?.cancel()
        motionJob = scope.launch {
            val animation = Animatable(mainOffset, Offset.VectorConverter)
            animation.animateTo(target, spec, velocity) {
                mainOffset = value
            }
        }
    }

    /** 卡片未按时切换时的兜底：把主层动画回中，避免“卡在中间、要滑第二次”。 */
    fun scheduleOffsetReset() {
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(SWIPE_RESET_TIMEOUT_MS)
            // 队列学完时最后一张卡不该再回来：完成弹窗已经出现，回中会从弹窗后面飞回。
            if (latestQueueFinished) return@launch
            motionJob?.cancel()
            val animation = Animatable(mainOffset, Offset.VectorConverter)
            animation.animateTo(Offset.Zero, ReturnSpring) {
                mainOffset = value
            }
        }
    }

    /**
     * 预览卡当场接管：第二张纸立即成为主层，旧卡同一帧消失。
     *
     * 这里刻意不保留“离场层”再让旧卡飞出：离场层需要在组合与协程之间共享
     * 位移/内容/代数三份状态，任何一次交错都可能把旧卡以旧位移重画一帧
     * （实测慢放可见旧卡闪回一帧）。不画旧卡，就不可能闪回。
     */
    fun commitPeek(peek: CardContent) {
        val previous = latestShown
        val dragOffset = mainOffset
        committed = peek
        mainOffset = Offset.Zero
        offsetOwner = peek.presentationId
        clearPeek()
        AppLog.d(
            "SWIPE",
            "commit main=#${peek.presentationId} ${peek.wordKey} " +
                "previous=#${previous?.presentationId} ${previous?.wordKey} " +
                "offset=(${dragOffset.x.toInt()},${dragOffset.y.toInt()}) " +
                "sameWord=${previous?.wordKey == peek.wordKey}",
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // 卡片只在卡片区域内绘制：不会画到边缘之外。
            .clipToBounds()
            .onSizeChanged { cardSize = it }
            .pointerInput(gestureAngleDegrees, cardSize) {
                val velocityTracker = VelocityTracker()
                var drag = Offset.Zero
                detectDragGestures(
                    onDragStart = {
                        drag = Offset.Zero
                        velocityTracker.resetTracking()
                        resetJob?.cancel()
                        motionJob?.cancel()
                        mainOffset = Offset.Zero
                        offsetOwner = latestShown?.presentationId ?: 0L
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        drag += amount
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        // 同步写入位移：不新建协程，卡片严格跟手。
                        mainOffset = drag
                        if (peekCard != null) {
                            val direction = dominantDirection(drag)
                            if (direction != peekDirection) {
                                peekDirection = direction
                                // 与当前卡同词时不预演：否则底层会露出一张一模一样的纸。
                                peeked = direction?.let(peekCard)
                                    ?.takeIf { it.wordKey != latestShown?.wordKey }
                            }
                        }
                    },
                    onDragCancel = {
                        clearPeek()
                        animateMain(Offset.Zero, Offset.Zero, ReturnSpring)
                    },
                    onDragEnd = {
                        val fling = velocityTracker.calculateVelocity()
                        val flingOffset = Offset(fling.x, fling.y)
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
                            clearPeek()
                            animateMain(Offset.Zero, Offset.Zero, ReturnSpring)
                            onSwipe(SwipeDirection.DOWN)
                            return@detectDragGestures
                        }

                        val direction = CardGestureClassifier.classify(
                            totalDrag = total,
                            angleDegrees = gestureAngleDegrees,
                            minDistancePx = size.width.toFloat() * MIN_DRAG_FRACTION,
                            velocity = flingOffset,
                            minVelocityPxPerSec = MIN_FLING_VELOCITY,
                        )
                        AppLog.d(
                            "SWIPE",
                            "release drag=(${drag.x.toInt()},${drag.y.toInt()}) " +
                                "fling=(${flingOffset.x.toInt()},${flingOffset.y.toInt()}) " +
                                "dir=$direction shown=#${latestShown?.presentationId}",
                        )
                        when (direction) {
                            null -> {
                                clearPeek()
                                animateMain(Offset.Zero, Offset.Zero, ReturnSpring)
                            }
                            SwipeDirection.DOWN -> {
                                // 兜底：经分类器识别出的下滑同样进详情。
                                clearPeek()
                                animateMain(Offset.Zero, Offset.Zero, ReturnSpring)
                                if (SwipeDirection.DOWN in allowedDirections) {
                                    onSwipe(SwipeDirection.DOWN)
                                }
                            }
                            else -> {
                                if (direction !in allowedDirections) {
                                    // 该方向不生效（横屏上下滑，需求 十二.6）：卡片回弹。
                                    clearPeek()
                                    animateMain(Offset.Zero, Offset.Zero, ReturnSpring)
                                } else {
                                    // 预览卡必须确实是另一张卡，否则交回镜像路径。
                                    val peek = peekCard?.invoke(direction)
                                        ?.takeIf { it.presentationId != latestShown?.presentationId }
                                    onSwipe(direction)
                                    if (peek != null) {
                                        commitPeek(peek)
                                    } else {
                                        animateMain(
                                            exitOffset(direction, cardSize),
                                            alignedVelocity(direction, flingOffset),
                                            ExitSpring,
                                        )
                                        scheduleOffsetReset()
                                    }
                                }
                            }
                        }
                    },
                )
            },
    ) {
        // 只画两张纸：底下的下一张 + 最上面的当前卡。
        // key(展示序号)：换卡时整棵子树重建，图层/组合状态不复用到下一张卡上。
        val bottom = peeked
        if (bottom != null && bottom.presentationId != shown?.presentationId) {
            key(bottom.presentationId) {
                CardLayer(
                    card = bottom,
                    offset = { Offset.Zero },
                ) { content(bottom) }
            }
        }
        if (shown != null) {
            key(shown.presentationId) {
                CardLayer(
                    card = shown,
                    offset = { if (ownerMatches) mainOffset else Offset.Zero },
                ) { content(shown) }
            }
        }
    }
}

/**
 * 一张不透明的“纸”：先铺不透明纸面再画内容。
 * 位移在布局阶段读取（只重新放置、不重新测量），拖动时不会重建文本。
 */
@Composable
private fun CardLayer(
    card: CardContent,
    offset: () -> Offset,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .offset {
                val value = offset()
                IntOffset(value.x.roundToInt(), value.y.roundToInt())
            },
    ) {
        // 纸面底色与卡片同圆角：方角会在卡片四角露出黑角（夜间模式尤其明显）。
        // 阴影只画在这层不透明纸面上，不会从半透明卡片底下透出一圈黑边。
        Box(
            Modifier
                .fillMaxSize()
                .shadow(elevation = 2.dp, shape = MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.background, MaterialTheme.shapes.medium),
        )
        content()
    }
}

/** 判定一次滑动手势所需的最小拖动距离（卡片宽度的比例）。 */
private const val MIN_DRAG_FRACTION = 0.2f

/** 下滑查词详情所需的最小垂直位移（卡片高度的比例），明显小于四方向手势阈值。 */
private const val SWIPE_DOWN_MIN_HEIGHT_FRACTION = 0.05f

/** 拖动向量的主导方向（底层预览用；与手势角度分区无关，仅决定露出哪张纸）。 */
private fun dominantDirection(drag: Offset): SwipeDirection? {
    if (drag == Offset.Zero) return null
    return if (abs(drag.x) >= abs(drag.y)) {
        if (drag.x >= 0f) SwipeDirection.RIGHT else SwipeDirection.LEFT
    } else {
        if (drag.y <= 0f) SwipeDirection.UP else SwipeDirection.DOWN
    }
}

/**
 * 只保留飞出方向上的速度分量。
 *
 * 手指拖出卡片、松手瞬间却带一点反向速度时，弹簧会先把卡片拉回来再飞出去
 * （看起来像“回弹”）；把反向分量归零后，卡片只会沿手势方向离开。
 */
private fun alignedVelocity(direction: SwipeDirection, velocity: Offset): Offset {
    val (x, y) = when (direction) {
        SwipeDirection.RIGHT -> 1f to 0f
        SwipeDirection.LEFT -> -1f to 0f
        SwipeDirection.UP -> 0f to -1f
        SwipeDirection.DOWN -> return Offset.Zero
    }
    val speed = (velocity.x * x + velocity.y * y).coerceAtLeast(0f)
    return Offset(x * speed, y * speed)
}

private fun exitOffset(direction: SwipeDirection, size: IntSize): Offset {
    val width = size.width.toFloat().takeIf { it > 0f } ?: 1080f
    val height = size.height.toFloat().takeIf { it > 0f } ?: 1920f
    return when (direction) {
        // 刚出屏即可，目标越远弹簧尾段拖得越久。
        SwipeDirection.RIGHT -> Offset(width * 1.05f, 0f)
        SwipeDirection.LEFT -> Offset(-width * 1.05f, 0f)
        SwipeDirection.UP -> Offset(0f, -height * 1.05f)
        // 下滑不用于飞出；兜底回中。
        SwipeDirection.DOWN -> Offset.Zero
    }
}
