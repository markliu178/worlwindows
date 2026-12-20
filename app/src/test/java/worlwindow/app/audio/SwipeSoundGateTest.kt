package worlwindow.app.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 滑动音效播放决策：单流上限、待播合并、重触发窗口（见 SoundEffectPlayer）。 */
class SwipeSoundGateTest {

    @Test
    fun `空闲时立即播放`() {
        val gate = SwipeSoundGate()
        assertTrue(gate.onTrigger(1000))
    }

    @Test
    fun `四十毫秒窗口内的重复触发直接合并`() {
        val gate = SwipeSoundGate()
        assertTrue(gate.onTrigger(1000))
        gate.onStarted(1000, 140)
        assertFalse(gate.onTrigger(1020))
        // 窗口内不算待播：结束后不会多补一声。
        assertFalse(gate.pending)
    }

    @Test
    fun `播放中窗口外的触发只保留一个待播`() {
        val gate = SwipeSoundGate()
        assertTrue(gate.onTrigger(1000))
        gate.onStarted(1000, 140)
        assertFalse(gate.onTrigger(1060))
        assertFalse(gate.onTrigger(1080))
        assertTrue(gate.pending)
        // 时长未到时结束检查无效。
        assertFalse(gate.onEnded(1100))
        // 结束后只补播一次。
        assertTrue(gate.onEnded(1140))
        assertFalse(gate.onEnded(1160))
    }

    @Test
    fun `上一声播完后窗口外立即播放`() {
        val gate = SwipeSoundGate()
        assertTrue(gate.onTrigger(1000))
        gate.onStarted(1000, 50)
        assertTrue(gate.onTrigger(1200))
    }

    @Test
    fun `重置后回到空闲状态`() {
        val gate = SwipeSoundGate()
        assertTrue(gate.onTrigger(1000))
        gate.onStarted(1000, 140)
        assertFalse(gate.onTrigger(1060))
        gate.reset()
        assertFalse(gate.pending)
        assertTrue(gate.onTrigger(2000))
    }
}
