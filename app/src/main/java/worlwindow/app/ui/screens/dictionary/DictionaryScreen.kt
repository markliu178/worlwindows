package worlwindow.app.ui.screens.dictionary

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.R
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.settings.Accent
import worlwindow.app.ui.common.rememberCreateDocumentPicker
import worlwindow.app.ui.common.rememberDocumentPicker
import worlwindow.app.ui.common.rememberFolderPicker
import worlwindow.app.ui.common.rememberStoragePermissionRequest
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.AppearanceSettingsPanel
import worlwindow.app.ui.components.BookStat
import worlwindow.app.ui.components.DictionaryBookHeader
import worlwindow.app.ui.screens.logs.LogViewerDialog

/**
 * 词典 Tab（需求 三 词典 Tab 1–7）：文件夹式导入、状态、排序、删除和词条列举；
 * 全局发音库入口；备份/导入入口（第 11 层）；外观设置入口（第 12 层）。
 */
@Composable
fun DictionaryScreen(viewModel: DictionaryViewModel = viewModel()) {
    val dictionaries by viewModel.dictionaries.collectAsStateWithLifecycle()
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val expandedEntries by viewModel.expandedEntries.collectAsStateWithLifecycle()
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val globalBritish by viewModel.globalBritish.collectAsStateWithLifecycle()
    val globalAmerican by viewModel.globalAmerican.collectAsStateWithLifecycle()
    val audioDialog by viewModel.audioDialog.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<DictionarySummary?>(null) }
    var pendingRename by remember { mutableStateOf<DictionarySummary?>(null) }
    var showAppearance by remember { mutableStateOf(false) }
    var showAudioLibrary by remember { mutableStateOf(false) }
    var showAllDictionaries by remember { mutableStateOf(false) }
    var showClearStep1 by remember { mutableStateOf(false) }
    var showClearStep2 by remember { mutableStateOf(false) }
    var showAudioClearConfirm by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    if (showLogs) {
        LogViewerDialog(onDismiss = { showLogs = false })
    }

    val folderPicker = rememberFolderPicker { treeUri ->
        if (treeUri != null) viewModel.setFolder(treeUri)
    }
    val requestStoragePermission = rememberStoragePermissionRequest { granted ->
        if (!granted) {
            viewModel.showStoragePermissionError()
            return@rememberStoragePermissionRequest
        }
        folderPicker()
    }

    // 全局发音库（需求 十.5）：每个口音三个库，点“第一/第二/第三发音库”选择文件夹；
    // 英式/美式按 MDD 文件名中的口音标记区分。
    var pendingLibrary by remember { mutableStateOf<Pair<Accent, Int>?>(null) }
    val libraryPicker = rememberFolderPicker { uri ->
        val target = pendingLibrary
        pendingLibrary = null
        if (uri != null && target != null) {
            viewModel.setGlobalAudioLibrary(target.first, target.second, uri)
        }
    }

    // 备份导出（ACTION_CREATE_DOCUMENT）与导入（ACTION_OPEN_DOCUMENT，第 11 层）。
    val createBackupFile = rememberCreateDocumentPicker(mimeType = "text/html") { uri ->
        if (uri != null) viewModel.exportBackup(uri) else viewModel.cancelExport()
    }
    val importPicker = rememberDocumentPicker(mimeTypes = arrayOf("text/html", "text/*", "*/*")) { uri ->
        if (uri != null) viewModel.importBackup(uri)
    }

    // 外观：图片背景选择（SAF，持久化 URI）。
    val backgroundPicker = rememberDocumentPicker(mimeTypes = arrayOf("image/*")) { uri ->
        viewModel.setAppearanceBackgroundImage(uri)
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    pendingRename?.let { dictionary ->
        RenameDictionaryDialog(
            dictionary = dictionary,
            onDismiss = { pendingRename = null },
            onConfirm = { newName ->
                viewModel.rename(dictionary.id, newName)
                pendingRename = null
            },
        )
    }

    pendingDelete?.let { dictionary ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除词典") },
            text = { Text("确定删除“${dictionary.name}”及其词条索引吗？全局单词学习进度会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(dictionary.id)
                    pendingDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }

    audioDialog?.let { dialog ->
        GlobalAudioLibraryDialog(
            state = dialog,
            onPickLibrary = { slot ->
                pendingLibrary = dialog.accent to slot
                libraryPicker()
            },
            onClear = viewModel::clearGlobalAudioLibraries,
            onDismiss = viewModel::closeGlobalAudioDialog,
        )
    }

    // 清除全部全局发音库：先确认再执行（图标在发音库栏右侧）。
    if (showAudioClearConfirm) {
        AlertDialog(
            onDismissRequest = { showAudioClearConfirm = false },
            title = { Text("清除全局发音库") },
            text = { Text("将清除英式与美式全部发音库设置，词典与学习进度不受影响。确定吗？") },
            confirmButton = {
                TextButton(onClick = {
                    showAudioClearConfirm = false
                    viewModel.clearAllGlobalAudioLibraries()
                }) { Text("清除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showAudioClearConfirm = false }) { Text("取消") }
            },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color.Transparent,
        // 透明容器推导不出内容色：暗色模式下不显式指定会退回黑色文字。
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.dictionary_title),
                    style = MaterialTheme.typography.headlineMedium,
                )
            }

            // ------------------------------------------------ 备份与导入（需求 十三）
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            createBackupFile(viewModel.prepareExport(dictionaryId = null))
                        },
                        enabled = !importing,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(AppIcons.BackupProgress, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.backup_all_progress), maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = importPicker,
                        enabled = !importing,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(AppIcons.ImportBackup, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.backup_import), maxLines = 1)
                    }
                }
            }

            item {
                Button(
                    onClick = requestStoragePermission,
                    enabled = !importing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(if (importing) "正在扫描导入…" else "选择词典文件夹")
                }
            }

            // ------------------------------------------- 外观设置（需求 三 词典 Tab 7）
            item {
                SectionHeader(
                    icon = AppIcons.Appearance,
                    title = stringResource(R.string.appearance_title),
                    expanded = showAppearance,
                    onToggle = { showAppearance = !showAppearance },
                )
            }
            if (showAppearance) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        AppearanceSettingsPanel(
                            appearance = appearance,
                            onBaseColor = viewModel::setAppearanceBaseColor,
                            onPickImage = backgroundPicker,
                            onClearImage = viewModel::clearAppearanceBackgroundImage,
                            onMaskOpacity = viewModel::setAppearanceMaskOpacity,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            // ------------------------------------------- 全局发音库（需求 十.5，可折叠）
            item {
                SectionHeader(
                    icon = AppIcons.AudioLibrary,
                    title = stringResource(R.string.global_audio_library_title),
                    expanded = showAudioLibrary,
                    onToggle = { showAudioLibrary = !showAudioLibrary },
                    // 清除入口靠右放在标题栏里，只保留一个安静的图标。
                    action = if (
                        globalBritish.any { it != null } || globalAmerican.any { it != null }
                    ) {
                        {
                            IconButton(onClick = { showAudioClearConfirm = true }) {
                                Icon(
                                    imageVector = AppIcons.ClearAudioLibrary,
                                    contentDescription = "清除全局发音库",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            if (showAudioLibrary) {
                item {
                    // 与上方“选择词典文件夹”同样的实心按钮，左右各占一半。
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { viewModel.openGlobalAudioDialog(Accent.BRITISH) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Text("英式")
                        }
                        Button(
                            onClick = { viewModel.openGlobalAudioDialog(Accent.AMERICAN) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Text("美式")
                        }
                    }
                }
            }

            // ------------------------------------------- 诊断与日志（单行入口，点击打开弹窗）
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { showLogs = true }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = AppIcons.Log,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "诊断与日志",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // ------------------------------------------- 百家词典（全部词典折叠为一栏）
            item {
                SectionHeader(
                    icon = AppIcons.TabDictionary,
                    title = "百家词典",
                    expanded = showAllDictionaries,
                    onToggle = { showAllDictionaries = !showAllDictionaries },
                    action = {
                        // 清除进度：两步确认（见下方弹窗），入口固定在栏目右侧；
                        // 用 onSurfaceVariant 静音，避免和标题、展开箭头抢视觉。
                        IconButton(onClick = { showClearStep1 = true }) {
                            Icon(
                                imageVector = AppIcons.Sparkle,
                                contentDescription = "清除进度",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                )
            }
            if (showAllDictionaries) {
                if (dictionaries.isEmpty()) {
                    item {
                        Text(
                            text = "尚未导入词典",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
                items(dictionaries, key = { it.id }) { dictionary ->
                    DictionaryCard(
                        dictionary = dictionary,
                        index = dictionaries.indexOfFirst { it.id == dictionary.id },
                        lastIndex = dictionaries.lastIndex,
                        importing = importing,
                        progress = progress[dictionary.id],
                        expanded = dictionary.id in expandedEntries,
                        entries = entries[dictionary.id],
                        onMoveUp = { viewModel.move(dictionary.id, moveUp = true) },
                        onMoveDown = { viewModel.move(dictionary.id, moveUp = false) },
                        onRename = { pendingRename = dictionary },
                        onDelete = { pendingDelete = dictionary },
                        onToggleEntries = { viewModel.toggleEntries(dictionary.id, dictionary.status) },
                    )
                }
            }
        }
    }

    // 清除学习进度：第一步说明影响，第二步再次确认（避免误触）。
    if (showClearStep1) {
        AlertDialog(
            onDismissRequest = { showClearStep1 = false },
            title = { Text("清除学习进度") },
            text = {
                Text(
                    "将删除所有单词的学习进度、熟悉度、复习计划与每日学习记录，" +
                        "并清空当前学习会话。词典与学习设置不受影响。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearStep1 = false
                    showClearStep2 = true
                }) { Text("继续") }
            },
            dismissButton = {
                TextButton(onClick = { showClearStep1 = false }) { Text("取消") }
            },
        )
    }
    if (showClearStep2) {
        AlertDialog(
            onDismissRequest = { showClearStep2 = false },
            title = { Text("再次确认") },
            text = { Text("清除后无法撤销（可用备份导入找回）。确定清除全部学习进度吗？") },
            confirmButton = {
                TextButton(onClick = {
                    showClearStep2 = false
                    viewModel.clearStudyProgress()
                }) { Text("确定清除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearStep2 = false }) { Text("取消") }
            },
        )
    }
}

/** 分组标题（图标 + 文字，可展开/收起；右侧可带一个独立操作按钮）。 */
@Composable
private fun SectionHeader(
    icon: ImageVector,
    title: String,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
    action: (@Composable () -> Unit)? = null,
    topPadding: Dp = 8.dp,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 统一整行可点区域（水波纹范围）：全宽、至少 48dp 高。
            .heightIn(min = 48.dp)
            .clickable(enabled = onToggle != null) { onToggle?.invoke() }
            .padding(top = topPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        action?.invoke()
        if (onToggle != null) {
            Icon(
                imageVector = if (expanded) AppIcons.MoveUp else AppIcons.MoveDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun DictionaryCard(
    dictionary: DictionarySummary,
    index: Int,
    lastIndex: Int,
    importing: Boolean,
    progress: Int?,
    expanded: Boolean,
    entries: List<EntryEntity>?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onToggleEntries: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        // 外框比书籍头部只多一点呼吸空间，避免红框显得比黄框大很多。
        Column(modifier = Modifier.padding(start = 7.dp, top = 12.dp, end = 7.dp, bottom = 0.dp)) {
            // 与学习 Tab 相同的书籍卡样式（参考图二），资源仅属于本词典。
            DictionaryBookHeader(
                title = dictionary.name,
                progress = when {
                    dictionary.status == ParseStatus.READY -> 1f
                    else -> (progress ?: 0) / 100f
                },
                stats = listOf(
                    BookStat("词条", "${dictionary.entryCount}"),
                    BookStat("状态", statusLabel(dictionary.status)),
                ),
                onChange = null,
                mdxUri = dictionary.mdxUri,
                coverFolderUri = dictionary.resourceFolderUri,
                // 百家词典的卡片不需要进度条（解析进度另有下方细条），高度固定为 79dp。
                showProgress = false,
                cardHeight = 83.dp,
                titleFontSize = 13.sp,
                // 黄框内全部内容相对黄框右移（学习 Tab 仍用默认 8dp）。
                contentStartPadding = 17.dp,
                titleOffsetX = 2.dp,
                // 封面上下留白各多 1dp。
                coverInset = 2.dp,
            )
            if (progress != null && dictionary.status == ParseStatus.PARSING) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "解析进度 $progress%",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 0.dp)
                    // 操作较多：窄屏可横向滚动，不会把按钮挤出屏幕。
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconTextButton(
                    icon = AppIcons.Rename,
                    text = "改名",
                    onClick = onRename,
                    enabled = !importing,
                )
                IconTextButton(
                    icon = AppIcons.MoveUp,
                    text = "上移",
                    onClick = onMoveUp,
                    enabled = !importing && index > 0,
                )
                IconTextButton(
                    icon = AppIcons.MoveDown,
                    text = "下移",
                    onClick = onMoveDown,
                    enabled = !importing && index < lastIndex,
                )
                // 删除为危险操作：警示色，形状与其他按钮统一（需求 14.10）。
                IconTextButton(
                    icon = AppIcons.DeleteDictionary,
                    text = "删除",
                    onClick = onDelete,
                    enabled = !importing,
                    danger = true,
                )
                if (dictionary.status == ParseStatus.READY) {
                    TextButton(onClick = onToggleEntries) { Text(if (expanded) "收起" else "词条") }
                }
            }
            if (expanded) {
                Spacer(Modifier.height(4.dp))
                when {
                    entries == null -> Text("正在读取词条…", style = MaterialTheme.typography.bodySmall)
                    entries.isEmpty() -> Text("无", style = MaterialTheme.typography.bodySmall)
                    else -> EntryPreview(entries, dictionary.entryCount)
                }
            }
        }
    }
}

/** 重命名词典：只改显示名，原始文件名（sourceName）保持不变。 */
@Composable
private fun RenameDictionaryDialog(
    dictionary: DictionarySummary,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(dictionary.id) { mutableStateOf(dictionary.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名词典") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("显示名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "新名称会应用到学习、查词、详情等所有页面；词典文件本身不变。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 图标 + 文字的文字按钮（统一线性图标风格）。 */
@Composable
private fun IconTextButton(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    danger: Boolean = false,
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 6.dp),
        modifier = Modifier.height(29.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, color = color, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun EntryPreview(entries: List<EntryEntity>, totalCount: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        entries.forEach { entry ->
            Column {
                Text(entry.word, style = MaterialTheme.typography.bodyMedium)
                val detail = listOfNotNull(
                    entry.partOfSpeech,
                    entry.phoneticUk?.let { "英 /$it/" },
                    entry.phoneticUs?.let { "美 /$it/" },
                ).joinToString("  ")
                if (detail.isNotBlank()) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (totalCount > entries.size) {
            Text(
                "仅预览前 ${entries.size} 条，共 $totalCount 条",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun statusLabel(status: ParseStatus): String = when (status) {
    ParseStatus.PENDING -> "等待解析"
    ParseStatus.PARSING -> "正在解析"
    ParseStatus.READY -> "解析完成"
    ParseStatus.FAILED -> "解析失败"
}
