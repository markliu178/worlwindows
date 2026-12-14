package worlwindow.app.engine

/**
 * 每日目标判定（需求 六.4、十六.7、十六.8）。
 *
 * 完成判定必须同时满足：
 * 1) 所有目标卡最后一次操作不是“不认识”；
 * 2) 当日重现队列清空（目标卡无剩余重现）。
 *
 * a = 当日目标队列中已完成的不同单词数，不含“今日内容复习”与补充学习
 * （这两类单词不在目标队列中，天然不参与计数）。
 */
object DailyGoalEvaluator {

    /**
     * 单张目标卡是否“已完成”：
     * 当日已操作（lastActionEpochDay == 今天）、最后一次操作不是“不认识”、
     * 且当日重现已清空。
     */
    fun isWordCompleted(progress: WordProgressSnapshot?, todayEpochDay: Long): Boolean {
        if (progress == null) return false
        if (progress.lastActionEpochDay != todayEpochDay) return false
        if (progress.lastAction == StudyAction.UNKNOWN.name) return false
        return progress.remainingToday == 0
    }

    /** a：当日目标队列中已完成的不同单词数（按单词去重）。 */
    fun countCompleted(
        goalWords: List<String>,
        progress: Map<String, WordProgressSnapshot>,
        todayEpochDay: Long,
    ): Int = goalWords.distinct().count { isWordCompleted(progress[it], todayEpochDay) }

    /**
     * 每日目标完成判定。目标队列为空视为完成（当日无可学内容）；
     * 完成弹窗的展示与否由调用方结合目标队列是否为空决定。
     */
    fun isGoalCompleted(
        goalWords: List<String>,
        progress: Map<String, WordProgressSnapshot>,
        todayEpochDay: Long,
    ): Boolean {
        if (goalWords.isEmpty()) return true
        return goalWords.all { isWordCompleted(progress[it], todayEpochDay) }
    }
}
