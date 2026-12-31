package worlwindow.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import worlwindow.app.R
import worlwindow.app.ui.theme.rememberBrandPalette

/**
 * 字标专用字体：Geist Bold（SIL OFL 1.1，Vercel 开源，许可证见 docs/brand/fonts/Geist-OFL.txt）。
 *
 * 随包内置而不是用系统字体：用户设备常把西文字体替换成衬线/等宽（打字机感），
 * 会破坏彩色字标的圆润几何气质；内置后字标在任何设备上都稳定一致。
 */
private val WordmarkFont = FontFamily(Font(R.font.geist_bold, weight = FontWeight.Bold))

/**
 * 首页彩色字标 "Worlwindow"：10 个字母按 “Worl 冷色组 + window 暖色组” 渐变着色
 * （见 [worlwindow.app.ui.theme.BrandPalette.wordmark]）。
 *
 * 字体固定为 Geist Bold 并收紧字距；字号、位置与动画仍由调用处的 Modifier / 主题决定。
 * 颜色由 [rememberBrandPalette] 按背景明暗自动切到浅底/深底两套色板。
 */
@Composable
fun ColorfulWordmark(modifier: Modifier = Modifier) {
    val palette = rememberBrandPalette()
    val word = stringResource(R.string.app_name)
    val styled = remember(word, palette) {
        buildAnnotatedString {
            word.forEachIndexed { index, letter ->
                withStyle(SpanStyle(color = palette.wordmark[index % palette.wordmark.size])) {
                    append(letter)
                }
            }
        }
    }
    Text(
        text = styled,
        // 42sp：帽高约 30dp，与 46.6dp 的搜索框形成 0.65 的纵向比例，宽度约 261dp
        // （360dp 屏去掉左右 20dp 边距后 320dp 内仍留白，320dp 窄屏也不换行）。
        style = MaterialTheme.typography.headlineLarge.copy(
            fontSize = 42.sp,
            lineHeight = 42.sp,
        ),
        fontFamily = WordmarkFont,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}
