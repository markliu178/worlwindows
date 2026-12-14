package worlwindow.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
