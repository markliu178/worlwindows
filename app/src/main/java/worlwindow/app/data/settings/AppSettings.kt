package worlwindow.app.data.settings

import worlwindow.app.util.AppConstants

/** 学习顺序（需求 五.4）。 */
enum class StudyOrder {
    /** 随机模式。 */
    RANDOM,

    /** 词典原顺序。 */
    DICTIONARY_ORDER,
    ;

    companion object {
        fun fromStorage(value: String): StudyOrder? = entries.firstOrNull { it.name == value }
    }
}

/** 发音口音（需求 五.7、十）。 */
enum class Accent {
    BRITISH,
    AMERICAN,
    ;

    companion object {
        fun fromStorage(value: String): Accent? = entries.firstOrNull { it.name == value }
    }
}

/** 摇一摇后的恢复策略（需求 八.8、五.13）。 */
enum class ShakeRecoveryStrategy {
    /** 关闭快速学习，需手动恢复（默认）。 */
    CLOSE_QUICK_LEARN,

    /** 暂停若干秒后自动继续。 */
    PAUSE_THEN_RESUME,
    ;

    companion object {
        fun fromStorage(value: String): ShakeRecoveryStrategy? =
            entries.firstOrNull { it.name == value }
    }
}

/** 卡片标题与主体的上下顺序（需求 五.14、十一）。 */
enum class ContentOrder {
    TITLE_FIRST,
    BODY_FIRST,
    ;

    companion object {
        fun fromStorage(value: String): ContentOrder? = entries.firstOrNull { it.name == value }
    }
}

/** 背屏学习模式中英文发音顺序（需求 九.7）。 */
enum class BackscreenSpeechOrder {
    ENGLISH_FIRST,
    CHINESE_FIRST,
    ;

    companion object {
        fun fromStorage(value: String): BackscreenSpeechOrder? =
            entries.firstOrNull { it.name == value }
    }
}

/** 四个可自定义顺序的学习快捷按钮（需求 七 底部快捷按钮自定义）。 */
enum class QuickButton {
    EXCHANGE,
    PRONOUNCE,
    QUICK_LEARN,
    UNKNOWN,
    ;

    companion object {
        fun fromStorage(value: String): QuickButton? = entries.firstOrNull { it.name == value }
    }
}

/**
 * 智能筛选器（需求 五.5）。
 *
 * 各项为 AND 关系；长度上下限为 null 表示不限制。
 */
data class SmartFilterSettings(
    val excludeNumbers: Boolean = true,
    val minLength: Int? = null,
    val maxLength: Int? = null,
    val minFamiliarity: Int = 0,
    val maxFamiliarity: Int = 13,
    /** 逗号分隔的剔除前缀；匹配时大小写不敏感。 */
    val excludedPrefixes: String = "",
    /** 只保留纯英文单词（剔除含数字、中文、符号等的词条）。 */
    val pureEnglishOnly: Boolean = false,
    /**
     * 要剔除的后缀（如 ing、ed、ly），大小写不敏感。
     * 空列表表示不限制。
     */
    val excludedSuffixes: List<String> = emptyList(),
)

/** 第 5 层：设置层的筛选器转 engine 筛选器。 */
fun SmartFilterSettings.toEngineFilter() = worlwindow.app.engine.SmartFilter(
    excludeArabicDigits = excludeNumbers,
    minLength = minLength,
    maxLength = maxLength,
    familiarityMin = minFamiliarity,
    familiarityMax = maxFamiliarity,
    excludedPrefixes = excludedPrefixes
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() },
    pureEnglishOnly = pureEnglishOnly,
    excludedSuffixes = excludedSuffixes
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet(),
)

/**
 * 外观设置（第 12 层，需求 14.3–14.4、三 词典 Tab 7）。
 *
 * - [baseColorArgb]：软件底色（ARGB），null 表示默认配色；
 * - [backgroundImageUri]：图片背景（SAF 持久化 URI），null 表示纯色；
 * - [maskOpacityPercent]：图片背景上的可读性遮罩强度 0–90，默认 40。
 * 亮/暗模式始终跟随系统。词典 Tab 与学习 Tab 的外观分组指向同一份设置。
 */
data class AppearanceSettings(
    val baseColorArgb: Int? = null,
    val backgroundImageUri: String? = null,
    val maskOpacityPercent: Int = DEFAULT_MASK_OPACITY_PERCENT,
) {
    companion object {
        const val DEFAULT_MASK_OPACITY_PERCENT = 40
        const val MIN_MASK_OPACITY_PERCENT = 0
        const val MAX_MASK_OPACITY_PERCENT = 90
    }
}

/**
 * 全部类型化设置。
 *
 * 默认值依据需求文档：口音默认英式、滑动音效默认开、振动默认开、
 * 摇一摇默认“关闭快速学习、手动恢复”、暂停默认 5 秒、快速学习间隔取范围内默认值。
 * 需求未指定默认值的项（每日新学数量、学习顺序、补充数量等）取下列常量。
 */
data class AppSettings(
    // 学习
    val studyDictionaryId: String? = null,
    val dailyNewTarget: Int = DEFAULT_DAILY_NEW_TARGET,
    val studyOrder: StudyOrder = StudyOrder.RANDOM,
    val smartFilter: SmartFilterSettings = SmartFilterSettings(),

    // 快速学习
    val quickLearnIntervalMs: Int = DEFAULT_QUICK_LEARN_INTERVAL_MS,

    // 发音与反馈
    val autoPronounceEnabled: Boolean = true,
    val accent: Accent = Accent.BRITISH,
    val swipeSoundEnabled: Boolean = true,
    /** 通过 SAF 导入的自定义音效 URI；为 null 时使用内置音效。 */
    val swipeSoundUri: String? = null,
    /** 内置滑动音效编号（1–3，需求 十.8“内置几种可选”）。 */
    val builtInSwipeSoundId: Int = DEFAULT_BUILT_IN_SWIPE_SOUND_ID,
    val vibrationEnabled: Boolean = true,

    // 补充学习
    val extraStudyCount: Int = DEFAULT_EXTRA_STUDY_COUNT,

    // 手势与摇一摇
    val gestureAngleDegrees: Int = DEFAULT_GESTURE_ANGLE_DEGREES,
    /** 0f–1f，越大越灵敏。 */
    val shakeSensitivity: Float = DEFAULT_SHAKE_SENSITIVITY,
    val shakeRecoveryStrategy: ShakeRecoveryStrategy = ShakeRecoveryStrategy.CLOSE_QUICK_LEARN,
    val shakePauseSeconds: Int = AppConstants.DEFAULT_BACKSCREEN_PAUSE_SECONDS,

    // 外观与按钮顺序
    val contentOrder: ContentOrder = ContentOrder.TITLE_FIRST,
    val portraitButtonOrder: List<QuickButton> = DEFAULT_PORTRAIT_BUTTON_ORDER,
    val landscapeButtonOrder: List<QuickButton> = DEFAULT_LANDSCAPE_BUTTON_ORDER,
    /** 第 12 层：底色、图片背景与可读性遮罩。 */
    val appearance: AppearanceSettings = AppearanceSettings(),
    /** 学习卡片单词的字母间隔（em，0 = 紧密）。 */
    val wordLetterSpacingEm: Float = DEFAULT_WORD_LETTER_SPACING_EM,

    // 全局发音库
    val globalBritishAudioLibraryUri: String? = null,
    val globalAmericanAudioLibraryUri: String? = null,

    // 背屏学习模式（无总开关，需求 九.1；仅中英文发音顺序可配）
    val backscreenSpeechOrder: BackscreenSpeechOrder = BackscreenSpeechOrder.ENGLISH_FIRST,

    // 词典文件夹（需求变更：选择文件夹后自动识别并导入其中全部词典）
    val dictionaryFolderUri: String? = null,
) {
    companion object {
        const val DEFAULT_DAILY_NEW_TARGET = 20
        const val MAX_DAILY_NEW_TARGET = 1000

        const val DEFAULT_EXTRA_STUDY_COUNT = 10
        const val MAX_EXTRA_STUDY_COUNT = 1000

        /** 需求要求默认值在 500–3333ms 范围内。 */
        const val DEFAULT_QUICK_LEARN_INTERVAL_MS = 2000

        const val DEFAULT_GESTURE_ANGLE_DEGREES = 36
        const val MIN_GESTURE_ANGLE_DEGREES = 10
        const val MAX_GESTURE_ANGLE_DEGREES = 80

        const val DEFAULT_SHAKE_SENSITIVITY = 0.5f

        /** 单词字母间隔（em）：默认略微拉开，便于阅读。 */
        const val DEFAULT_WORD_LETTER_SPACING_EM = 0.12f
        const val MIN_WORD_LETTER_SPACING_EM = 0f
        const val MAX_WORD_LETTER_SPACING_EM = 0.6f

        /** 内置滑动音效数量与默认编号（res/raw/swipe_sound_1..3）。 */
        const val BUILT_IN_SWIPE_SOUND_COUNT = 3
        const val DEFAULT_BUILT_IN_SWIPE_SOUND_ID = 1

        val DEFAULT_PORTRAIT_BUTTON_ORDER: List<QuickButton> = listOf(
            QuickButton.EXCHANGE,
            QuickButton.PRONOUNCE,
            QuickButton.QUICK_LEARN,
            QuickButton.UNKNOWN,
        )

        val DEFAULT_LANDSCAPE_BUTTON_ORDER: List<QuickButton> = listOf(
            QuickButton.UNKNOWN,
            QuickButton.QUICK_LEARN,
            QuickButton.PRONOUNCE,
            QuickButton.EXCHANGE,
        )

        /**
         * 把持久化的按钮顺序补齐为固定四个按钮：去重、丢弃非法值，缺失的按默认顺序补足。
         * 保证 UI 层读到的顺序永远完整。
         */
        fun normalizeButtonOrder(
            order: List<QuickButton>,
            fallback: List<QuickButton>,
        ): List<QuickButton> {
            val result = order.distinct().toMutableList()
            fallback.forEach { button ->
                if (button !in result) result.add(button)
            }
            return result
        }
    }
}
