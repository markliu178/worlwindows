package worlwindow.app.ui.theme

import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.unit.dp

/**
 * 形状与排版（第 12 层，需求 14.1）：Material Design 3 圆角体系（小 12dp、中 16dp、大 24dp），
 * 危险操作与普通控件共用同一套形状，仅以警示色区分（需求 14.10）。
 */
val AppShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(32.dp),
)

val Typography = Typography()
