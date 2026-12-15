package worlwindow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import worlwindow.app.R

/**
 * 横屏最左栏竖向搜索框（第 8 层，需求 十二.2）。
 *
 * - 竖排显示搜索图标 + a/b（竖排两行）；
 * - 点击进入搜索输入状态（输入层由 SearchResultOverlay 覆盖左两栏实现）；
 * - 退出搜索后恢复显示 a/b；
 * - 搜索期间暂停快速学习由调用方处理。
 */
@Composable
fun VerticalSearchBox(
    a: Int,
    b: Int,
    onActivateSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.card_search_description)
    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 14.dp, horizontal = 10.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onActivateSearch,
            )
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(18.dp))
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(28.dp)
                .padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(10.dp))
        // a/b 竖排显示：分子在上、分母在下。
        Text(
            text = a.toString(),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "─",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
        Text(
            text = b.toString(),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
    }
}

/** 搜索输入中的竖向框占位（激活后左栏被搜索层覆盖，本体保持高度）。 */
@Composable
fun VerticalSearchBoxPlaceholder(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 14.dp, horizontal = 10.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
    ) {}
}
