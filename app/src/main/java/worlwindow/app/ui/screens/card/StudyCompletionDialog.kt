package worlwindow.app.ui.screens.card

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import worlwindow.app.R

/** 完成提示的自动关闭时长：关闭后返回学习页。 */
private const val COMPLETION_AUTO_DISMISS_MS = 7000L

/** 一排碎条的数量。 */
private const val CONFETTI_COUNT = 9

/** 碎条交替使用的三种高度。 */
private val CONFETTI_HEIGHTS = intArrayOf(8, 12, 10)

/** 彩条点缀色：固定的庆祝色，不随主题变化。 */
private val CONFETTI_COLORS = listOf(
    Color(0xFFF48FB1), // 粉
    Color(0xFF81C784), // 绿
    Color(0xFFFFD54F), // 黄
    Color(0xFF64B5F6), // 蓝
    Color(0xFFBA68C8), // 紫
)

/**
 * 学完队列的完成提示。
 *
 * 圆角纸面 + 上下两排彩色碎条边饰；7 秒后自动关闭，由调用方返回学习页。
 * 文案按 [StudyCompletion] 的模式区分。
 */
@Composable
internal fun StudyCompletionDialog(
    completion: StudyCompletion,
    onDismiss: () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, spring(dampingRatio = 0.65f, stiffness = 320f))
    }
    // 到点自动关闭；用户提前点击时由 Dialog 的 onDismissRequest 关闭。
    LaunchedEffect(Unit) {
        delay(COMPLETION_AUTO_DISMISS_MS)
        onDismiss()
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ConfettiRow(progress = { progress.value }, seed = 0)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                shadowElevation = 6.dp,
            ) {
                Text(
                    text = completionMessage(completion),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                )
            }
            ConfettiRow(progress = { progress.value }, seed = 1)
        }
    }
}

/** 完成文案：按模式区分。 */
@Composable
private fun completionMessage(completion: StudyCompletion): String = when (completion.kind) {
    StudyCompletionKind.GOAL -> stringResource(R.string.card_goal_done_message)
    StudyCompletionKind.REVIEW -> stringResource(R.string.card_completion_review)
    StudyCompletionKind.EXTRA -> stringResource(R.string.card_completion_extra, completion.wordCount)
}

/**
 * 一排彩色碎条：随动画进度错落冒出，交替倾斜，作为弹窗的装饰边缀。
 *
 * [progress] 在绘制阶段读取，动画期间只重绘、不重组。
 */
@Composable
private fun ConfettiRow(progress: () -> Float, seed: Int) {
    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        repeat(CONFETTI_COUNT) { index ->
            val color = CONFETTI_COLORS[(index + seed) % CONFETTI_COLORS.size]
            val height = CONFETTI_HEIGHTS[(index + seed) % CONFETTI_HEIGHTS.size]
            Box(
                modifier = Modifier
                    .size(width = 4.dp, height = height.dp)
                    .graphicsLayer {
                        // 每根碎条依次出现：整体在进度 0.5 左右全部到位。
                        val local = ((progress() - index * 0.04f) / 0.5f).coerceIn(0f, 1f)
                        rotationZ = if ((index + seed) % 2 == 0) 28f else -28f
                        scaleY = local
                        alpha = local
                    }
                    .background(color, RoundedCornerShape(2.dp)),
            )
        }
    }
}
