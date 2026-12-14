package worlwindow.app.engine

/**
 * 复习计划（需求 七.7、七.10）。
 *
 * 复习日期按当天最后一次操作该单词后的熟悉度安排：
 * nextReviewEpochDay = 操作当天 + 熟悉度对应间隔。
 */
class ReviewScheduler {

    fun nextReviewEpochDay(familiarity: Int, todayEpochDay: Long): Long =
        todayEpochDay + FamiliarityRules.reviewIntervalDays(familiarity)
}
