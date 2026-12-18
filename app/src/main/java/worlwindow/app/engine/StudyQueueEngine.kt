package worlwindow.app.engine

import kotlin.random.Random

/** 学习顺序（需求 五.4）：随机模式、词典原顺序。 */
enum class StudyOrder {
    RANDOM,
    DICTIONARY_ORDER,
}

/**
 * 智能筛选器（需求 五.5，多项 AND 叠加）。
 *
 * 长度上下限为 null 表示不限制；熟悉度区间默认 0–13。
 */
data class SmartFilter(
    val excludeArabicDigits: Boolean = false,
    val minLength: Int? = null,
    val maxLength: Int? = null,
    val familiarityMin: Int = 0,
    val familiarityMax: Int = 13,
    val excludedPrefixes: List<String> = emptyList(),
    /** 只保留纯英文单词（字母，可含词内空格/连字符/撇号；剔除数字、中文、符号等）。 */
    val pureEnglishOnly: Boolean = false,
    /** 以这些后缀结尾的单词剔除（大小写不敏感）。 */
    val excludedSuffixes: Set<String> = emptySet(),
)

/** 词典学习统计（需求 三.5、五.5）。 */
data class DictionaryStudyStats(
    /** 共 Y：词典单词总数（按单词去重）。 */
    val totalWords: Int,
    /** 剩余 X = y：应用当前智能筛选器后的单词总数，随熟悉度动态更新。 */
    val remainingWords: Int,
    /** x：词典内全局进度曾被标记“很熟悉”的不同单词数，只增不减。 */
    val everVeryFamiliarCount: Int,
)

/** 当日目标计划（需求 六.1–6.3）。 */
data class DayStudyPlan(
    /** 目标队列：复习在前（未完成卡优先）、新学在后。 */
    val goalWords: List<String>,
    val reviewWords: List<String>,
    val newWords: List<String>,
    /** 顶部 b = 每日新学目标 + 当天到期复习总数。 */
    val plannedTotal: Int,
)

/**
 * 学习队列生成（需求 六）。
 *
 * 纯函数实现：数据由调用方取得后传入，便于 JVM 单元测试（跨层契约 5.4）。
 */
class StudyQueueEngine {

    /**
     * 生成当日目标计划。
     *
     * - 复习队列：当天到期复习词全部进入（不做筛选），仅限当前词典；
     *   按到期日期升序排列，越早到期（昨日未完成卡）越优先（需求 六.7）。
     * - 新学队列：当前词典中全局从未有学习记录（无进度行）且通过智能筛选的词；
     *   不足目标则学习剩余，不跨词典补足（需求 五.2、六.1–6.2）。
     * - 学习顺序（随机/词典原顺序）作用于新学词（需求 五.4）。
     */
    fun buildDayPlan(
        dictionaryWordKeys: List<String>,
        progress: Map<String, WordProgressSnapshot>,
        dueWordKeys: Set<String>,
        newTarget: Int,
        filter: SmartFilter,
        order: StudyOrder,
        random: Random,
    ): DayStudyPlan {
        val review = dictionaryWordKeys
            .filter { it in dueWordKeys }
            .sortedWith(compareBy({ progress[it]?.nextReviewEpochDay ?: 0L }, { it }))
        val newCandidates = dictionaryWordKeys.filter {
            !progress.containsKey(it) && SmartFilterEvaluator.matches(it, null, filter)
        }
        val newWords = when (order) {
            StudyOrder.DICTIONARY_ORDER -> newCandidates.take(newTarget)
            StudyOrder.RANDOM -> newCandidates.shuffled(random).take(newTarget)
        }
        return DayStudyPlan(
            goalWords = review + newWords,
            reviewWords = review,
            newWords = newWords,
            plannedTotal = newTarget + review.size,
        )
    }

    /**
     * 补充学习批次（需求 五.10、六.11）：
     * 目标队列之外、满足筛选、全局从未学过的词，数量为 [count]；
     * 不足则返回剩余，可反复点击。
     */
    fun buildExtraQueue(
        dictionaryWordKeys: List<String>,
        progress: Map<String, WordProgressSnapshot>,
        goalWords: Collection<String>,
        count: Int,
        filter: SmartFilter,
        order: StudyOrder,
        random: Random,
    ): List<String> {
        val goal = goalWords.toHashSet()
        val candidates = dictionaryWordKeys.filter {
            it !in goal && !progress.containsKey(it) &&
                SmartFilterEvaluator.matches(it, null, filter)
        }
        return when (order) {
            StudyOrder.DICTIONARY_ORDER -> candidates.take(count)
            StudyOrder.RANDOM -> candidates.shuffled(random).take(count)
        }
    }

    /**
     * 词典学习统计（需求 三.5、五.5、十六.6、十六.10）。
     *
     * - y：应用筛选后的单词总数，熟悉度随学习动态变化；
     * - x：曾标记“很熟悉”的不同单词数，后续复习不减少。
     */
    fun evaluateStats(
        dictionaryWordKeys: List<String>,
        progress: Map<String, WordProgressSnapshot>,
        filter: SmartFilter,
    ): DictionaryStudyStats {
        var remaining = 0
        var veryFamiliar = 0
        for (word in dictionaryWordKeys) {
            val snapshot = progress[word]
            if (snapshot?.everMarkedVeryFamiliar == true) veryFamiliar++
            if (SmartFilterEvaluator.matches(word, snapshot?.familiarity, filter)) remaining++
        }
        return DictionaryStudyStats(
            totalWords = dictionaryWordKeys.size,
            remainingWords = remaining,
            everVeryFamiliarCount = veryFamiliar,
        )
    }
}
