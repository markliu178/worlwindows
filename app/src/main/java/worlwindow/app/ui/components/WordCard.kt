package worlwindow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import worlwindow.app.R
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.ui.screens.card.CardContent

/**
 * 学习卡片内容（第 7 层竖屏、第 8 层横屏共用，需求 七 竖屏布局 2–6、十二.4）。
 *
 * - 卡片占满调用方给定的整个区域（[modifier] 由调用方 fillMaxSize），内容整体在卡内垂直居中偏上；
 * - 标题（单词 + 音标）与主体（释义 + 例句）的顺序由 [contentOrder] 决定，
 *   “交换”按钮切换（需求 五.14，顺序持久化）；
 * - 释义每条一行、最多 6 行，只列出中文意思（纯英文释义行在解析/加载时已过滤）；
 * - 竖屏例句最多 2 行省略，与释义之间留出足够呼吸空间；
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
) {
    Card(
        modifier = modifier.fillMaxSize(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 让卡片内容整体偏上，留出大段空白给底部提示，接近参考图排版。
            Spacer(Modifier.weight(0.35f))

            // 上半区：熟悉度、单词、音标。
            val titleBlock: @Composable () -> Unit = {
                FamiliarityBadge(familiarity = content.familiarity)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = content.displayWord,
                    style = MaterialTheme.typography.headlineLarge,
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
            // 下半区：中文释义，随后空出较大间距再接例句；占位卡先不显示空释义。
            val bodyBlock: @Composable () -> Unit = {
                if (!content.placeholder) {
                    SectionLabel(text = stringResource(R.string.card_definition_label))
                    Spacer(Modifier.height(8.dp))
                    DefinitionBlock(definitions = content.definitions)
                    if (showExample && content.example != null) {
                        Spacer(Modifier.height(28.dp))
                        Text(
                            text = content.example,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (contentOrder == ContentOrder.TITLE_FIRST) {
                titleBlock()
                Spacer(Modifier.height(48.dp))
                bodyBlock()
            } else {
                bodyBlock()
                Spacer(Modifier.height(48.dp))
                titleBlock()
            }

            Spacer(Modifier.weight(0.55f))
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
                maxLines = 1,
                modifier = Modifier.clickable(onClick = onPronounceUk),
            )
        }
        if (phoneticUk != null && phoneticUs != null) {
            Spacer(Modifier.width(28.dp))
        }
        if (phoneticUs != null) {
            Text(
                text = "美: /$phoneticUs/",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.clickable(onClick = onPronounceUs),
            )
        }
    }
}

/** 释义条目：每条单独一行、最多 6 行。 */
@Composable
private fun DefinitionBlock(
    definitions: List<String>,
) {
    if (definitions.isEmpty()) {
        Text(
            text = stringResource(R.string.search_no_result),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        definitions.forEach { definition ->
            Text(
                text = definition,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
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
