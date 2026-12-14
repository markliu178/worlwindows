package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每日目标判定测试（需求 六.4、十六.7、十六.8）。 */
class DailyGoalEvaluatorTest {

    private val today = 200L

    private fun progress(
        wordKey: String,
        lastAction: String? = null,
        remainingToday: Int = 0,
        lastActionEpochDay: Long = today,
    ) = WordProgressSnapshot(
        wordKey = wordKey,
        lastAction = lastAction,
        remainingToday = remainingToday,
        lastActionEpochDay = lastActionEpochDay,
    )

    @Test
    fun `目标卡已完成需当日操作且最后一次不是不认识且重现清空`() {
        assertTrue(DailyGoalEvaluator.isWordCompleted(progress("a", "KNOWN"), today))
        assertTrue(DailyGoalEvaluator.isWordCompleted(progress("a", "VERY_FAMILIAR"), today))
        // 最后一次操作为“不认识”：未完成
        assertFalse(DailyGoalEvaluator.isWordCompleted(progress("a", "UNKNOWN"), today))
        // 当日重现未清空：未完成
        assertFalse(DailyGoalEvaluator.isWordCompleted(progress("a", "KNOWN", remainingToday = 2), today))
        // 无进度（从未操作）：未完成
        assertFalse(DailyGoalEvaluator.isWordCompleted(null, today))
        // 操作发生在其他日期：未完成
        assertFalse(DailyGoalEvaluator.isWordCompleted(progress("a", "KNOWN", lastActionEpochDay = today - 1), today))
    }

    @Test
    fun `a 统计当日目标队列已完成的不同单词数`() {
        val goal = listOf("a", "b", "c", "a") // 含重复，按不同单词去重
        val progress = mapOf(
            "a" to progress("a", "KNOWN"),
            "b" to progress("b", "KNOWN", remainingToday = 1),
            "c" to progress("c", "UNKNOWN"),
        )
        assertEquals(1, DailyGoalEvaluator.countCompleted(goal, progress, today))
    }

    @Test
    fun `全部目标卡完成且重现清空则目标完成`() {
        val goal = listOf("a", "b")
        val progress = mapOf(
            "a" to progress("a", "KNOWN"),
            "b" to progress("b", "VERY_FAMILIAR"),
        )
        assertTrue(DailyGoalEvaluator.isGoalCompleted(goal, progress, today))
    }

    @Test
    fun `任一条件不满足则目标未完成`() {
        val base = mapOf(
            "a" to progress("a", "KNOWN"),
        )
        // 队列中还有未操作的词
        assertFalse(DailyGoalEvaluator.isGoalCompleted(listOf("a", "b"), base, today))
        // 队列中还有重现未清空的词
        val pending = base + ("b" to progress("b", "KNOWN", remainingToday = 3))
        assertFalse(DailyGoalEvaluator.isGoalCompleted(listOf("a", "b"), pending, today))
        // 队列中还有最后一次为不认识的词
        val unknown = base + ("b" to progress("b", "UNKNOWN"))
        assertFalse(DailyGoalEvaluator.isGoalCompleted(listOf("a", "b"), unknown, today))
    }

    @Test
    fun `目标队列为空视为完成`() {
        assertTrue(DailyGoalEvaluator.isGoalCompleted(emptyList(), emptyMap(), today))
        assertEquals(0, DailyGoalEvaluator.countCompleted(emptyList(), emptyMap(), today))
    }
}
