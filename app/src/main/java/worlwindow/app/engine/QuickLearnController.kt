package worlwindow.app.engine

import worlwindow.app.util.AppConstants

/**
 * 快速学习计时与暂停/恢复核心（第 6 层，需求 八、十六.14）。
 *
 * 纯 JVM、UI 无关：不播放动画/音效/发音，也不直接执行学习操作；
 * 由 UI（第 7 层）按 [nextAdvanceDelayMillis] 调度，到点后调用
 * StudySessionController.performQuickLearn，再调用 [onCardFeedbackStarted] 安排下一次推进。
 *
 * 推进时机（需求 八.5）：右滑动画、音效、自动发音全部结束后，再等待设置间隔。
 * 即 advanceAt = 当前时刻 + max(动画, 音效, 发音时长) + 间隔。
 */
class QuickLearnController(
    intervalMs: Int = AppConstants.MIN_QUICK_LEARN_INTERVAL_MS,
    private val shakePolicy: ShakeRecoveryPolicy = ShakeRecoveryPolicy(),
    /** 间隔上限；听写练习可到 9000ms，常规学习仍为 3333ms。 */
    private val maxIntervalMs: Int = AppConstants.MAX_QUICK_LEARN_INTERVAL_MS,
) {

    /** 自动推进间隔，限制在 [AppConstants.MIN_QUICK_LEARN_INTERVAL_MS]..[maxIntervalMs]。 */
    var intervalMs: Int = intervalMs.coerceIn(
        AppConstants.MIN_QUICK_LEARN_INTERVAL_MS,
        maxIntervalMs,
    )
        set(value) {
            field = value.coerceIn(
                AppConstants.MIN_QUICK_LEARN_INTERVAL_MS,
                maxIntervalMs,
            )
        }

    /** 快速学习开关（UI 底部按钮图标据此区分开/关）。 */
    var enabled: Boolean = false
        private set

    /** 目标达成后自动停止并关闭开关（需求 八.6）。 */
    var stoppedByGoal: Boolean = false
        private set

    /** 下一次自动推进的时刻；null 表示当前没有待推进的卡。 */
    private var advanceAtMillis: Long? = null

    /** 手指按住屏幕的开始时刻；非 null 表示处于按住暂停中（需求 八.9）。 */
    private var holdStartedAtMillis: Long? = null

    /** 摇一摇暂停的结束时刻；多次摇一摇重置、不叠加。 */
    private var shakePausedUntilMillis: Long = 0L

    /** 开/关快速学习。开启后由 UI 对当前卡调用 [onCardFeedbackStarted]。 */
    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) {
            advanceAtMillis = null
            holdStartedAtMillis = null
            shakePausedUntilMillis = 0L
        } else {
            stoppedByGoal = false
        }
    }

    /** 目标达成：自动停止并关闭开关。 */
    fun onGoalCompleted() {
        stoppedByGoal = true
        setEnabled(false)
    }

    /** 新会话开始时复位（保留开关设置由 UI 决定）。 */
    fun reset() {
        advanceAtMillis = null
        holdStartedAtMillis = null
        shakePausedUntilMillis = 0L
        stoppedByGoal = false
    }

    /**
     * 当前卡的反馈（动画/音效/发音）开始：安排下一次推进。
     *
     * 时长单位为毫秒；未开启自动发音或无音效时传 0。
     */
    fun onCardFeedbackStarted(
        nowMillis: Long,
        animationDurationMs: Long = 0L,
        soundDurationMs: Long = 0L,
        pronunciationDurationMs: Long = 0L,
    ) {
        if (!enabled || stoppedByGoal) {
            advanceAtMillis = null
            return
        }
        val feedback = maxOf(animationDurationMs, soundDurationMs, pronunciationDurationMs)
            .coerceAtLeast(0L)
        advanceAtMillis = nowMillis + feedback + intervalMs
    }

    /**
     * 距离下一次自动推进的毫秒数；返回 null 表示不应推进
     * （开关关闭、按住暂停、摇一摇暂停中或目标已停止）。0 表示已到点。
     */
    fun nextAdvanceDelayMillis(nowMillis: Long): Long? {
        val at = advanceAtMillis ?: return null
        if (!enabled || stoppedByGoal) return null
        if (holdStartedAtMillis != null) return null
        if (nowMillis < shakePausedUntilMillis) return null
        return (at - nowMillis).coerceAtLeast(0L)
    }

    /** 手指按住屏幕：暂停快速学习。 */
    fun onPress(nowMillis: Long) {
        if (holdStartedAtMillis == null) holdStartedAtMillis = nowMillis
    }

    /** 手指松开：继续快速学习，推进时刻按按住时长顺延。 */
    fun onRelease(nowMillis: Long) {
        val started = holdStartedAtMillis ?: return
        holdStartedAtMillis = null
        val held = (nowMillis - started).coerceAtLeast(0L)
        advanceAtMillis = advanceAtMillis?.plus(held)
    }

    /**
     * 摇一摇：等同左滑撤回由 UI 调 StudySessionController.undoLast 完成；
     * 此处处理恢复策略——默认关闭开关手动恢复，或暂停 x 秒后自动继续。
     * 多次摇一摇重置暂停计时，不叠加。
     */
    fun onShake(nowMillis: Long): ShakeRecoveryPolicy.Decision {
        val decision = shakePolicy.decide(nowMillis)
        if (decision.closeQuickLearn) {
            setEnabled(false)
        } else {
            shakePausedUntilMillis = decision.pausedUntilMillis ?: 0L
        }
        return decision
    }

    /** 摇一摇是否仍处于暂停中（供 UI 展示状态）。 */
    fun isShakePaused(nowMillis: Long): Boolean = nowMillis < shakePausedUntilMillis

    /** 是否处于按住暂停中。 */
    val isHeld: Boolean get() = holdStartedAtMillis != null
}
