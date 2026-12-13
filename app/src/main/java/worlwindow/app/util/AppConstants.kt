package worlwindow.app.util

import java.time.LocalDate
import java.util.Locale

/** 全局常量。数值取自需求文档，供各层统一引用。 */
object AppConstants {
    const val MAX_SEARCH_HISTORY = 150

    const val MIN_QUICK_LEARN_INTERVAL_MS = 500
    const val MAX_QUICK_LEARN_INTERVAL_MS = 3333

    const val DEFAULT_BACKSCREEN_PAUSE_SECONDS = 5
    const val MIN_BACKSCREEN_PAUSE_SECONDS = 1
    const val MAX_BACKSCREEN_PAUSE_SECONDS = 30

    const val DEFAULT_MAX_EXAMPLES_ON_CARD = 1
    const val MAX_DEFINITION_LINES_ON_CARD = 6
}

/**
 * 单词归一化（分层清单 2.5）。
 *
 * wordKey = 去首尾空白 + 转小写（Locale.ROOT）；搜索、进度与备份共用同一规则。
 */
object WordKey {
    fun of(word: String): String = word.trim().lowercase(Locale.ROOT)
}

/** 日期工具：统一使用本地日期 EpochDay。 */
object TimeUtils {
    fun todayEpochDay(): Long = LocalDate.now().toEpochDay()
}
