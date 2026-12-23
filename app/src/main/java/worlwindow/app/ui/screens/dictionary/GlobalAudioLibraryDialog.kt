package worlwindow.app.ui.screens.dictionary

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import worlwindow.app.data.settings.Accent

/**
 * 全局发音库设置弹窗。
 *
 * 上方三个选项分别对应第一、第二、第三发音库，点击即选择该库的文件夹（替换原选择）；
 * 名称显示该库内词典在“百家词典”中的名字。发音时按第一、第二、第三的顺序尝试，
 * 某本词典没有音频会自动继续下一本。
 */
@Composable
fun GlobalAudioLibraryDialog(
    state: GlobalAudioDialogState,
    onPickLibrary: (slot: Int) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                Text(
                    text = if (state.accent == Accent.BRITISH) "英式全局发音库" else "美式全局发音库",
                    style = MaterialTheme.typography.headlineSmall,
                )
                Spacer(Modifier.height(12.dp))
                repeat(LIBRARY_SLOTS) { slot ->
                    LibrarySlotRow(
                        label = slotLabel(slot),
                        names = libraryNames(state, slot),
                        onClick = { onPickLibrary(slot) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = onClear) { Text("清空") }
                    TextButton(onClick = onDismiss) { Text("返回") }
                }
            }
        }
    }
}

/** 每个口音的发音库槽位数（第一、第二、第三）。 */
private const val LIBRARY_SLOTS = 3

private fun slotLabel(slot: Int): String = when (slot) {
    0 -> "第一发音库"
    1 -> "第二发音库"
    else -> "第三发音库"
}

/** 某个发音库槽位的显示名：该库文件夹内词典的名字（百家词典中改名后的名字）。 */
private fun libraryNames(state: GlobalAudioDialogState, slot: Int): String {
    val uri = state.libraryUris.getOrNull(slot) ?: return "未设置"
    val names = state.dictionaries.filter { it.libraryUri == uri }.map { it.name }
    return names.joinToString("、").ifEmpty { "无可用词典" }
}

/** 一个发音库选项：左边固定名称，右边显示其中词典，点击重新选择文件夹。 */
@Composable
private fun LibrarySlotRow(label: String, names: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.titleSmall)
        Text(
            text = names,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
