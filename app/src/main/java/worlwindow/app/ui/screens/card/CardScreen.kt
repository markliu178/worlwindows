package worlwindow.app.ui.screens.card

import android.content.Context
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import android.os.Build
import android.os.SystemClock
import worlwindow.app.R
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.domain.search.SearchResultGroup
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.StudyQuickButtons
import worlwindow.app.ui.components.SwipeableStudyCard
import worlwindow.app.ui.components.WordCard
import worlwindow.app.ui.common.rememberNotificationPermissionRequest
import kotlin.math.abs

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

    // 离开卡片页（进入详情/退出）时清掉未消费的下滑事件，返回后不会再次自动跳转。
    DisposableEffect(viewModel) {
        onDispose { viewModel.drainDetailEvents() }
    }

    // 返回键退出学习：立即缓存队列与当前卡（需求 六.8）。
    BackHandler {
        viewModel.onExit()
        onBack()
    }

    // 摇一摇（加速度传感器，无需权限）：等同左滑撤回。
    ShakeEffect(
        sensitivity = ui.shakeSensitivity,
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

    // 达成每日目标：固定文案弹窗，仅一次（需求 六.5）。
    if (ui.showCompletionDialog) {
        AlertDialog(
            onDismissRequest = viewModel::onCompletionDialogDismissed,
            confirmButton = {
                TextButton(onClick = viewModel::onCompletionDialogDismissed) {
                    Text(stringResource(R.string.dialog_confirm))
                }
            },
            title = { Text(stringResource(R.string.card_goal_done_title)) },
            text = { Text(stringResource(R.string.card_goal_done_message)) },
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
    var searchResults by remember { mutableStateOf<List<SearchResultGroup>>(emptyList()) }

    /** 打开一条搜索结果（点击或键盘确认）：关闭搜索层并进入详情。 */
    fun openResult(group: SearchResultGroup) {
        val entry = group.entries.firstOrNull() ?: return
        searchActive = false
        searchQuery = ""
        searchResults = emptyList()
        viewModel.onSearchInactive()
        onOpenDetail(entry.word, group.dictionaryId, DetailOrigin.NONE)
    }

    // 搜索期间返回键关闭搜索层并恢复 a/b（需求 七.1）。
    BackHandler(searchActive) {
        searchActive = false
        searchQuery = ""
        searchResults = emptyList()
        viewModel.onSearchInactive()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        CardTopSearchBar(
            a = ui.a,
            b = ui.b,
            searchActive = searchActive,
            query = searchQuery,
            onQueryChange = { query ->
                searchQuery = query
                if (query.isBlank()) {
                    searchResults = emptyList()
                } else {
                    viewModel.search(query) { searchResults = it }
                }
            },
            onActivateSearch = {
                searchActive = true
                viewModel.onSearchActive()
            },
            onCloseSearch = {
                searchActive = false
                searchQuery = ""
                searchResults = emptyList()
                viewModel.onSearchInactive()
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
                ui.emptyQueue -> CardMessage(
                    text = stringResource(R.string.card_empty_queue),
                )
                ui.exhausted -> CardMessage(
                    text = stringResource(R.string.card_queue_done),
                )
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
                            modifier = Modifier.fillMaxSize(),
                        ) { content ->
                            WordCard(
                                content = content,
                                contentOrder = ui.contentOrder,
                                onPronounceUk = { viewModel.onPhoneticPronounce(Accent.BRITISH) },
                                onPronounceUs = { viewModel.onPhoneticPronounce(Accent.AMERICAN) },
                                letterSpacingEm = ui.wordLetterSpacingEm,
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

/** 顶部搜索框：默认显示 a/b；点击进入空白搜索输入（需求 七.1）。 */
@Composable
private fun CardTopSearchBar(
    a: Int,
    b: Int,
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onActivateSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onSearch: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        shape = RoundedCornerShape(28.dp),
        tonalElevation = 2.dp,
    ) {
        if (!searchActive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onActivateSearch,
                    )
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    AppIcons.Search,
                    contentDescription = stringResource(R.string.card_search_description),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "$a/$b",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                trailingIcon = {
                    IconButton(onClick = {
                        focusManager.clearFocus()
                        onCloseSearch()
                    }) {
                        Icon(
                            AppIcons.Close,
                            contentDescription = stringResource(R.string.search_clear_query),
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focusManager.clearFocus()
                        onSearch()
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 卡片页内搜索结果层（只读查词，复用第 4 层匹配规则）。 */
@Composable
private fun CardSearchOverlay(
    query: String,
    results: List<SearchResultGroup>,
    onResultClick: (SearchResultGroup) -> Unit,
    modifier: Modifier = Modifier,
) {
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
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.search_no_result),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    results.forEach { group ->
                        item(key = "header_${group.dictionaryId}") {
                            Text(
                                text = group.dictionaryName,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        items(group.entries, key = { "${group.dictionaryId}_${it.word}" }) { entry ->
                            Surface(
                                onClick = { onResultClick(group) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            ) {
                                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                    Text(
                                        text = entry.word,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    entry.definitions.firstOrNull()?.let { definition ->
                                        Text(
                                            text = definition,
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
            }
        }
    }
}

/** 空队列 / 完成后的占位提示。 */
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
 *   走路、轻放手机等单次抖动不会误触发撤回。
 */
@Composable
internal fun ShakeEffect(
    sensitivity: Float,
    onShake: () -> Unit,
) {
    val context = LocalContext.current
    val shake = sensitivity.coerceIn(0f, 1f)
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
