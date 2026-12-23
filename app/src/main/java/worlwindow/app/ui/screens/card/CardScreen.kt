package worlwindow.app.ui.screens.card

import android.content.Context
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import android.os.Build
import android.os.SystemClock
import worlwindow.app.R
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.domain.search.SearchEntry
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.RainbowSearchIcon
import worlwindow.app.ui.components.SearchCollapseRow
import worlwindow.app.ui.components.StudyQuickButtons
import worlwindow.app.ui.components.SwipeableStudyCard
import worlwindow.app.ui.components.WordCard
import worlwindow.app.ui.common.rememberNotificationPermissionRequest
import kotlin.math.abs

/** 黄金分割比：未输入时 a/b 的水平位置（约 38.2% 处，中间偏左）。 */
private const val GoldenRatio = 0.618f

/** 卡片页搜索放大镜的单色（纯蓝）。 */
private val SearchBlue = Color(0xFF4285F4)

/**
 * 学习卡片页（第 7 层竖屏 + 第 8 层横屏分发）。
 *
 * - 竖屏（需求 七 竖屏布局 1–8）：顶部搜索框 a/b、中部可滑动学习卡、
 *   底部四快捷按钮；
 * - 横屏（需求 十二）：四栏布局——最左竖向搜索框、中左常驻完整 MDX 详情、
 *   中右卡片（无例句无搜索框）、最右竖排按钮，由 [CardScreenLandscape] 实现。
 *
 * 返回键退出、摇一摇、完成弹窗为两方向共用。
 */
@Composable
fun CardScreen(
    onBack: () -> Unit,
    onOpenDetail: (word: String, dictionaryId: String?, origin: String) -> Unit,
    viewModel: CardViewModel = viewModel(),
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val card by viewModel.card.collectAsStateWithLifecycle()
    val pronouncing by viewModel.pronouncing.collectAsStateWithLifecycle()

    // 通知权限（第 10 层，需求 九.8、十五.2）：背屏学习的前台服务运行通知需要；
    // 仅 Android 13+ 且每次进程内首次进入卡片页时请求一次，普通模式其他页面不申请。
    val requestNotificationPermission = rememberNotificationPermissionRequest()
    LaunchedEffect(Unit) {
        if (!notificationPermissionAsked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionAsked = true
            requestNotificationPermission()
        }
    }

    // 下滑手势 → 进入当前词典详情（竖屏），与查词 Tab 共用同一详情页。
    LaunchedEffect(Unit) {
        viewModel.openDetail.collect { request ->
            onOpenDetail(request.word, request.dictionaryId, DetailOrigin.NONE)
        }
    }

    // 快速学习状态屏幕常亮；开关关闭或离开卡片页时自动清除。
    val view = LocalView.current
    DisposableEffect(ui.quickLearnEnabled) {
        view.keepScreenOn = ui.quickLearnEnabled
        onDispose { view.keepScreenOn = false }
    }

    // 离开卡片页（进入详情/退出）时清掉未消费的下滑事件，返回后不会再次自动跳转；
    // 快速学习同时暂停，返回卡片页后由 onCardScreenShown 重新计时恢复。
    DisposableEffect(viewModel) {
        onDispose {
            viewModel.onCardScreenHidden()
            viewModel.drainDetailEvents()
        }
    }
    LaunchedEffect(Unit) { viewModel.onCardScreenShown() }

    // 返回键：请求退出。等在途操作落库、保存位置后，由 exitToStudy 事件通知界面弹栈。
    BackHandler { viewModel.requestExit() }
    LaunchedEffect(viewModel) {
        viewModel.exitToStudy.collect { onBack() }
    }

    // 摇一摇（加速度传感器，无需权限）：等同左滑撤回。
    // 锁屏且未开启背屏模式时不生效：页面已不可见，摇动不应产生撤回与音效。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    ShakeEffect(
        sensitivity = ui.shakeSensitivity,
        isActive = {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                viewModel.isBackScreenMode()
        },
        onShake = { viewModel.onShake() },
    )

    val isLandscape =
        LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (isLandscape) {
        CardScreenLandscape(
            ui = ui,
            card = card,
            viewModel = viewModel,
            pronouncing = pronouncing,
        )
    } else {
        CardScreenPortrait(
            ui = ui,
            card = card,
            viewModel = viewModel,
            pronouncing = pronouncing,
            onOpenDetail = onOpenDetail,
        )
    }

    // 学完队列：带彩条装饰的完成提示，7 秒后自动关闭并返回学习页。
    ui.completion?.let { completion ->
        StudyCompletionDialog(
            completion = completion,
            onDismiss = viewModel::onCompletionDismissed,
        )
    }
}

/** 详情手势来源（需求 七.5）：从学习卡进入详情左右滑生效；从查词进入全部不生效。 */
object DetailOrigin {
    const val FROM_STUDY = "study"
    const val NONE = "none"
}

// ------------------------------------------------------------------ 竖屏布局

/** 竖屏卡片页（第 7 层，需求 七 竖屏 1–8）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardScreenPortrait(
    ui: CardUiState,
    card: CardContent?,
    viewModel: CardViewModel,
    pronouncing: Boolean,
    onOpenDetail: (word: String, dictionaryId: String?, origin: String) -> Unit,
) {
    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SearchEntry>>(emptyList()) }
    // 滑动候选导致的“被动”收键盘：只收键盘，不退出候选层。
    var passiveImeHide by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    /** 关闭搜索层并恢复 a/b。 */
    fun closeSearch() {
        searchActive = false
        searchQuery = ""
        searchResults = emptyList()
        passiveImeHide = false
        focusManager.clearFocus()
        keyboard?.hide()
        viewModel.onSearchInactive()
    }

    /** 打开一条搜索结果（点击或键盘确认）：关闭搜索层并进入详情。 */
    fun openResult(entry: SearchEntry) {
        closeSearch()
        onOpenDetail(entry.word, entry.dictionaryId, DetailOrigin.NONE)
    }

    // 搜索期间返回键关闭搜索层并恢复 a/b（需求 七.1）。
    BackHandler(searchActive) {
        closeSearch()
    }

    // 键盘不可见时：只有“主动”收起（返回键/点击别处）才退出搜索层；
    // 在候选上滑动导致的被动收起保留候选层，露出完整列表。
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) {
        if (imeVisible) {
            passiveImeHide = false
        } else if (searchActive && !passiveImeHide) {
            closeSearch()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // 点搜索框以外的地方：清除焦点、收起键盘，搜索层随之关闭。
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    if (searchActive) closeSearch()
                })
            },
    ) {
        CardTopSearchBar(
            a = ui.a,
            b = ui.b,
            searchActive = searchActive,
            query = searchQuery,
            onQueryChange = { query ->
                searchQuery = query
                viewModel.search(query) { searchResults = it }
            },
            onActivateSearch = {
                searchActive = true
                passiveImeHide = false
                viewModel.onSearchActive()
            },
            onSearch = { searchResults.firstOrNull()?.let { openResult(it) } },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                ui.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                else -> {
                    // 卡片占满中部空区（需求：内容多少不影响卡片大小）；裁切到区域内，
                    // 滑出动画不会画到顶部搜索框与底部按钮上。手指按住屏幕暂停快速学习（需求 八.9）。
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .holdToPauseQuickLearn(
                                onPress = viewModel::onHoldPress,
                                onRelease = viewModel::onHoldRelease,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        SwipeableStudyCard(
                            card = card,
                            gestureAngleDegrees = ui.gestureAngleDegrees,
                            onSwipe = viewModel::onSwipe,
                            peekCard = viewModel::peekCard,
                            queueFinished = ui.queueFinished,
                            modifier = Modifier.fillMaxSize(),
                        ) { content ->
                            WordCard(
                                content = content,
                                contentOrder = ui.contentOrder,
                                onPronounceUk = { viewModel.onPhoneticPronounce(Accent.BRITISH) },
                                onPronounceUs = { viewModel.onPhoneticPronounce(Accent.AMERICAN) },
                                letterSpacingEm = ui.wordLetterSpacingEm,
                                wordFontSizeSp = ui.wordFontSizeSp,
                                wordColor = ui.wordColorArgb?.let { Color(it) },
                            )
                        }
                    }
                }
            }

            // 搜索层：覆盖卡片区域；结果进入详情时全部手势不生效（需求 七.5）。
            if (searchActive) {
                CardSearchOverlay(
                    query = searchQuery,
                    results = searchResults,
                    onResultClick = { openResult(it) },
                    onCollapse = { closeSearch() },
                    onScrollStarted = { passiveImeHide = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        StudyQuickButtons(
            order = ui.buttonOrder,
            quickLearnEnabled = ui.quickLearnEnabled,
            pronouncing = pronouncing,
            onClick = { button ->
                when (button) {
                    QuickButton.EXCHANGE -> viewModel.onExchange()
                    QuickButton.PRONOUNCE -> viewModel.onPronounce()
                    QuickButton.QUICK_LEARN -> viewModel.onToggleQuickLearn()
                    QuickButton.UNKNOWN -> viewModel.onUnknown()
                }
            },
            onOrderChanged = viewModel::onButtonOrderChanged,
        )
    }
}

/**
 * 顶部搜索框：整个框体就是一条进度条（今日已完成卡片 / 今日卡片总数）。
 *
 * 输入框始终存在：点击直接落在输入框上，由系统聚焦并弹出键盘；
 * 获得焦点即进入搜索状态，显示 a/b，开始输入后 a/b 移到右侧并降到 66% 透明度。
 */
@Composable
private fun CardTopSearchBar(
    a: Int,
    b: Int,
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onActivateSearch: () -> Unit,
    onSearch: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val fraction = if (b > 0) (a.toFloat() / b).coerceIn(0f, 1f) else 0f

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        shape = RoundedCornerShape(28.dp),
        tonalElevation = 1.3.dp,
        // 描边让搜索框在背景上有清晰边界。
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            // 进度条铺满搜索框：轨道 + 主题色填充。
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
            )
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)),
            )
            TextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                // 紧凑行高：文字在 56dp 的胶囊内完整显示，不被上下裁切。
                textStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 20.sp),
                // 放大镜（纯蓝）作为 leading icon，与查词页同一形状。
                leadingIcon = {
                    RainbowSearchIcon(
                        color = SearchBlue,
                        modifier = Modifier.size(24.dp),
                    )
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focusManager.clearFocus()
                        onSearch()
                    },
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .onFocusChanged { focus ->
                        if (focus.isFocused) onActivateSearch()
                    },
            )
            if (searchActive) {
                Text(
                    text = "$a/$b",
                    style = MaterialTheme.typography.titleMedium,
                    letterSpacing = 0.17.em,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(if (query.isEmpty()) Alignment.CenterStart else Alignment.CenterEnd)
                        // 未输入时放在黄金分割位（约 38.2%），即中间偏左；输入后移到右侧。
                        .offset(x = if (query.isEmpty()) maxWidth * (1f - GoldenRatio) else 0.dp)
                        .padding(end = if (query.isEmpty()) 0.dp else 16.dp)
                        .alpha(if (query.isEmpty()) 1f else 0.66f),
                )
            }
        }
    }
}

/** 卡片页内搜索结果层（只读查词，复用第 4 层匹配规则）。 */
@Composable
private fun CardSearchOverlay(
    query: String,
    results: List<SearchEntry>,
    onResultClick: (SearchEntry) -> Unit,
    onCollapse: () -> Unit,
    onScrollStarted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    // 在候选上滑动时被动收起键盘：候选层保留，列表和底部“收起候选”才能露出来。
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            onScrollStarted()
            keyboard?.hide()
        }
    }
    Surface(
        modifier = modifier,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            if (query.isNotBlank() && results.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.search_no_result),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            } else {
                // 紧凑预览：单词 + 一行摘要，行高尽量小。
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    state = listState,
                ) {
                    itemsIndexed(
                        results,
                        key = { index, entry -> "$index:${entry.word}" },
                    ) { _, entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onResultClick(entry) }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = AppIcons.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = entry.word,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val summary = entry.definitions.firstOrNull()
                                    ?: entry.partOfSpeech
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
                    }
                }
            }
            // 常驻底部：向上收起候选，任何时候都能点到。
            SearchCollapseRow(onClick = onCollapse)
        }
    }
}

/** 居中的占位提示（横屏详情无内容 / 解析失败等）。 */
@Composable
internal fun CardMessage(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = text, style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * 按住屏幕暂停快速学习的指针处理（不消费事件，不影响滑动手势）。
 */
internal fun Modifier.holdToPauseQuickLearn(
    onPress: () -> Unit,
    onRelease: () -> Unit,
): Modifier = this.pointerInput(onPress, onRelease) {
    awaitEachGesture {
        awaitFirstDown()
        onPress()
        do {
            val event = awaitPointerEvent()
        } while (event.changes.any { it.pressed })
        onRelease()
    }
}

/**
 * 摇一摇监听：加速度传感器，灵敏度来自设置（需求 五.12、八.7）。
 *
 * - 灵敏度 0 = 关闭（不注册传感器）；1 = 非常灵敏；
 * - 阈值随灵敏度线性降低（30 → 6 m/s²），整段范围都能明显改变触发难度；
 * - 要求在 [SHAKE_WINDOW_MS] 内出现 [SHAKE_MIN_SPIKES] 次超阈值冲击才判定为摇一摇，
 *   走路、轻放手机等单次抖动不会误触发撤回；
 * - [isActive] 在每次传感器事件时实时判断（如锁屏且非背屏模式时摇一摇不生效），
 *   不放进 DisposableEffect 的 key，避免组合状态变化导致传感器反复注册。
 */
@Composable
internal fun ShakeEffect(
    sensitivity: Float,
    onShake: () -> Unit,
    isActive: () -> Boolean = { true },
) {
    val context = LocalContext.current
    val shake = sensitivity.coerceIn(0f, 1f)
    // 传感器回调在主线程：每次事件读取最新判断，不依赖可能已冻结的组合状态。
    val latestIsActive by rememberUpdatedState(isActive)
    DisposableEffect(context, shake) {
        if (shake <= 0.01f) return@DisposableEffect onDispose {}
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return@DisposableEffect onDispose {}
        var lastShakeAt = 0L
        var lastSpikeAt = 0L
        var spikes = 0
        val threshold = SHAKE_MAX_THRESHOLD - (SHAKE_MAX_THRESHOLD - SHAKE_MIN_THRESHOLD) * shake
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (!latestIsActive()) return
                val now = SystemClock.elapsedRealtime()
                if (now - lastShakeAt < SHAKE_COOLDOWN_MS) return
                val x = event.values.getOrNull(0) ?: return
                val y = event.values.getOrNull(1) ?: return
                val z = event.values.getOrNull(2) ?: return
                val delta = abs(x) + abs(y) + abs(z) - SensorManager.GRAVITY_EARTH
                if (delta <= threshold) return
                if (now - lastSpikeAt > SHAKE_WINDOW_MS) spikes = 0
                lastSpikeAt = now
                spikes++
                if (spikes >= SHAKE_MIN_SPIKES) {
                    spikes = 0
                    lastShakeAt = now
                    onShake()
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensorManager.unregisterListener(listener) }
    }
}

internal const val SHAKE_COOLDOWN_MS = 900L

/** 灵敏度 0 时的触发阈值（m/s²，L1 加速度减重力）：只有猛烈甩动才触发。 */
private const val SHAKE_MAX_THRESHOLD = 30f

/** 灵敏度 1 时的触发阈值：很灵敏但不至于走路也触发。 */
private const val SHAKE_MIN_THRESHOLD = 6f

/** 多次冲击的统计窗口：真摇一摇是来回摆动，窗口内会多次超阈值。 */
private const val SHAKE_WINDOW_MS = 350L

/** 判定为摇一摇所需的最少冲击次数。 */
private const val SHAKE_MIN_SPIKES = 2

/** 通知权限每次进程只请求一次，避免反复弹出系统对话框。 */
private var notificationPermissionAsked = false
