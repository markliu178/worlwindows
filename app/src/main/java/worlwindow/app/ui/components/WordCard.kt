package worlwindow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import worlwindow.app.R
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.ui.screens.card.CardContent
import kotlin.math.roundToInt

/**
 * 学习卡片内容（第 7 层竖屏、第 8 层横屏共用，需求 七 竖屏布局 2–6、十二.4）。
 *
 * - 卡片占满调用方给定的整个区域（[modifier] 由调用方 fillMaxSize），内容从固定锚点向下排布；
 *   放不下的整块内容直接隐藏，不在底边露出半行；
 * - 标题（单词 + 音标）与主体（释义 + 例句）的顺序由 [contentOrder] 决定，
 *   “交换”按钮切换（需求 五.14，顺序持久化）；
 * - 释义最多 6 条，只列出中文意思（纯英文释义行在解析/加载时已过滤），过长自动换行；
 *   释义与例句左对齐、首行缩进一个字符；
 * - 竖屏例句自动换行、不设行数上限；与释义之间留一行半正文间隔；
 * - 单词标题的可调字距只作用于标题本身；音标与例句使用各自的固定紧凑字距；
 * - 可点击区域仅音标文字本体（发音实现属第 9 层）。
 */
@Composable
fun WordCard(
    content: CardContent,
    contentOrder: ContentOrder,
    onPronounceUk: () -> Unit,
    onPronounceUs: () -> Unit,
    modifier: Modifier = Modifier,
    showExample: Boolean = true,
    /** 单词字母间隔（em），由设置调整。 */
    letterSpacingEm: Float = AppSettings.DEFAULT_WORD_LETTER_SPACING_EM,
    /** 单词字号（sp），由设置调整。 */
    wordFontSizeSp: Float = AppSettings.DEFAULT_WORD_FONT_SIZE_SP,
    /** 单词颜色；null 跟随主题。只作用于单词标题，不影响音标/释义/例句。 */
    wordColor: Color? = null,
) {
    Card(
        modifier = modifier
            .fillMaxSize()
            // 描边标出卡片边界；阴影画在卡片下层的不透明纸面上（见 SwipeAnimation）。
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                shape = CardDefaults.shape,
            ),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 9.dp, top = 19.dp, end = 9.dp, bottom = 7.dp)
                // 超出底边距的内容直接裁掉，不画到卡片边缘之外。
                .clipToBounds(),
        ) {
            // 固定锚点：单词/主体从同一高度开始，不随内容多少上下移动。
            // 在原有半行上抬的基础上，再整体上提一倍“单词主体”的行高。
            val wordLineLift = with(LocalDensity.current) {
                (wordFontSizeSp * WORD_LINE_HEIGHT_FACTOR).sp.toDp()
            }
            val topAnchor = (maxHeight * TOP_ANCHOR_FRACTION - HALF_LINE_LIFT - wordLineLift)
                .coerceAtLeast(0.dp)
            // 在 BoxWithConstraints 作用域内先取出宽度：嵌套的 @Composable lambda
            // 不能隐式访问布局作用域的 maxWidth。
            val contentMaxWidth = maxWidth
            // 上半区：熟悉度、单词、音标（整体居中）。
            val titleBlock: @Composable () -> Unit = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        // 徽标行整体上移一点，与单词主体拉开呼吸感。
                        modifier = Modifier.offset(y = (-11).dp),
                    ) {
                        FamiliarityBadge(
                            familiarity = content.familiarity,
                            intervalDays = content.intervalDays,
                            errorCount = content.errorCount,
                        )
                        if (content.reappearance) {
                            Spacer(Modifier.width(8.dp))
                            ReappearanceBadge()
                        }
                    }
                    Spacer(Modifier.height(BADGE_WORD_GAP))
                    val wordStyle = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = wordFontSizeSp.sp,
                        lineHeight = (wordFontSizeSp * WORD_LINE_HEIGHT_FACTOR).sp,
                    )
                    val wordSpacingEm = rememberCompressedLetterSpacing(
                        word = content.displayWord,
                        style = wordStyle,
                        baseSpacingEm = letterSpacingEm,
                        availableWidthDp = (contentMaxWidth - WORD_SIDE_MARGIN * 2)
                            .coerceAtLeast(0.dp),
                    )
                    Text(
                        text = content.displayWord,
                        style = wordStyle,
                        color = wordColor ?: MaterialTheme.colorScheme.onSurface,
                        letterSpacing = wordSpacingEm.em,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = WORD_SIDE_MARGIN)
                            .offset(y = 3.dp),
                    )
                    Spacer(Modifier.height(WORD_PHONETIC_GAP))
                    PhoneticRow(
                        phoneticUk = content.phoneticUk?.takeUnless { it.isBlank() },
                        phoneticUs = content.phoneticUs?.takeUnless { it.isBlank() },
                        onPronounceUk = onPronounceUk,
                        onPronounceUs = onPronounceUs,
                    )
                }
            }
            // 下半区：逐条释义与例句各自成块，放不下的整块丢弃（不露半行）。
            val bodyBlock: @Composable () -> Unit = {
                if (!content.placeholder) {
                    SectionLabel(text = stringResource(R.string.card_definition_label))
                    Spacer(Modifier.height(8.dp))
                    content.definitions.forEachIndexed { index, definition ->
                        Text(
                            text = definition,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                textIndent = TextIndent(firstLine = 1.em),
                            ),
                            textAlign = TextAlign.Start,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (index != content.definitions.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                    if (showExample && content.example != null) {
                        // 与释义之间留出一行半正文的间隔。
                        Spacer(Modifier.height(32.dp))
                        Text(
                            text = content.example,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                textIndent = TextIndent(firstLine = 1.em),
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            // 例句独立使用紧凑字距，不跟随单词标题的可调字距。
                            letterSpacing = 0.em,
                            textAlign = TextAlign.Start,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (contentOrder == ContentOrder.TITLE_FIRST) {
                FittingColumn(modifier = Modifier.fillMaxSize()) {
                    Spacer(Modifier.height(topAnchor))
                    titleBlock()
                    Spacer(Modifier.height(TITLE_BODY_GAP))
                    bodyBlock()
                }
            } else {
                // 解释在上：单词固定在中下部，释义只占上方空间；
                // 放不下时截断并显示居中的隔断行，单词永远不会被挤出屏幕。
                SwappedCardLayout(
                    topAnchor = topAnchor,
                    modifier = Modifier.fillMaxSize(),
                    title = titleBlock,
                    body = {
                        // 解释 + 例句块：放不下的整块丢弃，与单词块保持 17dp。
                        FittingColumn(modifier = Modifier.fillMaxWidth()) {
                            bodyBlock()
                        }
                    },
                )
            }
        }
    }
}

/** 副标题：左英式、右美式音标；仅音标文字本体可点击（需求 七.3、七.6）。 */
@Composable
private fun PhoneticRow(
    phoneticUk: String?,
    phoneticUs: String?,
    onPronounceUk: () -> Unit,
    onPronounceUs: () -> Unit,
) {
    val uk = phoneticUk?.primaryPhonetic()?.takeIf { it.isNotEmpty() }
    val us = phoneticUs?.primaryPhonetic()?.takeIf { it.isNotEmpty() }
    if (uk == null && us == null) return
    // 英/美间距固定为 2.5 个中文字符：按音标行基准字号换算成 dp（跟随系统字体缩放）。
    val accentGap = with(LocalDensity.current) {
        (MaterialTheme.typography.bodyMedium.fontSize * 2.5f).toDp()
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (uk != null) {
            PhoneticText(
                text = "英: $uk",
                onClick = onPronounceUk,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (uk != null && us != null) Spacer(Modifier.width(accentGap))
        if (us != null) {
            PhoneticText(
                text = "美: $us",
                onClick = onPronounceUs,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/**
 * 单行音标：最多占一半宽度，放不下时省略而不是溢出；
 * 文本较长时自动降一档字号，尽量保留完整内容。
 */
@Composable
private fun PhoneticText(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = if (text.length > PHONETIC_SHRINK_LENGTH) {
            MaterialTheme.typography.bodySmall
        } else {
            MaterialTheme.typography.bodyMedium
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.39f),
        // 音标独立字距：不使用单词标题的字距设置。
        letterSpacing = PHONETIC_LETTER_SPACING_EM.em,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clickable(onClick = onClick),
    )
}

/**
 * 长单词放不下时自动压缩字符间距。
 *
 * 按可用宽度实测文本宽度，把超出的像素均摊到每个字符间隙，
 * 最低压到 [MIN_COMPRESSED_LETTER_SPACING_EM]；仍放不下时由省略号兜底。
 */
@Composable
private fun rememberCompressedLetterSpacing(
    word: String,
    style: TextStyle,
    baseSpacingEm: Float,
    availableWidthDp: Dp,
): Float {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(word, style, baseSpacingEm, availableWidthDp, density) {
        if (word.length <= 1) {
            baseSpacingEm
        } else {
            val availablePx = with(density) { availableWidthDp.toPx() }
            val measured = measurer.measure(
                text = AnnotatedString(word),
                style = style.copy(letterSpacing = baseSpacingEm.em),
                maxLines = 1,
            )
            val overflowPx = measured.size.width - availablePx
            if (overflowPx <= 0f) {
                baseSpacingEm
            } else {
                val fontSizePx = with(density) { style.fontSize.toPx() }
                val gaps = (word.length - 1).coerceAtLeast(1)
                (baseSpacingEm - overflowPx / gaps / fontSizePx)
                    .coerceAtLeast(MIN_COMPRESSED_LETTER_SPACING_EM)
            }
        }
    }
}

/**
 * 纵向排布，只放置能完整放进高度约束的子项；放不下的整块丢弃。
 *
 * 卡片内容溢出时不会在底边被裁成半行：每个 Text/Spacer 是独立子项。
 */
@Composable
private fun FittingColumn(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val childConstraints = Constraints(
            minWidth = constraints.minWidth,
            maxWidth = constraints.maxWidth,
            minHeight = 0,
            maxHeight = Constraints.Infinity,
        )
        var y = 0
        val visible = ArrayList<Pair<Placeable, Int>>()
        for (measurable in measurables) {
            val placeable = measurable.measure(childConstraints)
            if (y + placeable.height > constraints.maxHeight) break
            visible += placeable to y
            y += placeable.height
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            visible.forEach { (placeable, top) -> placeable.placeRelative(0, top) }
        }
    }
}

/**
 * “解释在上”时的两段式布局：标题块固定在中下部锚点，释义固定在顶部锚点。
 *
 * 先测量标题块再测量释义，所以释义再长也不会把单词挤出屏幕；
 * 释义区与标题块之间固定留 [BODY_TITLE_GAP]。
 */
@Composable
private fun SwappedCardLayout(
    topAnchor: Dp,
    modifier: Modifier = Modifier,
    title: @Composable () -> Unit,
    body: @Composable () -> Unit,
) {
    Layout(
        contents = listOf(title, body),
        modifier = modifier,
    ) { (titleMeasurables, bodyMeasurables), constraints ->
        val titlePlaceable = titleMeasurables.firstOrNull()?.measure(
            constraints.copy(minHeight = 0),
        )
        val maxHeight = constraints.maxHeight
        val topAnchorPx = topAnchor.roundToPx()
        val titleHeight = titlePlaceable?.height ?: 0
        // 标题块整体居中在锚点：单词落在卡片中下部（参照截图的单词高度）。
        val maxTitleTop = (maxHeight - titleHeight).coerceAtLeast(0)
        val titleTop = ((maxHeight * BODY_FIRST_TITLE_ANCHOR_FRACTION).roundToInt() -
            titleHeight / 2)
            .coerceIn(minOf(topAnchorPx, maxTitleTop), maxTitleTop)
        val bodyMaxHeight = (titleTop - topAnchorPx - BODY_TITLE_GAP.roundToPx())
            .coerceAtLeast(0)
        val bodyPlaceable = bodyMeasurables.firstOrNull()?.measure(
            constraints.copy(minHeight = 0, maxHeight = bodyMaxHeight),
        )
        layout(constraints.maxWidth, maxHeight) {
            titlePlaceable?.place(0, titleTop)
            // 释义从顶部锚点开始固定排布：内容多少都不移动它。
            bodyPlaceable?.place(0, topAnchorPx)
        }
    }
}

/** 分区小标题：圆点 + 文字（参考图中“解释”标签样式）。 */
@Composable
private fun SectionLabel(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .padding(end = 6.dp)
                .size(8.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 单词/主体块的固定顶部锚点（占卡片内容区高度的比例），保证标题不随内容上下移动。 */
private const val TOP_ANCHOR_FRACTION = 0.19f

/** 在锚点基础上再上抬半行正文。 */
private val HALF_LINE_LIFT = 12.dp

/** 单词行高倍数（与 Material headlineLarge 的 40/32 一致）。 */
private const val WORD_LINE_HEIGHT_FACTOR = 1.25f

/**
 * 徽标 → 单词 → 音标的间距：音标与单词之间留足呼吸感（18dp）；
 * 徽标行在此基础上再上移 7dp，视觉上更靠上、不压单词。
 */
private val WORD_PHONETIC_GAP = 12.dp
private val BADGE_WORD_GAP = 19.4f.dp

/** 单词左右固定边距：超长单词在该区域内自动压缩字距。 */
private val WORD_SIDE_MARGIN = 11.dp

/** 标题块与“解释”正文之间的距离。 */
private val TITLE_BODY_GAP = 27.dp

/**
 * “解释在上”时标题块中心的锚点（占卡片内容区高度）。
 *
 * 参照正常卡片里单词的高度：单词落在中下部约 58% 处，标题块整体中心略高于它。
 */
private const val BODY_FIRST_TITLE_ANCHOR_FRACTION = 0.55f

/** “解释在上”时释义块与徽标行之间的距离。 */
private val BODY_TITLE_GAP = 17.dp

/** 自动压缩字距时的下限（再窄就交给省略号）。 */
private const val MIN_COMPRESSED_LETTER_SPACING_EM = -0.06f

/** 音标字距更紧凑（IPA 组合符号多，默认字距显得松散）。 */
private const val PHONETIC_LETTER_SPACING_EM = -0.04f

/** 音标超过该长度自动降一档字号（仍单行省略）。 */
private const val PHONETIC_SHRINK_LENGTH = 22

/**
 * 只取第一个发音变体：一个词常有多种发音（以 `$`、`;` 分隔），
 * 全部塞进一行会把真正的内容挤掉；完整音标仍保留在数据库与详情页。
 */
private fun String.primaryPhonetic(): String =
    split('$', ';')
        .asSequence()
        .map { it.trim().trim('/').trim() }
        .firstOrNull { it.isNotEmpty() }
        ?: ""
