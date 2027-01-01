package worlwindow.app.data.settings

/**
 * 设置项在 settings 表中的 key。
 *
 * 所有设置只能经由 SettingsRepository 读写；key 一旦发布不得随意改名，
 * 否则用户升级后会丢失已有设置。
 */
object SettingsKeys {
    // 学习
    const val STUDY_DICTIONARY_ID = "study.dictionary_id"
    const val DAILY_NEW_TARGET = "study.daily_new_target"
    const val STUDY_ORDER = "study.order"

    // SM-2 复习算法
    const val MAX_INTERVAL_DAYS = "study.max_interval_days"
    const val INTERVAL_FUZZ_ENABLED = "study.interval_fuzz_enabled"
    const val FAMILIARITY_FLOOR_ENABLED = "study.familiarity_floor_enabled"
    const val REVIEW_LIMIT = "study.review_limit"
    const val STUDY_MIX_ORDER = "study.mix_order"

    /**
     * 学习算法版本：升级到 SM-2 后为 2。
     * 版本变化时清空学习会话缓存与筛选统计缓存（旧队列不再兼容）。
     */
    const val SRS_ALGORITHM_VERSION = "study.srs_algorithm_version"

    // 智能筛选器（需求 五.5）：各类字符最多出现次数 + 长度 + 屏蔽开头/结尾 + 熟悉度
    const val FILTER_MAX_SPACES = "filter.max_spaces"
    const val FILTER_MAX_HYPHENS = "filter.max_hyphens"
    const val FILTER_MAX_APOSTROPHES = "filter.max_apostrophes"
    const val FILTER_MAX_OTHER_CHARS = "filter.max_other_chars"
    const val FILTER_MAX_DIGITS = "filter.max_digits"
    const val FILTER_MIN_LENGTH = "filter.min_length"
    const val FILTER_MAX_LENGTH = "filter.max_length"
    const val FILTER_MIN_FAMILIARITY = "filter.min_familiarity"
    const val FILTER_MAX_FAMILIARITY = "filter.max_familiarity"
    const val FILTER_EXCLUDED_PREFIXES = "filter.excluded_prefixes"
    const val FILTER_EXCLUDED_SUFFIXES = "filter.excluded_suffixes"
    /** 筛除无释义单词（@@@LINK= / >Refer to< / 完全无中文，需要先做词条内容检查）。 */
    const val FILTER_EXCLUDE_NO_DEFINITION_WORDS = "filter.exclude_no_definition_words"
    /** 筛除纯大写词（字母全为 A-Z）。 */
    const val FILTER_EXCLUDE_ALL_CAPS = "filter.exclude_all_caps"

    /** 旧键：仅用于读取旧开关值，不再写入。 */
    const val FILTER_EXCLUDE_REDIRECT_WORDS = "filter.exclude_redirect_words"

    /** 内容检查口径版本；变化时清空旧 contentFlags 重跑检查。 */
    const val CONTENT_CHECK_VERSION = "study.content_check_version"

    /** 旧版开关：新版本不再写入，只在升级读取时迁移为次数上限。 */
    const val FILTER_EXCLUDE_NUMBERS = "filter.exclude_numbers"
    const val FILTER_PURE_ENGLISH_ONLY = "filter.pure_english_only"

    // 快速学习（需求 五.6）
    const val QUICK_LEARN_INTERVAL_MS = "quick_learn.interval_ms"

    // 发音与反馈（需求 五.7–9、十）
    const val AUTO_PRONOUNCE_ENABLED = "audio.auto_pronounce_enabled"
    const val PRONOUNCE_ACCENT = "audio.accent"
    const val SWIPE_SOUND_ENABLED = "audio.swipe_sound_enabled"
    const val SWIPE_SOUND_URI = "audio.swipe_sound_uri"
    /** 内置滑动音效编号（1–3）；设置自定义音效 URI 后本项不生效。 */
    const val SWIPE_SOUND_BUILT_IN_ID = "audio.swipe_sound_built_in_id"
    const val VIBRATION_ENABLED = "feedback.vibration_enabled"

    // 补充学习（需求 五.10）
    const val EXTRA_STUDY_COUNT = "extra_study.count"

    // 例句学习
    const val EXAMPLE_WORD_COUNT = "example.word_count"
    const val EXAMPLE_AUTO_INTERVAL_MS = "example.auto_interval_ms"
    /** 所选词典 id，逗号分隔；空字符串表示用户取消了全部选择。 */
    const val EXAMPLE_DICTIONARY_IDS = "example.dictionary_ids"

    // 手势与摇一摇（需求 五.11–13）
    const val GESTURE_ANGLE_DEGREES = "gesture.angle_degrees"
    const val SHAKE_SENSITIVITY = "shake.sensitivity"
    const val SHAKE_RECOVERY_STRATEGY = "shake.recovery_strategy"
    const val SHAKE_PAUSE_SECONDS = "shake.pause_seconds"

    // 外观与按钮顺序（需求 五.14）
    const val CONTENT_ORDER = "appearance.content_order"
    const val PORTRAIT_BUTTON_ORDER = "buttons.portrait_order"
    const val LANDSCAPE_BUTTON_ORDER = "buttons.landscape_order"

    // 外观（第 12 层，需求 十四.3）：底色、图片背景、遮罩强度
    /** 旧键：单一软件底色，仅用于迁移到浅色/深色两套底色。 */
    const val APPEARANCE_BASE_COLOR = "appearance.base_color_argb"
    const val APPEARANCE_BASE_COLOR_LIGHT = "appearance.base_color_light_argb"
    const val APPEARANCE_BASE_COLOR_DARK = "appearance.base_color_dark_argb"
    const val APPEARANCE_BACKGROUND_IMAGE_URI = "appearance.background_image_uri"
    const val APPEARANCE_MASK_OPACITY = "appearance.mask_opacity_percent"
    /** 夜间模式：SYSTEM / LIGHT / DARK。 */
    const val APPEARANCE_DARK_MODE = "appearance.dark_mode"
    /** 学习卡片单词字母间隔（em）。 */
    const val WORD_LETTER_SPACING_EM = "appearance.word_letter_spacing_em"
    /** 学习卡片单词字号（sp）。 */
    const val WORD_FONT_SIZE_SP = "appearance.word_font_size_sp"
    /** 学习卡片单词颜色（ARGB）；缺省跟随主题。 */
    const val WORD_COLOR_ARGB = "appearance.word_color_argb"

    // 全局发音库（需求 十.5）：每个口音三个库，按第一、第二、第三的顺序尝试。
    const val GLOBAL_BRITISH_AUDIO_URI = "audio.library.british"
    const val GLOBAL_AMERICAN_AUDIO_URI = "audio.library.american"
    const val GLOBAL_BRITISH_AUDIO_URI_2 = "audio.library.british.2"
    const val GLOBAL_AMERICAN_AUDIO_URI_2 = "audio.library.american.2"
    const val GLOBAL_BRITISH_AUDIO_URI_3 = "audio.library.british.3"
    const val GLOBAL_AMERICAN_AUDIO_URI_3 = "audio.library.american.3"

    // 背屏学习模式（需求 九.7）
    const val BACKSCREEN_SPEECH_ORDER = "backscreen.speech_order"

    // 听写练习
    const val DICTATION_QUEUE_MODE = "dictation.queue_mode"
    const val DICTATION_RANDOM_COUNT = "dictation.random_count"
    const val DICTATION_QUICK_LEARN_INTERVAL_MS = "dictation.quick_learn_interval_ms"
    const val DICTATION_ACCENT = "dictation.accent"

    // 词典文件夹（需求变更：文件夹式导入）
    const val DICTIONARY_FOLDER_URI = "dictionary.folder_uri"
}
