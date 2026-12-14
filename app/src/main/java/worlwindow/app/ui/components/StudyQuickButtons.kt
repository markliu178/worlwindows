package worlwindow.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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

/**
 * 底部四个学习快捷按钮（第 7 层，需求 七.7–8、七 按钮自定义 1–5、十六.18）。
 *
 * - 只显示图标；长按显示名称提示；
 * - 长按后拖拽调整顺序（仅四个按钮、不能隐藏/改大小、无恢复默认）；
 * - 竖屏顺序由 [order] 决定，拖拽结束经 [onOrderChanged] 持久化
 *   （横屏顺序属第 8 层，本层只读写竖屏设置）。
 */
@Composable
fun StudyQuickButtons(
    order: List<QuickButton>,
    quickLearnEnabled: Boolean,
    onClick: (QuickButton) -> Unit,
    onOrderChanged: (List<QuickButton>) -> Unit,
    modifier: Modifier = Modifier,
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

    // 名称提示自动消失。
    LaunchedEffect(tooltipIndex) {
        if (tooltipIndex >= 0) {
            delay(TOOLTIP_MS)
            tooltipIndex = -1
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(84.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
                    .pointerInput(button) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                draggingIndex = index
                                tooltipIndex = index
                                dragOffset = Offset.Zero
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount
                                // 水平位移超过半个槽位即与相邻按钮交换（实时预览）。
                                val slotPx = size.width.toFloat().takeIf { it > 0f }
                                    ?: SLOT_SIZE.toPx()
                                var currentIndex = items.indexOf(button)
                                if (currentIndex >= 0) {
                                    while (dragOffset.x > slotPx / 2 && currentIndex < items.size - 1) {
                                        items.remove(button)
                                        items.add(currentIndex + 1, button)
                                        dragOffset = dragOffset.copy(x = dragOffset.x - slotPx)
                                        currentIndex += 1
                                    }
                                    while (dragOffset.x < -slotPx / 2 && currentIndex > 0) {
                                        items.remove(button)
                                        items.add(currentIndex - 1, button)
                                        dragOffset = dragOffset.copy(x = dragOffset.x + slotPx)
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
                    .pointerInput(button) {
                        detectTapGestures(
                            onTap = { if (!isDragging) onClick(button) },
                            onLongPress = { tooltipIndex = index },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = quickButtonIcon(button),
                    contentDescription = stringResource(quickButtonLabel(button)),
                    tint = when {
                        button == QuickButton.QUICK_LEARN && quickLearnEnabled ->
                            MaterialTheme.colorScheme.primary
                        button == QuickButton.UNKNOWN -> MaterialTheme.colorScheme.error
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
}

@Composable
private fun quickButtonIcon(button: QuickButton): ImageVector = when (button) {
    QuickButton.EXCHANGE -> QuickButtonIcons.Exchange
    QuickButton.PRONOUNCE -> QuickButtonIcons.Pronounce
    QuickButton.QUICK_LEARN -> QuickButtonIcons.QuickLearn
    QuickButton.UNKNOWN -> QuickButtonIcons.Unknown
}

@StringRes
private fun quickButtonLabel(button: QuickButton): Int = when (button) {
    QuickButton.EXCHANGE -> R.string.quick_button_exchange
    QuickButton.PRONOUNCE -> R.string.quick_button_pronounce
    QuickButton.QUICK_LEARN -> R.string.quick_button_quick_learn
    QuickButton.UNKNOWN -> R.string.quick_button_unknown
}
