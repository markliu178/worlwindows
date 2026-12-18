package worlwindow.app.ui.screens.logs

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.util.AppLog

/**
 * 日志查看页（全屏对话框）。
 *
 * - 每秒刷新一次，运行中也能看到新日志；
 * - 顶部固定显示“上次崩溃”（如果有），不受筛选影响；
 * - 可按 全部 / 错误 / 警告 / 词典 筛选；
 * - 复制、分享（文本）、清空。
 */
@Composable
fun LogViewerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf(AppLog.snapshot()) }
    var crash by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(LogFilter.ALL) }

    LaunchedEffect(Unit) {
        while (true) {
            lines = AppLog.snapshot()
            crash = withContext(Dispatchers.IO) { AppLog.readCrash(context) }
            delay(1000)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "诊断日志",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(AppIcons.Close, contentDescription = "关闭")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LogFilter.entries.forEach { option ->
                        FilterChip(
                            selected = filter == option,
                            onClick = { filter = option },
                            label = { Text(option.label) },
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        scope.launch {
                            val text = withContext(Dispatchers.IO) { AppLog.exportText(context) }
                            clipboard.setText(AnnotatedString(text))
                        }
                    }) { Text("复制") }
                    TextButton(onClick = {
                        scope.launch {
                            val text = withContext(Dispatchers.IO) { AppLog.exportText(context) }
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "WorlWindow 日志")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            context.startActivity(Intent.createChooser(intent, "分享日志"))
                        }
                    }) { Text("分享") }
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { AppLog.clear(context) }
                            lines = emptyList()
                            crash = null
                        }
                    }) { Text("清空") }
                }

                HorizontalDivider()

                val crashText = crash
                val visible = lines.filter(filter::matches)
                if (crashText == null && visible.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "暂无日志",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        if (crashText != null) {
                            item(key = "crash") {
                                Column(Modifier.padding(vertical = 8.dp)) {
                                    Text(
                                        text = "上次崩溃",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    Text(
                                        text = crashText,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    HorizontalDivider()
                                }
                            }
                        }
                        items(visible.asReversed()) { line ->
                            Text(
                                text = line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 日志筛选。 */
private enum class LogFilter(val label: String) {
    ALL("全部"),
    ERROR("错误"),
    WARNING("警告"),
    DICTIONARY("词典"),
    ;

    fun matches(line: String): Boolean = when (this) {
        ALL -> true
        ERROR -> line.contains(" E/")
        WARNING -> line.contains(" W/") || line.contains(" E/")
        DICTIONARY -> line.contains("/DICT")
    }
}
