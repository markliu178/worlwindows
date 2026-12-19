package worlwindow.app.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** 详情 Title 栏里可切换的一本词典。 */
data class TitleBarDictionary(val id: String, val name: String)

/**
 * 详情页固定 Title 栏（竖屏详情页与横屏中左详情区共用）。
 *
 * 这块区域由应用独占：正文 WebView 永远不绘制到这里，也不随正文滚动。
 * 词典切换条按当前单词实际命中的词典动态生成（不是固定名单），
 * 只有一本词典命中时整行不显示。
 *
 * @param title 标题文字（通常为当前选中词典名）。
 * @param dictionaries 当前单词命中的词典列表，顺序即展示顺序。
 * @param selectedDictionaryId 当前选中的词典 id。
 * @param onSelectDictionary 点击切换词典。
 * @param containerColor 不透明底色，默认与文章背景一致。
 * @param navigationIcon 导航图标（竖屏传返回按钮，横屏不传）。
 */
@Composable
fun ArticleTitleBar(
    title: String,
    dictionaries: List<TitleBarDictionary>,
    selectedDictionaryId: String?,
    onSelectDictionary: (String) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.background,
    navigationIcon: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            navigationIcon?.invoke()
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            )
        }
        if (dictionaries.size > 1) {
            // 词典集合变化（换词）时复位滚动位置；切换选中词典时保持。
            val dictionariesKey = dictionaries.joinToString("\u0000") { it.id }
            val scrollState = rememberSaveable(
                dictionariesKey,
                saver = ScrollState.Saver,
            ) { ScrollState(0) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scrollState)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                dictionaries.forEach { dictionary ->
                    val selected = dictionary.id == selectedDictionaryId
                    Text(
                        text = dictionary.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                },
                            )
                            .clickable { onSelectDictionary(dictionary.id) }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
