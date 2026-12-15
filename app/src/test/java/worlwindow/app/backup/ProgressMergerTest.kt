package worlwindow.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyAction
import worlwindow.app.engine.StudyMode
import worlwindow.app.engine.StudyOperationEntry
import worlwindow.app.engine.WordProgressSnapshot

/** 验收 十六.19：熟悉度取大、复习日期按较大熟悉度重算、每日统计取并集、合并幂等。 */
class ProgressMergerTest {

    private fun op(word: String, action: StudyAction, ts: Long, undone: Boolean = false) =
        StudyOperationEntry(
            wordKey = word,
            action = action,
            epochDay = 100,
            timestampMillis = ts,
            reappearance = false,
            mode = StudyMode.GOAL,
            undone = undone,
        )

    @Test
    fun `本地无记录时直接采用备份`() {
        val incoming = BackupWordProgress("apple", "Apple", 3, 105, 1, "KNOWN", 100, true, 7)
        val merged = ProgressMerger.mergeWord(null, incoming)
        assertEquals(3, merged.familiarity)
        assertEquals(105, merged.nextReviewEpochDay)
        assertEquals("Apple", merged.displayWord)
        assertTrue(merged.everMarkedVeryFamiliar)
    }

    @Test
    fun `熟悉度取较大值且曾标记很熟悉取或`() {
        val local = WordProgressSnapshot("apple", familiarity = 5, lastActionEpochDay = 100)
        val incoming = BackupWordProgress("apple", "Apple", 2, 102, 0, "KNOWN", 98, true, 5)
        val merged = ProgressMerger.mergeWord(local, incoming)
        assertEquals(5, merged.familiarity)
        assertTrue(merged.everMarkedVeryFamiliar)
    }

    @Test
    fun `复习日期按合并后较大熟悉度重新计算而不取较晚日期`() {
        // 本地：熟悉度 1，操作日 100，复习日 102；备份：熟悉度 8，操作日 90，复习日 105。
        val local = WordProgressSnapshot(
            wordKey = "apple", familiarity = 1, nextReviewEpochDay = 102, lastActionEpochDay = 100,
        )
        val incoming = BackupWordProgress(
            wordKey = "apple", familiarity = 8, nextReviewEpochDay = 105,
            lastActionEpochDay = 90,
        )
        val merged = ProgressMerger.mergeWord(local, incoming)
        assertEquals(8, merged.familiarity)
        // 基准取较晚一次操作日 100，间隔 15 天（熟悉度 8–12）。
        assertEquals(115, merged.nextReviewEpochDay)
    }

    @Test
    fun `本机已反映合并后熟悉度时保留本机复习日期`() {
        val local = WordProgressSnapshot(
            wordKey = "apple", familiarity = 8, nextReviewEpochDay = 99,
            lastActionEpochDay = 100,
        )
        val incoming = BackupWordProgress("apple", familiarity = 2, nextReviewEpochDay = 95)
        val merged = ProgressMerger.mergeWord(local, incoming)
        assertEquals(99, merged.nextReviewEpochDay)
        assertEquals(100, merged.lastActionEpochDay)
    }

    @Test
    fun `最后操作与当日剩余重现以较晚一次操作为准`() {
        val local = WordProgressSnapshot(
            wordKey = "apple", familiarity = -3, remainingToday = 2,
            lastAction = "UNKNOWN", lastActionEpochDay = 100,
        )
        val incoming = BackupWordProgress(
            wordKey = "apple", familiarity = -3, remainingToday = 4,
            lastAction = "UNKNOWN", lastActionEpochDay = 101,
        )
        val merged = ProgressMerger.mergeWord(local, incoming)
        assertEquals(4, merged.remainingToday)
        assertEquals(101, merged.lastActionEpochDay)
    }

    @Test
    fun `每日记录取并集不累加且标记取或`() {
        val local = SessionSnapshot(
            dateEpochDay = 100, newTarget = 10, goalWords = listOf("a", "b"),
            plannedTotal = 12, completedCount = 5, extraCount = 3,
            completionCelebrated = true, sourceDictionaryId = "dict",
        )
        val incoming = BackupDailySession(
            dateEpochDay = 100, newTarget = 10, goalWords = listOf("b", "c"),
            plannedTotal = 12, completedCount = 7, extraCount = 2,
            settled = true,
            operations = listOf(
                BackupOperation("a", "KNOWN", 100, 1, false, "GOAL"),
                BackupOperation("c", "UNKNOWN", 100, 2, true, "GOAL"),
            ),
        )
        val merged = ProgressMerger.mergeSession(local, listOf(op("a", StudyAction.KNOWN, 1)), incoming)
        assertEquals(listOf("a", "b", "c"), merged.snapshot.goalWords)
        assertEquals(7, merged.snapshot.completedCount)
        assertEquals(3, merged.snapshot.extraCount)
        assertTrue(merged.snapshot.completionCelebrated)
        assertTrue(merged.snapshot.settled)
        assertEquals("dict", merged.snapshot.sourceDictionaryId)
        // 操作记录按（单词、操作、时间戳、模式）去重：a/1 与 c/2 两条。
        assertEquals(2, merged.operations.size)
    }

    @Test
    fun `合并幂等_重复导入结果一致`() {
        val incoming = BackupWordProgress("apple", "Apple", 8, 105, 1, "KNOWN", 100, false, 9)
        val once = ProgressMerger.mergeWord(WordProgressSnapshot("apple", familiarity = 2), incoming)
        val twice = ProgressMerger.mergeWord(once, incoming)
        assertEquals(once, twice)

        val session = BackupDailySession(
            dateEpochDay = 100, goalWords = listOf("x"), extraCount = 2,
            operations = listOf(BackupOperation("x", "KNOWN", 100, 5, false, "GOAL")),
        )
        val onceSession = ProgressMerger.mergeSession(null, emptyList(), session)
        val twiceSession = ProgressMerger.mergeSession(
            onceSession.snapshot, onceSession.operations, session,
        )
        assertEquals(onceSession.snapshot, twiceSession.snapshot)
        assertEquals(onceSession.operations, twiceSession.operations)
    }

    @Test
    fun `本机无当日记录时直接写入备份记录`() {
        val incoming = BackupDailySession(dateEpochDay = 50, newTarget = 4, goalWords = listOf("q"))
        val merged = ProgressMerger.mergeSession(null, emptyList(), incoming)
        assertEquals(50, merged.snapshot.dateEpochDay)
        assertEquals(listOf("q"), merged.snapshot.goalWords)
        assertNull(merged.snapshot.sourceDictionaryId)
        assertFalse(merged.snapshot.settled)
    }
}
