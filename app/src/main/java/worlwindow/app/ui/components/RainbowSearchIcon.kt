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
 * 造型沿用原设计：手柄从圆内起笔（约 0.72 倍直径处），压住一点圆环再向右下伸出。
 * 线宽 3.9dp 不变，圆环直径取 0.68 倍边长，圈内留出足够孔径，避免粗线把六色挤成
 * 一团“甜甜圈”；段间留 8° 空隙，让六段颜色在 24dp 下也能分开辨认。
 *
 * [color] 非空时画成单色（例如纯蓝），形状不变。
 */
@Composable
fun RainbowSearchIcon(modifier: Modifier = Modifier, strokeWidth: Dp = 3.9.dp, color: Color? = null) {
    Canvas(modifier = modifier) {
        val strokePx = strokeWidth.toPx()
        val stroke = Stroke(width = strokePx, cap = StrokeCap.Round)
        // 圆环直径 0.68 倍边长，左上留 0.105；手柄向右下伸到 0.90，整体包围盒在画布内居中。
        val diameter = size.minDimension * 0.68f
        val topLeft = Offset(size.width * 0.105f, size.height * 0.105f)
        val arcSize = Size(diameter, diameter)
        // 六段等分弧，段间留 8° 空隙，圆头自然衔接。
        val arcColors = color?.let { single -> List(RainbowColors.size) { single } } ?: RainbowColors
        arcColors.forEachIndexed { index, arcColor ->
            drawArc(
                color = arcColor,
                startAngle = -90f + index * 60f + 4f,
                sweepAngle = 52f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = stroke,
            )
        }
        // 手柄：起点落在圆环内约 0.72 倍直径处（穿进去一点），画在圆环之后压住弧线。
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
