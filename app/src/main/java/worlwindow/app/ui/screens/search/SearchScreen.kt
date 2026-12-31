package worlwindow.app.ui.screens.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.R
import worlwindow.app.data.settings.DarkMode
import worlwindow.app.domain.search.SearchEntry
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.ColorfulWordmark
import worlwindow.app.ui.components.RainbowSearchIcon
import worlwindow.app.ui.theme.rememberBrandPalette
import kotlin.math.roundToInt

/**
 * 查词首页（需求 三.1–三.6）。
 *
 * Logo 居中、搜索框固定在页面中部；未查询时展示搜索历史，
 * 查询后展示扁平、去重的结果列表（不按词典分组）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    onOpenWord: (dictionaryId: String, word: String) -> Unit,
    viewModel: SearchViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    // 顶部搜索区的展开进度：直接跟系统键盘动画走，而不是“布尔值 + 固定时长 tween”。
    val imeProgress = rememberImeProgress()
    val ime = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    // 键盘是否还在屏幕上（含收起动画）。用 derivedStateOf 包一层：inset 每帧都在变，
    // 但布尔结果只在真正显示/隐藏时变化，避免每帧重组。
    val imeVisible by remember(ime, density) {
        derivedStateOf { ime.getBottom(density) > 0 }
    }
    // 键盘开始收起：ime 还没归零，但动画目标已经是 0。
    val imeHiding by remember(ime, imeTarget, density) {
        derivedStateOf {
            ime.getBottom(density) > 0 && imeTarget.getBottom(density) == 0
        }
    }
    val results = state.results
    val darkMode by viewModel.darkMode.collectAsStateWithLifecycle()
    // 明暗切换按钮的品牌强调色（浅/深底自动切板，不依赖用户自定义底色）。
    val brandPalette = rememberBrandPalette()
    var themeMenuExpanded by remember { mutableStateOf(false) }
    // 搜索框是否点开：只有点开时才列出搜索历史；点外面或按返回键收起。
    var searchBoxFocused by remember { mutableStateOf(false) }

    BackHandler(enabled = searchBoxFocused) {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    // 离开查词页（进入详情等）时就清空输入与联想并失焦：
    // 清空发生在页面不可见时，用户回到查词 Tab 看到的是干净页面。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                focusManager.clearFocus()
                keyboardController?.hide()
                searchBoxFocused = false
                viewModel.reset()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 键盘一开始收起就失焦（与收起动画同步）：光标离开搜索框，搜索历史随之收起。
    LaunchedEffect(imeHiding) {
        if (imeHiding) focusManager.clearFocus()
    }

    // 确认键搜索：只有精确命中才直接打开。先消费再导航，从详情返回后不会再次自动打开。
    LaunchedEffect(state.pendingOpen) {
        val request = state.pendingOpen ?: return@LaunchedEffect
        viewModel.consumeOpenRequest()
        // 导航前先清空 UI 并收起键盘，返回查词页时不会看到清空过程。
        keyboardController?.hide()
        focusManager.clearFocus()
        searchBoxFocused = false
        viewModel.reset()
        onOpenWord(request.dictionaryId, request.word)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            // 点搜索框以外的地方收起键盘与搜索历史。
            .pointerInput(Unit) {
                detectTapGestures(onTap = { focusManager.clearFocus() })
            },
    ) {
        // 顶部区域高度跟随键盘动画进度：展开时收缩到状态栏下方，收起时回到原位置。
        val collapsedTopPx = with(density) { (maxHeight * CollapsedTopFraction).toPx() }
        val expandedTopPx = with(density) { 44.dp.toPx() }
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    // 在布局阶段读取进度：与键盘同帧移动，且不触发每帧重组。
                    .layout { measurable, constraints ->
                        val fraction = imeProgress.value
                        val height =
                            (collapsedTopPx + (expandedTopPx - collapsedTopPx) * fraction)
                                .roundToInt()
                        val placeable = measurable.measure(
                            constraints.copy(minHeight = height, maxHeight = height),
                        )
                        layout(placeable.width, height) { placeable.place(0, 0) }
                    },
            ) {
                // 夜间模式开关固定右上角（跟随系统 / 浅色 / 深色）。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 40.dp)
                        .graphicsLayer { alpha = 1f - imeProgress.value },
                ) {
                    IconButton(
                        onClick = { themeMenuExpanded = true },
                        enabled = !imeVisible,
                        // 图标用品牌蓝（与字标 W、放大镜手柄同色，浅/深底自动切板），
                        // 圆底用同色淡叠层；不依赖用户自定义底色，任何底色上都成立。
                        colors = IconButtonDefaults.iconButtonColors(
                            contentColor = brandPalette.blue,
                        ),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(brandPalette.blue.copy(alpha = 0.08f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = when (darkMode) {
                                    DarkMode.SYSTEM -> AppIcons.AutoMode
                                    DarkMode.LIGHT -> AppIcons.LightMode
                                    DarkMode.DARK -> AppIcons.DarkMode
                                },
                                contentDescription = "夜间模式",
                                modifier = Modifier.size(20.dp),
                            )
                        }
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
                // 品牌标题贴近搜索框上方（参照 Google 首页布局），逐字母多色。
                // 字号 42sp（字标帽高约 30dp ≈ 搜索框 46.6dp 的 0.65），
                // 字标基线到搜索框上缘留约 20dp（≈ 框高的 0.43）；
                // 行盒底部到基线约 5dp，所以这里 padding 取 15dp，视觉间距正好 20dp。
                ColorfulWordmark(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 15.dp)
                        .graphicsLayer { alpha = 1f - imeProgress.value },
                )
            }
            CompactSearchBar(
                query = state.query,
                onQueryChange = viewModel::onQueryChange,
                onSubmit = { viewModel.submit() },
                onClear = viewModel::reset,
                onFocusChanged = { focused ->
                    searchBoxFocused = focused
                    if (!focused) keyboardController?.hide()
                },
            )
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(if (results == null) 0.9f else 2.4f),
            ) {
                when {
                    // 已有结果时继续显示旧列表，新结果返回后原地替换，避免按键闪烁。
                    results == null && state.searching -> LoadingIndicator()
                    results == null -> if (searchBoxFocused) {
                        SearchHistory(
                            history = history,
                            onSelect = { word -> viewModel.submit(word) },
                            onRemove = viewModel::removeHistory,
                            onClear = viewModel::clearHistory,
                        )
                    }
                    results.isEmpty() -> NoResult()
                    else -> SearchResultList(
                        results = results,
                        onOpenWord = { entry ->
                            viewModel.recordHistory(entry.word)
                            // 在导航前清空，保证从详情返回后搜索框干净且无清空过程。
                            keyboardController?.hide()
                            focusManager.clearFocus()
                            searchBoxFocused = false
                            viewModel.reset()
                            onOpenWord(entry.dictionaryId, entry.word)
                        },
                    )
                }
            }
        }
    }
}

/**
 * IME 动画进度（0 = 完全收起，1 = 完全展开）。
 *
 * 直接使用系统键盘动画的逐帧 inset，而不是“布尔值 + 固定时长 tween”：
 * 键盘一开始收起进度就下降，搜索框不会等键盘收完再回弹。
 * 读取进度的地方（布局 / 绘制）在调用侧，这里只提供 State，不主动重组。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun rememberImeProgress(): State<Float> {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val source = WindowInsets.imeAnimationSource
    val target = WindowInsets.imeAnimationTarget
    return remember(ime, source, target, density) {
        derivedStateOf {
            val current = ime.getBottom(density).toFloat()
            val from = source.getBottom(density).toFloat()
            val to = target.getBottom(density).toFloat()
            // source/target 是本次动画的两端，取最大值即键盘完全展开时的高度。
            val full = maxOf(current, from, to)
            if (full <= 0f) 0f else (current / full).coerceIn(0f, 1f)
        }
    }
}

/**
 * 紧凑搜索框：固定 [SearchBarHeight] 高度的胶囊，内部用 [BasicTextField]。
 *
 * Material3 的 TextField 自带上下各 16dp 内容边距，压到 46.6dp 会把文字裁掉；
 * BasicTextField 由我们自己布局，行高与垂直居中都可控，窄框也不会遮字。
 */
@Composable
private fun CompactSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(SearchBarHeight),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        // 深色模式没有投影，加一圈很淡的中性描边，让胶囊在任意底色上都有边界。
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onSubmit),
                contentAlignment = Alignment.Center,
            ) {
                RainbowSearchIcon(modifier = Modifier.size(24.dp))
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .onFocusChanged { onFocusChanged(it.isFocused) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = 20.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
            )
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClear),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        AppIcons.Close,
                        contentDescription = stringResource(R.string.search_clear_query),
                        modifier = Modifier.size(18.dp),
                    )
                }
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
    // 没有历史时整块不显示（不显示空标题与“暂无搜索记录”）。
    if (history.isEmpty()) return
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
            // 只留图标并靠右：文字放进无障碍描述里。
            IconButton(onClick = onClear) {
                Icon(
                    AppIcons.ClearHistory,
                    contentDescription = stringResource(R.string.search_clear_all),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            itemsIndexed(history, key = { index, word -> "$index:$word" }) { _, word ->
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

/** 扁平结果列表：同一单词只会出现一次，不再有词典分组标题。 */
@Composable
private fun SearchResultList(
    results: List<SearchEntry>,
    onOpenWord: (SearchEntry) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        itemsIndexed(
            items = results,
            key = { index, entry -> "entry:$index:${entry.dictionaryId}:${entry.word}" },
        ) { _, entry ->
            EntryRow(entry = entry, onClick = { onOpenWord(entry) })
        }
    }
}

@Composable
private fun EntryRow(entry: SearchEntry, onClick: () -> Unit) {
    // 预览只保留“单词 + 一行摘要”，行高压到最低，详细内容进详情页看。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(
            text = entry.word,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val summary = entry.definitions.firstOrNull() ?: entry.partOfSpeech
        if (!summary.isNullOrBlank()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 搜索框高度：有意做窄的外观参数，只改这一处即可整体调整。 */
private val SearchBarHeight = 46.6.dp

/** 收起布局时顶部区域占屏幕高度的比例（决定搜索框位置）。 */
private const val CollapsedTopFraction = 0.58f
