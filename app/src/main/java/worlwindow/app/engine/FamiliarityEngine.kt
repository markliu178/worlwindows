package worlwindow.app.engine

/** 学习操作类型。 */
enum class StudyAction {
    KNOWN,
    UNKNOWN,
    VERY_FAMILIAR,
    QUICK_LEARN,
}

/**
 * 熟悉度与当日重现规则（需求 七“熟悉度与当日重现最终规则”1–10、清单 2.6）。
 *
 * 第 1 层：常量与接口。
 * 第 6 层：全部状态转移为纯函数，时间与是否重现卡由参数注入，便于单元测试。
 */
object FamiliarityRules {
    const val INITIAL = 0
    const val MIN = -3
    const val MASTERED_THRESHOLD = 13

    /** 首次“认识”时，操作前熟悉度 ≤ 该值则当日重现 2 次，否则 1 次。 */
    const val TWO_REAPPEARANCE_MAX_FAMILIARITY = 15
    const val REAPPEARANCE_ON_FIRST_KNOWN = 2
    const val REAPPEARANCE_ON_FIRST_KNOWN_HIGH = 1
    const val REAPPEARANCE_ON_UNKNOWN = 3
    const val FIRST_KNOWN_DELTA = 1
    const val VERY_FAMILIAR_DELTA = 15

    /** 异日复习首卡按「操作后熟悉度」分档生成当日重现卡：≤3 → 2 张，4..5 → 1 张，>5 → 0 张（计划 m）。 */
    const val CROSS_DAY_LOW_FAMILIARITY_MAX = 3
    const val CROSS_DAY_MID_FAMILIARITY_MAX = 5
    const val CROSS_DAY_REAPPEARANCE_ON_LOW = 2
    const val CROSS_DAY_REAPPEARANCE_ON_MID = 1

    /** 熟悉度对应的保底间隔天数（SM-2 的间隔下限；沿用需求 七.10 的阶梯）。 */
    fun reviewIntervalDays(familiarity: Int): Int = when {
        familiarity <= -3 -> 1
        familiarity <= 0 -> 1
        familiarity <= 2 -> 2
        familiarity <= 4 -> 4
        familiarity <= 7 -> 7
        familiarity <= 12 -> 15
        else -> 30
    }

    /**
     * 单次操作后的熟悉度与当日剩余重现次数。
     *
     * @param before 操作前进度；null 表示全局从未学过（初始熟悉度 [INITIAL]）。
     * @param action 操作；[StudyAction.QUICK_LEARN] 等同右滑“认识”（需求 七.8）。
     * @param reappearance 是否当日重现卡（当日已操作过的卡也算，例如“今日内容复习”）。
     * @param crossDayReview 是否异日复习首卡（跨日到期复习的第一张卡，与 [reappearance] 互斥）；
     * 为 true 时按操作后熟悉度分档生成当日新重现卡（计划 m）。
     */
    fun transition(
        before: WordProgressSnapshot?,
        action: StudyAction,
        reappearance: Boolean,
        crossDayReview: Boolean = false,
    ): Transition {
        val familiarityBefore = before?.familiarity ?: INITIAL
        val remainingBefore = before?.remainingToday ?: 0
        if (crossDayReview) {
            val familiarity = when (action) {
                StudyAction.KNOWN, StudyAction.QUICK_LEARN -> familiarityBefore + FIRST_KNOWN_DELTA
                StudyAction.UNKNOWN -> MIN
                StudyAction.VERY_FAMILIAR -> familiarityBefore + VERY_FAMILIAR_DELTA
            }
            val remaining = when {
                familiarity <= CROSS_DAY_LOW_FAMILIARITY_MAX -> CROSS_DAY_REAPPEARANCE_ON_LOW
                familiarity <= CROSS_DAY_MID_FAMILIARITY_MAX -> CROSS_DAY_REAPPEARANCE_ON_MID
                else -> 0
            }
            return Transition(
                familiarity = familiarity,
                remainingToday = remaining,
                everMarkedVeryFamiliar = action == StudyAction.VERY_FAMILIAR ||
                    (before?.everMarkedVeryFamiliar ?: false),
            )
        }
        return when (action) {
            StudyAction.KNOWN, StudyAction.QUICK_LEARN ->
                if (reappearance) {
                    // 重现卡认识：熟悉度不变、不追加重现，仅消耗本次重现（需求 七.5）。
                    Transition(
                        familiarity = familiarityBefore,
                        remainingToday = (remainingBefore - 1).coerceAtLeast(0),
                        everMarkedVeryFamiliar = before?.everMarkedVeryFamiliar ?: false,
                    )
                } else {
                    Transition(
                        familiarity = familiarityBefore + FIRST_KNOWN_DELTA,
                        remainingToday = if (familiarityBefore <= TWO_REAPPEARANCE_MAX_FAMILIARITY) {
                            REAPPEARANCE_ON_FIRST_KNOWN
                        } else {
                            REAPPEARANCE_ON_FIRST_KNOWN_HIGH
                        },
                        everMarkedVeryFamiliar = before?.everMarkedVeryFamiliar ?: false,
                    )
                }

            StudyAction.UNKNOWN ->
                if (reappearance) {
                    // 重现卡不认识：设 -3，剩余重现在当前基础上 +3，不重置为 3（需求 七.6）。
                    Transition(
                        familiarity = MIN,
                        remainingToday = (remainingBefore - 1).coerceAtLeast(0) + REAPPEARANCE_ON_UNKNOWN,
                        everMarkedVeryFamiliar = before?.everMarkedVeryFamiliar ?: false,
                    )
                } else {
                    Transition(
                        familiarity = MIN,
                        remainingToday = REAPPEARANCE_ON_UNKNOWN,
                        everMarkedVeryFamiliar = before?.everMarkedVeryFamiliar ?: false,
                    )
                }

            StudyAction.VERY_FAMILIAR -> Transition(
                familiarity = familiarityBefore + VERY_FAMILIAR_DELTA,
                remainingToday = 0,
                everMarkedVeryFamiliar = true,
            )
        }
    }

    /** 状态转移结果。 */
    data class Transition(
        val familiarity: Int,
        val remainingToday: Int,
        val everMarkedVeryFamiliar: Boolean,
    )
}
