package worlwindow.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * 色板（第 12 层，需求 14.1、14.3）。
 *
 * 默认使用 Material Design 3 风格的蓝色系配色；用户自定义底色时由 [deriveColorScheme]
 * 以底色为种子派生整套配色（primary / container / surface / background），
 * 亮/暗模式分别派生并跟随系统（需求 14.4）。
 */
val Blue40 = Color(0xFF1A73E8)
val Blue80 = Color(0xFFA8C7FA)
val BlueGrey40 = Color(0xFF5F6368)
val BlueGrey80 = Color(0xFFC4C7C5)
val SurfaceLight = Color(0xFFFDFBFF)
val SurfaceDark = Color(0xFF1B1B1F)

/** 浅色模式默认配色（Material 3 蓝色系）。 */
val DefaultLightColors: ColorScheme = lightColorScheme(
    primary = Blue40,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = BlueGrey40,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8EAF0),
    onSecondaryContainer = Color(0xFF1B1F23),
    tertiary = Color(0xFF5B5F97),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE2E0FF),
    onTertiaryContainer = Color(0xFF171A4A),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = SurfaceLight,
    onBackground = Color(0xFF1A1B1F),
    surface = SurfaceLight,
    onSurface = Color(0xFF1A1B1F),
    surfaceVariant = Color(0xFFE7E8EE),
    onSurfaceVariant = Color(0xFF44474E),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0),
)

/** 暗色模式默认配色。 */
val DefaultDarkColors: ColorScheme = darkColorScheme(
    primary = Blue80,
    onPrimary = Color(0xFF00315C),
    primaryContainer = Color(0xFF00497D),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = BlueGrey80,
    onSecondary = Color(0xFF2F3033),
    secondaryContainer = Color(0xFF45464A),
    onSecondaryContainer = Color(0xFFE8EAF0),
    tertiary = Color(0xFFC5C4FF),
    onTertiary = Color(0xFF2D2E63),
    tertiaryContainer = Color(0xFF444579),
    onTertiaryContainer = Color(0xFFE2E0FF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = SurfaceDark,
    onBackground = Color(0xFFE6E1E5),
    surface = SurfaceDark,
    onSurface = Color(0xFFE6E1E5),
    surfaceVariant = Color(0xFF49454F),
    onSurfaceVariant = Color(0xFFCAC4D0),
    outline = Color(0xFF938F99),
    outlineVariant = Color(0xFF49454F),
)

/**
 * 按自定义底色派生整套配色（需求 14.3）。
 *
 * @param baseArgb 用户底色 ARGB；null 表示使用默认配色。
 * @param dark 是否暗色模式（跟随系统）。
 */
fun deriveColorScheme(baseArgb: Int?, dark: Boolean): ColorScheme {
    if (baseArgb == null) return if (dark) DefaultDarkColors else DefaultLightColors
    val base = Color(baseArgb)
    val defaults = if (dark) DefaultDarkColors else DefaultLightColors
    return if (!dark) {
        lightColorScheme(
            primary = base,
            onPrimary = onColorFor(base),
            primaryContainer = mix(base, Color.White, 0.82f),
            onPrimaryContainer = mix(base, Color.Black, 0.65f),
            secondary = mix(base, BlueGrey40, 0.5f),
            onSecondary = Color.White,
            secondaryContainer = mix(base, Color.White, 0.88f),
            onSecondaryContainer = mix(base, Color.Black, 0.7f),
            tertiary = mix(base, Color(0xFF5B5F97), 0.5f),
            onTertiary = Color.White,
            tertiaryContainer = mix(base, Color(0xFFE2E0FF), 0.6f),
            onTertiaryContainer = mix(base, Color.Black, 0.7f),
            error = defaults.error,
            onError = defaults.onError,
            errorContainer = defaults.errorContainer,
            onErrorContainer = defaults.onErrorContainer,
            background = mix(base, Color.White, 0.94f),
            onBackground = mix(base, Color.Black, 0.8f),
            surface = mix(base, Color.White, 0.96f),
            onSurface = mix(base, Color.Black, 0.8f),
            surfaceVariant = mix(base, Color.White, 0.86f),
            onSurfaceVariant = mix(base, Color.Black, 0.55f),
            outline = mix(base, Color(0xFF74777F), 0.4f),
            outlineVariant = mix(base, Color.White, 0.72f),
        )
    } else {
        darkColorScheme(
            primary = mix(base, Color.White, 0.6f),
            onPrimary = mix(base, Color.Black, 0.6f),
            primaryContainer = mix(base, Color.Black, 0.55f),
            onPrimaryContainer = mix(base, Color.White, 0.85f),
            secondary = mix(base, BlueGrey80, 0.55f),
            onSecondary = mix(base, Color.Black, 0.7f),
            secondaryContainer = mix(base, Color.Black, 0.6f),
            onSecondaryContainer = mix(base, Color.White, 0.85f),
            tertiary = mix(base, Color(0xFFC5C4FF), 0.55f),
            onTertiary = mix(base, Color.Black, 0.7f),
            tertiaryContainer = mix(base, Color.Black, 0.6f),
            onTertiaryContainer = mix(base, Color.White, 0.85f),
            error = defaults.error,
            onError = defaults.onError,
            errorContainer = defaults.errorContainer,
            onErrorContainer = defaults.onErrorContainer,
            background = mix(base, SurfaceDark, 0.86f),
            onBackground = Color(0xFFE6E1E5),
            surface = mix(base, SurfaceDark, 0.88f),
            onSurface = Color(0xFFE6E1E5),
            surfaceVariant = mix(base, Color(0xFF2B2930), 0.7f),
            onSurfaceVariant = Color(0xFFCAC4D0),
            outline = mix(base, Color(0xFF938F99), 0.6f),
            outlineVariant = mix(base, Color(0xFF49454F), 0.7f),
        )
    }
}

/** 与 [background] 对比度足够的黑/白文字色。 */
fun onColorFor(background: Color): Color =
    if (background.luminance() > 0.5f) Color.Black else Color.White

/** 线性插值混色：[fraction] 为 [target] 的占比。 */
fun mix(source: Color, target: Color, fraction: Float): Color {
    val f = fraction.coerceIn(0f, 1f)
    return Color(
        red = source.red + (target.red - source.red) * f,
        green = source.green + (target.green - source.green) * f,
        blue = source.blue + (target.blue - source.blue) * f,
        alpha = 1f,
    )
}
