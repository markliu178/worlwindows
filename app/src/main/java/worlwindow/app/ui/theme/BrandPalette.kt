package worlwindow.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * 品牌多色色板（首页彩色字标、底部 Tab 彩色图标、彩虹搜索图标共用）。
 *
 * 取色沿用 Google 四原色（蓝 / 红 / 黄 / 绿）的明快扁平风格，另配橙、紫两色用于
 * 搜索放大镜的六段圆环。两套色板按背景明暗自动切换：
 * - 浅色底：使用饱和品牌色（与 Google 标志在浅底上一致）；
 * - 深色底：使用提亮后的柔和色（如蓝 #8AB4F8、红 #F28B82），保证暗底上的对比度，
 *   避免纯品牌色在深色界面上发闷、看不清。
 *
 * 应用底色由用户自由设置（任意色相、任意明暗），所以彩色元素只依赖“背景明暗”这一
 * 维度切换色板，不针对某一具体底色做补偿；说人话就是：不管底是酒红、墨绿还是纯白，
 * 彩色都按同一套规则呈现。
 */
data class BrandPalette(
    val blue: Color,
    /** 实心蓝色块上的折角/高光色（比 [blue] 更柔和）。 */
    val blueSoft: Color,
    val red: Color,
    val yellow: Color,
    val green: Color,
    val orange: Color,
    val purple: Color,
    /** 首页字标 "Worlwindow" 的 10 字母配色（4 冷 + 6 暖）。 */
    val wordmark: List<Color>,
)

/** 浅色底品牌色（饱和）。 */
val LightBrandPalette = BrandPalette(
    blue = Color(0xFF4285F4),
    blueSoft = Color(0xFFA9C6FA),
    red = Color(0xFFEA4335),
    yellow = Color(0xFFFBBC05),
    green = Color(0xFF34A853),
    orange = Color(0xFFFA7B17),
    purple = Color(0xFFA142F4),
    wordmark = listOf(
        // Worl（冷色组，蓝 → 青 → 青绿 → 绿）：世界、地球。
        Color(0xFF4285F4), Color(0xFF1A9BE8), Color(0xFF12B5A5), Color(0xFF34A853),
        // window（暖色组，黄 → 橙 → 朱 → 红 → 朱 → 橙）：窗里透出的光，红落在 d 上达到峰值。
        Color(0xFFFBBC05), Color(0xFFFA8F17), Color(0xFFF4511E), Color(0xFFEA4335),
        Color(0xFFF4511E), Color(0xFFFA8F17),
    ),
)

/** 深色底品牌色（提亮柔和版，Google 深色主题同款色阶）。 */
val DarkBrandPalette = BrandPalette(
    blue = Color(0xFF8AB4F8),
    blueSoft = Color(0xFF5E7FB8),
    red = Color(0xFFF28B82),
    yellow = Color(0xFFFDD663),
    green = Color(0xFF81C995),
    orange = Color(0xFFFCAD70),
    purple = Color(0xFFD7AEFB),
    wordmark = listOf(
        // Worl（冷色组）。
        Color(0xFF8AB4F8), Color(0xFF79C2F9), Color(0xFF6FD6C8), Color(0xFF81C995),
        // window（暖色组）。
        Color(0xFFFDD663), Color(0xFFFCAD70), Color(0xFFF79A7E), Color(0xFFF28B82),
        Color(0xFFF79A7E), Color(0xFFFCAD70),
    ),
)

/**
 * 按当前主题背景明暗取品牌色板。
 *
 * 用背景亮度而不是 `isSystemInDarkTheme()`：应用支持自定义底色，用户可能在深色模式
 * 下选浅底色（或反之），跟随实际背景才能保证对比度。
 */
@Composable
fun rememberBrandPalette(): BrandPalette {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return remember(dark) { if (dark) DarkBrandPalette else LightBrandPalette }
}
