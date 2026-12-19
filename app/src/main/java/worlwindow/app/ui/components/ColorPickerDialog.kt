package worlwindow.app.ui.components

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import java.util.Locale

/**
 * 单词颜色编辑器：饱和度/明度方块 + 色相条 + 透明度条 + ARGB 文本输入。
 *
 * [initialArgb] 为 null 时从当前主题文字色开始；确定返回 ARGB Int。
 */
@Composable
fun ColorPickerDialog(
    title: String,
    initialArgb: Int?,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val start = initialArgb ?: MaterialTheme.colorScheme.onSurface.toArgb()
    val startHsv = remember(start) { FloatArray(3).also { AndroidColor.colorToHSV(start, it) } }
    var hue by remember(start) { mutableFloatStateOf(startHsv[0]) }
    var saturation by remember(start) { mutableFloatStateOf(startHsv[1]) }
    var value by remember(start) { mutableFloatStateOf(startHsv[2]) }
    var alpha by remember(start) { mutableFloatStateOf(AndroidColor.alpha(start) / 255f) }
    var hexText by remember(start) { mutableStateOf(formatArgb(start)) }

    fun currentArgb(): Int = Color.hsv(hue, saturation, value, alpha).toArgb()
    fun syncHex() {
        hexText = formatArgb(currentArgb())
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)

                // 饱和度（横）/ 明度（纵）方块。
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .pickerInput { x, y, width, height ->
                            saturation = (x / width).coerceIn(0f, 1f)
                            value = 1f - (y / height).coerceIn(0f, 1f)
                            syncHex()
                        },
                ) {
                    drawRect(
                        Brush.horizontalGradient(
                            listOf(Color.White, Color.hsv(hue, 1f, 1f)),
                        ),
                    )
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                    val indicator = Offset(
                        saturation * size.width,
                        (1f - value) * size.height,
                    )
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.45f),
                        radius = 10.dp.toPx(),
                        center = indicator,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 8.dp.toPx(),
                        center = indicator,
                        style = Stroke(width = 3.dp.toPx()),
                    )
                }

                // 色相条。
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .pickerInput { x, _, width, _ ->
                            hue = (x / width).coerceIn(0f, 1f) * 360f
                            syncHex()
                        },
                ) {
                    drawRect(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Red,
                                Color.Yellow,
                                Color.Green,
                                Color.Cyan,
                                Color.Blue,
                                Color.Magenta,
                                Color.Red,
                            ),
                        ),
                    )
                    // 当前位置滑块。
                    val x = (hue / 360f).coerceIn(0f, 1f) * size.width
                    drawLine(
                        color = Color.Black.copy(alpha = 0.5f),
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 5.dp.toPx(),
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 3.dp.toPx(),
                    )
                }

                // 透明度条。
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .pickerInput { x, _, width, _ ->
                            alpha = (x / width).coerceIn(0f, 1f)
                            syncHex()
                        },
                ) {
                    // 棋盘格底：透明区域可见。
                    val cell = 6.dp.toPx()
                    var row = 0
                    var y = 0f
                    while (y < size.height) {
                        var column = 0
                        var x = 0f
                        while (x < size.width) {
                            if ((row + column) % 2 == 0) {
                                drawRect(
                                    color = Color(0xFFE0E0E0),
                                    topLeft = Offset(x, y),
                                    size = Size(cell, cell),
                                )
                            }
                            x += cell
                            column++
                        }
                        y += cell
                        row++
                    }
                    drawRect(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.hsv(hue, saturation, value)),
                        ),
                    )
                    // 当前位置滑块。
                    val x = alpha * size.width
                    drawLine(
                        color = Color.Black.copy(alpha = 0.5f),
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 5.dp.toPx(),
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 3.dp.toPx(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 当前颜色预览。
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.hsv(hue, saturation, value, alpha)),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        value = hexText,
                        onValueChange = { text ->
                            hexText = text.uppercase(Locale.ROOT)
                            parseArgb(text)?.let { argb ->
                                val hsv = FloatArray(3)
                                AndroidColor.colorToHSV(argb, hsv)
                                hue = hsv[0]
                                saturation = hsv[1]
                                value = hsv[2]
                                alpha = AndroidColor.alpha(argb) / 255f
                            }
                        },
                        label = { Text("ARGB") },
                        singleLine = true,
                        isError = parseArgb(hexText) == null,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(currentArgb()) },
                        enabled = parseArgb(hexText) != null,
                    ) { Text("确定") }
                }
            }
        }
    }
}

/** 在区域内按住/拖动时回调坐标与区域大小。 */
private fun Modifier.pickerInput(
    onPick: (x: Float, y: Float, width: Float, height: Float) -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        onPick(down.position.x, down.position.y, size.width.toFloat(), size.height.toFloat())
        down.consume()
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            onPick(change.position.x, change.position.y, size.width.toFloat(), size.height.toFloat())
            change.consume()
        }
    }
}

/** #AARRGGBB。 */
private fun formatArgb(argb: Int): String = String.format(Locale.ROOT, "#%08X", argb)

/** 解析 #AARRGGBB / #RRGGBB（# 可省略）；非法返回 null。 */
private fun parseArgb(text: String): Int? {
    val normalized = text.trim().removePrefix("#")
    val parsed = normalized.toLongOrNull(16) ?: return null
    return when (normalized.length) {
        8 -> parsed.toInt()
        6 -> (0xFF000000L or parsed).toInt()
        else -> null
    }
}
