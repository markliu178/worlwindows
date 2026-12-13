package worlwindow.app.engine

/**
 * 复习计划。
 *
 * 第 1 层：接口。
 * 第 6 层：按当天最后一次操作后的熟悉度安排 nextReviewEpochDay。
 */
class ReviewScheduler {

    fun nextReviewEpochDay(familiarity: Int, todayEpochDay: Long): Long =
        TODO("L6: todayEpochDay + FamiliarityRules.reviewIntervalDays(familiarity)")
}
