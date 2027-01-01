package worlwindow.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import worlwindow.app.data.local.dao.SettingDao
import worlwindow.app.data.local.entity.SettingEntity
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.AppearanceMirror
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.BackscreenSpeechOrder
import worlwindow.app.data.settings.ContentOrder
import worlwindow.app.data.settings.DictationAccent
import worlwindow.app.data.settings.DictationQueueMode
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.data.settings.SettingsKeys
import worlwindow.app.data.settings.ShakeRecoveryStrategy
import worlwindow.app.data.settings.SmartFilterSettings
import worlwindow.app.data.settings.StudyMixOrder
import worlwindow.app.data.settings.StudyOrder
import worlwindow.app.util.AppConstants

/**
 * 设置仓库：settings 表的唯一入口。
 *
 * 第 2 层提供类型化读写、默认值与取值校验；UI 与其他层不得直接访问 SettingDao。
 * 所有写入都会立即落库，重启后保留。
 */
class SettingsRepository(
    private val settingDao: SettingDao,
    /** 外观镜像：仅用于冷启动首帧快速拿到真实外观，可为空（测试场景）。 */
    private val appearanceMirror: AppearanceMirror? = null,
) {

    /** 同步读取外观镜像（不访问数据库）；供冷启动首帧设置初始外观。 */
    fun cachedAppearance(): worlwindow.app.data.settings.AppearanceSettings =
        appearanceMirror?.read() ?: worlwindow.app.data.settings.AppearanceSettings()

    /** 一次性读取全部设置（缺失项使用默认值）。 */
    suspend fun load(): AppSettings {
        val values = settingDao.getAll().associate { it.key to it.value }
        return decode(values)
    }

    /** 观察全部设置，任一设置变化都会重新发射类型化结果。 */
    fun observe(): Flow<AppSettings> =
        settingDao.observeAll().map { rows -> decode(rows.associate { it.key to it.value }) }

    // ---------------------------------------------------------------- 学习

    suspend fun setStudyDictionaryId(dictionaryId: String?) =
        putOrDelete(SettingsKeys.STUDY_DICTIONARY_ID, dictionaryId?.takeIf { it.isNotBlank() })

    suspend fun setDailyNewTarget(target: Int) = put(
        SettingsKeys.DAILY_NEW_TARGET,
        target.coerceIn(1, AppSettings.MAX_DAILY_NEW_TARGET).toString(),
    )

    suspend fun setStudyOrder(order: StudyOrder) = put(SettingsKeys.STUDY_ORDER, order.name)

    // ------------------------------------------------------- SM-2 复习算法

    suspend fun setMaxIntervalDays(days: Int) = put(
        SettingsKeys.MAX_INTERVAL_DAYS,
        days.coerceIn(
            AppSettings.MIN_MAX_INTERVAL_DAYS,
            AppSettings.MAX_MAX_INTERVAL_DAYS,
        ).toString(),
    )

    suspend fun setIntervalFuzzEnabled(enabled: Boolean) =
        put(SettingsKeys.INTERVAL_FUZZ_ENABLED, enabled.toString())

    suspend fun setFamiliarityFloorEnabled(enabled: Boolean) =
        put(SettingsKeys.FAMILIARITY_FLOOR_ENABLED, enabled.toString())

    suspend fun setReviewLimit(limit: Int) = put(
        SettingsKeys.REVIEW_LIMIT,
        limit.coerceIn(0, AppSettings.MAX_REVIEW_LIMIT).toString(),
    )

    suspend fun setStudyMixOrder(order: StudyMixOrder) =
        put(SettingsKeys.STUDY_MIX_ORDER, order.name)

    /** 学习算法版本（升级时用于清空不兼容的会话缓存）。 */
    suspend fun srsAlgorithmVersion(): Int =
        settingDao.get(SettingsKeys.SRS_ALGORITHM_VERSION)?.toIntOrNull() ?: 1

    suspend fun setSrsAlgorithmVersion(version: Int) =
        put(SettingsKeys.SRS_ALGORITHM_VERSION, version.toString())

    /** 内容检查口径版本（变化时重跑词条检查）。 */
    suspend fun contentCheckVersion(): Int =
        settingDao.get(SettingsKeys.CONTENT_CHECK_VERSION)?.toIntOrNull() ?: 1

    suspend fun setContentCheckVersion(version: Int) =
        put(SettingsKeys.CONTENT_CHECK_VERSION, version.toString())

    /** 智能筛选器整体保存；各项范围会被校正，长度与熟悉度区间保证下限 ≤ 上限。 */
    suspend fun setSmartFilter(filter: SmartFilterSettings) {
        val normalized = normalizeFilter(filter)
        put(SettingsKeys.FILTER_MAX_SPACES, normalized.maxSpaces.toString())
        put(SettingsKeys.FILTER_MAX_HYPHENS, normalized.maxHyphens.toString())
        put(SettingsKeys.FILTER_MAX_APOSTROPHES, normalized.maxApostrophes.toString())
        put(SettingsKeys.FILTER_MAX_OTHER_CHARS, normalized.maxOtherChars.toString())
        put(SettingsKeys.FILTER_MAX_DIGITS, normalized.maxDigits.toString())
        put(SettingsKeys.FILTER_MIN_LENGTH, normalized.minLength.toString())
        put(SettingsKeys.FILTER_MAX_LENGTH, normalized.maxLength.toString())
        put(SettingsKeys.FILTER_MIN_FAMILIARITY, normalized.minFamiliarity.toString())
        put(SettingsKeys.FILTER_MAX_FAMILIARITY, normalized.maxFamiliarity.toString())
        put(SettingsKeys.FILTER_EXCLUDED_PREFIXES, normalized.excludedPrefixes)
        put(SettingsKeys.FILTER_EXCLUDED_SUFFIXES, normalized.excludedSuffixes)
        put(
            SettingsKeys.FILTER_EXCLUDE_NO_DEFINITION_WORDS,
            normalized.excludeNoDefinitionWords.toString(),
        )
        put(
            SettingsKeys.FILTER_EXCLUDE_ALL_CAPS,
            normalized.excludeAllCaps.toString(),
        )
    }

    // ------------------------------------------------------------ 快速学习

    suspend fun setQuickLearnIntervalMs(intervalMs: Int) = put(
        SettingsKeys.QUICK_LEARN_INTERVAL_MS,
        intervalMs.coerceIn(
            AppConstants.MIN_QUICK_LEARN_INTERVAL_MS,
            AppConstants.MAX_QUICK_LEARN_INTERVAL_MS,
        ).toString(),
    )

    // ------------------------------------------------------------ 发音与反馈

    suspend fun setAutoPronounceEnabled(enabled: Boolean) =
        put(SettingsKeys.AUTO_PRONOUNCE_ENABLED, enabled.toString())

    suspend fun setAccent(accent: Accent) = put(SettingsKeys.PRONOUNCE_ACCENT, accent.name)

    suspend fun setSwipeSoundEnabled(enabled: Boolean) =
        put(SettingsKeys.SWIPE_SOUND_ENABLED, enabled.toString())

    /** 自定义滑动音效；传 null 恢复为内置音效。 */
    suspend fun setSwipeSoundUri(uri: String?) =
        putOrDelete(SettingsKeys.SWIPE_SOUND_URI, uri?.takeIf { it.isNotBlank() })

    /** 内置滑动音效编号（1–内置数量）。 */
    suspend fun setBuiltInSwipeSoundId(soundId: Int) = put(
        SettingsKeys.SWIPE_SOUND_BUILT_IN_ID,
        soundId.coerceIn(1, AppSettings.BUILT_IN_SWIPE_SOUND_COUNT).toString(),
    )

    suspend fun setVibrationEnabled(enabled: Boolean) =
        put(SettingsKeys.VIBRATION_ENABLED, enabled.toString())

    // ------------------------------------------------------------ 补充学习

    suspend fun setExtraStudyCount(count: Int) = put(
        SettingsKeys.EXTRA_STUDY_COUNT,
        count.coerceIn(
            AppSettings.MIN_EXTRA_STUDY_COUNT,
            AppSettings.MAX_EXTRA_STUDY_COUNT,
        ).toString(),
    )

    // ------------------------------------------------------------ 例句学习

    suspend fun setExampleWordCount(count: Int) = put(
        SettingsKeys.EXAMPLE_WORD_COUNT,
        count.coerceIn(
            AppSettings.MIN_EXAMPLE_WORD_COUNT,
            AppSettings.MAX_EXAMPLE_WORD_COUNT,
        ).toString(),
    )

    suspend fun setExampleAutoIntervalMs(intervalMs: Int) = put(
        SettingsKeys.EXAMPLE_AUTO_INTERVAL_MS,
        intervalMs.coerceIn(
            AppSettings.MIN_EXAMPLE_AUTO_INTERVAL_MS,
            AppSettings.MAX_EXAMPLE_AUTO_INTERVAL_MS,
        ).toString(),
    )

    /** 例句学习所选词典；空集表示全部取消（与“从未选择”的 null 区分）。 */
    suspend fun setExampleDictionaryIds(ids: Set<String>) =
        put(SettingsKeys.EXAMPLE_DICTIONARY_IDS, ids.joinToString(","))

    // ------------------------------------------------------------ 手势与摇一摇

    suspend fun setGestureAngleDegrees(degrees: Int) = put(
        SettingsKeys.GESTURE_ANGLE_DEGREES,
        degrees.coerceIn(
            AppSettings.MIN_GESTURE_ANGLE_DEGREES,
            AppSettings.MAX_GESTURE_ANGLE_DEGREES,
        ).toString(),
    )

    suspend fun setShakeSensitivity(sensitivity: Float) =
        put(SettingsKeys.SHAKE_SENSITIVITY, sensitivity.coerceIn(0f, 1f).toString())

    suspend fun setShakeRecoveryStrategy(strategy: ShakeRecoveryStrategy) =
        put(SettingsKeys.SHAKE_RECOVERY_STRATEGY, strategy.name)

    suspend fun setShakePauseSeconds(seconds: Int) = put(
        SettingsKeys.SHAKE_PAUSE_SECONDS,
        seconds.coerceIn(
            AppConstants.MIN_BACKSCREEN_PAUSE_SECONDS,
            AppConstants.MAX_BACKSCREEN_PAUSE_SECONDS,
        ).toString(),
    )

    // -------------------------------------------------------- 外观与按钮顺序

    suspend fun setContentOrder(order: ContentOrder) =
        put(SettingsKeys.CONTENT_ORDER, order.name)

    suspend fun setPortraitButtonOrder(order: List<QuickButton>) = put(
        SettingsKeys.PORTRAIT_BUTTON_ORDER,
        AppSettings.normalizeButtonOrder(order, AppSettings.DEFAULT_PORTRAIT_BUTTON_ORDER)
            .joinToString(",") { it.name },
    )

    suspend fun setLandscapeButtonOrder(order: List<QuickButton>) = put(
        SettingsKeys.LANDSCAPE_BUTTON_ORDER,
        AppSettings.normalizeButtonOrder(order, AppSettings.DEFAULT_LANDSCAPE_BUTTON_ORDER)
            .joinToString(",") { it.name },
    )

    // ---------------------------------------------------------------- 外观（第 12 层）

    /** 浅色模式的软件底色（ARGB）；传 null 恢复默认配色。 */
    suspend fun setAppearanceBaseColorLight(argb: Int?) {
        putOrDelete(SettingsKeys.APPEARANCE_BASE_COLOR_LIGHT, argb?.toString())
        appearanceMirror?.update { it.copy(baseColorLightArgb = argb) }
    }

    /** 深色模式的软件底色（ARGB）；传 null 恢复默认配色。 */
    suspend fun setAppearanceBaseColorDark(argb: Int?) {
        putOrDelete(SettingsKeys.APPEARANCE_BASE_COLOR_DARK, argb?.toString())
        appearanceMirror?.update { it.copy(baseColorDarkArgb = argb) }
    }

    /** 图片背景（SAF 持久化 URI）；传 null 清除。 */
    suspend fun setAppearanceBackgroundImageUri(uri: String?) {
        val normalized = uri?.takeIf { it.isNotBlank() }
        putOrDelete(SettingsKeys.APPEARANCE_BACKGROUND_IMAGE_URI, normalized)
        appearanceMirror?.update { it.copy(backgroundImageUri = normalized) }
    }

    /** 图片背景可读性遮罩强度（0–90）。 */
    suspend fun setAppearanceMaskOpacity(percent: Int) {
        val normalized = percent.coerceIn(
            worlwindow.app.data.settings.AppearanceSettings.MIN_MASK_OPACITY_PERCENT,
            worlwindow.app.data.settings.AppearanceSettings.MAX_MASK_OPACITY_PERCENT,
        )
        put(SettingsKeys.APPEARANCE_MASK_OPACITY, normalized.toString())
        appearanceMirror?.update { it.copy(maskOpacityPercent = normalized) }
    }

    /** 夜间模式：跟随系统 / 浅色 / 深色。 */
    suspend fun setDarkMode(mode: worlwindow.app.data.settings.DarkMode) {
        put(SettingsKeys.APPEARANCE_DARK_MODE, mode.name)
        appearanceMirror?.update { it.copy(darkMode = mode) }
    }

    /** 学习卡片单词字母间隔（em）。 */
    suspend fun setWordLetterSpacingEm(em: Float) = put(
        SettingsKeys.WORD_LETTER_SPACING_EM,
        em.coerceIn(
            AppSettings.MIN_WORD_LETTER_SPACING_EM,
            AppSettings.MAX_WORD_LETTER_SPACING_EM,
        ).toString(),
    )

    /** 学习卡片单词字号（sp）。 */
    suspend fun setWordFontSizeSp(sp: Float) = put(
        SettingsKeys.WORD_FONT_SIZE_SP,
        sp.coerceIn(
            AppSettings.MIN_WORD_FONT_SIZE_SP,
            AppSettings.MAX_WORD_FONT_SIZE_SP,
        ).toString(),
    )

    /** 学习卡片单词颜色（ARGB）；传 null 跟随主题。 */
    suspend fun setWordColorArgb(argb: Int?) =
        putOrDelete(SettingsKeys.WORD_COLOR_ARGB, argb?.toString())

    // ------------------------------------------------------------ 全局发音库

    suspend fun setGlobalBritishAudioLibraryUri(uri: String?) =
        putOrDelete(SettingsKeys.GLOBAL_BRITISH_AUDIO_URI, uri?.takeIf { it.isNotBlank() })

    suspend fun setGlobalAmericanAudioLibraryUri(uri: String?) =
        putOrDelete(SettingsKeys.GLOBAL_AMERICAN_AUDIO_URI, uri?.takeIf { it.isNotBlank() })

    suspend fun setGlobalBritishAudioLibraryUri2(uri: String?) =
        putOrDelete(SettingsKeys.GLOBAL_BRITISH_AUDIO_URI_2, uri?.takeIf { it.isNotBlank() })

    suspend fun setGlobalAmericanAudioLibraryUri2(uri: String?) =
        putOrDelete(SettingsKeys.GLOBAL_AMERICAN_AUDIO_URI_2, uri?.takeIf { it.isNotBlank() })

    suspend fun setGlobalBritishAudioLibraryUri3(uri: String?) =
        putOrDelete(SettingsKeys.GLOBAL_BRITISH_AUDIO_URI_3, uri?.takeIf { it.isNotBlank() })

    suspend fun setGlobalAmericanAudioLibraryUri3(uri: String?) =
        putOrDelete(SettingsKeys.GLOBAL_AMERICAN_AUDIO_URI_3, uri?.takeIf { it.isNotBlank() })

    // ------------------------------------------------------------ 背屏学习模式

    suspend fun setBackscreenSpeechOrder(order: BackscreenSpeechOrder) =
        put(SettingsKeys.BACKSCREEN_SPEECH_ORDER, order.name)

    // ------------------------------------------------------------ 听写练习

    suspend fun setDictationQueueMode(mode: DictationQueueMode) =
        put(SettingsKeys.DICTATION_QUEUE_MODE, mode.name)

    suspend fun setDictationRandomCount(count: Int) =
        put(
            SettingsKeys.DICTATION_RANDOM_COUNT,
            count.coerceIn(
                AppSettings.MIN_DICTATION_RANDOM_COUNT,
                AppSettings.MAX_DICTATION_RANDOM_COUNT,
            ).toString(),
        )

    suspend fun setDictationQuickLearnIntervalMs(intervalMs: Int) =
        put(
            SettingsKeys.DICTATION_QUICK_LEARN_INTERVAL_MS,
            intervalMs.coerceIn(
                AppSettings.MIN_DICTATION_QUICK_LEARN_INTERVAL_MS,
                AppSettings.MAX_DICTATION_QUICK_LEARN_INTERVAL_MS,
            ).toString(),
        )

    suspend fun setDictationAccent(accent: DictationAccent) =
        put(SettingsKeys.DICTATION_ACCENT, accent.name)

    // ------------------------------------------------------------ 词典文件夹

    /** 设置词典文件夹（SAF 树 URI）；传 null 取消文件夹。 */
    suspend fun setDictionaryFolderUri(uri: String?) =
        putOrDelete(SettingsKeys.DICTIONARY_FOLDER_URI, uri?.takeIf { it.isNotBlank() })

    // ------------------------------------------------------------------ 内部

    private suspend fun put(key: String, value: String) =
        settingDao.put(SettingEntity(key = key, value = value))

    private suspend fun putOrDelete(key: String, value: String?) {
        if (value == null) settingDao.delete(key) else put(key, value)
    }

    private fun normalizeFilter(filter: SmartFilterSettings): SmartFilterSettings {
        var minLength = filter.minLength
            .coerceIn(0, SmartFilterSettings.MAX_WORD_LENGTH)
        var maxLength = filter.maxLength
            .coerceIn(0, SmartFilterSettings.MAX_WORD_LENGTH)
        if (minLength > maxLength) {
            val swap = minLength
            minLength = maxLength
            maxLength = swap
        }
        var minFamiliarity = filter.minFamiliarity.coerceIn(-3, 13)
        var maxFamiliarity = filter.maxFamiliarity.coerceIn(-3, 13)
        if (minFamiliarity > maxFamiliarity) {
            val swap = minFamiliarity
            minFamiliarity = maxFamiliarity
            maxFamiliarity = swap
        }
        fun count(value: Int): Int = value.coerceIn(0, SmartFilterSettings.MAX_COUNT_LIMIT)
        // 统一存成英文单引号分隔的规范文本（去空白、去重）。
        fun tokens(text: String): String =
            SmartFilterSettings.splitTokens(text).joinToString("'")
        return filter.copy(
            maxSpaces = count(filter.maxSpaces),
            maxHyphens = count(filter.maxHyphens),
            maxApostrophes = count(filter.maxApostrophes),
            maxOtherChars = count(filter.maxOtherChars),
            maxDigits = count(filter.maxDigits),
            minLength = minLength,
            maxLength = maxLength,
            minFamiliarity = minFamiliarity,
            maxFamiliarity = maxFamiliarity,
            excludedPrefixes = tokens(filter.excludedPrefixes),
            excludedSuffixes = tokens(filter.excludedSuffixes),
        )
    }

    /** 从原始 key-value 解析类型化设置；非法或缺失值一律回退到默认值。 */
    private fun decode(values: Map<String, String>): AppSettings {
        val defaults = AppSettings()
        val defaultFilter = defaults.smartFilter
        val limit = SmartFilterSettings.MAX_COUNT_LIMIT
        val smartFilter = SmartFilterSettings(
            maxSpaces = values.int(SettingsKeys.FILTER_MAX_SPACES, defaultFilter.maxSpaces)
                .coerceIn(0, limit),
            maxHyphens = values.int(SettingsKeys.FILTER_MAX_HYPHENS, defaultFilter.maxHyphens)
                .coerceIn(0, limit),
            maxApostrophes = values.int(
                SettingsKeys.FILTER_MAX_APOSTROPHES,
                defaultFilter.maxApostrophes,
            ).coerceIn(0, limit),
            // 旧版本只有“剔除数字”开关：关闭时迁移为不限制。
            maxDigits = values[SettingsKeys.FILTER_MAX_DIGITS]?.toIntOrNull()?.coerceIn(0, limit)
                ?: if (values[SettingsKeys.FILTER_EXCLUDE_NUMBERS] == "false") limit else 0,
            // 旧版本只有“纯英文”开关：关闭时迁移为不限制。
            maxOtherChars = values[SettingsKeys.FILTER_MAX_OTHER_CHARS]
                ?.toIntOrNull()
                ?.coerceIn(0, limit)
                ?: if (values[SettingsKeys.FILTER_PURE_ENGLISH_ONLY] == "false") limit else 0,
            minLength = values.int(SettingsKeys.FILTER_MIN_LENGTH, defaultFilter.minLength),
            maxLength = values.int(SettingsKeys.FILTER_MAX_LENGTH, defaultFilter.maxLength),
            minFamiliarity = values.int(
                SettingsKeys.FILTER_MIN_FAMILIARITY,
                defaultFilter.minFamiliarity,
            ),
            maxFamiliarity = values.int(
                SettingsKeys.FILTER_MAX_FAMILIARITY,
                defaultFilter.maxFamiliarity,
            ),
            excludedPrefixes = values[SettingsKeys.FILTER_EXCLUDED_PREFIXES]
                ?: defaultFilter.excludedPrefixes,
            // 旧格式每个后缀一行：转成单引号分隔的文本。
            excludedSuffixes = values[SettingsKeys.FILTER_EXCLUDED_SUFFIXES]
                ?.split('\n')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && it != "\r" }
                ?.joinToString("'")
                ?: defaultFilter.excludedSuffixes,
            excludeNoDefinitionWords = values.boolean(
                SettingsKeys.FILTER_EXCLUDE_NO_DEFINITION_WORDS,
                values.boolean(
                    SettingsKeys.FILTER_EXCLUDE_REDIRECT_WORDS,
                    defaultFilter.excludeNoDefinitionWords,
                ),
            ),
            excludeAllCaps = values.boolean(
                SettingsKeys.FILTER_EXCLUDE_ALL_CAPS,
                defaultFilter.excludeAllCaps,
            ),
        )

        val settings = AppSettings(
            studyDictionaryId = values[SettingsKeys.STUDY_DICTIONARY_ID]
                ?.takeIf { it.isNotBlank() },
            dailyNewTarget = values.int(SettingsKeys.DAILY_NEW_TARGET, defaults.dailyNewTarget)
                .coerceIn(1, AppSettings.MAX_DAILY_NEW_TARGET),
            studyOrder = values[SettingsKeys.STUDY_ORDER]
                ?.let { StudyOrder.fromStorage(it) }
                ?: defaults.studyOrder,
            smartFilter = normalizeFilter(smartFilter),
            maxIntervalDays = values.int(
                SettingsKeys.MAX_INTERVAL_DAYS,
                defaults.maxIntervalDays,
            ).coerceIn(
                AppSettings.MIN_MAX_INTERVAL_DAYS,
                AppSettings.MAX_MAX_INTERVAL_DAYS,
            ),
            intervalFuzzEnabled = values.boolean(
                SettingsKeys.INTERVAL_FUZZ_ENABLED,
                defaults.intervalFuzzEnabled,
            ),
            familiarityFloorEnabled = values.boolean(
                SettingsKeys.FAMILIARITY_FLOOR_ENABLED,
                defaults.familiarityFloorEnabled,
            ),
            reviewLimit = values.int(
                SettingsKeys.REVIEW_LIMIT,
                defaults.reviewLimit,
            ).coerceIn(0, AppSettings.MAX_REVIEW_LIMIT),
            studyMixOrder = values[SettingsKeys.STUDY_MIX_ORDER]
                ?.let { StudyMixOrder.fromStorage(it) }
                ?: defaults.studyMixOrder,
            quickLearnIntervalMs = values.int(
                SettingsKeys.QUICK_LEARN_INTERVAL_MS,
                defaults.quickLearnIntervalMs,
            ).coerceIn(
                AppConstants.MIN_QUICK_LEARN_INTERVAL_MS,
                AppConstants.MAX_QUICK_LEARN_INTERVAL_MS,
            ),
            autoPronounceEnabled = values.boolean(
                SettingsKeys.AUTO_PRONOUNCE_ENABLED,
                defaults.autoPronounceEnabled,
            ),
            accent = values[SettingsKeys.PRONOUNCE_ACCENT]
                ?.let { Accent.fromStorage(it) }
                ?: defaults.accent,
            swipeSoundEnabled = values.boolean(
                SettingsKeys.SWIPE_SOUND_ENABLED,
                defaults.swipeSoundEnabled,
            ),
            swipeSoundUri = values[SettingsKeys.SWIPE_SOUND_URI]?.takeIf { it.isNotBlank() },
            builtInSwipeSoundId = values.int(
                SettingsKeys.SWIPE_SOUND_BUILT_IN_ID,
                defaults.builtInSwipeSoundId,
            ).coerceIn(1, AppSettings.BUILT_IN_SWIPE_SOUND_COUNT),
            vibrationEnabled = values.boolean(
                SettingsKeys.VIBRATION_ENABLED,
                defaults.vibrationEnabled,
            ),
            extraStudyCount = values.int(
                SettingsKeys.EXTRA_STUDY_COUNT,
                defaults.extraStudyCount,
            ).coerceIn(
                AppSettings.MIN_EXTRA_STUDY_COUNT,
                AppSettings.MAX_EXTRA_STUDY_COUNT,
            ),
            exampleWordCount = values.int(
                SettingsKeys.EXAMPLE_WORD_COUNT,
                defaults.exampleWordCount,
            ).coerceIn(
                AppSettings.MIN_EXAMPLE_WORD_COUNT,
                AppSettings.MAX_EXAMPLE_WORD_COUNT,
            ),
            exampleAutoIntervalMs = values.int(
                SettingsKeys.EXAMPLE_AUTO_INTERVAL_MS,
                defaults.exampleAutoIntervalMs,
            ).coerceIn(
                AppSettings.MIN_EXAMPLE_AUTO_INTERVAL_MS,
                AppSettings.MAX_EXAMPLE_AUTO_INTERVAL_MS,
            ),
            exampleDictionaryIds = values[SettingsKeys.EXAMPLE_DICTIONARY_IDS]?.let { raw ->
                raw.split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            },
            gestureAngleDegrees = values.int(
                SettingsKeys.GESTURE_ANGLE_DEGREES,
                defaults.gestureAngleDegrees,
            ).coerceIn(
                AppSettings.MIN_GESTURE_ANGLE_DEGREES,
                AppSettings.MAX_GESTURE_ANGLE_DEGREES,
            ),
            shakeSensitivity = values.float(
                SettingsKeys.SHAKE_SENSITIVITY,
                defaults.shakeSensitivity,
            ).coerceIn(0f, 1f),
            shakeRecoveryStrategy = values[SettingsKeys.SHAKE_RECOVERY_STRATEGY]
                ?.let { ShakeRecoveryStrategy.fromStorage(it) }
                ?: defaults.shakeRecoveryStrategy,
            shakePauseSeconds = values.int(
                SettingsKeys.SHAKE_PAUSE_SECONDS,
                defaults.shakePauseSeconds,
            ).coerceIn(
                AppConstants.MIN_BACKSCREEN_PAUSE_SECONDS,
                AppConstants.MAX_BACKSCREEN_PAUSE_SECONDS,
            ),
            contentOrder = values[SettingsKeys.CONTENT_ORDER]
                ?.let { ContentOrder.fromStorage(it) }
                ?: defaults.contentOrder,
            portraitButtonOrder = AppSettings.normalizeButtonOrder(
                values[SettingsKeys.PORTRAIT_BUTTON_ORDER]
                    ?.split(',')
                    ?.mapNotNull { QuickButton.fromStorage(it.trim()) }
                    ?: emptyList(),
                AppSettings.DEFAULT_PORTRAIT_BUTTON_ORDER,
            ),
            landscapeButtonOrder = AppSettings.normalizeButtonOrder(
                values[SettingsKeys.LANDSCAPE_BUTTON_ORDER]
                    ?.split(',')
                    ?.mapNotNull { QuickButton.fromStorage(it.trim()) }
                    ?: emptyList(),
                AppSettings.DEFAULT_LANDSCAPE_BUTTON_ORDER,
            ),
            appearance = worlwindow.app.data.settings.AppearanceSettings(
                // 旧版本只有一个底色：迁移时浅色/深色都以它作为初始值。
                baseColorLightArgb = (values[SettingsKeys.APPEARANCE_BASE_COLOR_LIGHT]
                    ?: values[SettingsKeys.APPEARANCE_BASE_COLOR])?.toIntOrNull(),
                baseColorDarkArgb = (values[SettingsKeys.APPEARANCE_BASE_COLOR_DARK]
                    ?: values[SettingsKeys.APPEARANCE_BASE_COLOR])?.toIntOrNull(),
                backgroundImageUri = values[SettingsKeys.APPEARANCE_BACKGROUND_IMAGE_URI]
                    ?.takeIf { it.isNotBlank() },
                maskOpacityPercent = values.int(
                    SettingsKeys.APPEARANCE_MASK_OPACITY,
                    worlwindow.app.data.settings.AppearanceSettings.DEFAULT_MASK_OPACITY_PERCENT,
                ).coerceIn(
                    worlwindow.app.data.settings.AppearanceSettings.MIN_MASK_OPACITY_PERCENT,
                    worlwindow.app.data.settings.AppearanceSettings.MAX_MASK_OPACITY_PERCENT,
                ),
                darkMode = worlwindow.app.data.settings.DarkMode.fromStorage(
                    values[SettingsKeys.APPEARANCE_DARK_MODE],
                ),
            ),
            globalBritishAudioLibraryUri = values[SettingsKeys.GLOBAL_BRITISH_AUDIO_URI]
                ?.takeIf { it.isNotBlank() },
            globalAmericanAudioLibraryUri = values[SettingsKeys.GLOBAL_AMERICAN_AUDIO_URI]
                ?.takeIf { it.isNotBlank() },
            globalBritishAudioLibraryUri2 = values[SettingsKeys.GLOBAL_BRITISH_AUDIO_URI_2]
                ?.takeIf { it.isNotBlank() },
            globalAmericanAudioLibraryUri2 = values[SettingsKeys.GLOBAL_AMERICAN_AUDIO_URI_2]
                ?.takeIf { it.isNotBlank() },
            globalBritishAudioLibraryUri3 = values[SettingsKeys.GLOBAL_BRITISH_AUDIO_URI_3]
                ?.takeIf { it.isNotBlank() },
            globalAmericanAudioLibraryUri3 = values[SettingsKeys.GLOBAL_AMERICAN_AUDIO_URI_3]
                ?.takeIf { it.isNotBlank() },
            backscreenSpeechOrder = values[SettingsKeys.BACKSCREEN_SPEECH_ORDER]
                ?.let { BackscreenSpeechOrder.fromStorage(it) }
                ?: defaults.backscreenSpeechOrder,
            dictationQueueMode = values[SettingsKeys.DICTATION_QUEUE_MODE]
                ?.let { DictationQueueMode.fromStorage(it) }
                ?: defaults.dictationQueueMode,
            dictationRandomCount = values.int(
                SettingsKeys.DICTATION_RANDOM_COUNT,
                defaults.dictationRandomCount,
            ).coerceIn(
                AppSettings.MIN_DICTATION_RANDOM_COUNT,
                AppSettings.MAX_DICTATION_RANDOM_COUNT,
            ),
            dictationQuickLearnIntervalMs = values.int(
                SettingsKeys.DICTATION_QUICK_LEARN_INTERVAL_MS,
                defaults.dictationQuickLearnIntervalMs,
            ).coerceIn(
                AppSettings.MIN_DICTATION_QUICK_LEARN_INTERVAL_MS,
                AppSettings.MAX_DICTATION_QUICK_LEARN_INTERVAL_MS,
            ),
            dictationAccent = values[SettingsKeys.DICTATION_ACCENT]
                ?.let { DictationAccent.fromStorage(it) }
                ?: defaults.dictationAccent,
            dictionaryFolderUri = values[SettingsKeys.DICTIONARY_FOLDER_URI]
                ?.takeIf { it.isNotBlank() },
            wordLetterSpacingEm = values.float(
                SettingsKeys.WORD_LETTER_SPACING_EM,
                defaults.wordLetterSpacingEm,
            ).coerceIn(
                AppSettings.MIN_WORD_LETTER_SPACING_EM,
                AppSettings.MAX_WORD_LETTER_SPACING_EM,
            ),
            wordFontSizeSp = values.float(
                SettingsKeys.WORD_FONT_SIZE_SP,
                defaults.wordFontSizeSp,
            ).coerceIn(
                AppSettings.MIN_WORD_FONT_SIZE_SP,
                AppSettings.MAX_WORD_FONT_SIZE_SP,
            ),
            wordColorArgb = values[SettingsKeys.WORD_COLOR_ARGB]?.toIntOrNull(),
        )
        // 旧版本升级上来、镜像还没写入过时，用数据库里的真实外观补种一次；
        // 之后的外观变更都由写入入口同步镜像，不再回头覆盖。
        if (appearanceMirror?.isInitialized() == false) {
            appearanceMirror.write(settings.appearance)
        }
        return settings
    }
}

private fun Map<String, String>.int(key: String, default: Int): Int =
    this[key]?.toIntOrNull() ?: default

private fun Map<String, String>.float(key: String, default: Float): Float =
    this[key]?.toFloatOrNull() ?: default

private fun Map<String, String>.boolean(key: String, default: Boolean): Boolean =
    this[key]?.toBooleanStrictOrNull() ?: default
