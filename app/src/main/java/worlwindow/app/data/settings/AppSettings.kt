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

/** 新词与到期复习的混合方式（学习 Tab 设置）。 */
enum class StudyMixOrder {
    /** 先复习、后新词（默认）。 */
    REVIEW_FIRST,

    /** 按比例交错。 */
    MIXED,

    /** 先新词、后复习。 */
    NEW_FIRST,
    ;

    companion object {
        fun fromStorage(value: String): StudyMixOrder? = entries.firstOrNull { it.name == value }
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

/** 听写练习的队列来源：词表页队列 / 每次进入随机抽取的临时队列。 */
enum class DictationQueueMode {
    WORD_LIST,
    RANDOM,
    ;

    companion object {
        fun fromStorage(value: String): DictationQueueMode? =
            entries.firstOrNull { it.name == value }
    }
}

/** 听写练习的英文发音模式（背屏与普通模式共用）。 */
enum class DictationAccent {
    BRITISH,
    AMERICAN,
    BRITISH_THEN_AMERICAN,
    AMERICAN_THEN_BRITISH,
    ;

    companion object {
        fun fromStorage(value: String): DictationAccent? =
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
 * 各项为 AND 关系：字符出现次数上限、有效长度区间、屏蔽开头/结尾、熟悉度区间。
 * 开头/结尾为文本，用户用英文单引号 `'` 分隔多项（也兼容逗号）。
 */
data class SmartFilterSettings(
    /** 空格最多出现次数。 */
    val maxSpaces: Int = 2,
    /** 连字符 `-` 最多出现次数。 */
    val maxHyphens: Int = 1,
    /** 单引号 `'` / `’` 最多出现次数。 */
    val maxApostrophes: Int = 1,
    /** 其它字符最多出现次数。 */
    val maxOtherChars: Int = 0,
    /** 数字最多出现次数。 */
    val maxDigits: Int = 0,
    val minLength: Int = 1,
    val maxLength: Int = 15,
    /** 熟悉度下限：仅作用于复习卡队列（今日内容复习 / 词表页进入的卡片复习）。 */
    val minFamiliarity: Int = -3,
    /** 熟悉度上限：仅作用于复习卡队列；默认 13（已掌握阈值）。 */
    val maxFamiliarity: Int = 13,
    /** 屏蔽开头；英文单引号分隔，匹配时大小写不敏感。 */
    val excludedPrefixes: String = "",
    /** 屏蔽结尾；英文单引号分隔，匹配时大小写不敏感。 */
    val excludedSuffixes: String = "",
    /**
     * 筛除无释义单词：词条含 `@@@LINK=`、`>Refer to<`，或正文完全无中文。
     *
     * 需要先做一次词条内容检查（正文 ≤500 字符），未检查的词条默认保留。
     */
    val excludeNoDefinitionWords: Boolean = false,
    /** 筛除纯大写词（字母全部为 A-Z，如 USA/IBM）。 */
    val excludeAllCaps: Boolean = false,
) {
    companion object {
        /** 字符出现次数上限的可调范围。 */
        const val MAX_COUNT_LIMIT = 10

        /** 单词有效长度的可调范围。 */
        const val MIN_WORD_LENGTH = 1
        const val MAX_WORD_LENGTH = 30

        /** 把 `'` 分隔的文本拆成词项（兼容逗号、中文逗号与换行）。 */
        fun splitTokens(text: String): List<String> =
            text.split('\'', ',', '，', '\n', '\r')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
    }
}

/** 第 5 层：设置层的筛选器转 engine 筛选器。 */
fun SmartFilterSettings.toEngineFilter(): worlwindow.app.engine.SmartFilter {
    return worlwindow.app.engine.SmartFilter(
        maxSpaces = maxSpaces,
        maxHyphens = maxHyphens,
        maxApostrophes = maxApostrophes,
        maxOtherChars = maxOtherChars,
        maxDigits = maxDigits,
        minLength = minLength,
        maxLength = maxLength,
        excludedPrefixes = SmartFilterSettings.splitTokens(excludedPrefixes),
        excludedSuffixes = SmartFilterSettings.splitTokens(excludedSuffixes).toSet(),
        excludeNoDefinitionWords = excludeNoDefinitionWords,
        excludeAllCaps = excludeAllCaps,
        familiarityMin = minFamiliarity,
        familiarityMax = maxFamiliarity,
    )
}

/** SM-2 调度参数：设置层 → engine（增长系数与抖动幅度使用推荐常量）。 */
fun AppSettings.toSrsConfig(): worlwindow.app.engine.SrsConfig =
    worlwindow.app.engine.SrsConfig(
        maxIntervalDays = maxIntervalDays,
        intervalFuzzEnabled = intervalFuzzEnabled,
        familiarityFloorEnabled = familiarityFloorEnabled,
    )

/** 夜间模式：跟随系统 / 强制浅色 / 强制深色。 */
enum class DarkMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    companion object {
        fun fromStorage(value: String?): DarkMode =
            entries.firstOrNull { it.name == value } ?: SYSTEM
    }
}

/**
 * 外观设置（第 12 层，需求 14.3–14.4、三 词典 Tab 7）。
 *
 * - [baseColorLightArgb] / [baseColorDarkArgb]：浅色、深色模式各自的软件底色（ARGB），
 *   null 表示默认配色，随主题明暗切换；
 * - [backgroundImageUri]：图片背景（SAF 持久化 URI），null 表示纯色；
 * - [maskOpacityPercent]：图片背景上的可读性遮罩强度 0–90，默认 40；
 * - [darkMode]：夜间模式开关（查词 Tab 右上角），默认跟随系统。
 * 词典 Tab 与学习 Tab 的外观分组指向同一份设置。
 */
data class AppearanceSettings(
    val baseColorLightArgb: Int? = null,
    val baseColorDarkArgb: Int? = null,
    val backgroundImageUri: String? = null,
    val maskOpacityPercent: Int = DEFAULT_MASK_OPACITY_PERCENT,
    val darkMode: DarkMode = DarkMode.SYSTEM,
) {
    /** 当前主题明暗对应的软件底色。 */
    fun baseColorFor(dark: Boolean): Int? = if (dark) baseColorDarkArgb else baseColorLightArgb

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
    // SM-2 复习算法
    /** 间隔上限（天）。 */
    val maxIntervalDays: Int = DEFAULT_MAX_INTERVAL_DAYS,
    /** 复习排期抖动（避免同批词同一天到期）。 */
    val intervalFuzzEnabled: Boolean = true,
    /** SM-2 保底间隔（熟悉度阶梯作为间隔下限）。 */
    val familiarityFloorEnabled: Boolean = true,
    /** 每日复习上限，0 = 不限。 */
    val reviewLimit: Int = 0,
    /** 新词与复习的混合方式。 */
    val studyMixOrder: StudyMixOrder = StudyMixOrder.REVIEW_FIRST,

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

    // 例句学习
    /** 每次例句学习随机抽取的单词数。 */
    val exampleWordCount: Int = DEFAULT_EXAMPLE_WORD_COUNT,
    /** 一句播完到下一句之间的间隔（毫秒）。 */
    val exampleAutoIntervalMs: Int = DEFAULT_EXAMPLE_AUTO_INTERVAL_MS,
    /** 例句学习使用的词典 id；null 表示未选择过，默认当前学习词典。空集表示用户全部取消。 */
    val exampleDictionaryIds: Set<String>? = null,

    // 手势与摇一摇
    val gestureAngleDegrees: Int = DEFAULT_GESTURE_ANGLE_DEGREES,
    /** 0f–1f：0 = 关闭摇一摇，越大越灵敏。 */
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
    /** 学习卡片单词字号（sp）。 */
    val wordFontSizeSp: Float = DEFAULT_WORD_FONT_SIZE_SP,
    /** 学习卡片单词颜色（ARGB）；null 跟随主题。 */
    val wordColorArgb: Int? = null,

    // 全局发音库（第一、第二、第三三个库，按顺序尝试）
    val globalBritishAudioLibraryUri: String? = null,
    val globalAmericanAudioLibraryUri: String? = null,
    val globalBritishAudioLibraryUri2: String? = null,
    val globalAmericanAudioLibraryUri2: String? = null,
    val globalBritishAudioLibraryUri3: String? = null,
    val globalAmericanAudioLibraryUri3: String? = null,

    // 背屏学习模式（无总开关，需求 九.1；仅中英文发音顺序可配）
    val backscreenSpeechOrder: BackscreenSpeechOrder = BackscreenSpeechOrder.ENGLISH_FIRST,

    // 听写练习
    val dictationQueueMode: DictationQueueMode = DictationQueueMode.WORD_LIST,
    val dictationRandomCount: Int = DEFAULT_DICTATION_RANDOM_COUNT,
    val dictationQuickLearnIntervalMs: Int = DEFAULT_DICTATION_QUICK_LEARN_INTERVAL_MS,
    val dictationAccent: DictationAccent = DictationAccent.BRITISH,

    // 词典文件夹（需求变更：选择文件夹后自动识别并导入其中全部词典）
    val dictionaryFolderUri: String? = null,
) {
    companion object {
        const val DEFAULT_DAILY_NEW_TARGET = 20
        const val MAX_DAILY_NEW_TARGET = 1000

        /** SM-2 间隔上限默认 366 天（一年），可调 31–366 天。 */
        const val DEFAULT_MAX_INTERVAL_DAYS = 366
        const val MIN_MAX_INTERVAL_DAYS = 31
        const val MAX_MAX_INTERVAL_DAYS = 366

        /** 每日复习上限（0 = 不限）。 */
        const val MAX_REVIEW_LIMIT = 1700

        const val DEFAULT_EXTRA_STUDY_COUNT = 10
        const val MIN_EXTRA_STUDY_COUNT = 6
        const val MAX_EXTRA_STUDY_COUNT = 66

        /** 例句学习：抽词数量与自动连播间隔。 */
        const val DEFAULT_EXAMPLE_WORD_COUNT = 10
        const val MIN_EXAMPLE_WORD_COUNT = 10
        const val MAX_EXAMPLE_WORD_COUNT = 100
        const val DEFAULT_EXAMPLE_AUTO_INTERVAL_MS = 700
        const val MIN_EXAMPLE_AUTO_INTERVAL_MS = 300
        const val MAX_EXAMPLE_AUTO_INTERVAL_MS = 1700

        /** 需求要求默认值在 500–3333ms 范围内。 */
        const val DEFAULT_QUICK_LEARN_INTERVAL_MS = 2000

        /** 听写练习：随机队列数量 30–130，快速学习间隔 1–9 秒（步进 0.1 秒）。 */
        const val DEFAULT_DICTATION_RANDOM_COUNT = 30
        const val MIN_DICTATION_RANDOM_COUNT = 30
        const val MAX_DICTATION_RANDOM_COUNT = 130
        const val DEFAULT_DICTATION_QUICK_LEARN_INTERVAL_MS = 2000
        const val MIN_DICTATION_QUICK_LEARN_INTERVAL_MS = 1000
        const val MAX_DICTATION_QUICK_LEARN_INTERVAL_MS = 9000

        const val DEFAULT_GESTURE_ANGLE_DEGREES = 36
        const val MIN_GESTURE_ANGLE_DEGREES = 10
        const val MAX_GESTURE_ANGLE_DEGREES = 80

        const val DEFAULT_SHAKE_SENSITIVITY = 0.5f

        /** 单词字母间隔（em）：默认接近正常字距（参考卡片排版），可在设置中调大。 */
        const val DEFAULT_WORD_LETTER_SPACING_EM = 0.02f
        const val MIN_WORD_LETTER_SPACING_EM = 0f
        const val MAX_WORD_LETTER_SPACING_EM = 0.6f

        /** 单词字号（sp）：默认等于 Material headlineLarge（32sp），可小幅调整。 */
        const val DEFAULT_WORD_FONT_SIZE_SP = 32f
        const val MIN_WORD_FONT_SIZE_SP = 20f
        const val MAX_WORD_FONT_SIZE_SP = 52f

        /** 内置滑动音效数量与默认编号（res/raw/swipe_*.wav，见 AudioRepository.builtInSwipeSoundResId）。 */
        const val BUILT_IN_SWIPE_SOUND_COUNT = 18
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

/**
 * 指定口音的三个全局发音库槽位（下标 0/1/2 对应第一、第二、第三发音库；null = 未设置）。
 */
fun AppSettings.globalAudioLibrarySlots(accent: Accent): List<String?> = when (accent) {
    Accent.BRITISH -> listOf(
        globalBritishAudioLibraryUri,
        globalBritishAudioLibraryUri2,
        globalBritishAudioLibraryUri3,
    )
    Accent.AMERICAN -> listOf(
        globalAmericanAudioLibraryUri,
        globalAmericanAudioLibraryUri2,
        globalAmericanAudioLibraryUri3,
    )
}

/** 指定口音已设置的全局发音库（按第一、第二、第三的顺序，忽略未设置的槽位）。 */
fun AppSettings.globalAudioLibraries(accent: Accent): List<String> =
    globalAudioLibrarySlots(accent).filterNotNull()

/** 指定口音、指定序号（slot 从 1 开始）的全局发音库；未设置或越界返回 null。 */
fun AppSettings.globalAudioLibraryAt(accent: Accent, slot: Int): String? =
    globalAudioLibrarySlots(accent).getOrNull(slot - 1)
