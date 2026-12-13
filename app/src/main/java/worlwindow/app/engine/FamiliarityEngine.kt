package worlwindow.app.engine

/** 学习操作类型。 */
enum class StudyAction {
    KNOWN,
    UNKNOWN,
    VERY_FAMILIAR,
    QUICK_LEARN,
}

/**
 * 熟悉度与复习区间规则（需求 7.1–7.10）。
 *
 * 第 1 层：常量与接口。
 * 第 6 层：实现所有状态转移，并配套单元测试。
 */
object FamiliarityRules {
    const val INITIAL = 0
    const val MIN = -3
    const val MASTERED_THRESHOLD = 13

    /** 熟悉度修正艾宾浩斯：返回间隔天数。 */
    fun reviewIntervalDays(familiarity: Int): Int =
        TODO("L6: 按需求 7.10 实现 -3/0/2/4/7/15/30 天映射")
}
