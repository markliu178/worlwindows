package worlwindow.app.engine

import worlwindow.app.util.AppConstants

/**
 * 摇一摇恢复策略（需求 五.13、八.8，第 6 层纯逻辑）。
 *
 * - 默认“关闭快速学习，手动恢复”；
 * - 或“暂停 x 秒后自动继续”，x 默认 5 秒、范围 1–30 秒；
 * - 多次摇一摇重置计时、不叠加：每次决策都以本次时间重新计算暂停结束点。
 */
class ShakeRecoveryPolicy(
    private val strategy: Strategy = Strategy.CLOSE_QUICK_LEARN,
    pauseSeconds: Int = AppConstants.DEFAULT_BACKSCREEN_PAUSE_SECONDS,
) {

    enum class Strategy {
        /** 关闭快速学习，需手动恢复（默认）。 */
        CLOSE_QUICK_LEARN,

        /** 暂停若干秒后自动继续。 */
        PAUSE_THEN_RESUME,
    }

    /** 暂停秒数，非法值回退默认并限制在 1–30 秒。 */
    val pauseSeconds: Int = pauseSeconds
        .takeIf { it in AppConstants.MIN_BACKSCREEN_PAUSE_SECONDS..AppConstants.MAX_BACKSCREEN_PAUSE_SECONDS }
        ?: AppConstants.DEFAULT_BACKSCREEN_PAUSE_SECONDS

    /** 一次摇一摇的恢复决策。 */
    fun decide(nowMillis: Long): Decision = when (strategy) {
        Strategy.CLOSE_QUICK_LEARN -> Decision(closeQuickLearn = true, pausedUntilMillis = null)
        Strategy.PAUSE_THEN_RESUME -> Decision(
            closeQuickLearn = false,
            pausedUntilMillis = nowMillis + pauseSeconds * 1000L,
        )
    }

    data class Decision(
        /** true：关闭快速学习开关，需手动恢复。 */
        val closeQuickLearn: Boolean,
        /** 非 null：暂停到该时刻后自动继续（重复摇一摇直接替换，不叠加）。 */
        val pausedUntilMillis: Long?,
    )
}
