package worlwindow.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * 学习快捷按钮图标（第 7 层占位，需求 14.8 语义）。
 *
 * 路径数据取自 Material Symbols / Material Icons 线性图标（24dp 栅格），
 * 正式图标体系（圆角端点、亮暗填充状态）在第 12 层统一替换。
 * 仅工程内使用，图标本体许可证（Apache-2.0）与 GPL-3.0 兼容。
 */
object QuickButtonIcons {

    /** 交换：上下交换箭头（swap_vert）。 */
    val Exchange: ImageVector by lazy {
        icon(
            name = "quick_button_exchange",
            pathData = "M6.99,11L3,15l3.99,4v-3H14v-2H6.99V11z M21,9l-3.99-4v3H10v2h7.01v3L21,9z",
        )
    }

    /** 发音：喇叭与声波（volume_up）。 */
    val Pronounce: ImageVector by lazy {
        icon(
            name = "quick_button_pronounce",
            pathData = "M3,9v6h4l5,5V4L7,9H3z M16.5,12c0-1.77-1.02-3.29-2.5-4.03v8.05C15.48,15.29,16.5,13.77,16.5,12z M14,3.23v2.06 c2.89,0.86,5,3.54,5,6.71s-2.11,5.85-5,6.71v2.06c4.01-0.91,7-4.49,7-8.77S18.01,4.14,14,3.23z",
        )
    }

    /** 快速学习：闪电（flash_on）；开/关由颜色与填充状态区分（需求 八.10）。 */
    val QuickLearn: ImageVector by lazy {
        icon(
            name = "quick_button_quick_learn",
            pathData = "M7,2v11h3v9l7-12h-4l4-8H7z",
        )
    }

    /** 不认识：圆形叉号（highlight_off）。 */
    val Unknown: ImageVector by lazy {
        icon(
            name = "quick_button_unknown",
            pathData = "M14.59,8L12,10.59L9.41,8L8,9.41L10.59,12L8,14.59L9.41,16L12,13.41L14.59,16L16,14.59L13.41,12L16,9.41L14.59,8z M12,2 C6.47,2,2,6.47,2,12s4.47,10,10,10s10-4.47,10-10S17.53,2,12,2z M12,20c-4.41,0-8-3.59-8-8s3.59-8,8-8s8,3.59,8,8S16.41,20,12,20z",
        )
    }

    private fun icon(name: String, pathData: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData = addPathNodes(pathData),
            fill = SolidColor(Color.Black),
        ).build()
}
