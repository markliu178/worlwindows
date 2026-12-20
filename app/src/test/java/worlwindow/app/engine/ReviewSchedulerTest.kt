package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SM-2 调度测试（熟悉度融合、间隔增长、上下限、同日重现规则）。 */
class ReviewSchedulerTest {

    private val today = 100L
    private val exact = SrsConfig(intervalFuzzEnabled = false)
    private val scheduler = ReviewScheduler(exact)

    private fun snapshot(
        interval: Int = 0,
        efactor: Double = 2.5,
        errors: Int = 0,
        reviews: Int = 0,
        due: Long = 0,
        familiarity: Int = 0,
    ) = WordProgressSnapshot(
        wordKey = "apple",
        familiarity = familiarity,
        nextReviewEpochDay = due,
        efactor = efactor,
        intervalDays = interval,
        errorCount = errors,
        reviewCount = reviews,
    )

    // ------------------------------------------------------------ 首卡：SM-2 更新

    @Test
    fun `首次认识 EF 不变且间隔取熟悉度保底`() {
        val result = scheduler.schedule(
            before = null,
            action = StudyAction.KNOWN,
            familiarityAfter = 1,
            todayEpochDay = today,
            reappearance = false,
        )
        assertEquals(2.5, result.efactor, 1e-9)
        // SM-2 首卡 1 天，熟悉度 1 的保底为 2 天。
        assertEquals(2, result.intervalDays)
        assertEquals(today + 2, result.dueEpochDay)
        assertEquals(0, result.errorCount)
        assertEquals(1, result.reviewCount)
    }

    @Test
    fun `不认识重置间隔并降低 EF`() {
        val result = scheduler.schedule(
            before = snapshot(interval = 40, efactor = 2.5, familiarity = 10),
            action = StudyAction.UNKNOWN,
            familiarityAfter = -3,
            todayEpochDay = today,
            reappearance = false,
        )
        assertEquals(1, result.intervalDays)
        assertEquals(today + 1, result.dueEpochDay)
        assertEquals(1.96, result.efactor, 1e-9)
        assertEquals(1, result.errorCount)
    }

    @Test
    fun `很熟悉提高 EF 且间隔至少 30 天`() {
        val result = scheduler.schedule(
            before = snapshot(interval = 2, familiarity = 2),
            action = StudyAction.VERY_FAMILIAR,
            familiarityAfter = 17,
            todayEpochDay = today,
            reappearance = false,
        )
        assertEquals(2.6, result.efactor, 1e-9)
        assertEquals(30, result.intervalDays)
        assertEquals(today + 30, result.dueEpochDay)
    }

    @Test
    fun `成功复习按 EF 与熟悉度倍率增长`() {
        val result = scheduler.schedule(
            before = snapshot(interval = 10, familiarity = 4, reviews = 3),
            action = StudyAction.KNOWN,
            familiarityAfter = 5,
            todayEpochDay = today,
            reappearance = false,
        )
        // 10 × 2.5 × (1 + 5×0.02) = 27.5 → 28
        assertEquals(28, result.intervalDays)
        assertEquals(4, result.reviewCount)
    }

    @Test
    fun `熟悉度越高增长越快`() {
        val low = scheduler.schedule(
            snapshot(interval = 10), StudyAction.KNOWN, 0, today, reappearance = false,
        )
        val high = scheduler.schedule(
            snapshot(interval = 10), StudyAction.KNOWN, 18, today, reappearance = false,
        )
        assertTrue("高熟悉度应更长: ${low.intervalDays} vs ${high.intervalDays}",
            high.intervalDays > low.intervalDays)
    }

    @Test
    fun `间隔不超过上限`() {
        val capped = ReviewScheduler(exact.copy(maxIntervalDays = 365))
        val result = capped.schedule(
            before = snapshot(interval = 300),
            action = StudyAction.KNOWN,
            familiarityAfter = 19,
            todayEpochDay = today,
            reappearance = false,
        )
        assertEquals(365, result.intervalDays)
    }

    @Test
    fun `EF 保持上下限`() {
        val low = scheduler.schedule(
            snapshot(efactor = 1.3), StudyAction.UNKNOWN, -3, today, reappearance = false,
        )
        assertEquals(1.3, low.efactor, 1e-9)
        val high = scheduler.schedule(
            snapshot(efactor = 3.0), StudyAction.VERY_FAMILIAR, 17, today, reappearance = false,
        )
        assertEquals(3.0, high.efactor, 1e-9)
    }

    @Test
    fun `关闭熟悉度保底时间隔只由 SM-2 决定`() {
        val noFloor = ReviewScheduler(exact.copy(familiarityFloorEnabled = false))
        val result = noFloor.schedule(
            before = null,
            action = StudyAction.KNOWN,
            familiarityAfter = 1,
            todayEpochDay = today,
            reappearance = false,
        )
        assertEquals(1, result.intervalDays)
    }

    // ------------------------------------------------------------ 同日重现

    @Test
    fun `重现卡认识不改变长期排期`() {
        val result = scheduler.schedule(
            before = snapshot(interval = 12, due = 200, familiarity = 6),
            action = StudyAction.KNOWN,
            familiarityAfter = 6,
            todayEpochDay = today,
            reappearance = true,
        )
        assertEquals(12, result.intervalDays)
        assertEquals(200, result.dueEpochDay)
    }

    @Test
    fun `重现卡不认识只拉回次日不重复计错误`() {
        val result = scheduler.schedule(
            before = snapshot(interval = 12, errors = 2, familiarity = 6),
            action = StudyAction.UNKNOWN,
            familiarityAfter = -3,
            todayEpochDay = today,
            reappearance = true,
        )
        assertEquals(1, result.intervalDays)
        assertEquals(today + 1, result.dueEpochDay)
        assertEquals(2, result.errorCount)
    }

    @Test
    fun `重现卡很熟悉至少抬到熟悉度保底`() {
        val result = scheduler.schedule(
            before = snapshot(interval = 12, due = 200, familiarity = 6),
            action = StudyAction.VERY_FAMILIAR,
            familiarityAfter = 21,
            todayEpochDay = today,
            reappearance = true,
        )
        assertEquals(30, result.intervalDays)
        assertEquals(today + 30, result.dueEpochDay)
    }

    // ------------------------------------------------------------ 抖动

    @Test
    fun `间隔抖动确定且不突破保底`() {
        val fuzzed = ReviewScheduler(SrsConfig())
        val seed = "apple".hashCode().toLong() * 31 + today
        val first = fuzzed.schedule(
            snapshot(interval = 100), StudyAction.KNOWN, 12, today, reappearance = false, seed = seed,
        )
        val second = fuzzed.schedule(
            snapshot(interval = 100), StudyAction.KNOWN, 12, today, reappearance = false, seed = seed,
        )
        assertEquals(first.intervalDays, second.intervalDays)
        // 100 × 2.5 × 1.24 ≈ 310，允许 ±5% 抖动。
        assertTrue(first.intervalDays in 280..330)
    }
}
