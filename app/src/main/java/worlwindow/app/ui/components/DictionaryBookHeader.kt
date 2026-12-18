package worlwindow.app.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 书籍卡上的一组“标签 + 数值”。 */
data class BookStat(val label: String, val value: String)

/**
 * 词典书籍卡头部（学习 Tab 当前词典卡、词典 Tab 词条卡共用）。
 *
 * 视觉参考：左侧书封（优先使用词典文件夹里的 png/jpg 作为封面；无图时回退橙色书封），
 * 右侧深色磨砂区（大标题 + 更换按钮、进度条、学习中/已掌握/未学统计）。
 * 背景色/图片由 AppBackground 统一绘制，这里只画卡片自身，避免把词典资源做成全局样式。
 */
@Composable
fun DictionaryBookHeader(
    title: String,
    coverText: String,
    day: Int?,
    progress: Float,
    stats: List<BookStat>,
    onChange: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** 词典文件夹 SAF URI；不为空时会尝试加载其中的图片作为封面。 */
    resourceFolderUri: String? = null,
) {
    val coverImageUri = rememberDictionaryCoverImageUri(resourceFolderUri)
    val coverShape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            // 最小高度 132dp；系统字体放大时按内容自适应增高，避免底部“词条/状态”数值被裁切。
            .heightIn(min = 132.dp)
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xE665756E), Color(0xE6384340)),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左：书封。
        Box(
            modifier = Modifier
                .width(96.dp)
                .fillMaxHeight()
                .clip(coverShape),
        ) {
            val imageBitmap = rememberCoverImageBitmap(coverImageUri)
            if (imageBitmap != null) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize().background(CoverOrange),
                )
            }
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = coverText,
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                        .weight(1f),
                )
                if (imageBitmap == null) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(CoverDark),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(22.dp)) {
                            drawPlayTriangle(CoverOrange)
                        }
                    }
                } else {
                    Spacer(Modifier.height(46.dp))
                }
                if (day != null) {
                    Text(
                        text = "第${day}天",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CoverDark)
                            .padding(vertical = 6.dp),
                    )
                } else {
                    Spacer(Modifier.height(10.dp))
                }
            }
        }

        Spacer(Modifier.width(16.dp))

        // 右：标题、更换、进度、统计。
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onChange != null) {
                    Text(
                        text = "更换",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(50))
                            .clickable(onClick = onChange)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.28f),
            )
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                stats.forEach { stat ->
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stat.label,
                            color = Color.White.copy(alpha = 0.68f),
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                        Text(
                            text = stat.value,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** 从文件夹中记住一个封面图片 URI：优先找 cover.* / 词典名.*，否则取第一张 png/jpg。 */
@Composable
private fun rememberDictionaryCoverImageUri(folderUri: String?): Uri? {
    val context = LocalContext.current
    var uri by remember(folderUri) { mutableStateOf<Uri?>(null) }
    LaunchedEffect(folderUri) {
        uri = withContext(Dispatchers.IO) { findDictionaryCoverImageUri(context, folderUri) }
    }
    return uri
}

private fun findDictionaryCoverImageUri(context: Context, folderUri: String?): Uri? {
    if (folderUri.isNullOrBlank()) return null
    val root = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(folderUri)) }.getOrNull()
        ?: return null
    val children = runCatching { root.listFiles() }.getOrNull() ?: return null
    val images = children.filter { child ->
        child.isFile && (child.name?.substringAfterLast('.', "")?.lowercase() ?: "")
            .let { it in setOf("png", "jpg", "jpeg") }
    }
    if (images.isEmpty()) return null
    // 优先 cover.*
    images.firstOrNull { it.name?.startsWith("cover", ignoreCase = true) == true }?.let { return it.uri }
    // 否则取文件夹中第一张图片
    return images.firstOrNull()?.uri
}

/** 从 URI 异步加载封面位图。 */
@Composable
private fun rememberCoverImageBitmap(uri: Uri?): androidx.compose.ui.graphics.ImageBitmap? {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(uri) {
        bitmap = if (uri == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input)?.asImageBitmap()
                    }
                }.getOrNull()
            }
        }
    }
    return bitmap
}

private fun DrawScope.drawPlayTriangle(color: Color) {
    val path = Path().apply {
        moveTo(size.width * 0.28f, size.height * 0.1f)
        lineTo(size.width * 0.88f, size.height * 0.5f)
        lineTo(size.width * 0.28f, size.height * 0.9f)
        close()
    }
    drawPath(path, color)
}

private val CoverOrange = Color(0xFFF4673C)
private val CoverDark = Color(0xFFB8481F)
