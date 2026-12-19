package worlwindow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import worlwindow.app.R

/** “已掌握”绿色（需求 七.2：熟悉度 >13 时绿色显示）。 */
private val MasteredGreen = Color(0xFF2E7D32)

/**
 * 熟悉度小字徽标（第 7 层，需求 七.2）。
 *
 * 标题上方小字显示熟悉度；熟悉度 >13 时追加绿色“已掌握”。
 */
@Composable
fun FamiliarityBadge(
    familiarity: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.card_familiarity, familiarity),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (familiarity > 13) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.card_mastered),
                style = MaterialTheme.typography.labelSmall,
                color = MasteredGreen,
            )
        }
    }
}

/**
 * “重现”标记：当日重现卡与首次学习卡的内容通常完全相同，
 * 没有标记时切卡看起来像“没生效”。用它明确提示这是队列里新的一张卡。
 */
@Composable
fun ReappearanceBadge(modifier: Modifier = Modifier) {
    Text(
        text = "重现",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}
