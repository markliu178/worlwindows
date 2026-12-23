package worlwindow.app.ui.common

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** 启动（或旋转）后等系统栏稳定这么久再记录快照。 */
private const val LOCK_SETTLE_MS = 200L

/** 四边 inset 的数值快照；WindowInsets 对象本身会随系统状态变化，不能直接存引用。 */
private data class InsetsSnapshot(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    fun toWindowInsets(): WindowInsets =
        WindowInsets(left = left, top = top, right = right, bottom = bottom)
}

private fun WindowInsets.snapshot(density: Density, layoutDirection: LayoutDirection) =
    InsetsSnapshot(
        left = getLeft(density, layoutDirection),
        top = getTop(density),
        right = getRight(density, layoutDirection),
        bottom = getBottom(density),
    )

/**
 * 整场会话固定不变的系统栏 inset。
 *
 * 启动（以及旋转）时记录一次快照，之后系统导航栏随键盘出现、隐藏或被系统
 * 自动收起，都不再影响布局：打开时导航栏是隐藏的就一直全屏，是常驻的就
 * 始终预留，不会被遮挡，也不会上下跳动。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun rememberStableSystemBars(): WindowInsets {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val actual = WindowInsets.systemBars
    val ime = WindowInsets.ime
    val orientation = LocalConfiguration.current.orientation

    // 按屏幕方向记录；旋转后重新记录一次，其余时间永不更新。
    var locked by remember(orientation) { mutableStateOf<InsetsSnapshot?>(null) }
    LaunchedEffect(orientation) {
        // 键盘先完全收起，再等 inset 稳定，避免把动画中间值固定下来。
        snapshotFlow { ime.getBottom(density) }.first { it == 0 }
        delay(LOCK_SETTLE_MS)
        locked = actual.snapshot(density, layoutDirection)
    }

    // locked 非空后不再读取 actual，系统栏变化不会引起重组或布局变化。
    return (locked ?: actual.snapshot(density, layoutDirection)).toWindowInsets()
}
