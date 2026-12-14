package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 快速学习计时、暂停与摇一摇恢复测试（需求 八、十六.14）。 */
class QuickLearnControllerTest {

    private fun controller(
        interval: Int = 1000,
        policy: ShakeRecoveryPolicy = ShakeRecoveryPolicy(),
    ) = QuickLearnController(interval, policy)

    // ------------------------------------------------------------ 间隔

    @Test
    fun `间隔限制在500到3333毫秒`() {
        assertEquals(500, controller(interval = 100).intervalMs)
        assertEquals(3333, controller(interval = 9999).intervalMs)
        assertEquals(2000, controller(interval = 2000).intervalMs)
        val c = controller()
        c.intervalMs = 1
        assertEquals(500, c.intervalMs)
        c.intervalMs = 4000
        assertEquals(3333, c.intervalMs)
    }

    // ------------------------------------------------------------ 推进时机

    @Test
    fun `动画音效与发音全部结束后再等待设置间隔`() {
        val c = controller(interval = 500)
        c.setEnabled(true)
        c.onCardFeedbackStarted(
            nowMillis = 1000,
            animationDurationMs = 200,
            soundDurationMs = 100,
            pronunciationDurationMs = 300,
        )
        // 推进点 = 1000 + max(200,100,300) + 500 = 1800
        assertEquals(800L, c.nextAdvanceDelayMillis(1000))
        assertEquals(1L, c.nextAdvanceDelayMillis(1799))
        assertEquals(0L, c.nextAdvanceDelayMillis(1800))
        assertEquals(0L, c.nextAdvanceDelayMillis(5000))
    }

    @Test
    fun `无发音时按动画与音效计算推进点`() {
        val c = controller(interval = 500)
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000, animationDurationMs = 200)
        assertEquals(700L, c.nextAdvanceDelayMillis(1000))
    }

    @Test
    fun `开关关闭时不推进`() {
        val c = controller()
        c.onCardFeedbackStarted(1000)
        assertNull(c.nextAdvanceDelayMillis(5000))
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        c.setEnabled(false)
        assertNull(c.nextAdvanceDelayMillis(5000))
    }

    @Test
    fun `目标达成后自动停止并关闭开关`() {
        val c = controller()
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        c.onGoalCompleted()
        assertFalse(c.enabled)
        assertTrue(c.stoppedByGoal)
        assertNull(c.nextAdvanceDelayMillis(100_000))
    }

    // ------------------------------------------------------------ 按住暂停

    @Test
    fun `按住屏幕暂停松开后按按住时长顺延`() {
        val c = controller(interval = 500)
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        // 原推进点 1500
        c.onPress(1200)
        assertTrue(c.isHeld)
        assertNull(c.nextAdvanceDelayMillis(1300))
        c.onRelease(1500)
        assertFalse(c.isHeld)
        // 顺延 300ms → 1800
        assertEquals(300L, c.nextAdvanceDelayMillis(1500))
        assertEquals(0L, c.nextAdvanceDelayMillis(1800))
    }

    @Test
    fun `重复按住不会叠加计时误差`() {
        val c = controller(interval = 500)
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        c.onPress(1100)
        c.onPress(1150)
        c.onRelease(1200)
        // 按住 100ms → 推进点 1600
        assertEquals(400L, c.nextAdvanceDelayMillis(1200))
        // 未按住时松开不影响
        c.onRelease(1300)
        assertEquals(300L, c.nextAdvanceDelayMillis(1300))
    }

    // ------------------------------------------------------------ 摇一摇

    @Test
    fun `默认摇一摇关闭快速学习需手动恢复`() {
        val c = controller()
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        val decision = c.onShake(2000)
        assertTrue(decision.closeQuickLearn)
        assertNull(decision.pausedUntilMillis)
        assertFalse(c.enabled)
        assertNull(c.nextAdvanceDelayMillis(100_000))
    }

    @Test
    fun `摇一摇可设置为暂停x秒后自动继续`() {
        val c = controller(
            policy = ShakeRecoveryPolicy(
                ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME,
                pauseSeconds = 5,
            ),
        )
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        val decision = c.onShake(2000)
        assertFalse(decision.closeQuickLearn)
        assertEquals(7000L, decision.pausedUntilMillis)
        assertTrue(c.enabled)
        assertTrue(c.isShakePaused(6999))
        assertNull(c.nextAdvanceDelayMillis(6999))
        assertFalse(c.isShakePaused(7000))
        assertEquals(0L, c.nextAdvanceDelayMillis(7000))
    }

    @Test
    fun `多次摇一摇重置计时不叠加`() {
        val c = controller(
            policy = ShakeRecoveryPolicy(
                ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME,
                pauseSeconds = 5,
            ),
        )
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        c.onShake(2000)
        val second = c.onShake(4000)
        // 重置为 4000+5000=9000，而非 2000+4000 叠加
        assertEquals(9000L, second.pausedUntilMillis)
        assertNull(c.nextAdvanceDelayMillis(8999))
        assertEquals(0L, c.nextAdvanceDelayMillis(9000))
    }

    @Test
    fun `新会话复位暂停状态`() {
        val c = controller(
            policy = ShakeRecoveryPolicy(
                ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME,
                pauseSeconds = 30,
            ),
        )
        c.setEnabled(true)
        c.onCardFeedbackStarted(1000)
        c.onShake(2000)
        c.onPress(3000)
        c.reset()
        assertFalse(c.isHeld)
        assertFalse(c.isShakePaused(3000))
        assertFalse(c.stoppedByGoal)
    }
}
