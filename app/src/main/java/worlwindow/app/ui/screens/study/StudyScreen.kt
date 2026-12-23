package worlwindow.app.ui.screens.study

import androidx.compose.foundation.background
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.style.TextAlign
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
import worlwindow.app.data.settings.ShakeRecoveryStrategy
import worlwindow.app.data.settings.SmartFilterSettings
import worlwindow.app.data.settings.StudyMixOrder
import worlwindow.app.data.settings.StudyOrder
import worlwindow.app.ui.components.AppearanceSettingsPanel
import worlwindow.app.ui.components.AppIcons
import worlwindow.app.ui.components.BookStat
import worlwindow.app.ui.components.ColorPickerDialog
import worlwindow.app.ui.components.DictionaryBookHeader
import worlwindow.app.util.AppConstants
import java.util.Locale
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
) {
    val viewModel: StudyViewModel = viewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val prunePrompt by viewModel.prunePrompt.collectAsStateWithLifecycle()
    val contentCheck by viewModel.contentCheck.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showDictionaryPicker by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }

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
            contentCheck = contentCheck,
            onUpdate = viewModel::setSmartFilter,
            onRefreshStats = viewModel::refreshFilterStats,
            onDismiss = {
                showFilterDialog = false
                // 结构条件变化时统一确认一次，避免逐项调整时反复删除。
                viewModel.onFilterDialogClosed()
            },
        )
    }

    prunePrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = viewModel::dismissPrune,
            title = { Text("删除被筛除的单词进度？") },
            text = {
                Text(
                    "有 ${prompt.words.size} 个已学单词不再符合当前筛选条件。" +
                        "删除后词表也不再显示它们；删除前会自动保存一份进度快照。",
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmPrune) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPrune) { Text("保留") }
            },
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

            // ------------------------------------------------ 上方书籍卡与入口
            if (state.selectedDictionary == null) {
                DictionaryPicker(state = state, onSelect = viewModel::selectDictionary)
            } else {
                StudyBookCard(
                    state = state,
                    onChangeDictionary = { showDictionaryPicker = true },
                    onOpenWordList = onOpenWordList,
                    onStartGoal = viewModel::startGoalStudy,
                    onStartContentReview = viewModel::startContentReview,
                    onStartExtra = viewModel::startExtraStudy,
                )
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(Modifier.height(4.dp))

            // ------------------------------------------------ 下方分组滚动设置
            SettingsGroup(title = "学习", icon = AppIcons.Filter) {
                StepperRow(
                    label = "每日新学数量",
                    value = settings.dailyNewTarget,
                    min = 1,
                    max = AppSettings.MAX_DAILY_NEW_TARGET,
                    onChange = viewModel::setDailyNewTarget,
                )
                SegmentedRow(
                    label = "学习顺序",
                    options = listOf("随机" to StudyOrder.RANDOM, "词典原顺序" to StudyOrder.DICTIONARY_ORDER),
                    current = settings.studyOrder,
                    display = { order -> if (order == StudyOrder.RANDOM) "随机" else "词典原顺序" },
                    onSelect = viewModel::setStudyOrder,
                )
                SegmentedRow(
                    label = "新词与复习",
                    options = listOf(
                        "先复习" to StudyMixOrder.REVIEW_FIRST,
                        "交错" to StudyMixOrder.MIXED,
                        "先新词" to StudyMixOrder.NEW_FIRST,
                    ),
                    current = settings.studyMixOrder,
                    display = { order ->
                        when (order) {
                            StudyMixOrder.REVIEW_FIRST -> "先复习"
                            StudyMixOrder.MIXED -> "交错"
                            StudyMixOrder.NEW_FIRST -> "先新词"
                        }
                    },
                    onSelect = viewModel::setStudyMixOrder,
                )
                SliderRow(
                    label = "每日复习上限",
                    initial = settings.reviewLimit.toFloat(),
                    valueRange = 0f..AppSettings.MAX_REVIEW_LIMIT.toFloat(),
                    display = { if (it.toInt() <= 0) "不限" else "${it.toInt()} 个" },
                    onCommit = { viewModel.setReviewLimit(it.toInt()) },
                )
                SliderRow(
                    label = "最长复习间隔",
                    initial = settings.maxIntervalDays.toFloat(),
                    valueRange = AppSettings.MIN_MAX_INTERVAL_DAYS.toFloat()..
                        AppSettings.MAX_MAX_INTERVAL_DAYS.toFloat(),
                    display = { "${it.toInt()} 天" },
                    onCommit = { viewModel.setMaxIntervalDays(it.toInt()) },
                )
                SwitchRow(
                    label = "间隔随机抖动",
                    checked = settings.intervalFuzzEnabled,
                    onChange = viewModel::setIntervalFuzzEnabled,
                )
                SwitchRow(
                    label = "熟悉度保底间隔",
                    checked = settings.familiarityFloorEnabled,
                    onChange = viewModel::setFamiliarityFloorEnabled,
                )
                // 筛选器收成一行入口，点开后在弹窗里逐项调整。
                TextButton(
                    onClick = {
                        viewModel.onFilterDialogOpened()
                        showFilterDialog = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        AppIcons.Filter,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("筛选器（字符 / 长度 / 开头结尾 / 熟悉度 / 跳转词）")
                }
                SliderRow(
                    label = "自动推进间隔",
                    initial = settings.quickLearnIntervalMs.toFloat(),
                    valueRange = AppConstants.MIN_QUICK_LEARN_INTERVAL_MS.toFloat()..
                        AppConstants.MAX_QUICK_LEARN_INTERVAL_MS.toFloat(),
                    display = { "${it.toInt()} 毫秒" },
                    onCommit = { viewModel.setQuickLearnIntervalMs(it.toInt()) },
                )
                SwitchRow(
                    label = "自动发音",
                    checked = settings.autoPronounceEnabled,
                    onChange = viewModel::setAutoPronounceEnabled,
                    icon = AppIcons.AutoPronounce,
                )
                SegmentedRow(
                    label = "发音口音",
                    options = listOf("英式" to Accent.BRITISH, "美式" to Accent.AMERICAN),
                    current = settings.accent,
                    display = { accent -> if (accent == Accent.BRITISH) "英式" else "美式" },
                    onSelect = viewModel::setAccent,
                )
                SwitchRow(
                    label = "滑动音效",
                    checked = settings.swipeSoundEnabled,
                    onChange = viewModel::setSwipeSoundEnabled,
                    icon = AppIcons.SwipeSound,
                )
                // 内置音效多种可选（需求 十.8）；自定义音效优先于内置。
                if (settings.swipeSoundUri == null) {
                    var showSoundPicker by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSoundPicker = true }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "内置音效",
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = swipeSoundName(settings.builtInSwipeSoundId),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (showSoundPicker) {
                        AlertDialog(
                            onDismissRequest = { showSoundPicker = false },
                            title = { Text("内置音效") },
                            text = {
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    BUILT_IN_SWIPE_SOUNDS.forEach { (id, name) ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { viewModel.setBuiltInSwipeSoundId(id) }
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            RadioButton(
                                                selected = settings.builtInSwipeSoundId == id,
                                                onClick = null,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(name)
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showSoundPicker = false }) { Text("完成") }
                            },
                        )
                    }
                } else {
                    Text(
                        text = "音效：使用自定义音效文件（优先于内置音效）",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(
                        onClick = { viewModel.clearSwipeSoundUri() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("恢复内置音效") }
                }
                val soundPicker = worlwindow.app.ui.common.rememberDocumentPicker(
                    onPicked = { uri -> viewModel.setSwipeSoundUri(uri) },
                )
                TextButton(
                    onClick = soundPicker,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("导入自定义音效（单个 mp3/ogg/wav）") }
                SwitchRow(
                    label = "振动反馈",
                    checked = settings.vibrationEnabled,
                    onChange = viewModel::setVibrationEnabled,
                    icon = AppIcons.Vibration,
                )
                SliderRow(
                    label = "补充学习数量",
                    initial = settings.extraStudyCount.toFloat(),
                    valueRange = AppSettings.MIN_EXTRA_STUDY_COUNT.toFloat()..
                        AppSettings.MAX_EXTRA_STUDY_COUNT.toFloat(),
                    display = { "${it.toInt()}" },
                    // 区间内每个整数一个刻度：中间刻度数 = 取值个数 - 两端。
                    steps = AppSettings.MAX_EXTRA_STUDY_COUNT -
                        AppSettings.MIN_EXTRA_STUDY_COUNT - 1,
                    onCommit = { viewModel.setExtraStudyCount(it.toInt()) },
                )
                // 背屏学习模式并入“学习”组（原独立分组）。
                IconRow(icon = AppIcons.Tts, label = "背屏中文朗读：TTS-第一释义")
                IconRow(icon = AppIcons.AutoPronounce, label = "背屏英文朗读：MDD音频")
                val englishFirstLabel = stringResource(R.string.backscreen_english_first)
                val chineseFirstLabel = stringResource(R.string.backscreen_chinese_first)
                SegmentedRow(
                    label = stringResource(R.string.backscreen_speech_order),
                    icon = AppIcons.SpeechOrder,
                    options = listOf(
                        englishFirstLabel to BackscreenSpeechOrder.ENGLISH_FIRST,
                        chineseFirstLabel to BackscreenSpeechOrder.CHINESE_FIRST,
                    ),
                    current = settings.backscreenSpeechOrder,
                    display = { order ->
                        if (order == BackscreenSpeechOrder.ENGLISH_FIRST) englishFirstLabel else chineseFirstLabel
                    },
                    onSelect = viewModel::setBackscreenSpeechOrder,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "例句学习",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderRow(
                    label = "例句学习单词数量",
                    initial = settings.exampleWordCount.toFloat(),
                    valueRange = AppSettings.MIN_EXAMPLE_WORD_COUNT.toFloat()..
                        AppSettings.MAX_EXAMPLE_WORD_COUNT.toFloat(),
                    display = { "${it.toInt()} 个" },
                    steps = AppSettings.MAX_EXAMPLE_WORD_COUNT -
                        AppSettings.MIN_EXAMPLE_WORD_COUNT - 1,
                    onCommit = { viewModel.setExampleWordCount(it.toInt()) },
                )
                SliderRow(
                    label = "自动连播间隔",
                    initial = settings.exampleAutoIntervalMs / 1000f,
                    valueRange = AppSettings.MIN_EXAMPLE_AUTO_INTERVAL_MS / 1000f..
                        AppSettings.MAX_EXAMPLE_AUTO_INTERVAL_MS / 1000f,
                    display = { String.format(US, "%.1f 秒", it) },
                    steps = (AppSettings.MAX_EXAMPLE_AUTO_INTERVAL_MS -
                        AppSettings.MIN_EXAMPLE_AUTO_INTERVAL_MS) / 100 - 1,
                    onCommit = { viewModel.setExampleAutoIntervalMs((it * 1000).roundToInt()) },
                )
            }

            SettingsGroup(title = "手势", icon = AppIcons.Undo) {
                SliderRow(
                    label = "手势角度",
                    initial = settings.gestureAngleDegrees.toFloat(),
                    valueRange = AppSettings.MIN_GESTURE_ANGLE_DEGREES.toFloat()..
                        AppSettings.MAX_GESTURE_ANGLE_DEGREES.toFloat(),
                    display = { "${it.toInt()}°" },
                    onCommit = { viewModel.setGestureAngleDegrees(it.toInt()) },
                )
                SliderRow(
                    label = "摇一摇灵敏度（0 = 关闭）",
                    initial = settings.shakeSensitivity,
                    valueRange = 0f..1f,
                    display = { if (it <= 0.01f) "关闭" else String.format(US, "%.0f%%", it * 100) },
                    onCommit = { viewModel.setShakeSensitivity(it) },
                )
                SegmentedRow(
                    label = "摇一摇恢复策略",
                    options = listOf(
                        "关闭快速学习，手动恢复" to ShakeRecoveryStrategy.CLOSE_QUICK_LEARN,
                        "暂停后自动继续" to ShakeRecoveryStrategy.PAUSE_THEN_RESUME,
                    ),
                    current = settings.shakeRecoveryStrategy,
                    display = { strategy ->
                        if (strategy == ShakeRecoveryStrategy.CLOSE_QUICK_LEARN) {
                            "关闭快速学习，手动恢复"
                        } else {
                            "暂停后自动继续"
                        }
                    },
                    onSelect = viewModel::setShakeRecoveryStrategy,
                )
                if (settings.shakeRecoveryStrategy == ShakeRecoveryStrategy.PAUSE_THEN_RESUME) {
                    SliderRow(
                        label = "摇一摇暂停时长",
                        initial = settings.shakePauseSeconds.toFloat(),
                        valueRange = AppConstants.MIN_BACKSCREEN_PAUSE_SECONDS.toFloat()..
                            AppConstants.MAX_BACKSCREEN_PAUSE_SECONDS.toFloat(),
                        steps = AppConstants.MAX_BACKSCREEN_PAUSE_SECONDS -
                            AppConstants.MIN_BACKSCREEN_PAUSE_SECONDS - 1,
                        display = { "${it.toInt()} 秒" },
                        onCommit = { viewModel.setShakePauseSeconds(it.toInt()) },
                    )
                }
            }

            SettingsGroup(title = "外观", icon = AppIcons.Appearance) {
                SegmentedRow(
                    label = "标题/主体顺序",
                    options = listOf(
                        "标题在上" to ContentOrder.TITLE_FIRST,
                        "主体在上" to ContentOrder.BODY_FIRST,
                    ),
                    current = settings.contentOrder,
                    display = { order -> if (order == ContentOrder.TITLE_FIRST) "标题在上" else "主体在上" },
                    onSelect = viewModel::setContentOrder,
                )
                SliderRow(
                    label = "单词字母间隔",
                    initial = settings.wordLetterSpacingEm,
                    valueRange = AppSettings.MIN_WORD_LETTER_SPACING_EM..
                        AppSettings.MAX_WORD_LETTER_SPACING_EM,
                    display = { String.format(US, "%.2f em", it) },
                    onCommit = { viewModel.setWordLetterSpacingEm(it) },
                )
                SliderRow(
                    label = "单词字号",
                    initial = settings.wordFontSizeSp,
                    valueRange = AppSettings.MIN_WORD_FONT_SIZE_SP..
                        AppSettings.MAX_WORD_FONT_SIZE_SP,
                    display = { String.format(US, "%.0f sp", it) },
                    onCommit = { viewModel.setWordFontSizeSp(it) },
                )
                WordColorRow(
                    argb = settings.wordColorArgb,
                    onPick = viewModel::setWordColorArgb,
                )
                // 底色、图片背景、遮罩强度与词典 Tab 的“外观设置”指向同一份设置（需求 三 词典 Tab 7）。
                val imagePicker = worlwindow.app.ui.common.rememberDocumentPicker(
                    mimeTypes = arrayOf("image/*"),
                    onPicked = { uri -> viewModel.setAppearanceBackgroundImage(uri) },
                )
                AppearanceSettingsPanel(
                    appearance = settings.appearance,
                    onBaseColor = viewModel::setAppearanceBaseColor,
                    onPickImage = imagePicker,
                    onClearImage = viewModel::clearAppearanceBackgroundImage,
                    onMaskOpacity = viewModel::setAppearanceMaskOpacity,
                    // 学习 Tab 不再提供“软件底色”，只在词典 Tab 的外观设置里改。
                    showBaseColor = false,
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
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
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.goalWordsEmpty,
            ) {
                Text(text = if (state.goalWordsEmpty) "今日暂无可学单词" else "开始学习")
            }
        } else {
            // 每日目标完成后的两个入口，“今日内容复习”在上（需求 三.6）
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onStartContentReview,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(AppIcons.ReviewToday, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("今日内容复习")
                }
                OutlinedButton(
                    onClick = onStartExtra,
                    modifier = Modifier.fillMaxWidth(),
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
 * 分组设置标题（需求 三.2）；可选图标与全局线性图标风格统一（需求 14.9、14.11）。
 *
 * 可折叠：学习 Tab 只保留“学习 / 手势 / 外观”三组，默认全部收起，点标题展开。
 */
@Composable
private fun SettingsGroup(title: String, icon: ImageVector? = null, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) AppIcons.MoveUp else AppIcons.MoveDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                content()
            }
        }
    }
}

/** 带图标的说明行（背屏学习模式设置项，需求 14.11）。 */
@Composable
private fun IconRow(icon: ImageVector, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** 数值步进行（点击 ± 提交，避免输入法未提交触发整页重算）。 */
@Composable
private fun StepperRow(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    display: (Int) -> String = { "$it" },
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "$label：${display(value)}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { if (value > min) onChange(value - 1) }) {
            Text("−", style = MaterialTheme.typography.titleLarge)
        }
        IconButton(onClick = { if (value < max) onChange(value + 1) }) {
            Text("+", style = MaterialTheme.typography.titleLarge)
        }
    }
}

/** 单选分段行；可选图标（需求 14.9）。 */
@Composable
private fun <T> SegmentedRow(
    label: String,
    options: List<Pair<String, T>>,
    current: T,
    display: (T) -> String,
    onSelect: (T) -> Unit,
    icon: ImageVector? = null,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = "$label：${display(current)}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (optionLabel, optionValue) ->
                OutlinedButton(
                    onClick = { onSelect(optionValue) },
                    enabled = optionValue != current,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(optionLabel, maxLines = 1)
                }
            }
        }
    }
}

/** 滑动条行：拖动结束才提交，避免重算风暴。 */
@Composable
private fun SliderRow(
    label: String,
    initial: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    display: (Float) -> String,
    steps: Int = 0,
    onCommit: (Float) -> Unit,
) {
    var value by remember(initial) { mutableFloatStateOf(initial) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "$label：${display(value)}",
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = value,
            onValueChange = { value = it },
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = { onCommit(value) },
        )
    }
}

/** 单词颜色行：色块 + 当前 ARGB，点击打开 HSV 颜色编辑器。 */
@Composable
private fun WordColorRow(
    argb: Int?,
    onPick: (Int?) -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showPicker = true }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "单词颜色",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(argb?.let(::Color) ?: MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = argb?.let { String.format(Locale.ROOT, "#%08X", it) } ?: "默认",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (showPicker) {
        ColorPickerDialog(
            title = "单词颜色",
            initialArgb = argb,
            onDismiss = { showPicker = false },
            onConfirm = {
                onPick(it)
                showPicker = false
            },
        )
    }
}

/** 逗号分隔列表输入行（前缀/后缀剔除共用，大小写不敏感）。 */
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
    contentCheck: ContentCheckState,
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
                    StepperRow(
                        label = "空格最多出现",
                        value = filter.maxSpaces,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxSpaces = it)) },
                    )
                    StepperRow(
                        label = "连字符最多出现",
                        value = filter.maxHyphens,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxHyphens = it)) },
                    )
                    StepperRow(
                        label = "单引号最多出现",
                        value = filter.maxApostrophes,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxApostrophes = it)) },
                    )
                    StepperRow(
                        label = "其他字符最多出现",
                        value = filter.maxOtherChars,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxOtherChars = it)) },
                    )
                    StepperRow(
                        label = "数字最多出现",
                        value = filter.maxDigits,
                        min = 0,
                        max = maxCount,
                        display = { "$it 次" },
                        onChange = { onUpdate(filter.copy(maxDigits = it)) },
                    )

                    Text("单词长度（不含空格、连字符、单引号）", style = MaterialTheme.typography.titleSmall)
                    StepperRow(
                        label = "长度下限",
                        value = filter.minLength,
                        min = 1,
                        max = maxLength,
                        onChange = { onUpdate(filter.copy(minLength = it)) },
                    )
                    StepperRow(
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

                    Text("内容筛选（需检查词条正文）", style = MaterialTheme.typography.titleSmall)
                    SwitchRow(
                        label = "筛除跳转单词（只有跳转、没有正文）",
                        checked = filter.excludeRedirectWords,
                        onChange = { onUpdate(filter.copy(excludeRedirectWords = it)) },
                    )
                    if (filter.excludeRedirectWords) {
                        val total = contentCheck.total
                        val fraction = if (total > 0) {
                            contentCheck.checked.toFloat() / total
                        } else {
                            0f
                        }
                        Text(
                            text = when {
                                contentCheck.running ->
                                    "正在检查当前词典：${contentCheck.checked} / $total 条词条"
                                total > 0 && contentCheck.checked >= total ->
                                    "内容检查已完成：共 $total 条词条"
                                total > 0 ->
                                    "内容检查：${contentCheck.checked} / $total 条（暂停中，回到学习页继续）"
                                else -> "内容检查：等待开始（只读短词条，大词典可能需要一会儿）"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Text("熟悉度区间", style = MaterialTheme.typography.titleSmall)
                    StepperRow(
                        label = "熟悉度下限",
                        value = filter.minFamiliarity,
                        min = -3,
                        max = 100,
                        onChange = { onUpdate(filter.copy(minFamiliarity = it)) },
                    )
                    StepperRow(
                        label = "熟悉度上限",
                        value = filter.maxFamiliarity,
                        min = -3,
                        max = 100,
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
