package worlwindow.app.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 学习会话控制器测试（需求 七、十六.12–13）。 */
private const val TODAY = 100L

class StudySessionControllerTest {



    // ------------------------------------------------------------ 测试替身

    private class InMemoryProgressStore : WordProgressStore {
        val data = linkedMapOf<String, WordProgressSnapshot>()

        override suspend fun findProgress(wordKey: String): WordProgressSnapshot? = data[wordKey]

        override suspend fun progressFor(wordKeys: Collection<String>): List<WordProgressSnapshot> =
            wordKeys.distinct().mapNotNull { data[it] }

        override suspend fun saveProgress(snapshot: WordProgressSnapshot) {
            data[snapshot.wordKey] = snapshot
        }

        override suspend fun restoreProgress(wordKey: String, snapshot: WordProgressSnapshot?) {
            if (snapshot == null) data.remove(wordKey) else data[wordKey] = snapshot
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

    private class RecordingOperationLog : StudyOperationLog {
        val entries = mutableListOf<StudyOperationEntry>()

        override suspend fun appendOperation(entry: StudyOperationEntry) {
            entries.add(entry)
        }

        override suspend fun markLastOperationUndone(epochDay: Long, wordKey: String) {
            val index = entries.indexOfLast {
                it.epochDay == epochDay && it.wordKey == wordKey && !it.undone
            }
            if (index >= 0) entries[index] = entries[index].copy(undone = true)
        }
    }

    private class Fixture(
        goalWords: List<String>,
        val mode: StudyMode = StudyMode.GOAL,
    ) {
        val progress = InMemoryProgressStore()
        val sessions = InMemorySessionStore()
        val operations = RecordingOperationLog()
        // 固定种子：重现卡随机插入位置在测试中可复现。
        val controller = StudySessionController(progress, sessions, operations, random = Random(7))
        val session = SessionSnapshot(
            dateEpochDay = TODAY,
            newTarget = goalWords.size,
            goalWords = goalWords,
            plannedTotal = goalWords.size,
            sourceDictionaryId = "d1",
        )

        suspend fun start(): StudySessionState =
            controller.start(session, mode, session.goalWords)

        /** 追加不参与目标计数的填充词，为重现卡提供插入空间。 */
        suspend fun startWithPadding(padding: Int): StudySessionState {
            val paddedWords = session.goalWords + (1..padding).map { "pad$it" }
            val paddedSession = session.copy(
                newTarget = session.goalWords.size,
                plannedTotal = paddedWords.size,
            )
            return controller.start(paddedSession, mode, paddedWords)
        }

        /** 从当前位置起操作下一个指定单词的卡（跳过填充词）。 */
        suspend fun performNext(
            word: String,
            action: StudyAction,
            nowMillis: Long,
        ): StudySessionState {
            val index = controller.state.cards.indices.first {
                it >= controller.state.currentIndex && controller.state.cards[it].wordKey == word
            }
            controller.moveTo(index)
            return controller.perform(action, nowMillis)
        }
    }

    private fun fixture(vararg words: String, mode: StudyMode = StudyMode.GOAL) =
        Fixture(words.toList(), mode)

    // ------------------------------------------------------------ 听写练习

    @Test
    fun `听写认识不改进度但撤回不删已有进度`() = runBlocking {
        val f = fixture("apple", "banana")
        f.progress.data["apple"] = WordProgressSnapshot("apple", familiarity = 8)
        f.controller.start(
            session = f.session,
            mode = StudyMode.CONTENT_REVIEW,
            queueWords = listOf("apple", "banana"),
            allowReappearance = false,
            rateOnce = false,
            dictationMode = true,
        )
        f.controller.perform(StudyAction.KNOWN, nowMillis = 1000)
        assertEquals(8, f.progress.data["apple"]!!.familiarity)
        assertEquals(1, f.controller.state.currentIndex)
        assertEquals(0, f.operations.entries.size)
        // 撤回只回退卡片位置，不删除原有进度
        f.controller.undoLast()
        assertEquals(8, f.progress.data["apple"]!!.familiarity)
        assertEquals(0, f.controller.state.currentIndex)
    }

    @Test
    fun `听写选择不认识走正常不认识处理路径`() = runBlocking {
        val f = fixture("apple", "banana")
        f.progress.data["apple"] = WordProgressSnapshot("apple", familiarity = 8)
        f.controller.start(
            session = f.session,
            mode = StudyMode.CONTENT_REVIEW,
            queueWords = listOf("apple", "banana"),
            allowReappearance = false,
            rateOnce = false,
            dictationMode = true,
        )
        f.controller.perform(StudyAction.UNKNOWN, nowMillis = 1000)
        val saved = f.progress.data["apple"]
        assertNotNull(saved)
        assertEquals(-3, saved!!.familiarity)
        assertEquals(TODAY + 1, saved.nextReviewEpochDay)
        assertEquals(1, f.operations.entries.size)
        assertEquals(listOf("apple", "banana"), f.controller.state.cards.map { it.wordKey })
    }

    // ------------------------------------------------------------ 首次认识与重现队列

    @Test
    fun `首次认识后追加两次当日重现并安排复习`() = runBlocking {
        val f = fixture("apple")
        f.startWithPadding(10)
        val state = f.controller.perform(StudyAction.KNOWN, nowMillis = 1000)

        val saved = f.progress.data["apple"]
        assertNotNull(saved)
        assertEquals(1, saved!!.familiarity)
        assertEquals(2, saved.remainingToday)
        assertEquals(TODAY + 2, saved.nextReviewEpochDay)
        assertEquals("KNOWN", saved.lastAction)
        assertEquals(TODAY, saved.lastActionEpochDay)
        assertEquals(1000L, saved.updatedAt)
        // 分散插入 2 张重现卡，首次学习卡顺序不变
        val indices = state.cards.indices.filter { state.cards[it].wordKey == "apple" }
        assertEquals(listOf(0), indices.take(1))
        assertEquals(3, indices.size)
        assertTrue(indices.drop(1).all { state.cards[it].reappearance })
        assertEquals(1, state.currentIndex)
        assertTrue(state.canUndo)
        // 重现已排但尚未完成，a 仍为 0
        assertEquals(0, state.completedCount)
        assertFalse(state.goalCompleted)
        assertEquals(1, f.operations.entries.size)
        assertFalse(f.operations.entries[0].reappearance)
        // 卡片口径进度同步到每日会话：已完成 1 张，队列共 13 张。
        assertEquals(1, f.sessions.sessions[TODAY]!!.cardDone)
        assertEquals(13, f.sessions.sessions[TODAY]!!.cardTotal)
    }

    @Test
    fun `重现卡按复习曲线分散插入且不与同词卡相邻`() = runBlocking {
        val words = (1..30).map { "w$it" }
        val f = fixture(*words.toTypedArray())
        f.start()
        val state = f.controller.perform(StudyAction.KNOWN, 1000)
        val cards = state.cards
        val indices = cards.indices.filter { cards[it].wordKey == "w1" }

        // 首次卡 + 两张重现卡。
        assertEquals(0, indices.first())
        assertTrue("重现卡不足: $indices", indices.size >= 3)
        indices.zipWithNext().forEach { (first, second) ->
            assertTrue("同词卡相邻: $indices", second - first >= 3)
        }
        // 不是全部堆在队尾。
        assertTrue(indices.drop(1).any { it < cards.size - 2 })
        // 其它单词顺序不变。
        assertEquals(words, cards.filterNot { it.reappearance }.map { it.wordKey })
    }

    @Test
    fun `重现卡与其它重现卡尽量错开不连续扎堆`() = runBlocking {
        val words = (1..16).map { "w$it" }
        val f = fixture(*words.toTypedArray())
        f.start()
        // 依次学习前 5 个新词（跳过重现卡），每个新词各追加 2 张重现卡。
        repeat(5) {
            val nextFirst = f.controller.state.cards.indexOfFirst { !it.reappearance }
            assertTrue(nextFirst >= 0)
            f.controller.moveTo(nextFirst)
            f.controller.perform(StudyAction.KNOWN, 1000L)
        }
        val cards = f.controller.state.cards
        var run = 0
        var maxRun = 0
        for (card in cards) {
            if (card.reappearance) {
                run++
                maxRun = maxOf(maxRun, run)
            } else {
                run = 0
            }
        }
        assertTrue("连续重现卡过多: $maxRun", maxRun <= 2)
        // 首次学习卡相对顺序不变（已学过的首次卡仍留在队列前半段）。
        assertEquals(words, cards.filterNot { it.reappearance }.map { it.wordKey })
        // 同词间隔仍满足下限。
        for (word in words.take(5)) {
            val indices = cards.indices.filter { cards[it].wordKey == word }
            indices.zipWithNext().forEach { (first, second) ->
                assertTrue("同词卡相邻: $indices", second - first >= 3)
            }
        }
    }

    @Test
    fun `重现卡认识不追加重现且清空后目标完成`() = runBlocking {
        val f = fixture("apple")
        f.startWithPadding(10)
        f.controller.perform(StudyAction.KNOWN, 1000)
        // 第 1 次重现
        val second = f.performNext("apple", StudyAction.KNOWN, 2000)
        assertEquals(1, f.progress.data["apple"]!!.familiarity)
        assertEquals(1, f.progress.data["apple"]!!.remainingToday)
        assertEquals(1, second.cards.drop(second.currentIndex).count { it.wordKey == "apple" })
        assertTrue(f.operations.entries[1].reappearance)
        assertEquals(0, second.completedCount)

        // 第 2 次重现：清空，目标完成
        val third = f.performNext("apple", StudyAction.KNOWN, 3000)
        assertEquals(0, f.progress.data["apple"]!!.remainingToday)
        assertEquals(1, third.completedCount)
        assertTrue(third.goalCompleted)
        assertTrue(third.goalJustCompleted)
        // 复习计划按当天最后一次操作后的熟悉度安排
        assertEquals(TODAY + 2, f.progress.data["apple"]!!.nextReviewEpochDay)
        assertEquals(1, f.sessions.sessions[TODAY]!!.completedCount)
        // 目标已完成后再次操作不再重复“刚完成”
        val again = f.controller.perform(StudyAction.KNOWN, 4000)
        assertFalse(again.goalJustCompleted)
    }

    @Test
    fun `首次不认识重现3次且目标不完成`() = runBlocking {
        val f = fixture("apple")
        f.startWithPadding(10)
        val state = f.controller.perform(StudyAction.UNKNOWN, 1000)
        val saved = f.progress.data["apple"]!!
        assertEquals(-3, saved.familiarity)
        assertEquals(3, saved.remainingToday)
        assertEquals(TODAY + 1, saved.nextReviewEpochDay)
        assertEquals(3, state.cards.drop(state.currentIndex).count { it.wordKey == "apple" })
        assertEquals(14, state.cards.size)
        assertFalse(state.goalCompleted)
        assertEquals(0, state.completedCount)
    }

    @Test
    fun `重现卡不认识剩余重现加3`() = runBlocking {
        val f = fixture("apple")
        f.startWithPadding(10)
        f.controller.perform(StudyAction.KNOWN, 1000)
        val state = f.performNext("apple", StudyAction.UNKNOWN, 2000)
        val saved = f.progress.data["apple"]!!
        assertEquals(-3, saved.familiarity)
        assertEquals(4, saved.remainingToday)
        assertEquals(TODAY + 1, saved.nextReviewEpochDay)
        // 待重现 4 张
        assertEquals(4, state.cards.drop(state.currentIndex).count { it.wordKey == "apple" })
        assertFalse(state.goalCompleted)
    }

    @Test
    fun `很熟悉取消当日剩余重现并立即完成`() = runBlocking {
        val f = fixture("apple")
        f.startWithPadding(10)
        f.controller.perform(StudyAction.KNOWN, 1000)
        val state = f.performNext("apple", StudyAction.VERY_FAMILIAR, 2000)
        val saved = f.progress.data["apple"]!!
        assertEquals(16, saved.familiarity)
        assertEquals(0, saved.remainingToday)
        assertTrue(saved.everMarkedVeryFamiliar)
        assertEquals(TODAY + 30, saved.nextReviewEpochDay)
        assertFalse(state.cards.drop(state.currentIndex).any { it.wordKey == "apple" })
        assertTrue(state.goalCompleted)
        assertTrue(state.goalJustCompleted)
        assertEquals(1, state.completedCount)
    }

    @Test
    fun `换卡回调在落库之前触发`() = runBlocking {
        val f = fixture("apple")
        f.start()
        var stateAtCallback: StudySessionState? = null
        var progressSavedAtCallback: Boolean? = null
        f.controller.perform(StudyAction.KNOWN, 1000) { state ->
            stateAtCallback = state
            progressSavedAtCallback = f.progress.data.containsKey("apple")
        }
        // 回调时内存状态已推进到下一张，但数据库尚未写入：界面不必等落库。
        assertEquals(1, stateAtCallback?.currentIndex)
        assertEquals(false, progressSavedAtCallback)
        assertNotNull(f.progress.data["apple"])
    }

    @Test
    fun `快速学习等同右滑认识`() = runBlocking {
        val f = fixture("apple")
        f.startWithPadding(10)
        f.controller.performQuickLearn(1000)
        val saved = f.progress.data["apple"]!!
        assertEquals(1, saved.familiarity)
        assertEquals(2, saved.remainingToday)
        assertEquals("QUICK_LEARN", saved.lastAction)
    }

    @Test
    fun `异日复习后熟悉度大于5时不生成当日重现卡`() = runBlocking {
        val f = fixture("apple")
        f.progress.data["apple"] = WordProgressSnapshot(
            wordKey = "apple",
            displayWord = "Apple",
            familiarity = 16,
            lastAction = "KNOWN",
            lastActionEpochDay = 99,
        )
        f.start()
        f.controller.perform(StudyAction.KNOWN, 1000)
        assertEquals(17, f.progress.data["apple"]!!.familiarity)
        // 计划 m：异日复习首卡按操作后熟悉度分档，>5 不再生成当日重现卡。
        assertEquals(0, f.progress.data["apple"]!!.remainingToday)
        assertEquals(1, f.controller.state.cards.size)
        // 展示文本沿用已有记录
        assertEquals("Apple", f.progress.data["apple"]!!.displayWord)
    }

    @Test
    fun `操作后持久化 SM-2 长期记忆参数`() = runBlocking {
        val f = fixture("apple")
        f.start()
        f.controller.perform(StudyAction.UNKNOWN, 1000)
        val saved = f.progress.data["apple"]!!
        assertEquals(1.96, saved.efactor, 1e-9)
        assertEquals(1, saved.intervalDays)
        assertEquals(1, saved.errorCount)
        assertEquals(1, saved.reviewCount)
        assertEquals("UNKNOWN", saved.lastRating)
        assertEquals(1000L, saved.lastReviewedAt)
    }

    @Test
    fun `重现卡操作不重复增长长期间隔`() = runBlocking {
        val f = fixture("apple")
        f.start()
        f.controller.perform(StudyAction.KNOWN, 1000)
        val afterFirst = f.progress.data["apple"]!!
        f.controller.perform(StudyAction.KNOWN, 2000)
        val afterSecond = f.progress.data["apple"]!!
        // 同一天的重现卡认识：间隔与 EF 不变。
        assertEquals(afterFirst.intervalDays, afterSecond.intervalDays)
        assertEquals(afterFirst.efactor, afterSecond.efactor, 1e-9)
    }

    // ------------------------------------------------------------ 撤回

    @Test
    fun `撤回回滚进度复习计划与当日重现并返回上一张`() = runBlocking {
        val f = fixture("apple")
        f.start()
        f.controller.perform(StudyAction.UNKNOWN, 1000)
        val state = f.controller.undoLast()

        assertNull(f.progress.data["apple"])
        assertEquals(1, state.cards.size)
        assertEquals(0, state.currentIndex)
        assertEquals("apple", state.currentCard!!.wordKey)
        assertFalse(state.canUndo)
        assertTrue(f.operations.entries[0].undone)
        // 撤回后卡片进度同步回滚。
        assertEquals(0, f.sessions.sessions[TODAY]!!.cardDone)
        assertEquals(1, f.sessions.sessions[TODAY]!!.cardTotal)
        // 撤回后重新学习
        f.controller.perform(StudyAction.KNOWN, 2000)
        assertEquals(1, f.progress.data["apple"]!!.familiarity)
        assertTrue(f.controller.state.canUndo)
    }

    @Test
    fun `撤回快速学习自动推进的卡`() = runBlocking {
        val f = fixture("apple")
        f.start()
        f.controller.performQuickLearn(1000)
        val state = f.controller.undoLast()
        assertNull(f.progress.data["apple"])
        assertEquals(0, state.currentIndex)
        assertFalse(state.canUndo)
    }

    @Test
    fun `最多撤回一个单词`() = runBlocking {
        val f = fixture("apple", "banana")
        f.start()
        f.controller.perform(StudyAction.KNOWN, 1000)
        f.controller.perform(StudyAction.KNOWN, 2000)
        val undone = f.controller.undoLast()
        // 撤回到 banana，apple 的操作保留
        assertEquals("banana", undone.currentCard!!.wordKey)
        assertEquals(1, f.progress.data["apple"]!!.familiarity)
        assertNull(f.progress.data["banana"])
        // 再次撤回无效
        val again = f.controller.undoLast()
        assertEquals(undone, again)
        assertNotNull(f.progress.data["apple"])
    }

    @Test
    fun `撤回后a与完成状态回滚`() = runBlocking {
        val f = fixture("apple")
        f.start()
        f.controller.perform(StudyAction.VERY_FAMILIAR, 1000)
        assertTrue(f.controller.state.goalCompleted)
        val state = f.controller.undoLast()
        assertFalse(state.goalCompleted)
        assertEquals(0, state.completedCount)
        assertEquals(0, f.sessions.sessions[TODAY]!!.completedCount)
    }

    // ------------------------------------------------------------ 目标计数与模式

    @Test
    fun `a只统计当日目标队列中已完成的不同单词`() = runBlocking {
        val f = fixture("apple", "banana")
        f.startWithPadding(20)
        // 目标词 apple / banana：各自首次认识后重现 2 次，填充词不影响 a 计数
        f.performNext("apple", StudyAction.KNOWN, 1000)
        val b = f.performNext("banana", StudyAction.KNOWN, 2000)
        assertEquals(0, b.completedCount)
        f.performNext("apple", StudyAction.KNOWN, 3000)
        val done = f.performNext("apple", StudyAction.KNOWN, 4000)
        assertEquals(1, done.completedCount)
        assertFalse(done.goalCompleted)
        assertEquals(22, done.plannedTotal)
        // banana 重现卡不认识：不算完成，a 不变
        val unknown = f.performNext("banana", StudyAction.UNKNOWN, 5000)
        assertEquals(1, unknown.completedCount)
        assertFalse(unknown.goalCompleted)
    }

    @Test
    fun `补充学习与今日内容复习不改变目标计数`() = runBlocking {
        val f = fixture("apple", mode = StudyMode.EXTRA)
        f.start()
        val state = f.controller.perform(StudyAction.VERY_FAMILIAR, 1000)
        assertEquals(0, state.completedCount)
        assertFalse(state.goalCompleted)
        assertFalse(state.goalJustCompleted)
        // 进度与复习计划仍更新（需求 六.10–11）
        assertEquals(15, f.progress.data["apple"]!!.familiarity)
        assertEquals(StudyMode.EXTRA, f.operations.entries[0].mode)
    }

    @Test
    fun `缓存恢复时重复出现的单词视为重现卡`() = runBlocking {
        val f = fixture("apple")
        val state = f.controller.start(
            session = f.session,
            mode = StudyMode.GOAL,
            queueWords = listOf("apple", "apple"),
            currentIndex = 1,
        )
        assertTrue(state.currentCard!!.reappearance)
        assertEquals(1, state.currentIndex)
        assertEquals(listOf("apple", "apple") to 1, f.controller.cacheState())
    }

    @Test
    fun `临时复习固定队列且每张卡只记第一次操作`() = runBlocking {
        val f = fixture("apple", "banana")
        val state = f.controller.start(
            session = f.session,
            mode = StudyMode.CONTENT_REVIEW,
            queueWords = listOf("apple", "banana"),
            allowReappearance = false,
            rateOnce = true,
        )
        assertEquals(2, state.cards.size)

        f.controller.perform(StudyAction.UNKNOWN, 1000)
        val familiarity = f.progress.data["apple"]!!.familiarity
        // 固定队列：不认识也不追加重现卡。
        assertEquals(2, f.controller.state.cards.size)

        f.controller.moveTo(0)
        assertEquals(0, f.controller.state.currentIndex)
        val again = f.controller.perform(StudyAction.KNOWN, 2000)
        // 同一张卡第二次操作只前进，不再更新熟悉度。
        assertEquals(familiarity, f.progress.data["apple"]!!.familiarity)
        assertEquals(1, again.currentIndex)
        assertEquals(2, again.cards.size)
    }

    @Test
    fun `当前卡操作后复习日期按最后一次操作熟悉度重排`() = runBlocking {
        val f = fixture("apple")
        f.startWithPadding(10)
        f.controller.perform(StudyAction.KNOWN, 1000)
        assertEquals(TODAY + 2, f.progress.data["apple"]!!.nextReviewEpochDay)
        f.performNext("apple", StudyAction.UNKNOWN, 2000)
        assertEquals(TODAY + 1, f.progress.data["apple"]!!.nextReviewEpochDay)
        f.performNext("apple", StudyAction.VERY_FAMILIAR, 3000)
        // -3 + 15 = 12 → 15 天后
        assertEquals(12, f.progress.data["apple"]!!.familiarity)
        assertEquals(TODAY + 15, f.progress.data["apple"]!!.nextReviewEpochDay)
        // 很熟悉后当日重现被移除，队列中不再有该词
        assertFalse(f.controller.state.cards.drop(f.controller.state.currentIndex)
            .any { it.wordKey == "apple" })
    }

    // ------------------------------------------------------------ 异日复习分档（计划 m）

    private fun crossDayFixture(word: String, familiarityBefore: Int): Fixture {
        val f = Fixture(listOf(word))
        f.progress.data[word] = WordProgressSnapshot(
            wordKey = word,
            familiarity = familiarityBefore,
            remainingToday = 0,
            lastActionEpochDay = TODAY,
            nextReviewEpochDay = TODAY + 1,
            efactor = ReviewScheduler.DEFAULT_EFACTOR,
            intervalDays = 2,
        )
        return f
    }

    private suspend fun Fixture.startOn(epochDay: Long, padding: Int = 0): StudySessionState {
        val daySession = session.copy(dateEpochDay = epochDay)
        val words = daySession.goalWords + (1..padding).map { "pad$it" }
        return controller.start(daySession, mode, words)
    }

    @Test
    fun `异日复习后熟悉度小于等于3时插入2张当日重现卡且SM2正常增长`() = runBlocking {
        val f = crossDayFixture("apple", familiarityBefore = 1)
        val state = f.startOn(TODAY + 1, padding = 10)
        assertFalse(state.currentCard!!.reappearance)
        val after = f.controller.perform(StudyAction.KNOWN, 1000)
        assertEquals(2, f.progress.data["apple"]!!.familiarity)
        assertEquals(2, f.progress.data["apple"]!!.remainingToday)
        assertEquals(2, after.cards.count { it.reappearance })
        assertEquals(3, after.cards.count { it.wordKey == "apple" })
        // 跨日复习首卡不属于当日重现卡，长期间隔照常按 SM-2 增长。
        assertTrue(f.progress.data["apple"]!!.intervalDays >= 5)
    }

    @Test
    fun `异日复习后熟悉度大于5时不插入当日重现卡`() = runBlocking {
        val f = crossDayFixture("apple", familiarityBefore = 5)
        f.startOn(TODAY + 1)
        val after = f.controller.perform(StudyAction.KNOWN, 1000)
        assertEquals(6, f.progress.data["apple"]!!.familiarity)
        assertEquals(0, f.progress.data["apple"]!!.remainingToday)
        assertEquals(0, after.cards.count { it.reappearance })
        assertEquals(1, after.cards.count { it.wordKey == "apple" })
        assertTrue(f.progress.data["apple"]!!.intervalDays >= 7)
    }

    @Test
    fun `异日复习点不认识后熟悉度为负3时插入2张当日重现卡`() = runBlocking {
        val f = crossDayFixture("apple", familiarityBefore = 8)
        f.startOn(TODAY + 1, padding = 10)
        val after = f.controller.perform(StudyAction.UNKNOWN, 1000)
        assertEquals(-3, f.progress.data["apple"]!!.familiarity)
        assertEquals(2, f.progress.data["apple"]!!.remainingToday)
        assertEquals(2, after.cards.count { it.reappearance })
        assertEquals(TODAY + 2, f.progress.data["apple"]!!.nextReviewEpochDay)
    }

    // ------------------------------------------------------------ 队尾重现卡

    @Test
    fun `队尾最后一张卡不硬塞重现并对齐进度`() = runBlocking {
        val f = fixture("apple")
        f.start()
        val state = f.controller.perform(StudyAction.KNOWN, 1000)

        // 队尾没有其它卡可垫，2 张重现卡不生成，进度里同步清零，目标判定不被挂起卡拖住
        assertEquals(0, f.progress.data["apple"]!!.remainingToday)
        assertEquals(1, state.cards.size)
        assertEquals(1, state.currentIndex)
        assertTrue(state.goalCompleted)
        // 撤回精确还原操作前的队列与进度
        val undone = f.controller.undoLast()
        assertEquals(1, undone.cards.size)
        assertEquals(0, undone.currentIndex)
        assertNull(f.progress.data["apple"])
    }

    @Test
    fun `队尾剩余不足时不产生连续同词卡`() = runBlocking {
        val f = fixture("apple", "banana", "cherry", "date", "elder")
        f.start()
        f.controller.moveTo(3) // date 之后只剩 elder 1 张
        val state = f.controller.perform(StudyAction.UNKNOWN, 1000)
        val tail = state.cards.drop(state.currentIndex)
        assertEquals(1, tail.count { it.wordKey == "date" })
        assertEquals(1, f.progress.data["date"]!!.remainingToday)
        for (i in 1 until tail.size) {
            assertTrue(tail[i - 1].wordKey != tail[i].wordKey)
        }
    }
}
