package worlwindow.app.ui.screens.dictionary

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.R
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.ui.common.rememberDocumentPicker
import worlwindow.app.ui.common.rememberFolderPicker
import worlwindow.app.ui.common.rememberMultipleDocumentsPicker
import worlwindow.app.ui.common.rememberStoragePermissionRequest

/** 词典 Tab：文件夹式导入、状态、排序、删除和词条列举。 */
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
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val expandedEntries by viewModel.expandedEntries.collectAsStateWithLifecycle()
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val folderUri by viewModel.folderUri.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<DictionarySummary?>(null) }
    var pendingMdx by remember { mutableStateOf<Uri?>(null) }
    var showSingleFileImport by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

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

    // 全局发音库（需求 十.5）：分别指定英式/美式全局 MDD，SAF 持久化 URI。
    val britishLibraryPicker = rememberDocumentPicker { uri ->
        viewModel.setGlobalBritishLibrary(uri)
    }
    val americanLibraryPicker = rememberDocumentPicker { uri ->
        viewModel.setGlobalAmericanLibrary(uri)
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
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

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { innerPadding ->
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
            // 全局发音库入口（需求 三 词典 Tab 6、十.5）。
            item {
                Text(
                    text = stringResource(R.string.global_audio_library_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item {
                TextButton(
                    onClick = britishLibraryPicker,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        globalBritishUri?.let { "英式全局发音库：${audioLibraryName(it)}" }
                            ?: "选择英式全局发音库 MDD",
                    )
                }
            }
            item {
                TextButton(
                    onClick = americanLibraryPicker,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        globalAmericanUri?.let { "美式全局发音库：${audioLibraryName(it)}" }
                            ?: "选择美式全局发音库 MDD",
                    )
                }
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
                    onDelete = { pendingDelete = dictionary },
                    onToggleEntries = { viewModel.toggleEntries(dictionary.id, dictionary.status) },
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
    onDelete: () -> Unit,
    onToggleEntries: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(dictionary.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "状态：${statusLabel(dictionary.status)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (dictionary.status == ParseStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Text("${dictionary.entryCount} 条", style = MaterialTheme.typography.bodyMedium)
            }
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
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = onMoveUp, enabled = !importing && index > 0) { Text("上移") }
                TextButton(onClick = onMoveDown, enabled = !importing && index < lastIndex) { Text("下移") }
                TextButton(onClick = onDelete, enabled = !importing) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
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
        .ifBlank { treeUri }

/** 从 SAF 文件 URI 提取发音库文件显示名（第 9 层全局发音库入口）。 */
private fun audioLibraryName(uri: String): String =
    Uri.decode(uri)
        .removeSuffix("/")
        .substringAfterLast('/')
        .ifBlank { uri }
