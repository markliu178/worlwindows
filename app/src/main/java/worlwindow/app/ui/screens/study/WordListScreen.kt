package worlwindow.app.ui.screens.study

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.BookStat
import worlwindow.app.ui.components.DictionaryBookHeader
import worlwindow.app.ui.components.FamiliarityNumberBadge
import kotlin.random.Random

/**
 * 词表页：从学习 Tab 的词典卡进入。
 *
 * 第一行保留词典卡；第二行是排序、模式与典集；下方为全局进度单词列表。
 * 作为独立路由展示（底部 Tab 不保留），返回由系统返回键完成。
 */
@Composable
fun WordListScreen(
    viewModel: StudyViewModel,
    onBack: () -> Unit,
    onOpenDetail: (word: String, dictionaryId: String?) -> Unit,
    onStartReview: () -> Unit,
    onOpenExampleStudy: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val rows by viewModel.wordRows.collectAsStateWithLifecycle()
    val rowsLoading by viewModel.wordRowsLoading.collectAsStateWithLifecycle()
    val sort by viewModel.wordListSort.collectAsStateWithLifecycle()
    val wordListMode by viewModel.wordListMode.collectAsStateWithLifecycle()
    var showDictionaryPicker by remember { mutableStateOf(false) }
    var showExampleDictionaries by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    // 两个模式按钮共用同一套取色：保留主题色的饱和度与明度，随机色相与填充透明度。
    // 按钮2 每次进入页面随机一次；按钮1 随状态切换重新随机一次。
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val exampleButtonColor = remember(primaryColor) {
        jitterColor(primaryColor, Random.Default)
    }
    val exampleButtonAlpha = remember { randomButtonAlpha() }
    val modeButtonColor = remember(wordListMode, primaryColor) {
        jitterColor(primaryColor, Random.Default)
    }
    val modeButtonAlpha = remember(wordListMode) { randomButtonAlpha() }

    // 排序切换后列表回到最上方。
    LaunchedEffect(sort) {
        if (rows.isNotEmpty()) listState.scrollToItem(0)
    }

    BackHandler(onBack = onBack)

    // 每次进入词表页默认“卡片复习”；页面存活期间的切换由 ViewModel 保持。
    LaunchedEffect(Unit) {
        viewModel.setWordListMode(WordListMode.CARD_REVIEW)
        viewModel.onWordListResumed()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.onWordListResumed()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showDictionaryPicker) {
        DictionaryPickerDialog(
            state = state,
            onSelect = { id ->
                viewModel.selectDictionary(id)
                showDictionaryPicker = false
            },
            onDismiss = { showDictionaryPicker = false },
        )
    }

    if (showExampleDictionaries) {
        val selected = settings.exampleDictionaryIds
            ?: setOfNotNull(settings.studyDictionaryId)
        ExampleDictionaryDialog(
            dictionaries = state.dictionaries,
            selected = selected,
            onToggle = { id ->
                viewModel.setExampleDictionaryIds(
                    if (id in selected) selected - id else selected + id,
                )
            },
            onDismiss = { showExampleDictionaries = false },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val dictionary = state.selectedDictionary
        if (dictionary != null) {
            DictionaryBookHeader(
                title = dictionary.name,
                progress = if (state.totalWords > 0) {
                    state.masteredWords.toFloat() / state.totalWords
                } else {
                    0f
                },
                todayProgress = if (state.b > 0) state.a.toFloat() / state.b else 0f,
                stats = listOf(
                    BookStat("学习中", "${(state.learnedWords - state.masteredWords).coerceAtLeast(0)}"),
                    BookStat("已掌握", "${state.masteredWords}"),
                    BookStat("未学", "${state.filteredUnlearned}"),
                ),
                onChange = { showDictionaryPicker = true },
                mdxUri = dictionary.mdxUri,
                coverFolderUri = dictionary.resourceFolderUri,
                cardHeight = 108.dp,
                coverInset = 11.dp,
                titleOffsetX = 6.dp,
            )
        }

        // 第二行：两侧文字贴边，两个模式按钮整体居中。
        Box(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (sort == WordListSort.ALPHABETICAL) "字母" else "先后",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.31f),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clickable {
                        viewModel.setWordListSort(
                            if (sort == WordListSort.ALPHABETICAL) {
                                WordListSort.RECENT
                            } else {
                                WordListSort.ALPHABETICAL
                            },
                        )
                    },
            )
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ModeButton(
                    text = when (wordListMode) {
                        WordListMode.CARD_REVIEW -> "卡片复习"
                        WordListMode.DETAIL -> "单词详情"
                        WordListMode.DICTATION -> "听写练习"
                    },
                    color = modeButtonColor,
                    contentColor = primaryColor,
                    fillAlpha = modeButtonAlpha,
                    onClick = { viewModel.cycleWordListMode() },
                )
                ModeButton(
                    text = "例句学习",
                    color = exampleButtonColor,
                    contentColor = tertiaryColor,
                    fillAlpha = exampleButtonAlpha,
                    onClick = {
                        // 保持默认的“卡片复习”，退出例句学习后不跳回其它模式。
                        viewModel.setWordListMode(WordListMode.CARD_REVIEW)
                        onOpenExampleStudy()
                    },
                )
            }
            Text(
                text = "典集",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.31f),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clickable { showExampleDictionaries = true },
            )
        }

        if (rowsLoading && rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "还没有学过的单词",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(rows, key = { it.wordKey }) { row ->
                    WordRow(
                        row = row,
                        onClick = {
                            when (wordListMode) {
                                WordListMode.DETAIL -> {
                                    // 词表进详情默认打开第一个词典（按词典优先级），
                                    // 而不是该行释义来源的词典。
                                    onOpenDetail(row.displayWord, null)
                                }
                                WordListMode.DICTATION -> {
                                    if (viewModel.prepareDictation(row.wordKey)) onStartReview()
                                }
                                WordListMode.CARD_REVIEW -> {
                                    if (viewModel.prepareTemporaryReview(row.wordKey)) onStartReview()
                                }
                            }
                        },
                        onPronounce = {
                            viewModel.pronounceWord(row.wordKey, row.displayWord)
                        },
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                }
            }
        }
    }
}

/** 只在色相（图1 彩带的横向）上随机：饱和度与明度完全保留源色。 */
private fun jitterColor(base: Color, random: Random): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(base.toArgb(), hsv)
    hsv[0] = random.nextFloat() * 360f
    return Color.hsv(hsv[0], hsv[1], hsv[2])
}

/** 模式按钮填充透明度：21% 上下浮动 12 个百分点（9%–33%）。 */
private fun randomButtonAlpha(): Float =
    (0.21f + (Random.Default.nextFloat() - 0.5f) * 0.24f).coerceIn(0.09f, 0.33f)

/** 主题色填充的模式按钮：填充色、文字色与透明度由调用方给出。 */
@Composable
private fun ModeButton(
    text: String,
    color: Color,
    contentColor: Color,
    fillAlpha: Float,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = fillAlpha),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/** 一行：喇叭、单词、首条释义（30% 透明度）、熟悉度数字徽标。 */
@Composable
private fun WordRow(
    row: WordListRow,
    onClick: () -> Unit,
    onPronounce: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPronounce, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = AppIcons.Pronounce,
                contentDescription = "发音",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = row.displayWord,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 150.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = row.definition,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        FamiliarityNumberBadge(familiarity = row.familiarity)
    }
}

/** 典集：多选词典，左侧圆圈填主题色表示选中。 */
@Composable
private fun ExampleDictionaryDialog(
    dictionaries: List<DictionarySummary>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ready = dictionaries.filter { it.status == ParseStatus.READY }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("典集") },
        text = {
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                if (ready.isEmpty()) {
                    item {
                        Text(
                            text = "暂无可用词典",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(ready, key = { it.id }) { dictionary ->
                    val checked = dictionary.id in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(dictionary.id) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                .background(
                                    if (checked) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        Color.Transparent
                                    },
                                ),
                        )
                        Text(
                            text = dictionary.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
