package worlwindow.app.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 每日会话管理测试（需求 六 全部）。 */
class SessionManagerTest {

    // ------------------------------------------------------------ 测试替身

    private class FakeDataProvider(
        var dictionaries: List<DictionaryRef> = emptyList(),
        var dictionaryWords: Map<String, List<String>> = emptyMap(),
        var progress: List<WordProgressSnapshot> = emptyList(),
        var dueWords: Set<String> = emptySet(),
        /** 模拟内容检查出的无释义词（只在筛选器开启时生效）。 */
        var noDefinitionWords: Map<String, Set<String>> = emptyMap(),
    ) : StudyDataProvider {
        val pulledForward = mutableListOf<Pair<Collection<String>, Long>>()

        override suspend fun readyDictionaries(): List<DictionaryRef> = dictionaries

        override suspend fun dictionaryWordKeys(
            dictionaryId: String,
            filter: SmartFilter,
        ): List<String> {
            val words = dictionaryWords[dictionaryId] ?: emptyList()
            if (!filter.excludeNoDefinitionWords) return words
            val excluded = noDefinitionWords[dictionaryId] ?: return words
            return words.filterNot { it in excluded }
        }

        override suspend fun allProgress(): List<WordProgressSnapshot> = progress

        override suspend fun dueWordKeys(todayEpochDay: Long): List<String> =
            dueWords.toList().filter {
                val p = progress.firstOrNull { s -> s.wordKey == it }
                p != null && p.nextReviewEpochDay in 1..todayEpochDay
            }

        override suspend fun progressRevision(): String =
            progress.size.toString() + ":" +
                progress.sumOf { it.familiarity } + ":" +
                (progress.maxOfOrNull { it.updatedAt } ?: 0L)

        override suspend fun pullReviewForward(wordKeys: Collection<String>, epochDay: Long) {
            pulledForward.add(wordKeys to epochDay)
        }
    }

    private class InMemorySessionStore : DailySessionStore {
        val sessions = linkedMapOf<Long, SessionSnapshot>()

        override suspend fun findSession(epochDay: Long): SessionSnapshot? = sessions[epochDay]

        override suspend fun saveSession(snapshot: SessionSnapshot) {
            sessions[snapshot.dateEpochDay] = snapshot
        }

        override suspend fun unsettledBefore(epochDay: Long): List<SessionSnapshot> =
            sessions.values.filter { it.dateEpochDay < epochDay && !it.settled }
    }

    private fun manager(data: FakeDataProvider, store: InMemorySessionStore) =
        SessionManager(data, store)

    private val filter = SmartFilter()
    private val random = Random(42)

    // ------------------------------------------------------------ 当日计划

    @Test
    fun `生成当日计划并持久化`() = runBlocking {
        val data = FakeDataProvider(
            dictionaries = listOf(DictionaryRef("d1", "词典一")),
            dictionaryWords = mapOf("d1" to listOf("apple", "banana", "cherry")),
            dueWords = setOf(),
        )
        val store = InMemorySessionStore()
        val manager = manager(data, store)

        val session = manager.ensureTodayPlan(
            todayEpochDay = 100,
            dictionaryId = "d1",
            newTarget = 2,
            filter = filter,
            order = StudyOrder.DICTIONARY_ORDER,
            random = random,
        )
        // 新学 2 + 复习 0
        assertEquals(listOf("apple", "banana"), session.goalWords)
        assertEquals(2, session.plannedTotal)
        assertEquals("d1", session.sourceDictionaryId)
        assertFalse(session.settled)
        assertEquals(session, store.sessions[100])
    }

    @Test
    fun `当日已存在时不重建队列供中断恢复`() = runBlocking {
        val data = FakeDataProvider(
            dictionaries = listOf(DictionaryRef("d1", "词典一")),
            dictionaryWords = mapOf("d1" to listOf("apple", "banana", "cherry")),
        )
        val store = InMemorySessionStore()
        val manager = manager(data, store)

        val first = manager.ensureTodayPlan(100, "d1", 3, filter, StudyOrder.DICTIONARY_ORDER, random)
        // 修改目标后再次确保：未强制重建，保持原队列
        val second = manager.ensureTodayPlan(100, "d1", 1, filter, StudyOrder.RANDOM, random)
        assertEquals(first.goalWords, second.goalWords)
        assertEquals(3, second.newTarget)

        // 强制重建（当日尚未开始）：按最新设置重建
        val third = manager.ensureTodayPlan(100, "d1", 1, filter, StudyOrder.DICTIONARY_ORDER, random, forceRegenerate = true)
        assertEquals(listOf("apple"), third.goalWords)
        assertEquals(1, third.newTarget)
    }

    @Test
    fun `切换词典后重建当日计划`() = runBlocking {
        val data = FakeDataProvider(
            dictionaries = listOf(DictionaryRef("d1", "词典一"), DictionaryRef("d2", "词典二")),
            dictionaryWords = mapOf(
                "d1" to listOf("apple", "banana"),
                "d2" to listOf("zebra"),
            ),
        )
        val store = InMemorySessionStore()
        val manager = manager(data, store)

        manager.ensureTodayPlan(100, "d1", 2, filter, StudyOrder.DICTIONARY_ORDER, random)
        val switched = manager.ensureTodayPlan(100, "d2", 2, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals("d2", switched.sourceDictionaryId)
        assertEquals(listOf("zebra"), switched.goalWords)
    }

    @Test
    fun `筛除无释义词后队列与统计都不含这些词`() = runBlocking {
        val data = FakeDataProvider(
            dictionaries = listOf(DictionaryRef("d1", "词典一")),
            dictionaryWords = mapOf("d1" to listOf("alias", "apple", "banana")),
            noDefinitionWords = mapOf("d1" to setOf("alias")),
        )
        val manager = manager(data, InMemorySessionStore())
        val noDefFilter = filter.copy(excludeNoDefinitionWords = true)

        // 关闭时不剔除。
        assertEquals(3, manager.studyStats("d1", filter).totalWords)
        // 开启后词表与统计都只剩两个。
        val stats = manager.studyStats("d1", noDefFilter)
        assertEquals(2, stats.totalWords)
        assertEquals(2, stats.remainingWords)

        val plan = manager.ensureTodayPlan(
            todayEpochDay = 100,
            dictionaryId = "d1",
            newTarget = 2,
            filter = noDefFilter,
            order = StudyOrder.DICTIONARY_ORDER,
            random = random,
        )
        assertEquals(listOf("apple", "banana"), plan.goalWords)
    }

    @Test
    fun `结构与无释义统一作用于当日计划与统计且熟悉度不剔除`() = runBlocking {
        val data = FakeDataProvider(
            dictionaryWords = mapOf("d1" to listOf("alias", "old", "ab1", "apple", "banana")),
            noDefinitionWords = mapOf("d1" to setOf("alias")),
            progress = listOf(
                WordProgressSnapshot("old", familiarity = 20, nextReviewEpochDay = 100),
            ),
            dueWords = setOf("old"),
        )
        val manager = manager(data, InMemorySessionStore())
        val activeFilter = filter.copy(excludeNoDefinitionWords = true)

        val plan = manager.ensureTodayPlan(
            todayEpochDay = 100,
            dictionaryId = "d1",
            newTarget = 5,
            filter = activeFilter,
            order = StudyOrder.DICTIONARY_ORDER,
            random = random,
        )
        // 熟悉度 20 的到期复习词不再被剔除；alias（无释义）与 ab1（数字）不入队。
        assertEquals(listOf("old", "apple", "banana"), plan.goalWords)
        val stats = manager.studyStats("d1", activeFilter)
        assertEquals(4, stats.totalWords)
        assertEquals(3, stats.remainingWords)
        assertEquals(2, stats.filteredUnlearnedWords)
    }

    // ------------------------------------------------------------ 00:00 结算

    @Test
    fun `结算时昨日已操作未完成卡提前到次日复习且会话标记结算`() = runBlocking {
        val yesterday = 99L
        val today = 100L
        val data = FakeDataProvider(
            progress = listOf(
                // 昨日已操作（认识，但还有剩余重现没学完）
                WordProgressSnapshot(
                    "apple",
                    lastAction = "KNOWN",
                    lastActionEpochDay = yesterday,
                    remainingToday = 1,
                ),
                // 昨日已操作（不认识）
                WordProgressSnapshot("banana", lastAction = "UNKNOWN", lastActionEpochDay = yesterday),
                // 昨日已完成（很熟悉、已掌握）：保持 SM-2 排期，不拉回次日
                WordProgressSnapshot(
                    "date",
                    familiarity = 16,
                    intervalDays = 101,
                    nextReviewEpochDay = yesterday + 101,
                    lastAction = "VERY_FAMILIAR",
                    lastActionEpochDay = yesterday,
                ),
                // 完全未操作：无进度行
            ),
        )
        val store = InMemorySessionStore()
        store.saveSession(
            SessionSnapshot(
                dateEpochDay = yesterday,
                goalWords = listOf("apple", "banana", "cherry", "date"),
                sourceDictionaryId = "d1",
            ),
        )
        val manager = manager(data, store)

        manager.settleIfNeeded(today)

        // 未完成的两词被提前到次日（= 100）复习；未操作词与已完成词不动
        assertEquals(1, data.pulledForward.size)
        assertEquals(setOf("apple", "banana"), data.pulledForward[0].first.toSet())
        assertEquals(yesterday + 1, data.pulledForward[0].second)
        assertTrue(store.sessions[yesterday]!!.settled)
    }

    @Test
    fun `跨多日延后结算时未完成词提前到结算当天`() = runBlocking {
        val sessionDay = 99L
        val exitDay = 102L
        val data = FakeDataProvider(
            progress = listOf(
                WordProgressSnapshot(
                    "apple",
                    lastAction = "KNOWN",
                    lastActionEpochDay = sessionDay,
                    remainingToday = 1,
                ),
            ),
        )
        val store = InMemorySessionStore()
        store.saveSession(
            SessionSnapshot(
                dateEpochDay = sessionDay,
                goalWords = listOf("apple"),
                sourceDictionaryId = "d1",
            ),
        )

        manager(data, store).settleIfNeeded(exitDay)

        assertEquals(1, data.pulledForward.size)
        assertEquals(setOf("apple"), data.pulledForward[0].first.toSet())
        assertEquals(exitDay, data.pulledForward[0].second)
        assertTrue(store.sessions[sessionDay]!!.settled)
    }

    @Test
    fun `没有未结算会话时结算不做任何事`() = runBlocking {
        val data = FakeDataProvider()
        val store = InMemorySessionStore()
        manager(data, store).settleIfNeeded(100)
        assertTrue(data.pulledForward.isEmpty())
        assertTrue(store.sessions.isEmpty())
    }

    // ------------------------------------------------------------ 目标判定

    @Test
    fun `刷新完成状态并落库 a`() = runBlocking {
        val data = FakeDataProvider(
            progress = listOf(
                WordProgressSnapshot("apple", lastAction = "KNOWN", lastActionEpochDay = 100),
                WordProgressSnapshot("banana", lastAction = "KNOWN", lastActionEpochDay = 100, remainingToday = 1),
            ),
        )
        val store = InMemorySessionStore()
        store.saveSession(SessionSnapshot(dateEpochDay = 100, goalWords = listOf("apple", "banana", "cherry")))
        val manager = manager(data, store)

        val refreshed = manager.refreshCompletion(store.sessions[100]!!, 100)
        assertEquals(1, refreshed.completedCount)
        assertEquals(1, store.sessions[100]!!.completedCount)
        assertFalse(manager.isGoalCompleted(refreshed, 100))

        // 标记庆祝后仅一次
        val celebrated = manager.markCelebrated(refreshed.dateEpochDay)
        assertTrue(celebrated!!.completionCelebrated)
        assertTrue(store.sessions[100]!!.completionCelebrated)
    }

    @Test
    fun `刷新完成状态同时返回目标是否完成`() = runBlocking {
        val data = FakeDataProvider(
            progress = listOf(
                WordProgressSnapshot("apple", lastAction = "KNOWN", lastActionEpochDay = 100),
                WordProgressSnapshot("banana", lastAction = "KNOWN", lastActionEpochDay = 100),
            ),
        )
        val store = InMemorySessionStore()
        store.saveSession(SessionSnapshot(dateEpochDay = 100, goalWords = listOf("apple", "banana")))
        val manager = manager(data, store)

        val (snapshot, completed) = manager.refreshCompletionState(store.sessions[100]!!, 100)
        assertEquals(2, snapshot.completedCount)
        assertEquals(2, store.sessions[100]!!.completedCount)
        assertTrue(completed)
    }

    @Test
    fun `标记庆祝只改标记不覆盖卡片进度`() = runBlocking {
        val store = InMemorySessionStore()
        store.saveSession(
            SessionSnapshot(
                dateEpochDay = 100,
                plannedTotal = 3,
                cardDone = 3,
                cardTotal = 3,
            ),
        )
        val manager = manager(FakeDataProvider(), store)

        manager.markCelebrated(100)

        assertEquals(3, store.sessions[100]!!.cardDone)
        assertEquals(3, store.sessions[100]!!.cardTotal)
        assertTrue(store.sessions[100]!!.completionCelebrated)
    }

    // ------------------------------------------------------------ 新学数量即时调整

    @Test
    fun `调整新学数量增补未学新词或移除未开始的新词`() = runBlocking {
        val data = FakeDataProvider(
            dictionaryWords = mapOf("d1" to listOf("a", "b", "c", "d", "e", "f")),
            progress = listOf(
                WordProgressSnapshot("a", lastAction = "KNOWN", lastActionEpochDay = 100),
                WordProgressSnapshot("b", lastAction = "KNOWN", lastActionEpochDay = 100),
            ),
        )
        val store = InMemorySessionStore()
        store.saveSession(
            SessionSnapshot(
                dateEpochDay = 100,
                newTarget = 3,
                goalWords = listOf("a", "b", "c"),
                plannedTotal = 3,
                sourceDictionaryId = "d1",
            ),
        )
        val manager = manager(data, store)

        // 调大：补入 2 个未学新词。
        val up = manager.adjustTodayNewTarget(
            store.sessions[100]!!, 5, filter, StudyOrder.DICTIONARY_ORDER, random,
        )
        assertEquals(listOf("d", "e"), up!!.added)
        assertEquals(listOf("a", "b", "c", "d", "e"), store.sessions[100]!!.goalWords)
        assertEquals(5, store.sessions[100]!!.newTarget)
        assertEquals(5, store.sessions[100]!!.plannedTotal)

        // 调小：从队尾移除 2 个尚未开始的新词，已学过的 a/b 不动。
        val down = manager.adjustTodayNewTarget(
            store.sessions[100]!!, 3, filter, StudyOrder.DICTIONARY_ORDER, random,
        )
        assertEquals(listOf("e", "d"), down!!.removed)
        assertEquals(listOf("a", "b", "c"), store.sessions[100]!!.goalWords)
        assertEquals(3, store.sessions[100]!!.newTarget)
    }

    @Test
    fun `目标完成后调整新学数量只同步设置`() = runBlocking {
        val data = FakeDataProvider(
            dictionaryWords = mapOf("d1" to listOf("a", "b", "c")),
            progress = listOf(
                WordProgressSnapshot("a", lastAction = "KNOWN", lastActionEpochDay = 100),
            ),
        )
        val store = InMemorySessionStore()
        store.saveSession(
            SessionSnapshot(
                dateEpochDay = 100,
                newTarget = 1,
                goalWords = listOf("a"),
                plannedTotal = 1,
                sourceDictionaryId = "d1",
            ),
        )
        val manager = manager(data, store)

        val adjustment = manager.adjustTodayNewTarget(
            store.sessions[100]!!, 3, filter, StudyOrder.DICTIONARY_ORDER, random,
        )

        assertEquals(listOf("a"), store.sessions[100]!!.goalWords)
        assertEquals(3, store.sessions[100]!!.newTarget)
        assertTrue(adjustment!!.added.isEmpty())
    }

    // ------------------------------------------------------------ 补充学习

    @Test
    fun `再学一些生成批次并累计补充数量可反复`() = runBlocking {
        val data = FakeDataProvider(
            dictionaryWords = mapOf("d1" to listOf("a", "b", "c", "d", "e")),
        )
        val store = InMemorySessionStore()
        val session = SessionSnapshot(
            dateEpochDay = 100,
            goalWords = listOf("a", "b"),
            sourceDictionaryId = "d1",
        )
        store.saveSession(session)
        val manager = manager(data, store)

        val (afterFirst, firstBatch) = manager.startExtraStudy(session, "d1", 2, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(listOf("c", "d"), firstBatch)
        assertEquals(2, afterFirst.extraCount)

        // 未产生任何学习操作时再次点击：批次词仍无全局学习记录，
        // 按“从未学过”规则重新提供（真实使用中由第 6 层操作写入进度后才会轮空）
        val (afterRepeat, repeatBatch) =
            manager.startExtraStudy(afterFirst, "d1", 2, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(listOf("c", "d"), repeatBatch)
        assertEquals(4, afterRepeat.extraCount)

        // 模拟第 6 层操作：c、d 产生学习进度后，下一批只剩 e
        data.progress = listOf(
            WordProgressSnapshot("c", lastAction = "KNOWN", lastActionEpochDay = 100),
            WordProgressSnapshot("d", lastAction = "KNOWN", lastActionEpochDay = 100),
        )
        val (afterSecond, secondBatch) =
            manager.startExtraStudy(afterRepeat, "d1", 2, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(listOf("e"), secondBatch)
        assertEquals(5, afterSecond.extraCount)
        assertEquals(5, store.sessions[100]!!.extraCount)
    }

    @Test
    fun `补充学习操作数按当日操作的不同单词统计`() = runBlocking {
        val data = FakeDataProvider(
            progress = listOf(
                WordProgressSnapshot("c", lastAction = "KNOWN", lastActionEpochDay = 100),
                WordProgressSnapshot("d", lastAction = "KNOWN", lastActionEpochDay = 99), // 昨日操作，不计
            ),
        )
        val manager = manager(data, InMemorySessionStore())
        assertEquals(1, manager.countExtraOperated(listOf("c", "d", "e"), 100))
    }

    // ------------------------------------------------------------ x/y 统计

    @Test
    fun `词典统计只针对当前学习词典且各词典互不影响`() = runBlocking {
        val data = FakeDataProvider(
            dictionaries = listOf(DictionaryRef("d1", "词典一"), DictionaryRef("d2", "词典二")),
            dictionaryWords = mapOf(
                "d1" to listOf("apple", "banana"),
                "d2" to listOf("cat", "dog42"),
            ),
            progress = listOf(
                WordProgressSnapshot("apple", familiarity = 20, everMarkedVeryFamiliar = true),
            ),
        )
        val manager = manager(data, InMemorySessionStore())

        val stats = manager.studyStats("d1", filter)
        assertEquals(2, stats.totalWords)
        // 熟悉度不参与筛选，apple 仍计入剩余。
        assertEquals(2, stats.remainingWords)
        assertEquals(1, stats.everVeryFamiliarCount)

        // 另一本词典单独查询：只看自己的单词，不受 d1 的筛选影响。
        val second = manager.studyStats("d2", filter)
        assertEquals(2, second.totalWords)
        // dog42 含数字被剔除
        assertEquals(1, second.remainingWords)
    }
}
