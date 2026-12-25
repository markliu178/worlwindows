package worlwindow.app.engine

import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * SM-2 排期参数（可调；默认值即推荐值）。
 *
 * 熟悉度以三种方式参与算法：
 * 1. [familiarityFloorEnabled]：SM-2 保底间隔（熟悉度阶梯作为间隔下限）；
 * 2. [familiarityGrowth]：熟悉度越高，间隔增长倍率越大；
 * 3. 复习队列排序（见 StudyQueueEngine）。
 */
data class SrsConfig(
    /** 间隔上限（天），防止 SM-2 间隔无限增长。 */
    val maxIntervalDays: Int = DEFAULT_MAX_INTERVAL_DAYS,
    /** EF 下限（SM-2 标准值 1.3）。 */
    val minEfactor: Double = MIN_EFACTOR,
    /** EF 上限：防止“很熟悉”多次后间隔爆炸。 */
    val maxEfactor: Double = MAX_EFACTOR,
    /** 是否开启复习排期抖动（避免同一批词永远同一天到期）。 */
    val intervalFuzzEnabled: Boolean = true,
    /** 抖动幅度（±比例，默认 5%）。 */
    val intervalFuzzPercent: Double = DEFAULT_FUZZ_PERCENT,
    /** 是否启用 SM-2 保底间隔（熟悉度阶梯作为间隔下限）。 */
    val familiarityFloorEnabled: Boolean = true,
    /** 熟悉度增长系数：增长倍率 = 1 + clamp(熟悉度) × 该值。 */
    val familiarityGrowth: Double = DEFAULT_FAMILIARITY_GROWTH,
) {
    companion object {
        const val MIN_EFACTOR = 1.3
        const val MAX_EFACTOR = 3.0
        const val DEFAULT_MAX_INTERVAL_DAYS = 366
        const val DEFAULT_FUZZ_PERCENT = 0.05
        const val DEFAULT_FAMILIARITY_GROWTH = 0.02

        val DEFAULT = SrsConfig()
    }
}

/** 一次排期的结果（长期记忆参数）。 */
data class SrsSchedule(
    val intervalDays: Int,
    val efactor: Double,
    val dueEpochDay: Long,
    val errorCount: Int,
    val reviewCount: Int,
)

/**
 * SM-2 复习调度（改进版），替代“熟悉度阶梯”作为唯一排期依据。
 *
 * - 评价映射 SM-2 质量：不认识 = 1，认识/快速学习 = 4，很熟悉 = 5；
 * - EF 按 SM-2 公式调整并限制在 [SrsConfig.minEfactor]..[SrsConfig.maxEfactor]；
 * - 成功时间隔按 `旧间隔 × EF × (1 + 熟悉度 × 增长系数)` 增长，
 *   再与 SM-2 保底间隔取较大值，最后做 ±抖动并限制上限；
 * - 不认识：间隔重置为 1 天、错误数 +1；
 * - 每词每天只做一次长期更新（首卡）。当日重现卡不重复增长间隔：
 *   · 认识：保持排期不变；
 *   · 不认识：间隔重置为 1 天、次日到期（错误数不重复累加）；
 *   · 很熟悉：到期日至少抬升到 SM-2 保底间隔。
 */
class ReviewScheduler(
    var config: SrsConfig = SrsConfig.DEFAULT,
) {

    /**
     * 计算一次操作后的长期排期。
     *
     * @param before 操作前进度；null 表示从未学过。
     * @param action 本次操作。
     * @param familiarityAfter 熟悉度规则更新后的熟悉度。
     * @param todayEpochDay 本地当天。
     * @param reappearance 是否当日重现卡（或当天已操作过该词）。
     * @param seed 抖动种子（词 + 日期），保证同一天重复计算得到相同结果。
     */
    fun schedule(
        before: WordProgressSnapshot?,
        action: StudyAction,
        familiarityAfter: Int,
        todayEpochDay: Long,
        reappearance: Boolean,
        seed: Long = 0L,
    ): SrsSchedule {
        val prevInterval = before?.intervalDays ?: 0
        val prevEfactor = before?.efactor ?: DEFAULT_EFACTOR
        val prevErrors = before?.errorCount ?: 0
        val prevReviews = before?.reviewCount ?: 0

        if (reappearance) {
            return when (action) {
                // 重现卡不认识：只把排期拉回明天，不重复扣 EF、不重复累计错误数。
                StudyAction.UNKNOWN -> SrsSchedule(
                    intervalDays = 1,
                    efactor = prevEfactor,
                    dueEpochDay = todayEpochDay + 1,
                    errorCount = prevErrors,
                    reviewCount = prevReviews,
                )
                // 重现卡很熟悉：熟悉度大幅提高，到期日至少抬到保底间隔。
                StudyAction.VERY_FAMILIAR -> {
                    val interval = maxOf(prevInterval, familiarityFloor(familiarityAfter))
                    SrsSchedule(
                        intervalDays = interval,
                        efactor = prevEfactor,
                        dueEpochDay = todayEpochDay + interval,
                        errorCount = prevErrors,
                        reviewCount = prevReviews,
                    )
                }
                // 重现卡认识：不改变长期排期。
                StudyAction.KNOWN, StudyAction.QUICK_LEARN -> SrsSchedule(
                    intervalDays = prevInterval,
                    efactor = prevEfactor,
                    dueEpochDay = before?.nextReviewEpochDay
                        ?.takeIf { it > 0 }
                        ?: (todayEpochDay + maxOf(prevInterval, 1)),
                    errorCount = prevErrors,
                    reviewCount = prevReviews,
                )
            }
        }

        val quality = qualityOf(action)
        val efactor = (prevEfactor + efactorDelta(quality))
            .coerceIn(config.minEfactor, config.maxEfactor)

        var interval: Int
        var errorCount = prevErrors
        var reviewCount = prevReviews
        if (action == StudyAction.UNKNOWN) {
            interval = 1
            errorCount += 1
            reviewCount += 1
        } else {
            val growth = efactor * (1.0 + familiarityClamped(familiarityAfter) * config.familiarityGrowth)
            interval = if (prevInterval <= 0) 1 else maxOf(1, (prevInterval * growth).roundToInt())
            reviewCount += 1
        }

        // 先抖动 SM-2 间隔，再套熟悉度保底：保底值本身保持精确，不被抖动破坏。
        interval = fuzz(interval, seed)
        interval = maxOf(interval, familiarityFloor(familiarityAfter))
            .coerceIn(1, config.maxIntervalDays)

        return SrsSchedule(
            intervalDays = interval,
            efactor = efactor,
            dueEpochDay = todayEpochDay + interval,
            errorCount = errorCount,
            reviewCount = reviewCount,
        )
    }

    private fun familiarityFloor(familiarity: Int): Int =
        if (config.familiarityFloorEnabled) {
            FamiliarityRules.reviewIntervalDays(familiarity)
        } else {
            1
        }

    private fun familiarityClamped(familiarity: Int): Int = familiarity.coerceIn(-3, 19)

    private fun qualityOf(action: StudyAction): Int = when (action) {
        StudyAction.UNKNOWN -> 1
        StudyAction.KNOWN, StudyAction.QUICK_LEARN -> 4
        StudyAction.VERY_FAMILIAR -> 5
    }

    /** SM-2 的 EF 增量公式：0.1 − (5−q) × (0.08 + (5−q) × 0.02)。 */
    private fun efactorDelta(quality: Int): Double {
        val miss = 5 - quality
        return 0.1 - miss * (0.08 + miss * 0.02)
    }

    /** 间隔抖动：确定性随机（同一 seed 结果一致），短间隔不抖动。 */
    private fun fuzz(interval: Int, seed: Long): Int {
        if (!config.intervalFuzzEnabled || interval < MIN_FUZZ_INTERVAL_DAYS) return interval
        val factor = 1.0 + (Random(seed).nextDouble() * 2 - 1) * config.intervalFuzzPercent
        return maxOf(1, (interval * factor).roundToInt())
    }

    companion object {
        /** 默认 EF（SM-2 标准初始值）。 */
        const val DEFAULT_EFACTOR = 2.5

        /** 小于该天数的间隔不做抖动，避免 3 天变成 2 天。 */
        const val MIN_FUZZ_INTERVAL_DAYS = 3
    }
}
