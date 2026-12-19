package worlwindow.app.ui.screens.dictionary

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.R
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.ui.common.rememberCreateDocumentPicker
import worlwindow.app.ui.common.rememberDocumentPicker
import worlwindow.app.ui.common.rememberFolderPicker
import worlwindow.app.ui.common.rememberMultipleDocumentsPicker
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
    val folderUri by viewModel.folderUri.collectAsStateWithLifecycle()
    val globalBritishUri by viewModel.globalBritishUri.collectAsStateWithLifecycle()
    val globalAmericanUri by viewModel.globalAmericanUri.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<DictionarySummary?>(null) }
    var pendingRename by remember { mutableStateOf<DictionarySummary?>(null) }
    var pendingMdx by remember { mutableStateOf<Uri?>(null) }
    var showSingleFileImport by remember { mutableStateOf(false) }
    var showAppearance by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    if (showLogs) {
        LogViewerDialog(onDismiss = { showLogs = false })
    }

    val folderPicker = rememberFolderPicker { treeUri ->
        if (treeUri != null) viewModel.setFolder(treeUri)
    }
    val mddPicker = rememberMultipleDocumentsPicker { mddUris ->
        pendingMdx?.let { mdxUri -> viewModel.import(mdxUri, mddUris) }
        pendingMdx = null
    }
    val mdxPicker = rememberDocumentPicker { mdxUri ->
        if (mdxUri != null) {
            pendingMdx = mdxUri
            mddPicker()
        }
    }
    val requestStoragePermission = rememberStoragePermissionRequest { granted ->
        if (!granted) {
            viewModel.showStoragePermissionError()
            return@rememberStoragePermissionRequest
        }
        if (showSingleFileImport) {
            showSingleFileImport = false
            mdxPicker()
        } else {
            folderPicker()
        }
    }

    // 全局发音库（需求 十.5）：选择词典文件夹，自动读取其中全部 MDD；
    // 英式/美式按 MDD 文件名中的口音标记区分，同一文件夹可同时选择。
    val britishLibraryPicker = rememberFolderPicker { uri ->
        if (uri != null) viewModel.setGlobalBritishLibrary(uri)
    }
    val americanLibraryPicker = rememberFolderPicker { uri ->
        if (uri != null) viewModel.setGlobalAmericanLibrary(uri)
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
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(AppIcons.BackupProgress, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.backup_all_progress), maxLines = 1)
                    }
                    OutlinedButton(onClick = importPicker, enabled = !importing, modifier = Modifier.weight(1f)) {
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
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (importing) "正在扫描导入…" else "选择词典文件夹")
                }
            }
            item {
                Text(
                    text = folderUri?.let { "词典文件夹：${folderDisplayName(it)}" }
                        ?: "选择一个文件夹，其中的全部 MDX/MDD 会自动识别为词典",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                Text(
                    text = "多 MDD 词典：与 MDX 同名的 base.mdd、base.1.mdd… 会按卷号自动合并，" +
                        "详情页的图片、发音等资源依次在各分卷中查找；" +
                        "不同名的 MDD 不会被当作该词典的分卷。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (folderUri != null) {
                item {
                    TextButton(
                        onClick = { viewModel.rescanFolder() },
                        enabled = !importing,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("重新扫描文件夹") }
                }
            }
            item {
                TextButton(
                    onClick = {
                        showSingleFileImport = true
                        requestStoragePermission()
                    },
                    enabled = !importing,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("导入单个词典文件（MDX + MDD）") }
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

            // ------------------------------------------- 全局发音库（需求 十.5）
            item {
                SectionHeader(
                    icon = AppIcons.AudioLibrary,
                    title = stringResource(R.string.global_audio_library_title),
                    expanded = true,
                    onToggle = null,
                )
            }
            item {
                TextButton(
                    onClick = britishLibraryPicker,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        globalBritishUri?.let { "英式全局发音库文件夹：${audioLibraryName(it)}" }
                            ?: "选择英式全局发音库文件夹（自动读取全部 MDX/MDD）",
                    )
                }
            }
            item {
                TextButton(
                    onClick = americanLibraryPicker,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        globalAmericanUri?.let { "美式全局发音库文件夹：${audioLibraryName(it)}" }
                            ?: "选择美式全局发音库文件夹（自动读取全部 MDX/MDD）",
                    )
                }
            }
            item {
                Text(
                    text = "全局发音库选择的是词典文件夹：软件自动读取其中全部 MDX/MDD 词典。" +
                        "点卡片发音按钮时，用单词在词典自己的词条中查出发音引用，再按同名 MDD 取音频，" +
                        "不依赖不同词典的命名规则。MDD 文件名含 uk / br / bre / rp / gb 的归英式，" +
                        "含 us / ame / ga 的归美式，无口音标记的作为两种口音通用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (globalBritishUri != null || globalAmericanUri != null) {
                item {
                    TextButton(
                        onClick = {
                            viewModel.setGlobalBritishLibrary(null)
                            viewModel.setGlobalAmericanLibrary(null)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("清除全局发音库") }
                }
            }

            // ------------------------------------------- 诊断日志（排查故障用）
            item {
                SectionHeader(
                    icon = AppIcons.Search,
                    title = "诊断与日志",
                    expanded = true,
                    onToggle = null,
                )
            }
            item {
                TextButton(
                    onClick = { showLogs = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("查看运行日志 / 上次崩溃记录") }
            }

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
                    onBackup = {
                        createBackupFile(viewModel.prepareExport(dictionary.id))
                    },
                )
            }
        }
    }
}

/** 分组标题（图标 + 文字，可展开/收起）。 */
@Composable
private fun SectionHeader(
    icon: ImageVector,
    title: String,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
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
        if (onToggle != null) {
            TextButton(onClick = onToggle, contentPadding = PaddingValues(4.dp)) {
                Icon(
                    imageVector = if (expanded) AppIcons.MoveUp else AppIcons.MoveDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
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
    onBackup: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp)) {
            // 与学习 Tab 相同的书籍卡样式（参考图二），资源仅属于本词典。
            DictionaryBookHeader(
                title = dictionary.name,
                coverText = dictionary.name,
                day = null,
                progress = when {
                    dictionary.status == ParseStatus.READY -> 1f
                    else -> (progress ?: 0) / 100f
                },
                stats = listOf(
                    BookStat("词条", "${dictionary.entryCount}"),
                    BookStat("状态", statusLabel(dictionary.status)),
                ),
                onChange = null,
                resourceFolderUri = dictionary.resourceFolderUri,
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
                    .padding(top = 10.dp)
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
                IconTextButton(
                    icon = AppIcons.BackupProgress,
                    text = stringResource(R.string.backup_dictionary_progress),
                    onClick = onBackup,
                    enabled = !importing,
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
    TextButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, color = color, maxLines = 1)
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

/** 从 SAF 树 URI 提取可读的文件夹显示名。 */
private fun folderDisplayName(treeUri: String): String =
    Uri.decode(treeUri)
        .removeSuffix("/")
        .substringAfterLast('/')
        .substringAfterLast(':')
        .ifBlank { treeUri }

/** 从 SAF 树/文件 URI 提取发音库文件夹显示名（全局发音库入口）。 */
private fun audioLibraryName(uri: String): String =
    folderDisplayName(uri)
