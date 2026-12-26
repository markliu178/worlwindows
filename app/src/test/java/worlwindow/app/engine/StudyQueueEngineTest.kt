package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 学习队列生成测试（需求 六.1–6.3、6.7、五.2）。 */
class StudyQueueEngineTest {

    private val engine = StudyQueueEngine()
    private val filter = SmartFilter() // 默认不剔除数字、不限长度、熟悉度 0–13
    private val random = Random(42)

    private fun words(vararg list: String) = list.toList()

    private fun progressOf(vararg pairs: Pair<String, WordProgressSnapshot>) = pairs.toMap()

    @Test
    fun `新学只取当前词典中全局从未学过的词`() {
        val dict = words("apple", "banana", "cherry")
        val progress = progressOf(
            "banana" to WordProgressSnapshot("banana", lastAction = "KNOWN"),
        )
        val plan = engine.buildDayPlan(dict, progress, emptySet(), 2, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(listOf("apple", "cherry"), plan.newWords)
    }

    @Test
    fun `新学不足目标时学习剩余不跨词典补足`() {
        val dict = words("apple", "banana")
        val plan = engine.buildDayPlan(dict, emptyMap(), emptySet(), 5, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(2, plan.newWords.size)
        assertEquals(listOf("apple", "banana"), plan.newWords)
        // b = 每日新学目标 + 当天到期复习总数（目标不足仍按目标计入）
        assertEquals(5, plan.plannedTotal)
    }

    @Test
    fun `当天到期复习词全部进入复习队列且仅限当前词典`() {
        val dict = words("apple", "banana", "cherry")
        val progress = progressOf(
            "apple" to WordProgressSnapshot("apple", nextReviewEpochDay = 100),
            "cherry" to WordProgressSnapshot("cherry", nextReviewEpochDay = 98),
            // 来自其他词典的到期词，不进入当前词典队列
            "zebra" to WordProgressSnapshot("zebra", nextReviewEpochDay = 100),
        )
        val plan = engine.buildDayPlan(dict, progress, setOf("apple", "cherry", "zebra"), 3, filter, StudyOrder.RANDOM, random)
        assertEquals(setOf("apple", "cherry"), plan.reviewWords.toSet())
        // 复习在前、新学在后
        assertEquals(plan.reviewWords + plan.newWords, plan.goalWords)
        // b = 新学目标 + 到期复习总数
        assertEquals(3 + 2, plan.plannedTotal)
    }

    @Test
    fun `复习队列按到期日期升序使未完成卡优先`() {
        val dict = words("a", "b", "c", "d")
        val progress = progressOf(
            "a" to WordProgressSnapshot("a", nextReviewEpochDay = 100),
            "b" to WordProgressSnapshot("b", nextReviewEpochDay = 97), // 昨日未完成，最早到期
            "c" to WordProgressSnapshot("c", nextReviewEpochDay = 99),
            "d" to WordProgressSnapshot("d", nextReviewEpochDay = 98),
        )
        val plan = engine.buildDayPlan(dict, progress, setOf("a", "b", "c", "d"), 0, filter, StudyOrder.RANDOM, random)
        assertEquals(listOf("b", "d", "c", "a"), plan.reviewWords)
    }

    @Test
    fun `智能筛选应用于新学词与复习词`() {
        val dict = words("ab1", "apple", "banana")
        val progress = progressOf(
            "ab1" to WordProgressSnapshot("ab1", nextReviewEpochDay = 90),
        )
        // 默认筛选器数字上限为 0：含数字的词被剔除；复习词也受结构筛选约束。
        val plan = engine.buildDayPlan(dict, progress, setOf("ab1"), 5, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(emptyList<String>(), plan.reviewWords)
        // 新学剔除含数字词
        assertEquals(listOf("apple", "banana"), plan.newWords)
    }

    @Test
    fun `熟悉度区间作为入队前置条件影响目标补充与统计`() {
        val dict = words("apple", "banana", "cherry")
        val narrow = filter.copy(familiarityMin = 0, familiarityMax = 5)
        val progress = progressOf(
            "apple" to WordProgressSnapshot("apple", familiarity = 8, nextReviewEpochDay = 90),
            "banana" to WordProgressSnapshot("banana", familiarity = 3, nextReviewEpochDay = 90),
        )
        val plan = engine.buildDayPlan(
            dict, progress, setOf("apple", "banana"), 5, narrow,
            StudyOrder.DICTIONARY_ORDER, random,
        )
        assertEquals(listOf("banana"), plan.reviewWords)
        assertEquals(listOf("cherry"), plan.newWords)
        assertEquals(
            emptyList<String>(),
            engine.buildExtraQueue(dict, progress, plan.goalWords, 5, narrow, StudyOrder.DICTIONARY_ORDER, random),
        )
        val stats = engine.evaluateStats(dict, progress, narrow)
        assertEquals(2, stats.remainingWords)
        assertEquals(1, stats.filteredUnlearnedWords)

        // 未学词按熟悉度 0 处理，下限高于 0 时不会进入学习队列。
        val highMin = filter.copy(familiarityMin = 2, familiarityMax = 19)
        val newPlan = engine.buildDayPlan(dict, emptyMap(), emptySet(), 5, highMin, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(emptyList<String>(), newPlan.newWords)
    }

    @Test
    fun `学习顺序随机与词典原顺序`() {
        // 纯字母单词：默认筛选器数字上限为 0。
        val dict = (0 until 20).map { "word${'a' + it}" }
        val dictionaryOrderPlan = engine.buildDayPlan(dict, emptyMap(), emptySet(), 5, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(dict.take(5), dictionaryOrderPlan.newWords)

        val randomPlan = engine.buildDayPlan(dict, emptyMap(), emptySet(), 5, filter, StudyOrder.RANDOM, Random(7))
        assertEquals(5, randomPlan.newWords.size)
        assertEquals(5, randomPlan.newWords.toSet().size)
        assertTrue(randomPlan.newWords.all { it in dict })
    }

    @Test
    fun `补充学习批次排除目标队列与已学词`() {
        val dict = words("a", "b", "c", "d", "e", "f")
        val progress = progressOf(
            "a" to WordProgressSnapshot("a", lastAction = "KNOWN"),
        )
        val goal = listOf("b", "c")
        val batch = engine.buildExtraQueue(dict, progress, goal, 2, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(listOf("d", "e"), batch)
        // 数量不足则返回剩余
        val rest = engine.buildExtraQueue(dict, progress, listOf("b", "c", "d", "e"), 5, filter, StudyOrder.DICTIONARY_ORDER, random)
        assertEquals(listOf("f"), rest)
    }

    @Test
    fun `复习日期升序后同到期日按熟悉度与错误数排序`() {
        val dict = words("a", "b", "c")
        val progress = progressOf(
            "a" to WordProgressSnapshot("a", nextReviewEpochDay = 100, familiarity = 8),
            "b" to WordProgressSnapshot("b", nextReviewEpochDay = 100, familiarity = 2),
            "c" to WordProgressSnapshot("c", nextReviewEpochDay = 100, familiarity = 2, errorCount = 5),
        )
        val plan = engine.buildDayPlan(dict, progress, setOf("a", "b", "c"), 0, filter, StudyOrder.RANDOM, Random(1))
        // 熟悉度低优先；熟悉度相同则错误数多优先。
        assertEquals(listOf("c", "b", "a"), plan.reviewWords)
    }

    @Test
    fun `每日复习上限只截取前 N 个到期词`() {
        val dict = words("a", "b", "c", "d")
        val progress = progressOf(
            "a" to WordProgressSnapshot("a", nextReviewEpochDay = 97),
            "b" to WordProgressSnapshot("b", nextReviewEpochDay = 98),
            "c" to WordProgressSnapshot("c", nextReviewEpochDay = 99),
            "d" to WordProgressSnapshot("d", nextReviewEpochDay = 100),
        )
        val plan = engine.buildDayPlan(
            dict, progress, setOf("a", "b", "c", "d"), 0, filter,
            StudyOrder.RANDOM, Random(1), reviewLimit = 2,
        )
        assertEquals(listOf("a", "b"), plan.reviewWords)
        assertEquals(2, plan.plannedTotal)
    }

    @Test
    fun `交错模式按比例混合新词与复习`() {
        val dict = words("a", "b", "c", "d", "ra", "rb", "rc", "rd")
        val progress = progressOf(
            "ra" to WordProgressSnapshot("ra", nextReviewEpochDay = 100),
            "rb" to WordProgressSnapshot("rb", nextReviewEpochDay = 100),
            "rc" to WordProgressSnapshot("rc", nextReviewEpochDay = 100),
            "rd" to WordProgressSnapshot("rd", nextReviewEpochDay = 100),
        )
        val plan = engine.buildDayPlan(
            dict, progress, setOf("ra", "rb", "rc", "rd"), 2, filter,
            StudyOrder.DICTIONARY_ORDER, Random(1),
            mixOrder = StudyMixOrder.MIXED,
        )
        assertEquals(6, plan.goalWords.size)
        assertEquals(plan.reviewWords.toSet() + plan.newWords.toSet(), plan.goalWords.toSet())
        // 交错：不是“全部复习 + 全部新词”。
        assertTrue(plan.goalWords != plan.reviewWords + plan.newWords)
    }

    @Test
    fun `先新词模式把新词放在前面`() {
        val dict = words("a", "b")
        val progress = progressOf("a" to WordProgressSnapshot("a", nextReviewEpochDay = 100))
        val plan = engine.buildDayPlan(
            dict, progress, setOf("a"), 1, filter,
            StudyOrder.DICTIONARY_ORDER, Random(1),
            mixOrder = StudyMixOrder.NEW_FIRST,
        )
        assertEquals(listOf("b", "a"), plan.goalWords)
    }

    @Test
    fun `词典统计计算 x 与 y`() {
        val dict = words("apple", "banana", "cherry", "date")
        val progress = progressOf(
            "apple" to WordProgressSnapshot("apple", familiarity = 20, everMarkedVeryFamiliar = true),
            "banana" to WordProgressSnapshot("banana", familiarity = 5),
            "cherry" to WordProgressSnapshot("cherry", familiarity = 20),
        )
        val stats = engine.evaluateStats(dict, progress, filter)
        assertEquals(4, stats.totalWords)
        // 熟悉度上限默认 19：apple/cherry（20）被筛除，剩余 banana/date 2 个。
        assertEquals(2, stats.remainingWords)
        assertEquals(1, stats.everVeryFamiliarCount)
        // 新口径：apple/banana/cherry 学过；apple/cherry 已掌握（熟悉度 >13）。
        assertEquals(3, stats.learnedWords)
        assertEquals(2, stats.masteredWords)
        // 通过筛选的 banana/date 中，从未学过的只有 date。
        assertEquals(1, stats.filteredUnlearnedWords)
    }

    @Test
    fun `y 随熟悉度变化而 x 不减少`() {
        val dict = words("apple", "banana")
        val before = progressOf(
            "apple" to WordProgressSnapshot("apple", familiarity = 5, everMarkedVeryFamiliar = true),
        )
        val after = progressOf(
            "apple" to WordProgressSnapshot("apple", familiarity = 20, everMarkedVeryFamiliar = true),
        )
        assertEquals(2, engine.evaluateStats(dict, before, filter).remainingWords)
        assertEquals(1, engine.evaluateStats(dict, after, filter).remainingWords)
        // x 不受熟悉度变化影响
        assertEquals(1, engine.evaluateStats(dict, after, filter).everVeryFamiliarCount)
    }
}
