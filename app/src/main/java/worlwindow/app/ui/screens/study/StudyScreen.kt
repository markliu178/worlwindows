package worlwindow.app.ui.screens.study

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.R
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.BackscreenSpeechOrder
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.data.settings.DictationAccent
import worlwindow.app.data.settings.DictationQueueMode
import worlwindow.app.data.settings.ShakeRecoveryStrategy
import worlwindow.app.data.settings.SmartFilterSettings
import worlwindow.app.data.settings.StudyMixOrder
import worlwindow.app.data.settings.StudyOrder
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.BookStat
import worlwindow.app.ui.components.ColorPickerDialog
import worlwindow.app.ui.components.DictionaryBookHeader
import worlwindow.app.ui.components.SettingChoiceRow
import worlwindow.app.ui.components.SettingGroupCard
import worlwindow.app.ui.components.SettingNavRow
import worlwindow.app.ui.components.SettingNoteBlock
import worlwindow.app.ui.components.SettingSingleChoiceDialog
import worlwindow.app.ui.components.SettingSliderRow
import worlwindow.app.ui.components.SettingStepperRow
import worlwindow.app.ui.components.SettingSwitchRow
import worlwindow.app.util.AppConstants
import java.util.Locale.US
import kotlin.math.roundToInt

/**
 * 学习前置页（需求 三 学习 Tab 1–8）。
 *
 * 上方：当前学习词典书籍卡（x/y）与学习入口；每日目标完成后显示
 * “今日内容复习”（上）与“再学一些”（下）。下方：分组滚动设置。
 */
@Composable
fun StudyScreen(
    onStartStudy: () -> Unit,
    onOpenWordList: () -> Unit = {},
    // 每次递增表示用户再次点击了已选中的“学习”Tab：收起所有设置分组。
    collapseSettingsSignal: Int = 0,
) {
    val viewModel: StudyViewModel = viewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val contentCheck by viewModel.contentCheck.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showDictionaryPicker by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var showSoundPicker by remember { mutableStateOf(false) }
    // 手风琴：同一时间只展开一个设置分组；用 remember 而非 rememberSaveable，
    // 离开学习 Tab（页面离开组合）后再回来自然全部收起。
    var expandedGroup by remember { mutableStateOf<String?>(null) }
    val toggleGroup: (String) -> Unit = { name ->
        expandedGroup = if (expandedGroup == name) null else name
    }
    LaunchedEffect(collapseSettingsSignal) {
        if (collapseSettingsSignal > 0) expandedGroup = null
    }
    // 文件选择器在页面顶层注册：分组折叠或页面重组时不丢失回调。
    val soundPickerLauncher = worlwindow.app.ui.common.rememberDocumentPicker(
        onPicked = { uri -> viewModel.setSwipeSoundUri(uri) },
    )

    // 回到学习 Tab（含首次进入与从卡片页返回）：结算检查 + 补充学习退出提示
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.onScreenResumed()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 进入卡片学习页的一次性导航事件
    LaunchedEffect(Unit) {
        viewModel.navigateToCards.collect { onStartStudy() }
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    // 更换学习词典：已选词典后仍可随时切换（只改词典，不影响其他设置）。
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

    if (showFilterDialog) {
        SmartFilterDialog(
            filter = settings.smartFilter,
            currentStat = state.currentFilterStat,
            onUpdate = viewModel::setSmartFilter,
            onRefreshStats = viewModel::refreshFilterStats,
            onDismiss = { showFilterDialog = false },
        )
    }

    if (showSoundPicker) {
        SwipeSoundDialog(
            currentBuiltInId = settings.builtInSwipeSoundId,
            hasCustomSound = settings.swipeSoundUri != null,
            onSelectBuiltIn = { id ->
                // 自定义音效优先于内置；选了内置就同时清除自定义，避免“选了没生效”。
                if (settings.swipeSoundUri != null) viewModel.clearSwipeSoundUri()
                viewModel.setBuiltInSwipeSoundId(id)
            },
            onImportCustom = {
                showSoundPicker = false
                soundPickerLauncher()
            },
            onClearCustom = { viewModel.clearSwipeSoundUri() },
            onDismiss = { showSoundPicker = false },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 背景由 AppBackground 统一绘制（底色/图片/遮罩），容器透明。
        containerColor = Color.Transparent,
        // 透明容器推导不出内容色：暗色模式下不显式指定会退回黑色文字。
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "学习",
                style = MaterialTheme.typography.headlineMedium,
            )

            if (contentCheck.blockingLearning || contentCheck.failed) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = when {
                            contentCheck.failed -> "学习词典预处理失败：部分词条正文读取不到，完成后才能学习"
                            else -> "正在预处理学习词典：${contentCheck.checked} / ${contentCheck.total} 条词条"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (contentCheck.total > 0) {
                        LinearProgressIndicator(
                            progress = {
                                contentCheck.checked.toFloat() / contentCheck.total
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (contentCheck.failed) {
                        TextButton(onClick = viewModel::retryContentPreprocess) { Text("重试") }
                    }
                }
            }

            // ------------------------------------------------ 上方书籍卡与入口
            if (state.selectedDictionary == null) {
                if (state.loading) {
                    // 首屏还没拿到状态（首次安装/无快照）时只显示中性占位，
                    // 不再先闪“选择学习词典 / 暂无可用词典”再跳成书籍卡。
                    StudyBookPlaceholder()
                } else {
                    DictionaryPicker(state = state, onSelect = viewModel::selectDictionary)
                }
            } else {
                StudyBookCard(
                    state = state,
                    preprocessBlocking = contentCheck.blockingLearning,
                    onChangeDictionary = { showDictionaryPicker = true },
                    onOpenWordList = onOpenWordList,
                    onStartGoal = viewModel::startGoalStudy,
                    onStartContentReview = viewModel::startContentReview,
                    onStartExtra = viewModel::startExtraStudy,
                )
            }

            Spacer(Modifier.height(4.dp))

            // ------------------------------------------------ 设置卡片（统一行规格，分组可折叠）
            SettingsGroup(
                icon = AppIcons.StudyPlan,
                title = "学习计划",
                expanded = expandedGroup == "学习计划",
                onToggle = { toggleGroup("学习计划") },
            ) {
                SettingStepperRow(
                    label = "每日新学数量",
                    value = settings.dailyNewTarget,
                    min = 1,
                    max = AppSettings.MAX_DAILY_NEW_TARGET,
                    onChange = viewModel::setDailyNewTarget,
                    showDivider = false,
                )
                SettingStepperRow(
                    label = "补充学习数量",
                    value = settings.extraStudyCount,
                    min = AppSettings.MIN_EXTRA_STUDY_COUNT,
                    max = AppSettings.MAX_EXTRA_STUDY_COUNT,
                    display = { "$it 个" },
                    onChange = viewModel::setExtraStudyCount,
                )
                SettingChoiceRow(
                    label = "学习顺序",
                    options = listOf("随机" to StudyOrder.RANDOM, "词典原顺序" to StudyOrder.DICTIONARY_ORDER),
                    current = settings.studyOrder,
                    onSelect = viewModel::setStudyOrder,
                )
                SettingChoiceRow(
                    label = "新词与复习",
                    options = listOf(
                        "先复习" to StudyMixOrder.REVIEW_FIRST,
                        "交错" to StudyMixOrder.MIXED,
                        "先新词" to StudyMixOrder.NEW_FIRST,
                    ),
                    current = settings.studyMixOrder,
                    onSelect = viewModel::setStudyMixOrder,
                )
                SettingSliderRow(
                    label = "每日复习上限",
                    initial = settings.reviewLimit.toFloat(),
                    valueRange = 0f..AppSettings.MAX_REVIEW_LIMIT.toFloat(),
                    display = { if (it.toInt() <= 0) "不限" else "${it.toInt()} 个" },
                    onCommit = { viewModel.setReviewLimit(it.toInt()) },
                )
                SettingSliderRow(
                    label = "最长复习间隔",
                    initial = settings.maxIntervalDays.toFloat(),
                    valueRange = AppSettings.MIN_MAX_INTERVAL_DAYS.toFloat()..
                        AppSettings.MAX_MAX_INTERVAL_DAYS.toFloat(),
                    display = { "${it.toInt()} 天" },
                    onCommit = { viewModel.setMaxIntervalDays(it.toInt()) },
                )
                SettingSliderRow(
                    label = "自动推进间隔",
                    initial = settings.quickLearnIntervalMs.toFloat(),
                    valueRange = AppConstants.MIN_QUICK_LEARN_INTERVAL_MS.toFloat()..
                        AppConstants.MAX_QUICK_LEARN_INTERVAL_MS.toFloat(),
                    display = { "${it.toInt()} 毫秒" },
                    onCommit = { viewModel.setQuickLearnIntervalMs(it.toInt()) },
                )
                SettingNavRow(
                    label = "筛选器",
                    onClick = { showFilterDialog = true },
                )
            }

            SettingsGroup(
                icon = AppIcons.AutoPronounce,
                title = "发音与音效",
                expanded = expandedGroup == "发音与音效",
                onToggle = { toggleGroup("发音与音效") },
            ) {
                SettingSwitchRow(
                    label = "自动发音",
                    checked = settings.autoPronounceEnabled,
                    onChange = viewModel::setAutoPronounceEnabled,
                    showDivider = false,
                )
                SettingChoiceRow(
                    label = "发音口音",
                    options = listOf("英式" to Accent.BRITISH, "美式" to Accent.AMERICAN),
                    current = settings.accent,
                    onSelect = viewModel::setAccent,
                )
                // 音效名显示在开关左侧；点整行（开关之外）进入音效选择与导入。
                SettingSwitchRow(
                    label = "滑动音效",
                    checked = settings.swipeSoundEnabled,
                    onChange = viewModel::setSwipeSoundEnabled,
                    trailing = {
                        Text(
                            text = if (settings.swipeSoundUri != null) {
                                "自定义"
                            } else {
                                swipeSoundName(settings.builtInSwipeSoundId)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onRowClick = { showSoundPicker = true },
                )
                SettingSwitchRow(
                    label = "振动反馈",
                    checked = settings.vibrationEnabled,
                    onChange = viewModel::setVibrationEnabled,
                )
            }

            SettingsGroup(
                icon = AppIcons.LockScreen,
                title = "背屏、例句和听写",
                expanded = expandedGroup == "背屏、例句和听写",
                onToggle = { toggleGroup("背屏、例句和听写") },
            ) {
                SettingNoteBlock(
                    lines = listOf(
                        "背屏中文朗读：TTS-第一释义",
                        "背屏英文朗读：MDD 音频",
                    ),
                    showDivider = false,
                )
                SettingChoiceRow(
                    label = stringResource(R.string.backscreen_speech_order),
                    options = listOf(
                        stringResource(R.string.backscreen_english_first) to BackscreenSpeechOrder.ENGLISH_FIRST,
                        stringResource(R.string.backscreen_chinese_first) to BackscreenSpeechOrder.CHINESE_FIRST,
                    ),
                    current = settings.backscreenSpeechOrder,
                    onSelect = viewModel::setBackscreenSpeechOrder,
                )
                SettingStepperRow(
                    label = "例句学习单词数量",
                    value = settings.exampleWordCount,
                    min = AppSettings.MIN_EXAMPLE_WORD_COUNT,
                    max = AppSettings.MAX_EXAMPLE_WORD_COUNT,
                    display = { "$it 个" },
                    onChange = viewModel::setExampleWordCount,
                )
                SettingSliderRow(
                    label = "自动连播间隔",
                    initial = settings.exampleAutoIntervalMs / 1000f,
                    valueRange = AppSettings.MIN_EXAMPLE_AUTO_INTERVAL_MS / 1000f..
                        AppSettings.MAX_EXAMPLE_AUTO_INTERVAL_MS / 1000f,
                    display = { String.format(US, "%.1f 秒", it) },
                    steps = (AppSettings.MAX_EXAMPLE_AUTO_INTERVAL_MS -
                        AppSettings.MIN_EXAMPLE_AUTO_INTERVAL_MS) / 100 - 1,
                    onCommit = { viewModel.setExampleAutoIntervalMs((it * 1000).roundToInt()) },
                )

                Text("听写", style = MaterialTheme.typography.titleSmall)
                SettingChoiceRow(
                    label = "听写队列",
                    options = listOf(
                        "词表队列" to DictationQueueMode.WORD_LIST,
                        "随机听写" to DictationQueueMode.RANDOM,
                    ),
                    current = settings.dictationQueueMode,
                    onSelect = viewModel::setDictationQueueMode,
                )
                SettingSliderRow(
                    label = "随机听写数量",
                    initial = settings.dictationRandomCount.toFloat(),
                    valueRange = AppSettings.MIN_DICTATION_RANDOM_COUNT.toFloat()..
                        AppSettings.MAX_DICTATION_RANDOM_COUNT.toFloat(),
                    display = { "${it.roundToInt()} 个" },
                    steps = AppSettings.MAX_DICTATION_RANDOM_COUNT -
                        AppSettings.MIN_DICTATION_RANDOM_COUNT - 1,
                    onCommit = { viewModel.setDictationRandomCount(it.roundToInt()) },
                )
                SettingSliderRow(
                    label = "听写自动推进间隔",
                    initial = settings.dictationQuickLearnIntervalMs / 1000f,
                    valueRange = AppSettings.MIN_DICTATION_QUICK_LEARN_INTERVAL_MS / 1000f..
                        AppSettings.MAX_DICTATION_QUICK_LEARN_INTERVAL_MS / 1000f,
                    display = { String.format(US, "%.1f 秒", it) },
                    steps = (AppSettings.MAX_DICTATION_QUICK_LEARN_INTERVAL_MS -
                        AppSettings.MIN_DICTATION_QUICK_LEARN_INTERVAL_MS) / 100 - 1,
                    onCommit = {
                        viewModel.setDictationQuickLearnIntervalMs((it * 1000).roundToInt())
                    },
                )
                SettingChoiceRow(
                    label = "听写发音",
                    options = listOf(
                        "英式" to DictationAccent.BRITISH,
                        "美式" to DictationAccent.AMERICAN,
                        "英美式" to DictationAccent.BRITISH_THEN_AMERICAN,
                        "美英式" to DictationAccent.AMERICAN_THEN_BRITISH,
                    ),
                    current = settings.dictationAccent,
                    onSelect = viewModel::setDictationAccent,
                )
            }

            SettingsGroup(
                icon = AppIcons.Shake,
                title = "手势设置",
                expanded = expandedGroup == "手势设置",
                onToggle = { toggleGroup("手势设置") },
            ) {
                SettingSliderRow(
                    label = "手势角度",
                    initial = settings.gestureAngleDegrees.toFloat(),
                    valueRange = AppSettings.MIN_GESTURE_ANGLE_DEGREES.toFloat()..
                        AppSettings.MAX_GESTURE_ANGLE_DEGREES.toFloat(),
                    display = { "${it.toInt()}°" },
                    onCommit = { viewModel.setGestureAngleDegrees(it.toInt()) },
                    showDivider = false,
                )
                SettingSliderRow(
                    label = "摇一摇灵敏度（0 = 关闭）",
                    initial = settings.shakeSensitivity,
                    valueRange = 0f..1f,
                    display = { if (it <= 0.01f) "关闭" else String.format(US, "%.0f%%", it * 100) },
                    onCommit = { viewModel.setShakeSensitivity(it) },
                )
                var showShakeStrategy by remember { mutableStateOf(false) }
                SettingNavRow(
                    label = "摇一摇恢复策略",
                    value = if (settings.shakeRecoveryStrategy == ShakeRecoveryStrategy.CLOSE_QUICK_LEARN) {
                        "手动恢复"
                    } else {
                        "暂停后自动继续"
                    },
                    onClick = { showShakeStrategy = true },
                )
                if (showShakeStrategy) {
                    SettingSingleChoiceDialog(
                        title = "摇一摇恢复策略",
                        options = listOf(
                            "关闭快速学习，手动恢复" to ShakeRecoveryStrategy.CLOSE_QUICK_LEARN,
                            "暂停后自动继续" to ShakeRecoveryStrategy.PAUSE_THEN_RESUME,
                        ),
                        current = settings.shakeRecoveryStrategy,
                        onSelect = { strategy ->
                            viewModel.setShakeRecoveryStrategy(strategy)
                            showShakeStrategy = false
                        },
                        onDismiss = { showShakeStrategy = false },
                    )
                }
                if (settings.shakeRecoveryStrategy == ShakeRecoveryStrategy.PAUSE_THEN_RESUME) {
                    SettingStepperRow(
                        label = "摇一摇暂停时长",
                        value = settings.shakePauseSeconds,
                        min = AppConstants.MIN_BACKSCREEN_PAUSE_SECONDS,
                        max = AppConstants.MAX_BACKSCREEN_PAUSE_SECONDS,
                        display = { "$it 秒" },
                        onChange = viewModel::setShakePauseSeconds,
                    )
                }
            }

            SettingsGroup(
                icon = AppIcons.Appearance,
                title = "外观设置",
                expanded = expandedGroup == "外观设置",
                onToggle = { toggleGroup("外观设置") },
            ) {
                SettingChoiceRow(
                    label = "标题/主体顺序",
                    options = listOf(
                        "标题在上" to ContentOrder.TITLE_FIRST,
                        "主体在上" to ContentOrder.BODY_FIRST,
                    ),
                    current = settings.contentOrder,
                    onSelect = viewModel::setContentOrder,
                    showDivider = false,
                )
                SettingSliderRow(
                    label = "单词字母间隔",
                    initial = settings.wordLetterSpacingEm,
                    valueRange = AppSettings.MIN_WORD_LETTER_SPACING_EM..
                        AppSettings.MAX_WORD_LETTER_SPACING_EM,
                    display = { String.format(US, "%.2f em", it) },
                    onCommit = { viewModel.setWordLetterSpacingEm(it) },
                )
                SettingSliderRow(
                    label = "单词字号",
                    initial = settings.wordFontSizeSp,
                    valueRange = AppSettings.MIN_WORD_FONT_SIZE_SP..
                        AppSettings.MAX_WORD_FONT_SIZE_SP,
                    display = { String.format(US, "%.0f sp", it) },
                    onCommit = { viewModel.setWordFontSizeSp(it) },
                )
                var showWordColorPicker by remember { mutableStateOf(false) }
                SettingNavRow(
                    label = "单词颜色",
                    onClick = { showWordColorPicker = true },
                    showChevron = false,
                    trailing = {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    settings.wordColorArgb?.let(::Color)
                                        ?: MaterialTheme.colorScheme.surfaceVariant,
                                ),
                        )
                    },
                )
                if (showWordColorPicker) {
                    ColorPickerDialog(
                        title = "单词颜色",
                        initialArgb = settings.wordColorArgb,
                        onDismiss = { showWordColorPicker = false },
                        onConfirm = {
                            viewModel.setWordColorArgb(it)
                            showWordColorPicker = false
                        },
                    )
                }
                // 软件底色、图片背景与可读性遮罩只在词典 Tab 的“外观设置”里提供；
                // 学习页外观只保留单词显示相关设置（顺序、字距、字号、颜色）。
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 首屏状态尚未就绪时的书籍卡占位（与书籍卡同高，避免布局跳动）。 */
@Composable
private fun StudyBookPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
    )
}

/** 未选择学习词典时展示可选词典（只能选一本，需求 三.4）。 */
@Composable
private fun DictionaryPicker(
    state: StudyUiState,
    onSelect: (String) -> Unit,
) {
    val readyDictionaries = state.dictionaries.filter {
        it.status == worlwindow.app.data.model.ParseStatus.READY
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = "选择学习词典（只能选择一本）",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))
            if (readyDictionaries.isEmpty()) {
                Text(
                    text = "暂无可用词典，请先在词典 Tab 导入",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                readyDictionaries.forEach { dictionary ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = dictionary.id == state.selectedDictionary?.id,
                            onClick = { onSelect(dictionary.id) },
                        )
                        Text(
                            text = dictionary.name,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

/** 已选词典后“更换词典”弹窗（只切换词典 id，其他学习设置保持不变）。 */
@Composable
internal fun DictionaryPickerDialog(
    state: StudyUiState,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val readyDictionaries = state.dictionaries.filter {
        it.status == worlwindow.app.data.model.ParseStatus.READY
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("更换学习词典") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (readyDictionaries.isEmpty()) {
                    Text(
                        text = "暂无可用词典，请先在词典 Tab 导入",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = "只能选择一本；切换后今日未完成的学习队列会按新词典重新生成。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    readyDictionaries.forEach { dictionary ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = dictionary.id == state.selectedDictionary?.id,
                                onClick = { onSelect(dictionary.id) },
                            )
                            Text(
                                text = dictionary.name,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

/** 当前词典书籍卡与学习入口（需求 三.1、三.5–3.6）。 */
@Composable
private fun StudyBookCard(
    state: StudyUiState,
    preprocessBlocking: Boolean,
    onChangeDictionary: () -> Unit,
    onOpenWordList: () -> Unit,
    onStartGoal: () -> Unit,
    onStartContentReview: () -> Unit,
    onStartExtra: () -> Unit,
) {
    val dictionary = state.selectedDictionary ?: return
    Column(modifier = Modifier.fillMaxWidth()) {
        // 书籍卡样式（参考图二）：橙色书封 + 磨砂信息区 + 进度条 + 学习统计。
        DictionaryBookHeader(
            title = dictionary.name,
            // 下条：词典总进度（已掌握 / 总词数）；上条：今日进度 a/b。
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
            onChange = onChangeDictionary,
            onOpen = onOpenWordList,
            mdxUri = dictionary.mdxUri,
            coverFolderUri = dictionary.resourceFolderUri,
            // 默认 61dp 放不下双进度条 + 统计行，加高避免统计被裁切。
            cardHeight = 108.dp,
            // 卡片加高后封面跟着变得过高，上下多留白让封面与文字内容比例协调。
            coverInset = 11.dp,
            titleOffsetX = 6.dp,
        )
        Spacer(Modifier.height(12.dp))
        if (!state.goalCompleted) {
            Button(
                onClick = onStartGoal,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                enabled = !state.goalWordsEmpty && !preprocessBlocking,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    text = when {
                        preprocessBlocking -> "学习词典预处理中"
                        state.goalWordsEmpty -> "今日暂无可学单词"
                        else -> "开始学习"
                    },
                )
            }
        } else {
            // 每日目标完成后两个入口：“今日内容复习”为主操作（实心），“再学一些”为次操作（tonal）。
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onStartContentReview,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    enabled = !preprocessBlocking,
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Icon(AppIcons.ReviewToday, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("今日内容复习")
                }
                FilledTonalButton(
                    onClick = onStartExtra,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    enabled = !preprocessBlocking,
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Icon(AppIcons.StudyMore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("再学一些")
                }
            }
        }
    }
}

/**
 * 分组标题 + 可折叠设置卡片：展开状态由页面统一持有（手风琴：同时只展开一个）。
 *
 * 与词典 Tab 的分组标题同规格：20dp 主题色图标 + titleSmall 文字 + 行尾箭头，
 * 48dp 行高、无额外左右内边距（左缘与卡片对齐）。
 */
@Composable
private fun SettingsGroup(
    icon: ImageVector,
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(onClick = onToggle),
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
            Icon(
                imageVector = if (expanded) AppIcons.MoveUp else AppIcons.MoveDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            SettingGroupCard(content = content)
        }
    }
}

/** 英文单引号分隔的 Token 列表输入行（屏蔽开头/结尾共用，大小写不敏感）。 */
@Composable
private fun TokenExclusionRow(
    label: String,
    hint: String,
    initial: String,
    onCommit: (String) -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(hint) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onCommit(text) }),
            trailingIcon = {
                TextButton(onClick = { onCommit(text) }) { Text("保存") }
            },
        )
    }
}

/**
 * 筛选器设置弹窗：把全部筛选条件集合在一处逐项调整。
 *
 * 顺序：空格、连字符、单引号、其他字符、数字、单词长度、屏蔽开头/结尾，熟悉度放最后。
 * 数值项点 ± 立即生效；文本框点“保存”生效。
 */
@Composable
private fun SmartFilterDialog(
    filter: SmartFilterSettings,
    currentStat: DictionaryFilterStat?,
    onUpdate: (SmartFilterSettings) -> Unit,
    onRefreshStats: () -> Unit,
    onDismiss: () -> Unit,
) {
    val maxCount = SmartFilterSettings.MAX_COUNT_LIMIT
    val maxLength = SmartFilterSettings.MAX_WORD_LENGTH
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 4.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "筛选器",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text("完成") }
                }
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("各类字符最多出现次数", style = MaterialTheme.typography.titleSmall)
                    SettingStepperRow(
                        label = "空格最多出现",
                        value = filter.maxSpaces,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxSpaces = it)) },
                    )
                    SettingStepperRow(
                        label = "连字符最多出现",
                        value = filter.maxHyphens,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxHyphens = it)) },
                    )
                    SettingStepperRow(
                        label = "单引号最多出现",
                        value = filter.maxApostrophes,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxApostrophes = it)) },
                    )
                    SettingStepperRow(
                        label = "其他字符最多出现",
                        value = filter.maxOtherChars,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxOtherChars = it)) },
                    )
                    SettingStepperRow(
                        label = "数字最多出现",
                        value = filter.maxDigits,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxDigits = it)) },
                    )

                    Text("单词长度（不含空格、连字符、单引号）", style = MaterialTheme.typography.titleSmall)
                    SettingStepperRow(
                        label = "长度下限",
                        value = filter.minLength,
                        min = 1,
                        max = maxLength,
                        onChange = { onUpdate(filter.copy(minLength = it)) },
                    )
                    SettingStepperRow(
                        label = "长度上限",
                        value = filter.maxLength,
                        min = 1,
                        max = maxLength,
                        onChange = { onUpdate(filter.copy(maxLength = it)) },
                    )

                    TokenExclusionRow(
                        label = "屏蔽开头（英文单引号分隔，大小写不敏感）",
                        hint = "例如：a'un're",
                        initial = filter.excludedPrefixes,
                        onCommit = { onUpdate(filter.copy(excludedPrefixes = it)) },
                    )
                    TokenExclusionRow(
                        label = "屏蔽结尾（英文单引号分隔，大小写不敏感）",
                        hint = "例如：ing'ed'ly",
                        initial = filter.excludedSuffixes,
                        onCommit = { onUpdate(filter.copy(excludedSuffixes = it)) },
                    )

                    Text("内容筛选", style = MaterialTheme.typography.titleSmall)
                    SettingSwitchRow(
                        label = "筛除无释义单词（跳转 / Refer to / 无中文）",
                        checked = filter.excludeNoDefinitionWords,
                        onChange = { onUpdate(filter.copy(excludeNoDefinitionWords = it)) },
                    )
                    SettingSwitchRow(
                        label = "筛除纯大写词（如 USA / IBM）",
                        checked = filter.excludeAllCaps,
                        onChange = { onUpdate(filter.copy(excludeAllCaps = it)) },
                    )

                    Text("熟悉度区间", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "仅作用于复习卡队列（今日内容复习、词表页进入的卡片复习）；不影响常规学习计划与已学进度。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SettingStepperRow(
                        label = "熟悉度下限",
                        value = filter.minFamiliarity,
                        min = -3,
                        max = 13,
                        onChange = { onUpdate(filter.copy(minFamiliarity = it)) },
                    )
                    SettingStepperRow(
                        label = "熟悉度上限",
                        value = filter.maxFamiliarity,
                        min = -3,
                        max = 13,
                        onChange = { onUpdate(filter.copy(maxFamiliarity = it)) },
                    )

                    if (currentStat != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "筛选结果（剩余为应用筛选后的单词数）",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onRefreshStats) { Text("重新统计") }
                        }
                        Text(
                            text = "${currentStat.name}：剩余 ${currentStat.remaining} / 共 ${currentStat.total}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

/** 滑动音效选择与导入：内置音效单选 + 导入自定义音效 + 恢复内置音效。 */
@Composable
private fun SwipeSoundDialog(
    currentBuiltInId: Int,
    hasCustomSound: Boolean,
    onSelectBuiltIn: (Int) -> Unit,
    onImportCustom: () -> Unit,
    onClearCustom: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("滑动音效") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (hasCustomSound) {
                    Text(
                        text = "当前使用自定义音效（优先于内置音效）；选择内置音效后恢复内置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
                BUILT_IN_SWIPE_SOUNDS.forEach { (id, name) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectBuiltIn(id) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = !hasCustomSound && currentBuiltInId == id,
                            onClick = null,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(name)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                TextButton(
                    onClick = onImportCustom,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("自定义音效 mp3 / ogg / wav") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
        dismissButton = if (hasCustomSound) {
            { TextButton(onClick = onClearCustom) { Text("恢复内置音效") } }
        } else {
            null
        },
    )
}

/**
 * 内置滑动音效（id 与 [worlwindow.app.audio.AudioRepository.builtInSwipeSoundResId] 对应）。
 *
 * 全部为项目内原创合成音效（res/raw/swipe_*.wav），随软件以 GPL-3.0 分发。
 */
private val BUILT_IN_SWIPE_SOUNDS: List<Pair<Int, String>> = listOf(
    1 to "纸页",
    2 to "轻叩",
    3 to "翻页",
    4 to "钟琴",
    5 to "铃音",
    6 to "柔铃",
    7 to "玻璃",
    8 to "五度铃",
    9 to "木扣",
    10 to "清铃",
    11 to "轻点",
    12 to "小钟",
    13 to "上滑",
    14 to "下滑",
    15 to "气声",
    16 to "四度",
    17 to "冰晶",
    18 to "冰裂",
)

/** 内置音效名称；未知 id 显示默认音效名。 */
private fun swipeSoundName(id: Int): String =
    BUILT_IN_SWIPE_SOUNDS.firstOrNull { it.first == id }?.second ?: BUILT_IN_SWIPE_SOUNDS[0].second
