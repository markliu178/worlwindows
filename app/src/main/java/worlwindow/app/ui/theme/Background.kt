package worlwindow.app.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import worlwindow.app.data.settings.AppearanceSettings

/**
 * 应用背景（第 12 层，需求 14.3）。
 *
 * 底色来自主题配色；设置了图片背景时铺满显示，并叠加可读性遮罩
 * （亮色模式白色遮罩、暗色模式黑色遮罩，强度来自设置），保证文字对比度。
 * 背景图按屏幕尺寸降采样解码并缓存，避免大图占用内存（需求 一.8）。
 */
@Composable
fun AppBackground(
    appearance: AppearanceSettings,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val image = appearance.backgroundImageUri?.let { rememberBackgroundImage(it) }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            val scrim = if (MaterialTheme.colorScheme.background.luminanceCompat() > 0.5f) {
                Color.White
            } else {
                Color.Black
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(scrim.copy(alpha = appearance.maskOpacityPercent / 100f)),
            )
        }
        // 根级内容色：暗色模式下未显式指定颜色的文字也使用 onBackground，
        // 否则默认黑色文字会压在深色背景上（夜间模式“字太黑”）。
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground,
        ) {
            content()
        }
    }
}

/** 解码并缓存背景图（同一 URI 只解码一次；失败时返回 null，退回纯色底）。 */
@Composable
private fun rememberBackgroundImage(uri: String): ImageBitmap? {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf(BackgroundImageCache.get(uri)) }
    LaunchedEffect(uri) {
        if (bitmap == null) {
            val size = context.resources.displayMetrics.let { IntSize(it.widthPixels, it.heightPixels) }
            bitmap = withContext(Dispatchers.IO) {
                runCatching { decodeDownsampled(context, Uri.parse(uri), size) }
                    .getOrNull()
                    ?.asImageBitmap()
                    ?.also { BackgroundImageCache.put(uri, it) }
            }
        }
    }
    return bitmap
}

/**
 * 背景图内存缓存：只保留当前这一张（全屏位图约数 MB，多张并存是内存占用的主要来源之一），
 * 切换背景时旧图立即移出。
 */
private object BackgroundImageCache {
    @Volatile
    private var cached: Pair<String, ImageBitmap>? = null

    fun get(uri: String): ImageBitmap? = cached?.takeIf { it.first == uri }?.second

    fun put(uri: String, image: ImageBitmap) {
        cached = uri to image
    }

    fun evict(uri: String) {
        if (cached?.first == uri) cached = null
    }
}

/**
 * 两步解码：先读边界，再按目标尺寸降采样，避免整张大图进入内存；
 * 使用 RGB_565（每像素 2 字节而非 4 字节），背景图不需要透明通道。
 */
private fun decodeDownsampled(context: Context, uri: Uri, target: IntSize): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    var width = bounds.outWidth
    var height = bounds.outHeight
    val maxWidth = target.width.coerceAtLeast(720)
    val maxHeight = target.height.coerceAtLeast(1280)
    while (width / 2 >= maxWidth && height / 2 >= maxHeight) {
        width /= 2
        height /= 2
        sampleSize *= 2
    }

    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    }
}

/** 主题背景亮度（决定遮罩用白还是黑）。 */
private fun Color.luminanceCompat(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
