package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 摇一摇恢复策略参数校验（需求 五.13：默认 5 秒，范围 1–30 秒）。 */
class ShakeRecoveryPolicyTest {

    @Test
    fun `默认策略为关闭快速学习且暂停默认5秒`() {
        val policy = ShakeRecoveryPolicy()
        assertEquals(5, policy.pauseSeconds)
        val decision = policy.decide(1000)
        assertTrue(decision.closeQuickLearn)
        assertNull(decision.pausedUntilMillis)
    }

    @Test
    fun `暂停秒数限制在1到30秒`() {
        assertEquals(
            1,
            ShakeRecoveryPolicy(ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME, 1).pauseSeconds,
        )
        assertEquals(
            30,
            ShakeRecoveryPolicy(ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME, 30).pauseSeconds,
        )
        // 非法值回退默认 5 秒
        assertEquals(
            5,
            ShakeRecoveryPolicy(ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME, 0).pauseSeconds,
        )
        assertEquals(
            5,
            ShakeRecoveryPolicy(ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME, 31).pauseSeconds,
        )
    }

    @Test
    fun `暂停恢复决策按注入时间计算`() {
        val policy = ShakeRecoveryPolicy(ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME, 10)
        assertEquals(12_000L, policy.decide(2000).pausedUntilMillis)
        assertEquals(22_000L, policy.decide(12_000).pausedUntilMillis)
    }
}
