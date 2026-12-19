package worlwindow.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import worlwindow.app.data.settings.AppearanceSettings

/**
 * 全局主题（第 12 层，需求 14.1–14.4）。
 *
 * Material Design 3：自定义底色派生整套配色，亮/暗跟随系统，统一形状与排版。
 * 图片背景与遮罩由 [AppBackground] 负责。
 */
@Composable
fun WorlWindowTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    appearance: AppearanceSettings = AppearanceSettings(),
    content: @Composable () -> Unit,
) {
    val baseColor = appearance.baseColorFor(darkTheme)
    val colorScheme = remember(baseColor, darkTheme) {
        deriveColorScheme(baseColor, darkTheme)
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content,
    )
}
