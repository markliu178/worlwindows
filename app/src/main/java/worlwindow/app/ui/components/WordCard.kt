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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import worlwindow.app.R
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.ui.screens.card.CardContent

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
            // 固定锚点：单词/主体从同一高度开始，不随内容多少上下移动；再上抬半行。
            val topAnchor = (maxHeight * TOP_ANCHOR_FRACTION - HALF_LINE_LIFT)
                .coerceAtLeast(0.dp)
            FittingColumn(modifier = Modifier.fillMaxSize()) {
                Spacer(Modifier.height(topAnchor))

                // 上半区：熟悉度、单词、音标（整体居中）。
                val titleBlock: @Composable () -> Unit = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FamiliarityBadge(familiarity = content.familiarity)
                            if (content.reappearance) {
                                Spacer(Modifier.width(8.dp))
                                ReappearanceBadge()
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = content.displayWord,
                            style = MaterialTheme.typography.headlineLarge,
                            color = wordColor ?: MaterialTheme.colorScheme.onSurface,
                            letterSpacing = letterSpacingEm.em,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(16.dp))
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
                    titleBlock()
                    Spacer(Modifier.height(36.dp))
                    bodyBlock()
                } else {
                    bodyBlock()
                    Spacer(Modifier.height(36.dp))
                    titleBlock()
                }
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
    if (phoneticUk == null && phoneticUs == null) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (phoneticUk != null) {
            Text(
                text = "英: /$phoneticUk/",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // 音标独立字距：不使用单词标题的字距设置。
                letterSpacing = (-0.02f).em,
                maxLines = 1,
                modifier = Modifier.clickable(onClick = onPronounceUk),
            )
        }
        if (phoneticUk != null && phoneticUs != null) {
            Spacer(Modifier.width(16.dp))
        }
        if (phoneticUs != null) {
            Text(
                text = "美: /$phoneticUs/",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // 音标独立字距：不使用单词标题的字距设置。
                letterSpacing = (-0.02f).em,
                maxLines = 1,
                modifier = Modifier.clickable(onClick = onPronounceUs),
            )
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
