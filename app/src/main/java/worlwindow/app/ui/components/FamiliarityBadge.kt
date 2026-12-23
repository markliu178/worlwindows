package worlwindow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import worlwindow.app.R
import worlwindow.app.engine.FamiliarityRules

/**
 * 记忆阶段的配色（由熟悉度 + 当前间隔推导）。
 *
 * 颜色随掌握程度推进：新词蓝 → 学习中琥珀 → 巩固青绿 → 熟练紫 → 已掌握绿。
 * 每种阶段使用横向渐变底 + 对比文字，浅色/深色主题下都保持可读。
 */
private enum class MemoryTier(
    val start: Color,
    val end: Color,
    val content: Color,
) {
    NEW(Color(0xFF4F8EF7), Color(0xFF7BC6FF), Color.White),
    LEARNING(Color(0xFFF59E0B), Color(0xFFFBBF24), Color(0xFF4A2A00)),
    CONSOLIDATING(Color(0xFF0EA5A4), Color(0xFF34D399), Color(0xFF003B33)),
    MATURE(Color(0xFF7C3AED), Color(0xFFA78BFA), Color.White),
    MASTERED(Color(0xFF15803D), Color(0xFF4ADE80), Color.White),
}

/** 难词徽标配色（与阶段无关，独立警示色）。 */
private val LeechStart = Color(0xFFE11D48)
private val LeechEnd = Color(0xFFFB7185)
private val ReappearanceStart = Color(0xFF8B5CF6)
private val ReappearanceEnd = Color(0xFFC4B5FD)

/** 达到该遗忘次数显示“难词”。 */
private const val LEECH_ERROR_THRESHOLD = 4

private fun tierOf(familiarity: Int, intervalDays: Int): MemoryTier = when {
    familiarity > FamiliarityRules.MASTERED_THRESHOLD -> MemoryTier.MASTERED
    intervalDays >= 30 -> MemoryTier.MATURE
    intervalDays >= 7 -> MemoryTier.CONSOLIDATING
    intervalDays > 0 || familiarity != 0 -> MemoryTier.LEARNING
    else -> MemoryTier.NEW
}

/**
 * 记忆徽标（第 7 层，需求 七.2 的扩展）：熟悉度 + 已掌握 + 当前间隔 + 难词。
 *
 * 熟悉度 >13 时仍显示绿色“已掌握”（需求 七.2）；额外展示间隔天数与难词标记，
 * 让用户在卡片上直接看到 SM-2 的排期结果。
 */
@Composable
fun FamiliarityBadge(
    familiarity: Int,
    intervalDays: Int = 0,
    errorCount: Int = 0,
    modifier: Modifier = Modifier,
) {
    val mastered = familiarity > FamiliarityRules.MASTERED_THRESHOLD
    val tier = tierOf(familiarity, intervalDays)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GradientPill(
            text = stringResource(R.string.card_familiarity, familiarity) +
                if (mastered) " · " + stringResource(R.string.card_mastered) else "",
            start = tier.start,
            end = tier.end,
            contentColor = tier.content,
        )
        if (intervalDays > 0) {
            SoftPill(text = stringResource(R.string.card_interval_days, intervalDays))
        }
        if (errorCount >= LEECH_ERROR_THRESHOLD) {
            GradientPill(
                text = stringResource(R.string.card_leech),
                start = LeechStart,
                end = LeechEnd,
                contentColor = Color.White,
            )
        }
    }
}

/** 紧凑徽标：只显示熟悉度数字（词表行使用）。 */
@Composable
fun FamiliarityNumberBadge(familiarity: Int, modifier: Modifier = Modifier) {
    val tier = tierOf(familiarity, 0)
    Text(
        text = "$familiarity",
        style = MaterialTheme.typography.labelSmall,
        color = tier.content,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Brush.horizontalGradient(listOf(tier.start, tier.end)))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** 渐变胶囊：阶段/难词标记。 */
@Composable
private fun GradientPill(
    text: String,
    start: Color,
    end: Color,
    contentColor: Color,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = contentColor,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Brush.horizontalGradient(listOf(start, end)))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** 中性胶囊：间隔天数等辅助信息，不抢视觉焦点。 */
@Composable
private fun SoftPill(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/**
 * “重现”标记：当日重现卡与首次学习卡的内容通常完全相同，
 * 没有标记时切卡看起来像“没生效”。用它明确提示这是队列里新的一张卡。
 */
@Composable
fun ReappearanceBadge(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.card_reappearance),
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Brush.horizontalGradient(listOf(ReappearanceStart, ReappearanceEnd)))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}
