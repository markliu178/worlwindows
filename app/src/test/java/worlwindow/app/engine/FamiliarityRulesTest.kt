package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 熟悉度与当日重现规则测试（需求 七.1–7.10、十六.12）。 */
class FamiliarityRulesTest {

    // ------------------------------------------------------------ 复习区间

    @Test
    fun `复习区间完整映射`() {
        // ≤ -3：次日
        assertEquals(1, FamiliarityRules.reviewIntervalDays(-10))
        assertEquals(1, FamiliarityRules.reviewIntervalDays(-3))
        // -2..0：隔 1 天
        assertEquals(1, FamiliarityRules.reviewIntervalDays(-2))
        assertEquals(1, FamiliarityRules.reviewIntervalDays(0))
        // 1..2：隔 2 天
        assertEquals(2, FamiliarityRules.reviewIntervalDays(1))
        assertEquals(2, FamiliarityRules.reviewIntervalDays(2))
        // 3..4：隔 4 天
        assertEquals(4, FamiliarityRules.reviewIntervalDays(3))
        assertEquals(4, FamiliarityRules.reviewIntervalDays(4))
        // 5..7：隔 7 天
        assertEquals(7, FamiliarityRules.reviewIntervalDays(5))
        assertEquals(7, FamiliarityRules.reviewIntervalDays(7))
        // 8..12：隔 15 天
        assertEquals(15, FamiliarityRules.reviewIntervalDays(8))
        assertEquals(15, FamiliarityRules.reviewIntervalDays(12))
        // ≥13：隔 30 天
        assertEquals(30, FamiliarityRules.reviewIntervalDays(13))
        assertEquals(30, FamiliarityRules.reviewIntervalDays(100))
    }

    @Test
    fun `保底间隔与熟悉度阶梯一致`() {
        // 熟悉度阶梯现在作为 SM-2 的间隔下限使用（见 ReviewScheduler）。
        assertEquals(1, FamiliarityRules.reviewIntervalDays(-3))
        assertEquals(2, FamiliarityRules.reviewIntervalDays(1))
        assertEquals(15, FamiliarityRules.reviewIntervalDays(8))
        assertEquals(30, FamiliarityRules.reviewIntervalDays(15))
    }

    // ------------------------------------------------------------ 首次学习

    @Test
    fun `首次认识加1且操作前熟悉度小于等于15时重现2次`() {
        val result = FamiliarityRules.transition(null, StudyAction.KNOWN, reappearance = false)
        assertEquals(1, result.familiarity)
        assertEquals(2, result.remainingToday)
        assertFalse(result.everMarkedVeryFamiliar)

        val high = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 15),
            StudyAction.KNOWN,
            reappearance = false,
        )
        assertEquals(16, high.familiarity)
        assertEquals(2, high.remainingToday)
    }

    @Test
    fun `首次认识且操作前熟悉度大于15时重现1次`() {
        val result = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 16),
            StudyAction.KNOWN,
            reappearance = false,
        )
        assertEquals(17, result.familiarity)
        assertEquals(1, result.remainingToday)
    }

    @Test
    fun `首次不认识直接设为负3并重现3次`() {
        val result = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 20, remainingToday = 0),
            StudyAction.UNKNOWN,
            reappearance = false,
        )
        assertEquals(-3, result.familiarity)
        assertEquals(3, result.remainingToday)
    }

    @Test
    fun `首次很熟悉加15并取消当日重现`() {
        val result = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 2, remainingToday = 3),
            StudyAction.VERY_FAMILIAR,
            reappearance = false,
        )
        assertEquals(17, result.familiarity)
        assertEquals(0, result.remainingToday)
        assertTrue(result.everMarkedVeryFamiliar)
    }

    @Test
    fun `快速学习等同右滑认识`() {
        val known = FamiliarityRules.transition(null, StudyAction.KNOWN, reappearance = false)
        val quick = FamiliarityRules.transition(null, StudyAction.QUICK_LEARN, reappearance = false)
        assertEquals(known, quick)
    }

    // ------------------------------------------------------------ 当日重现卡

    @Test
    fun `重现卡认识熟悉度不变且不追加重现`() {
        val result = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 1, remainingToday = 2),
            StudyAction.KNOWN,
            reappearance = true,
        )
        assertEquals(1, result.familiarity)
        assertEquals(1, result.remainingToday)
    }

    @Test
    fun `重现卡认识在最后一次重现后清零`() {
        val result = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 1, remainingToday = 1),
            StudyAction.KNOWN,
            reappearance = true,
        )
        assertEquals(0, result.remainingToday)
    }

    @Test
    fun `重现卡不认识设负3且剩余重现在当前基础上加3`() {
        val result = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 8, remainingToday = 2),
            StudyAction.UNKNOWN,
            reappearance = true,
        )
        assertEquals(-3, result.familiarity)
        // 消耗本次重现后剩 1，再 +3 = 4，不重置为 3
        assertEquals(4, result.remainingToday)
    }

    @Test
    fun `很熟悉保留曾被标记很熟悉标记`() {
        val result = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 0, everMarkedVeryFamiliar = true),
            StudyAction.UNKNOWN,
            reappearance = false,
        )
        assertTrue(result.everMarkedVeryFamiliar)
    }

    // ------------------------------------------------------------ 异日复习分档（计划 m）

    @Test
    fun `异日复习操作后熟悉度小于等于3时生成2张重现卡`() {
        val low = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 1, remainingToday = 3),
            StudyAction.KNOWN,
            reappearance = false,
            crossDayReview = true,
        )
        assertEquals(2, low.familiarity)
        assertEquals(2, low.remainingToday)

        val unknown = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 10),
            StudyAction.UNKNOWN,
            reappearance = false,
            crossDayReview = true,
        )
        assertEquals(FamiliarityRules.MIN, unknown.familiarity)
        assertEquals(2, unknown.remainingToday)
    }

    @Test
    fun `异日复习操作后熟悉度为4或5时生成1张重现卡`() {
        val four = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 3),
            StudyAction.KNOWN,
            reappearance = false,
            crossDayReview = true,
        )
        assertEquals(4, four.familiarity)
        assertEquals(1, four.remainingToday)

        val five = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 4),
            StudyAction.QUICK_LEARN,
            reappearance = false,
            crossDayReview = true,
        )
        assertEquals(5, five.familiarity)
        assertEquals(1, five.remainingToday)
    }

    @Test
    fun `异日复习操作后熟悉度大于5时不生成重现卡`() {
        val six = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 5),
            StudyAction.KNOWN,
            reappearance = false,
            crossDayReview = true,
        )
        assertEquals(6, six.familiarity)
        assertEquals(0, six.remainingToday)

        val veryFamiliar = FamiliarityRules.transition(
            WordProgressSnapshot("w", familiarity = 5),
            StudyAction.VERY_FAMILIAR,
            reappearance = false,
            crossDayReview = true,
        )
        assertEquals(20, veryFamiliar.familiarity)
        assertEquals(0, veryFamiliar.remainingToday)
        assertTrue(veryFamiliar.everMarkedVeryFamiliar)
    }
}
