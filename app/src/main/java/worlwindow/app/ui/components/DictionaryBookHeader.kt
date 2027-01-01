package worlwindow.app.ui.components

import android.content.ContentResolver
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import worlwindow.app.util.AppLog

/** 书籍卡上的一组“标签 + 数值”。 */
data class BookStat(val label: String, val value: String)

/**
 * 词典书籍卡头部（学习 Tab 当前词典卡、词典 Tab 词条卡共用）。
 *
 * 视觉参考：左侧书封（直接使用 mdx 所在文件夹里的图片作为封面；无图时回退橙色书封），
 * 右侧深色磨砂区（大标题 + 更换按钮、进度条、学习中/已掌握/未学统计）。
 *
 * - 卡片高度固定为 [cardHeight]，所有文字按这个高度排版；封面只在其内部自适应
 *   （上下各留 [coverInset]，宽高比 3:4），绝不会反过来把卡片撑高；
 * - 封面文件夹由 [mdxUri] 反推（父目录的 tree URI），不依赖数据库里另存的索引；
 * - [todayProgress] 非空时进度条为上下紧贴的两条：上今日（翠绿）、下词典（红），
 *   两条底色都是高透明度的淡白色；
 * - [showProgress] = false 时不画进度条（词典 Tab 的卡片不需要）；
 * - 背景色/图片由 AppBackground 统一绘制，这里只画卡片自身。
 */
@Composable
fun DictionaryBookHeader(
    title: String,
    progress: Float,
    stats: List<BookStat>,
    onChange: (() -> Unit)?,
    /** 点击整张卡片的入口（学习 Tab 进入词表）；null 表示不可点。 */
    onOpen: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** 词典 MDX 的 SAF 文档 URI：封面图片直接从它所在的文件夹读取。 */
    mdxUri: String? = null,
    /** 今日进度（0..1）；非空时显示第二条进度条（在上，颜色不同）。 */
    todayProgress: Float? = null,
    /** 是否显示进度条。 */
    showProgress: Boolean = true,
    /** 卡片固定高度。 */
    cardHeight: Dp = 61.dp,
    /** 词典名称字号。 */
    titleFontSize: TextUnit = 15.sp,
    /** 封面相对卡片上下边缘的留白。 */
    coverInset: Dp = 1.dp,
    /** 内容相对卡片左边缘的额外留白。 */
    contentStartPadding: Dp = HeaderStartPadding,
    /** 词典名水平偏移。 */
    titleOffsetX: Dp = 0.dp,
    /** 词典所在文件夹 URI（优先用于查找封面图片）。 */
    coverFolderUri: String? = null,
) {
    val coverImageUri = rememberDictionaryCoverImageUri(mdxUri, coverFolderUri)
    val coverShape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(cardHeight)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xE665756E), Color(0xE6384340)),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
            .clickable(enabled = onOpen != null) { onOpen?.invoke() }
            .padding(start = contentStartPadding, top = HeaderPadding, end = HeaderPadding, bottom = HeaderPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左：书封。高度跟随固定的卡片高度，上下留一点边距，宽度按 3:4 推导。
        Box(
            modifier = Modifier
                .padding(vertical = coverInset)
                .fillMaxHeight()
                .aspectRatio(CoverAspect, matchHeightConstraintsFirst = true)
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
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(CoverDark),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(8.dp)) {
                            drawPlayTriangle(CoverOrange)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        // 右：标题、更换、进度、统计。全部按固定高度压缩排版。
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = titleFontSize,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).offset(x = titleOffsetX),
                )
                if (onChange != null) {
                    Text(
                        text = "更换",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clickable(onClick = onChange)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            if (showProgress) {
                Spacer(Modifier.height(3.5.dp))
                // 进度条：有今日进度时上下两条紧贴（上今日、下词典），外层统一裁圆角。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(3.dp)),
                ) {
                    if (todayProgress != null) {
                        LinearProgressIndicator(
                            progress = { todayProgress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp),
                            color = TodayProgressColor,
                            trackColor = ProgressTrackColor,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = if (todayProgress != null) DictionaryProgressColor else TodayProgressColor,
                        trackColor = ProgressTrackColor,
                    )
                }
            }
            // 进度条下方间距：有进度条时与上方对称加宽，无进度条时保持紧凑。
            Spacer(Modifier.height(if (showProgress) 6.5.dp else 2.dp))
            // 统计行整体比标题略靠左。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset(x = 2.dp),
            ) {
                stats.forEach { stat ->
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stat.label,
                            color = Color.White.copy(alpha = 0.68f),
                            fontSize = 8.sp,
                            lineHeight = 9.sp,
                            maxLines = 1,
                        )
                        Text(
                            text = stat.value,
                            color = Color.White,
                            // 数字字形比汉字矮，放大 1sp 让两者视觉高度接近；仅数字再下移做光学对齐。
                            fontSize = if (stat.value.any { it.isDigit() }) 11.sp else 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.offset(y = if (stat.value.any { it.isDigit() }) 5.6.dp else 3.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 从词典文件夹中取封面图片 URI：文件夹内任意图片即封面，不按文件名匹配。
 *
 * 结果按 (mdxUri, folderUri) 做进程内缓存，避免每次进入学习 Tab 都重新查询 SAF。
 */
@Composable
private fun rememberDictionaryCoverImageUri(mdxUri: String?, folderUri: String?): Uri? {
    val context = LocalContext.current
    val key = "${mdxUri.orEmpty()}\n${folderUri.orEmpty()}"
    var uri by remember(key) { mutableStateOf(cachedCoverUri(key).second) }
    LaunchedEffect(key) {
        val cached = cachedCoverUri(key)
        if (cached.first) {
            uri = cached.second
            return@LaunchedEffect
        }
        val resolved = withContext(Dispatchers.IO) {
            findDictionaryCoverImageUri(context, mdxUri, folderUri)
        }
        synchronized(coverUriCache) { coverUriCache[key] = resolved }
        uri = resolved
    }
    return uri
}

/** 封面 URI 缓存结果：(是否命中缓存, URI)；未找到封面也会缓存 null，避免重复查 SAF。 */
private fun cachedCoverUri(key: String): Pair<Boolean, Uri?> = synchronized(coverUriCache) {
    if (coverUriCache.containsKey(key)) true to coverUriCache[key] else false to null
}

private const val COVER_URI_CACHE_SIZE = 4

private val coverUriCache = object : LinkedHashMap<String, Uri?>(COVER_URI_CACHE_SIZE, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Uri?>?): Boolean =
        size > COVER_URI_CACHE_SIZE
}

/**
 * 由 MDX 文档 URI 反推它所在的文件夹（tree URI）。
 *
 * SAF 文档 URI 形如 `content://authority/document/primary%3A词典%2FCambridge%2FCambridge.mdx`，
 * documentId 去掉最后一段文件名即父目录，拼成
 * `content://authority/tree/primary%3A词典%2FCambridge`。
 */
private fun parentTreeUri(mdxUri: String): Uri? = runCatching {
    val uri = Uri.parse(mdxUri)
    val documentId = documentIdOf(uri) ?: return@runCatching null
    val parent = documentId.substringBeforeLast('/', missingDelimiterValue = "")
    if (parent.isBlank()) return@runCatching null
    DocumentsContract.buildTreeDocumentUri(uri.authority, parent)
}.getOrNull()

private fun findDictionaryCoverImageUri(context: Context, mdxUri: String?, folderUri: String?): Uri? {
    // 优先用导入时记录的词典文件夹；没有时再从 MDX 文件 URI 反推。
    val treeUri = folderUri?.takeIf { it.isNotBlank() }?.let(::treeUriOf)
        ?: mdxUri?.let(::parentTreeUri)
    if (treeUri == null) {
        AppLog.w("COVER", "无法确定词典文件夹: folder=$folderUri mdx=${mdxUri?.take(100)}")
        return null
    }
    val documentId = documentIdOf(treeUri)
    if (documentId == null) {
        AppLog.w("COVER", "无法解析文件夹 ID: $treeUri")
        return null
    }
    val resolver = context.contentResolver
    // 候选授权树：精确匹配排最前，其次按树 ID 长度（越具体越优先）。
    val grantedTrees = resolver.persistedUriPermissions
        .asSequence()
        .filter { it.isReadPermission }
        .map { it.uri }
        .mapNotNull { uri -> treeIdOf(uri)?.let { id -> id to uri } }
        .filter { (treeId, _) -> documentId == treeId || documentId.startsWith("$treeId/") }
        .sortedByDescending { (treeId, _) -> treeId.length }
        .map { (_, uri) -> uri }
        .toList()

    // 在已授权树内查询：子目录本身通常没有独立授权。
    for (tree in grantedTrees) {
        val children = listChildren(resolver, tree, documentId) ?: continue
        return pickCoverFromChildren(resolver, tree, documentId, children)
    }
    // 没有任何授权记录时回退到直接打开该目录（旧行为）。
    val root = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
    val children = root?.let { runCatching { it.listFiles() }.getOrNull() }
    return children?.firstOrNull(::isCoverImage)?.uri
}

/** 从目录子项里挑封面：先同级图片，再下一层子文件夹（根目录不向下找）。 */
private fun pickCoverFromChildren(
    resolver: ContentResolver,
    tree: Uri,
    documentId: String,
    children: List<FolderChild>,
): Uri? {
    val direct = children.filter { !it.isDirectory && it.isCoverImage() }
    if (direct.isNotEmpty()) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, direct.first().documentId)
    }
    // 词典文件夹就是授权根目录（例如单个 mdx 直接放在根里）时：
    // 子文件夹属于别的词典，不能拿它们的图片当封面。
    if (documentId == treeIdOf(tree)) {
        return null
    }
    children.filter { it.isDirectory }.forEach { dir ->
        val nested = listChildren(resolver, tree, dir.documentId) ?: return@forEach
        val image = nested.firstOrNull { !it.isDirectory && it.isCoverImage() }
        if (image != null) {
            return DocumentsContract.buildDocumentUriUsingTree(tree, image.documentId)
        }
    }
    return null
}

/** 目录中的一个子项（来自 ContentResolver 查询）。 */
private data class FolderChild(
    val documentId: String,
    val name: String,
    val isDirectory: Boolean,
)

private fun FolderChild.isCoverImage(): Boolean =
    name.substringAfterLast('.', "").lowercase() in CoverImageExtensions

/** 在已授权树内列出某个目录的子项；失败返回 null。 */
private fun listChildren(
    resolver: ContentResolver,
    tree: Uri,
    parentDocumentId: String,
): List<FolderChild>? {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocumentId)
    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    return runCatching {
        val result = ArrayList<FolderChild>()
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val isDir = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                result += FolderChild(id, name, isDir)
            }
        }
        result
    }.onFailure {
        AppLog.w("COVER", "查询子文件失败: $parentDocumentId (${it.javaClass.simpleName}: ${it.message})")
    }.getOrNull()
}

/** 词典文件夹 URI（tree+document 或 tree）转 tree URI。 */
private fun treeUriOf(folderUri: String): Uri? = runCatching {
    val uri = Uri.parse(folderUri)
    val documentId = documentIdOf(uri) ?: return@runCatching null
    DocumentsContract.buildTreeDocumentUri(uri.authority, documentId)
}.getOrNull()

/** URI 中的文档 ID：tree+document 取 document 段，纯 tree 取树段。 */
private fun documentIdOf(uri: Uri): String? = runCatching {
    val segments = uri.pathSegments
    if (segments.size >= 4 && segments[2] == "document") {
        segments[3]
    } else {
        DocumentsContract.getTreeDocumentId(uri)
    }
}.getOrNull()

/** URI 的树 ID（tree 段）。 */
private fun treeIdOf(uri: Uri): String? = runCatching {
    DocumentsContract.getTreeDocumentId(uri)
}.getOrNull()

private fun isCoverImage(file: DocumentFile): Boolean =
    file.isFile && (file.name?.substringAfterLast('.', "")?.lowercase() ?: "") in CoverImageExtensions

private val CoverImageExtensions = setOf("png", "jpg", "jpeg", "webp")

/** 封面位图内存缓存：避免每次进入学习 Tab 重新读取照片并解码。 */
private const val COVER_BITMAP_CACHE_SIZE = 8

private val coverBitmapCache =
    object : LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(COVER_BITMAP_CACHE_SIZE) {}

/** 从 URI 异步加载封面位图（命中内存缓存时首帧直接显示，不再闪默认橙色书封）。 */
@Composable
private fun rememberCoverImageBitmap(uri: Uri?): androidx.compose.ui.graphics.ImageBitmap? {
    val context = LocalContext.current
    val key = uri?.toString()
    var bitmap by remember(key) { mutableStateOf(key?.let { coverBitmapCache.get(it) }) }
    LaunchedEffect(key) {
        if (key == null) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = coverBitmapCache.get(key)
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            runCatching { decodeDownsampledBitmap(context, uri)?.asImageBitmap() }.getOrNull()
        }
        if (loaded != null) coverBitmapCache.put(key, loaded)
        bitmap = loaded
    }
    return bitmap
}

/**
 * 封面按目标尺寸降采样解码：书封只有几十 dp，原图（常见几百甚至几千像素）
 * 整张解码既浪费内存也会拖慢页面切换。
 */
private fun decodeDownsampledBitmap(
    context: Context,
    uri: Uri,
    maxSizePx: Int = 256,
): android.graphics.Bitmap? {
    // 一次读出全部字节再解码：SAF 流不可重复打开/不可 seek，二次读取容易失败。
    val bytes = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.onFailure {
        AppLog.w("COVER", "读取图片失败: $uri (${it.javaClass.simpleName}: ${it.message})")
    }.getOrNull()
    if (bytes == null) {
        AppLog.w("COVER", "图片流为空: $uri")
        return null
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        AppLog.w("COVER", "无法识别图片格式: $uri (${bytes.size} 字节)")
        return null
    }
    var sampleSize = 1
    while (bounds.outWidth / (sampleSize * 2) >= maxSizePx ||
        bounds.outHeight / (sampleSize * 2) >= maxSizePx
    ) {
        sampleSize *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (bitmap == null) {
        AppLog.w(
            "COVER",
            "图片解码失败: ${bounds.outWidth}x${bounds.outHeight} sample=$sampleSize $uri",
        )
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

/** 卡片内边距。 */
private val HeaderPadding = 4.dp

/** 左侧额外留白：书封与右侧文字整体略向右，视觉上更居中。 */
private val HeaderStartPadding = 8.dp

/** 封面宽高比（3:4）。 */
private const val CoverAspect = 0.75f

private val CoverOrange = Color(0xFFF4673C)
private val CoverDark = Color(0xFFB8481F)

/** 双进度条颜色：上为今日进度（翠绿），下为词典总进度（柔和的红）。 */
private val TodayProgressColor = Color(0xFF2ECC71)
private val DictionaryProgressColor = Color(0xFFE57373)

/** 进度条底色：高透明度的淡白色。 */
private val ProgressTrackColor = Color.White.copy(alpha = 0.12f)
