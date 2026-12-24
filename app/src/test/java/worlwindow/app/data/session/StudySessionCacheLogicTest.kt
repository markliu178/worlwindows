package worlwindow.app.data.session

import org.junit.Assert.assertEquals
import org.junit.Test
import worlwindow.app.engine.StudyMode
import worlwindow.app.engine.WordProgressSnapshot

/** 学习缓存的队列修补与断点恢复（避免删词/缓存丢失把今天进度清零）。 */
class StudySessionCacheLogicTest {

    private val today = 100L

    private fun cache(queue: List<String>, index: Int) = CachedStudySession(
        dateEpochDay = today,
        dictionaryId = "d1",
        mode = StudyMode.GOAL,
        queueWords = queue,
        currentIndex = index,
    )

    @Test
    fun `删除已学部分的词时当前下标递减`() {
        val updated = cache(listOf("a", "b", "c", "d"), 2)
            .updatedWords(removed = setOf("a"))

        assertEquals(listOf("b", "c", "d"), updated.queueWords)
        assertEquals(1, updated.currentIndex)
    }

    @Test
    fun `删除未学部分的词时已学位置不变并保留重现卡`() {
        val updated = cache(listOf("a", "b", "b", "c", "d"), 2)
            .updatedWords(removed = setOf("c"))

        assertEquals(listOf("a", "b", "b", "d"), updated.queueWords)
        assertEquals(2, updated.currentIndex)
    }

    @Test
    fun `新增词追加到队尾且不影响当前位置`() {
        val updated = cache(listOf("a", "b", "c"), 2)
            .updatedWords(added = listOf("x", "y"))

        assertEquals(listOf("a", "b", "c", "x", "y"), updated.queueWords)
        assertEquals(2, updated.currentIndex)
    }

    @Test
    fun `缓存丢失时定位到今天第一张未完成的卡`() {
        val progress = mapOf(
            "a" to WordProgressSnapshot(
                "a", lastAction = "KNOWN", lastActionEpochDay = today, remainingToday = 0,
            ),
            "b" to WordProgressSnapshot(
                "b", lastAction = "VERY_FAMILIAR", lastActionEpochDay = today, remainingToday = 0,
            ),
            "c" to WordProgressSnapshot(
                "c", lastAction = "KNOWN", lastActionEpochDay = today, remainingToday = 2,
            ),
        )

        assertEquals(
            2,
            firstUnfinishedIndex(listOf("a", "b", "c", "d"), today, progress),
        )
        assertEquals(
            2,
            firstUnfinishedIndex(listOf("a", "b", "c"), today, progress),
        )
        assertEquals(
            3,
            firstUnfinishedIndex(
                listOf("a", "b", "c"),
                today,
                progress + ("c" to WordProgressSnapshot(
                    "c", lastAction = "KNOWN", lastActionEpochDay = today, remainingToday = 0,
                )),
            ),
        )
    }
}
