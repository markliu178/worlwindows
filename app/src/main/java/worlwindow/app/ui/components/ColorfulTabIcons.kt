package worlwindow.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import worlwindow.app.ui.theme.BrandPalette
import worlwindow.app.ui.theme.DarkBrandPalette
import worlwindow.app.ui.theme.LightBrandPalette

/**
 * 底部三个一级 Tab 的多色图标（Google 式四色：蓝 / 红 / 黄 / 绿）。
 *
 * 与 [AppIcons] 的单色线性图标不同，这里每条路径直接带颜色，配合 `Icon(tint = Color.Unspecified)`
 * 原样呈现：
 * - 未选中：彩色线框（2.2dp 圆头圆角），线宽与选中实心版的视觉重量对齐，不显得单薄；
 * - 选中：实心色块版本，用“填充”而不是换色来表达选中。
 *
 * 三个图标的画框统一：横向约 3–21、纵向 4–20，视觉中心都落在 (12, 12) 附近；
 * 同一图标的线框版与实心版共用同一套外轮廓坐标，切换时尺寸不跳动。
 *
 * 颜色按背景明暗整套切换（见 [BrandPalette]），所以不再套用 NavigationBar 的 contentColor tint。
 */
class ColorfulTabIconSet(
    val search: ImageVector,
    val searchSelected: ImageVector,
    val study: ImageVector,
    val studySelected: ImageVector,
    val dictionary: ImageVector,
    val dictionarySelected: ImageVector,
)

/** 按当前主题背景明暗取对应的一套多色 Tab 图标（浅/深各只构建一次）。 */
@Composable
fun rememberColorfulTabIcons(): ColorfulTabIconSet {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return remember(dark) { if (dark) DarkTabIcons else LightTabIcons }
}

private val LightTabIcons: ColorfulTabIconSet by lazy { buildTabIcons(LightBrandPalette) }
private val DarkTabIcons: ColorfulTabIconSet by lazy { buildTabIcons(DarkBrandPalette) }

private fun buildTabIcons(p: BrandPalette): ColorfulTabIconSet = ColorfulTabIconSet(
    search = buildIcon("tab_search_color") {
        // 词页 3.6–18.4；放大镜中心 (15.8, 13.8)、半径 3，压在词页右缘并探出一部分。
        stroke("M3.6,4 h10.8 l4,4 v12 h-14.8 z", p.blue)
        stroke("M14.4,4 v4 h4", p.blue)
        stroke("M15.8,10.8 a3,3 0 1,0 0,6 a3,3 0 1,0 0,-6", p.green)
        stroke("M17.9,15.9 L21,19", p.red)
    },
    searchSelected = buildIcon("tab_search_color_selected") {
        // 实心蓝页 + 柔蓝折角 + 白色标题线；黄镜片 + 绿镜圈 + 红手柄，镜片压在词页右缘并探出。
        fill("M3.6,4 h10.8 l4,4 v12 h-14.8 z", p.blue)
        fill("M14.4,4 L18.4,8 H14.4 Z", p.blueSoft)
        stroke("M7.1,8.6 H11.2", Color.White.copy(alpha = 0.92f), width = 1.7f)
        fill("M15.8,10.6 a3.2,3.2 0 1,0 0,6.4 a3.2,3.2 0 1,0 0,-6.4", p.yellow)
        stroke("M15.8,10.6 a3.2,3.2 0 1,0 0,6.4 a3.2,3.2 0 1,0 0,-6.4", p.green)
        stroke("M18.1,16.1 L21,19", p.red)
    },
    study = buildIcon("tab_study_color") {
        // 左页蓝、右页绿；左页上的生词卡：黄色卡面 + 红色字线。
        stroke("M3,6 c3,-1.5 6,-1.5 9,0 v13 c-3,-1.5 -6,-1.5 -9,0 z", p.blue)
        stroke("M12,6 c3,-1.5 6,-1.5 9,0 v13 c-3,-1.5 -6,-1.5 -9,0 z", p.green)
        fill("M7.3,9.3 H10.1 A1,1 0 0 1 11.1,10.3 V12.7 A1,1 0 0 1 10.1,13.7 H7.3 A1,1 0 0 1 6.3,12.7 V10.3 A1,1 0 0 1 7.3,9.3 Z", p.yellow)
        stroke("M7.4,11 H9.1", p.red, width = 1.4f)
    },
    studySelected = buildIcon("tab_study_color_selected") {
        // 实心蓝绿书页，中间留白书脊与右页白色字线，黄色生词卡更醒目。
        fill("M3,6 c3,-1.5 6,-1.5 9,0 v13 c-3,-1.5 -6,-1.5 -9,0 z", p.blue)
        fill("M12,6 c3,-1.5 6,-1.5 9,0 v13 c-3,-1.5 -6,-1.5 -9,0 z", p.green)
        stroke("M11.4,6.6 V19.3", Color.White.copy(alpha = 0.85f), width = 1.3f)
        stroke("M14.6,10.6 H18 M14.6,13.6 H18", Color.White.copy(alpha = 0.9f), width = 1.5f)
        fill("M6.9,9.2 H9.7 A1.1,1.1 0 0 1 10.8,10.3 V12.9 A1.1,1.1 0 0 1 9.7,14 H6.9 A1.1,1.1 0 0 1 5.8,12.9 V10.3 A1.1,1.1 0 0 1 6.9,9.2 Z", p.yellow)
        stroke("M7,11.2 H8.7", p.red, width = 1.5f)
    },
    dictionary = buildIcon("tab_dictionary_color") {
        // 三本立书：红 3.0–7.4、黄 7.9–12.3、蓝 12.8–20.8；每本内部都留得出空心，绿色书签在蓝书上。
        stroke("M4.2,4 H6.2 A1.2,1.2 0 0 1 7.4,5.2 V18.8 A1.2,1.2 0 0 1 6.2,20 H4.2 A1.2,1.2 0 0 1 3,18.8 V5.2 A1.2,1.2 0 0 1 4.2,4 Z", p.red)
        stroke("M9.1,4 H11.1 A1.2,1.2 0 0 1 12.3,5.2 V18.8 A1.2,1.2 0 0 1 11.1,20 H9.1 A1.2,1.2 0 0 1 7.9,18.8 V5.2 A1.2,1.2 0 0 1 9.1,4 Z", p.yellow)
        stroke("M14,4 H19.6 A1.2,1.2 0 0 1 20.8,5.2 V18.8 A1.2,1.2 0 0 1 19.6,20 H14 A1.2,1.2 0 0 1 12.8,18.8 V5.2 A1.2,1.2 0 0 1 14,4 Z", p.blue)
        fill("M16.2,4 H19.4 V10.4 L17.8,8.9 L16.2,10.4 Z", p.green)
    },
    dictionarySelected = buildIcon("tab_dictionary_color_selected") {
        // 与线框版同一外轮廓的实心三书（红 / 黄 / 蓝），细缝分隔，绿色书签压在蓝书上。
        fill("M4.3,4 H6.1 A1.3,1.3 0 0 1 7.4,5.3 V18.7 A1.3,1.3 0 0 1 6.1,20 H4.3 A1.3,1.3 0 0 1 3,18.7 V5.3 A1.3,1.3 0 0 1 4.3,4 Z", p.red)
        fill("M9.2,4 H11 A1.3,1.3 0 0 1 12.3,5.3 V18.7 A1.3,1.3 0 0 1 11,20 H9.2 A1.3,1.3 0 0 1 7.9,18.7 V5.3 A1.3,1.3 0 0 1 9.2,4 Z", p.yellow)
        fill("M14.1,4 H19.5 A1.3,1.3 0 0 1 20.8,5.3 V18.7 A1.3,1.3 0 0 1 19.5,20 H14.1 A1.3,1.3 0 0 1 12.8,18.7 V5.3 A1.3,1.3 0 0 1 14.1,4 Z", p.blue)
        fill("M16.2,4 H19.4 V10.6 L17.8,9.1 L16.2,10.6 Z", p.green)
    },
)

/** 24dp 栅格、2.2dp 圆头圆角描边的彩色图标构建器。 */
private class ColorfulIconBuilder(private val name: String) {
    private val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )

    fun fill(path: String, color: Color) {
        builder.addPath(pathData = addPathNodes(path), fill = SolidColor(color))
    }

    fun stroke(path: String, color: Color, width: Float = 2.2f) {
        builder.addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(color),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }

    fun build(): ImageVector = builder.build()
}

private inline fun buildIcon(name: String, block: ColorfulIconBuilder.() -> Unit): ImageVector =
    ColorfulIconBuilder(name).apply(block).build()
