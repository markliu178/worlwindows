package worlwindow.app.ui.screens.example

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.ui.components.AppIcons
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 例句学习页：随机抽词后连续播放可提取到音频的例句。
 *
 * 点击句子即从该句开始自动连播；当前句高亮并滚动到视口 38.2% 的黄金位置。
 * 底部为睡眠定时、暂停/继续与倍速。
 */
@Composable
fun ExampleStudyScreen(
    onBack: () -> Unit,
    viewModel: ExampleStudyViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val currentIndex by viewModel.currentIndex.collectAsStateWithLifecycle()
    val paused by viewModel.paused.collectAsStateWithLifecycle()
    val speed by viewModel.speed.collectAsStateWithLifecycle()
    val timerRemaining by viewModel.timerRemainingSeconds.collectAsStateWithLifecycle()
    val timerActive by viewModel.timerActive.collectAsStateWithLifecycle()

    fun leave() {
        viewModel.stop()
        onBack()
    }

    BackHandler { leave() }
    DisposableEffect(Unit) {
        onDispose { viewModel.stop() }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 返回栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = ::leave) {
                Icon(AppIcons.Back, contentDescription = "返回")
            }
            Text("例句学习", style = MaterialTheme.typography.titleLarge)
        }

        when (val ui = state) {
            ExampleUiState.Loading -> Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "正在收集例句…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            ExampleUiState.Empty -> Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "没有可播放的例句",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            is ExampleUiState.Ready -> BoxWithConstraints(
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                val golden = maxHeight * GOLDEN_POSITION
                val goldenPx = with(LocalDensity.current) { golden.toPx() }
                val listState = rememberLazyListState()
                val palette = listOf(
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.tertiary,
                    MaterialTheme.colorScheme.secondary,
                )
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    // 顶部留出黄金位置的高度：第一句也能滚到该位置。
                    item { Spacer(Modifier.height(golden)) }
                    itemsIndexed(ui.items) { index, item ->
                        ExampleRow(
                            text = item.text,
                            color = palette[index % palette.size],
                            highlighted = currentIndex == index,
                            onClick = { viewModel.play(index) },
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                }
                LaunchedEffect(currentIndex, goldenPx) {
                    val index = currentIndex ?: return@LaunchedEffect
                    // 一次滚到位：item 顶部落在黄金位置（负偏移 = 向下）。
                    // 不要再先滚到顶部，否则会看到“先跳顶部再回位”。
                    listState.animateScrollToItem(
                        index = index + 1,
                        scrollOffset = -goldenPx.roundToInt(),
                    )
                }
            }
        }

        // 下方功能区：定时 / 暂停 / 速度
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TimerControl(
                remainingSeconds = timerRemaining,
                active = timerActive,
                onSetTimer = viewModel::setTimer,
            )
            TextButton(onClick = viewModel::togglePause) {
                Text(if (paused) "继续" else "暂停")
            }
            TextButton(onClick = viewModel::cycleSpeed) {
                Text("${speed}x")
            }
        }
    }
}

/** 定时按钮：点击弹出“小时-分钟-秒”滚轮，上下滑动改数值。 */
@Composable
private fun TimerControl(
    remainingSeconds: Int,
    active: Boolean,
    onSetTimer: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var hours by remember { mutableIntStateOf(0) }
    var minutes by remember { mutableIntStateOf(30) }
    var seconds by remember { mutableIntStateOf(0) }

    fun open() {
        val total = if (remainingSeconds > 0) remainingSeconds else DEFAULT_TIMER_SECONDS
        hours = total / 3600
        minutes = (total % 3600) / 60
        seconds = total % 60
        expanded = true
    }

    Box {
        TextButton(onClick = ::open) {
            Text(if (active) formatTimer(remainingSeconds) else "定时")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            // 220 x 136 dp ≈ 1.618 : 1（黄金分割），三列均分宽度。
            Column(
                modifier = Modifier
                    .width(220.dp)
                    .height(136.dp)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NumberWheel("时", hours, 0..3, Modifier.weight(1f)) { hours = it }
                    NumberWheel("分", minutes, 0..59, Modifier.weight(1f)) { minutes = it }
                    NumberWheel("秒", seconds, 0..59, Modifier.weight(1f)) { seconds = it }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { expanded = false }) { Text("取消") }
                    TextButton(onClick = {
                        val total = (hours * 3600 + minutes * 60 + seconds)
                            .coerceIn(MIN_TIMER_SECONDS, MAX_TIMER_SECONDS)
                        onSetTimer(total)
                        expanded = false
                    }) { Text("确定") }
                }
            }
        }
    }
}

/** 滚轮一行的高度（固定，数字变化不改变布局）。 */
private val WHEEL_ROW_HEIGHT = 28.dp

/** 拖动灵敏度：小于 1 时手指移动更久才走一格（速度更慢）。 */
private const val WHEEL_DRAG_SENSITIVITY = 0.6f

/**
 * 单列滚轮：连续跟手拖动，跨过一格才改数值，松手吸附。
 *
 * 显示顺序与手势一致：上滑数值增大，所以上方是小数字、下方是大数字。
 */
@Composable
private fun NumberWheel(
    label: String,
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
) {
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onChange)
    val rowHeightPx = with(LocalDensity.current) { WHEEL_ROW_HEIGHT.toPx() }
    var offset by remember { mutableFloatStateOf(0f) }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
                .draggable(
                    state = rememberDraggableState { delta ->
                        var current = latestValue
                        var next = offset + delta * WHEEL_DRAG_SENSITIVITY
                        // 上滑（delta < 0）→ 数值增大；每跨一格把偏移扣回一行。
                        while (next <= -rowHeightPx) {
                            if (current < range.last) {
                                current++
                                next += rowHeightPx
                            } else {
                                // 到边界只保留一点回弹，不把空白行拖到中间。
                                next = -rowHeightPx * 0.2f
                                break
                            }
                        }
                        while (next >= rowHeightPx) {
                            if (current > range.first) {
                                current--
                                next -= rowHeightPx
                            } else {
                                next = rowHeightPx * 0.2f
                                break
                            }
                        }
                        offset = next
                        if (current != latestValue) latestOnChange(current)
                    },
                    orientation = Orientation.Vertical,
                    onDragStopped = {
                        animate(offset, 0f) { value, _ -> offset = value }
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.graphicsLayer { translationY = offset },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WheelNumber(value - 1, range, faded = true)
                WheelNumber(value, range)
                WheelNumber(value + 1, range, faded = true)
            }
        }
    }
}

/** 滚轮中的一个数字：固定行高、等宽数字，避免 1 位/2 位切换时跳变。 */
@Composable
private fun WheelNumber(value: Int, range: IntRange, faded: Boolean = false) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(WHEEL_ROW_HEIGHT),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (value in range) "$value" else "",
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = if (faded) {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            textAlign = TextAlign.Center,
        )
    }
}

/** 一条例句：首行缩进；当前播放句用主题色 11% 背景。 */
@Composable
private fun ExampleRow(
    text: String,
    color: Color,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge.copy(
            textIndent = TextIndent(firstLine = 2.em),
            lineHeight = 26.sp,
        ),
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (highlighted) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
                } else {
                    Color.Transparent
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

private fun formatTimer(totalSeconds: Int): String {
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/** 黄金位置：视口高度的 38.2%。 */
private const val GOLDEN_POSITION = 0.382f

private const val DEFAULT_TIMER_SECONDS = 30 * 60
private const val MIN_TIMER_SECONDS = 10 * 60
private const val MAX_TIMER_SECONDS = 180 * 60
