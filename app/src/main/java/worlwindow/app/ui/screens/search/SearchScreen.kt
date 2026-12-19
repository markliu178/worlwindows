package worlwindow.app.ui.screens.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.R
import worlwindow.app.data.settings.DarkMode
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.domain.search.SearchEntry
import worlwindow.app.domain.search.SearchResultGroup

/**
 * 查词首页（需求 三.1–三.6）。
 *
 * Logo 居中、搜索框固定在页面中部；未查询时展示搜索历史，
 * 查询后按词典 priority 分组展示，默认展开前 3 本。
 */
@Composable
fun SearchScreen(
    onOpenWord: (dictionaryId: String, word: String) -> Unit,
    viewModel: SearchViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val groups = state.groups
    val darkMode by viewModel.darkMode.collectAsStateWithLifecycle()
    var themeMenuExpanded by remember { mutableStateOf(false) }

    // 确认键搜索：直接打开首条命中（最高优先级词典的第一条），无需在结果列表里选词典。
    // 先消费再导航，从详情返回后不会再次自动打开。
    LaunchedEffect(state.pendingOpen) {
        val request = state.pendingOpen ?: return@LaunchedEffect
        viewModel.consumeOpenRequest()
        onOpenWord(request.dictionaryId, request.word)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
    ) {
        // 标题居中，右上角是夜间模式开关（跟随系统 / 浅色 / 深色）。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 40.dp),
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                IconButton(onClick = { themeMenuExpanded = true }) {
                    Icon(
                        imageVector = when (darkMode) {
                            DarkMode.SYSTEM -> AppIcons.AutoMode
                            DarkMode.LIGHT -> AppIcons.LightMode
                            DarkMode.DARK -> AppIcons.DarkMode
                        },
                        contentDescription = "夜间模式",
                    )
                }
                DropdownMenu(
                    expanded = themeMenuExpanded,
                    onDismissRequest = { themeMenuExpanded = false },
                ) {
                    listOf(
                        DarkMode.SYSTEM to "跟随系统",
                        DarkMode.LIGHT to "浅色",
                        DarkMode.DARK to "深色",
                    ).forEach { (mode, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (mode) {
                                        DarkMode.SYSTEM -> AppIcons.AutoMode
                                        DarkMode.LIGHT -> AppIcons.LightMode
                                        DarkMode.DARK -> AppIcons.DarkMode
                                    },
                                    contentDescription = null,
                                )
                            },
                            trailingIcon = {
                                if (mode == darkMode) Text("✓")
                            },
                            onClick = {
                                viewModel.setDarkMode(mode)
                                themeMenuExpanded = false
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = {
                IconButton(onClick = {
                    viewModel.submit()
                    keyboardController?.hide()
                    focusManager.clearFocus()
                }) {
                    Icon(AppIcons.Search, contentDescription = null)
                }
            },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = viewModel::reset) {
                        Icon(
                            AppIcons.Close,
                            contentDescription = stringResource(R.string.search_clear_query),
                        )
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    viewModel.submit()
                    keyboardController?.hide()
                    focusManager.clearFocus()
                },
            ),
        )
        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(if (groups == null) 0.9f else 2.4f),
        ) {
            when {
                state.searching -> LoadingIndicator()
                groups == null -> SearchHistory(
                    history = history,
                    onSelect = { word -> viewModel.submit(word) },
                    onRemove = viewModel::removeHistory,
                    onClear = viewModel::clearHistory,
                )
                groups.isEmpty() -> NoResult()
                else -> SearchResultList(
                    groups = groups,
                    expandedDictionaryIds = state.expandedDictionaryIds,
                    onToggle = viewModel::toggleGroup,
                    onOpenWord = onOpenWord,
                )
            }
        }
    }
}

@Composable
private fun LoadingIndicator() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun NoResult() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = stringResource(R.string.search_no_result),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SearchHistory(
    history: List<String>,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.search_history),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (history.isNotEmpty()) {
                TextButton(onClick = onClear) {
                    Icon(AppIcons.ClearHistory, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.search_clear_all))
                }
            }
        }
        if (history.isEmpty()) {
            Text(
                text = stringResource(R.string.search_history_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(history, key = { it }) { word ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(word) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = word,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 4.dp),
                        )
                        IconButton(onClick = { onRemove(word) }) {
                            Icon(
                                AppIcons.Delete,
                                contentDescription = stringResource(R.string.search_delete),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultList(
    groups: List<SearchResultGroup>,
    expandedDictionaryIds: Set<String>,
    onToggle: (String) -> Unit,
    onOpenWord: (dictionaryId: String, word: String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        groups.forEach { group ->
            item(key = "group:${group.dictionaryId}") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onToggle(group.dictionaryId) }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = group.dictionaryName,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = group.entries.size.toString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (group.dictionaryId in expandedDictionaryIds) {
                            AppIcons.MoveUp
                        } else {
                            AppIcons.MoveDown
                        },
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (group.dictionaryId in expandedDictionaryIds) {
                itemsIndexed(
                    items = group.entries,
                    key = { index, entry -> "entry:${group.dictionaryId}:$index:${entry.word}" },
                ) { _, entry ->
                    EntryRow(
                        entry = entry,
                        onClick = { onOpenWord(group.dictionaryId, entry.word) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: SearchEntry, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = entry.word,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
        )
        val meta = listOfNotNull(
            entry.partOfSpeech,
            entry.phoneticUk?.let { "英 /$it/" },
            entry.phoneticUs?.let { "美 /$it/" },
        ).joinToString("  ")
        if (meta.isNotBlank()) {
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        entry.definitions.firstOrNull()?.let { definition ->
            Text(
                text = definition,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
