package worlwindow.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 彩虹色放大镜：圆环由六段弧组成（红橙黄绿蓝紫），手柄用蓝色。
 *
 * [color] 非空时画成单色（例如纯蓝），形状不变。
 */
@Composable
fun RainbowSearchIcon(modifier: Modifier = Modifier, strokeWidth: Dp = 3.dp, color: Color? = null) {
    Canvas(modifier = modifier) {
        val strokePx = strokeWidth.toPx()
        val stroke = Stroke(width = strokePx, cap = StrokeCap.Round)
        val diameter = size.minDimension * 0.6f
        val topLeft = Offset(size.width * 0.12f, size.height * 0.12f)
        val arcSize = Size(diameter, diameter)
        // 六段等分弧，段间留 4° 空隙，圆头自然衔接。
        val arcColors = color?.let { single -> List(RainbowColors.size) { single } } ?: RainbowColors
        arcColors.forEachIndexed { index, arcColor ->
            drawArc(
                color = arcColor,
                startAngle = -90f + index * 60f + 2f,
                sweepAngle = 56f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = stroke,
            )
        }
        // 手柄：从圆环右下沿伸出。
        val ringEdge = Offset(
            topLeft.x + diameter * 0.72f,
            topLeft.y + diameter * 0.72f,
        )
        drawLine(
            color = color ?: GoogleBlue,
            start = ringEdge,
            end = Offset(size.width * 0.9f, size.height * 0.9f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )
    }
}

private val GoogleBlue = Color(0xFF4285F4)

/** 红、橙、黄、绿、蓝、紫六色。 */
private val RainbowColors = listOf(
    Color(0xFFEA4335),
    Color(0xFFFA7B17),
    Color(0xFFFBBC05),
    Color(0xFF34A853),
    Color(0xFF4285F4),
    Color(0xFFA142F4),
)
