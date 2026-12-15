package worlwindow.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import worlwindow.app.R
import worlwindow.app.data.settings.QuickButton
import kotlin.math.roundToInt

/** 单个按钮槽位尺寸（不可改大小，需求 七 按钮自定义 2）。 */
private val SLOT_SIZE = 56.dp

/** 长按名称提示的展示时长。 */
private const val TOOLTIP_MS = 1_600L

/** 快捷按钮排列方向：竖屏为底部横排，横屏为最右栏竖排（需求 十二.5）。 */
enum class QuickButtonOrientation {
    HORIZONTAL,
    VERTICAL,
}

/**
 * 四个学习快捷按钮（第 7 层竖屏、第 8 层横屏共用，需求 七.7–8、十二.5、十六.18）。
 *
 * - 只显示图标；长按显示名称提示；
 * - 长按后拖拽调整顺序（仅四个按钮、不能隐藏/改大小、无恢复默认）：
 *   横排沿水平拖拽、竖排沿垂直拖拽，越过半个槽位即与相邻按钮交换（实时预览）；
 * - 竖屏/横屏顺序分别由 [order] 决定，拖拽结束经 [onOrderChanged] 持久化；
 * - 传 [enabled] 时按钮可点，学习队列完成等场景可禁用。
 */
@Composable
fun StudyQuickButtons(
    order: List<QuickButton>,
    quickLearnEnabled: Boolean,
    onClick: (QuickButton) -> Unit,
    onOrderChanged: (List<QuickButton>) -> Unit,
    modifier: Modifier = Modifier,
    orientation: QuickButtonOrientation = QuickButtonOrientation.HORIZONTAL,
    enabled: Boolean = true,
    /** 是否正在播放发音（发音按钮图标填充，需求 14.8）。 */
    pronouncing: Boolean = false,
) {
    val items = remember { order.toMutableStateList() }
    // 外部顺序变化（如设置恢复）时同步本地列表。
    LaunchedEffect(order) {
        if (items.toList() != order) {
            items.clear()
            items.addAll(order)
        }
    }
    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var tooltipIndex by remember { mutableIntStateOf(-1) }
    // “不认识”按下时填充警示色（需求 14.8、14.10：形状统一，仅颜色警示）。
    var pressedButton by remember { mutableStateOf<QuickButton?>(null) }

    // 名称提示自动消失。
    LaunchedEffect(tooltipIndex) {
        if (tooltipIndex >= 0) {
            delay(TOOLTIP_MS)
            tooltipIndex = -1
        }
    }

    val containerModifier = when (orientation) {
        QuickButtonOrientation.HORIZONTAL ->
            modifier.fillMaxWidth().height(84.dp)
        QuickButtonOrientation.VERTICAL ->
            modifier.fillMaxHeight().width(84.dp)
    }
    val arrangement = when (orientation) {
        QuickButtonOrientation.HORIZONTAL -> Arrangement.SpaceEvenly
        QuickButtonOrientation.VERTICAL -> Arrangement.SpaceEvenly
    }

    val buttonsContent: @Composable () -> Unit = {
        items.forEachIndexed { index, button ->
            val isDragging = draggingIndex == index
            Box(
                modifier = Modifier
                    .size(SLOT_SIZE)
                    .zIndex(if (isDragging) 1f else 0f)
                    .offset {
                        if (isDragging) {
                            IntOffset(dragOffset.x.roundToInt(), dragOffset.y.roundToInt())
                        } else {
                            IntOffset.Zero
                        }
                    }
                    .pointerInput(button, orientation) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                draggingIndex = index
                                tooltipIndex = index
                                dragOffset = Offset.Zero
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount
                                // 位移沿排列轴超过半个槽位即与相邻按钮交换（实时预览）。
                                val slotPx = when (orientation) {
                                    QuickButtonOrientation.HORIZONTAL ->
                                        size.width.toFloat().takeIf { it > 0f } ?: SLOT_SIZE.toPx()
                                    QuickButtonOrientation.VERTICAL ->
                                        size.height.toFloat().takeIf { it > 0f } ?: SLOT_SIZE.toPx()
                                }
                                val forward = when (orientation) {
                                    QuickButtonOrientation.HORIZONTAL -> dragOffset.x > slotPx / 2
                                    QuickButtonOrientation.VERTICAL -> dragOffset.y > slotPx / 2
                                }
                                val backward = when (orientation) {
                                    QuickButtonOrientation.HORIZONTAL -> dragOffset.x < -slotPx / 2
                                    QuickButtonOrientation.VERTICAL -> dragOffset.y < -slotPx / 2
                                }
                                var currentIndex = items.indexOf(button)
                                if (currentIndex >= 0) {
                                    while (forward && currentIndex < items.size - 1) {
                                        items.remove(button)
                                        items.add(currentIndex + 1, button)
                                        dragOffset -= when (orientation) {
                                            QuickButtonOrientation.HORIZONTAL -> Offset(slotPx, 0f)
                                            QuickButtonOrientation.VERTICAL -> Offset(0f, slotPx)
                                        }
                                        currentIndex += 1
                                    }
                                    while (backward && currentIndex > 0) {
                                        items.remove(button)
                                        items.add(currentIndex - 1, button)
                                        dragOffset += when (orientation) {
                                            QuickButtonOrientation.HORIZONTAL -> Offset(slotPx, 0f)
                                            QuickButtonOrientation.VERTICAL -> Offset(0f, slotPx)
                                        }
                                        currentIndex -= 1
                                    }
                                }
                            },
                            onDragEnd = {
                                draggingIndex = -1
                                dragOffset = Offset.Zero
                                onOrderChanged(items.toList())
                            },
                            onDragCancel = {
                                draggingIndex = -1
                                dragOffset = Offset.Zero
                            },
                        )
                    }
                    .pointerInput(button, enabled) {
                        detectTapGestures(
                            onPress = {
                                pressedButton = button
                                tryAwaitRelease()
                                pressedButton = null
                            },
                            onTap = { if (!isDragging && enabled) onClick(button) },
                            onLongPress = { tooltipIndex = index },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                val unknownPressed = button == QuickButton.UNKNOWN && pressedButton == QuickButton.UNKNOWN
                Icon(
                    imageVector = if (unknownPressed) AppIcons.UnknownFilled else {
                        quickButtonIcon(button, quickLearnEnabled, pronouncing)
                    },
                    contentDescription = stringResource(quickButtonLabel(button)),
                    tint = when {
                        button == QuickButton.QUICK_LEARN && quickLearnEnabled ->
                            MaterialTheme.colorScheme.primary
                        button == QuickButton.UNKNOWN -> MaterialTheme.colorScheme.error
                        // 快速学习关闭：低强调（需求 14.8）。
                        button == QuickButton.QUICK_LEARN ->
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(28.dp),
                )
                if (tooltipIndex == index) {
                    Popup(alignment = Alignment.TopCenter) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            tonalElevation = 4.dp,
                            shadowElevation = 4.dp,
                        ) {
                            Text(
                                text = stringResource(quickButtonLabel(button)),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (orientation == QuickButtonOrientation.HORIZONTAL) {
        Row(
            modifier = containerModifier,
            horizontalArrangement = arrangement,
            verticalAlignment = Alignment.CenterVertically,
        ) { buttonsContent() }
    } else {
        Column(
            modifier = containerModifier,
            verticalArrangement = arrangement,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { buttonsContent() }
    }
}

@Composable
private fun quickButtonIcon(button: QuickButton, quickLearnEnabled: Boolean, pronouncing: Boolean): ImageVector =
    when (button) {
        QuickButton.EXCHANGE -> AppIcons.Exchange
        // 发音：播放中填充并显示声波（需求 14.8）。
        QuickButton.PRONOUNCE -> if (pronouncing) AppIcons.PronouncePlaying else AppIcons.Pronounce
        // 快速学习开：闪电 + 向右播放三角，开启时填充；关：闪电 + 暂停双竖线，线性低强调。
        QuickButton.QUICK_LEARN -> if (quickLearnEnabled) AppIcons.QuickLearnOn else AppIcons.QuickLearnOff
        QuickButton.UNKNOWN -> AppIcons.Unknown
    }

@StringRes
private fun quickButtonLabel(button: QuickButton): Int = when (button) {
    QuickButton.EXCHANGE -> R.string.quick_button_exchange
    QuickButton.PRONOUNCE -> R.string.quick_button_pronounce
    QuickButton.QUICK_LEARN -> R.string.quick_button_quick_learn
    QuickButton.UNKNOWN -> R.string.quick_button_unknown
}
