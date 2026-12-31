package worlwindow.app.engine

import kotlin.random.Random

/** 学习顺序（需求 五.4）：随机模式、词典原顺序。 */
enum class StudyOrder {
    RANDOM,
    DICTIONARY_ORDER,
}

/** 新词与到期复习的混合方式（参考欧路“复习顺序”设置）。 */
enum class StudyMixOrder {
    /** 先复习、后新词（默认，保持原行为）。 */
    REVIEW_FIRST,

    /** 按比例交错，记忆效果更均衡。 */
    MIXED,

    /** 先新词、后复习。 */
    NEW_FIRST,
}

/**
 * 智能筛选器（需求 五.5）。
 *
 * 全部条件 AND 叠加：
 * - 空格 / 连字符 / 单引号 / 其它字符 / 数字的出现次数不得超过各自上限；
 * - 有效长度（不含空格、连字符、单引号）在 [minLength]..[maxLength]；
 * - 不以 [excludedPrefixes] 开头、不以 [excludedSuffixes] 结尾（大小写不敏感）；
 * - [excludeNoDefinitionWords] 开启时，无释义词条由数据层从学习词典的完备预处理结果中剔除；
 * - [excludeAllCaps] 开启时，剔除纯大写词（字母全部为 A-Z，如 USA/IBM）；
 * - [familiarityMin]/[familiarityMax] 仅作用于复习卡队列（今日内容复习 / 词表页进入的卡片复习），
 *   不影响常规学习计划入队与学习进度。
 */
data class SmartFilter(
    /** 空格最多出现次数。 */
    val maxSpaces: Int = 2,
    /** 连字符 `-` 最多出现次数。 */
    val maxHyphens: Int = 1,
    /** 单引号 `'` / `’` 最多出现次数。 */
    val maxApostrophes: Int = 1,
    /** 其它字符（非字母、空格、连字符、单引号、数字）最多出现次数。 */
    val maxOtherChars: Int = 0,
    /** 数字最多出现次数。 */
    val maxDigits: Int = 0,
    val minLength: Int = 1,
    val maxLength: Int = 15,
    val excludedPrefixes: List<String> = emptyList(),
    /** 以这些后缀结尾的单词剔除（大小写不敏感）。 */
    val excludedSuffixes: Set<String> = emptySet(),
    /**
     * 筛除无释义单词：词条含 `@@@LINK=`、`>Refer to<`，或正文完全无中文。
     *
     * 学习词典就绪时一次性完成内容检查（正文 ≤500 字符），词表由数据层按完备结论过滤，
     * 本字段只决定是否启用该过滤。
     */
    val excludeNoDefinitionWords: Boolean = false,
    /** 筛除纯大写词（字母全部为 A-Z，如 USA/IBM）。 */
    val excludeAllCaps: Boolean = false,
    /** 熟悉度下限：仅用于复习卡队列。 */
    val familiarityMin: Int = -3,
    /** 熟悉度上限：仅用于复习卡队列（默认 13）。 */
    val familiarityMax: Int = 13,
)

/** 词典学习统计（需求 三.5、五.5）。 */
data class DictionaryStudyStats(
    /** 共 Y：词典单词总数（按单词去重）。 */
    val totalWords: Int,
    /** 剩余 X = y：应用当前智能筛选器结构条件（及内容排除）后的单词总数。 */
    val remainingWords: Int,
    /** x：词典内全局进度曾被标记“很熟悉”的不同单词数，只增不减。 */
    val everVeryFamiliarCount: Int,
    /** 有学习进度的不同单词数（任意进度行）。 */
    val learnedWords: Int = 0,
    /** 已掌握的不同单词数：熟悉度超过阈值或曾被标记“很熟悉”。 */
    val masteredWords: Int = 0,
    /** 通过智能筛选且从未学过的不同单词数（“未学”显示值）。 */
    val filteredUnlearnedWords: Int = 0,
)

/** 当日目标计划（需求 六.1–6.3）。 */
data class DayStudyPlan(
    /** 目标队列：复习与新词的顺序由混合方式决定（默认复习在前）。 */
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
     * - 复习队列：当天到期复习词中，通过筛选器结构条件的词进入，仅限当前词典；
     *   按到期日期升序（越早到期越优先），同一天到期时熟悉度低的优先、
     *   错误次数多的优先，最后随机平局（先洗牌再稳定排序）；
     *   [reviewLimit] > 0 时只取前 N 个，其余顺延到次日。
     * - 新学队列：当前词典中全局从未有学习记录（无进度行）且通过筛选器结构条件的词；
     *   不足目标则学习剩余，不跨词典补足（需求 五.2、六.1–6.2）。
     * - 学习顺序（随机/词典原顺序）作用于新学词（需求 五.4）；
     *   [mixOrder] 决定新词与复习的混合方式。
     */
    fun buildDayPlan(
        dictionaryWordKeys: List<String>,
        progress: Map<String, WordProgressSnapshot>,
        dueWordKeys: Set<String>,
        newTarget: Int,
        filter: SmartFilter,
        order: StudyOrder,
        random: Random,
        reviewLimit: Int = 0,
        mixOrder: StudyMixOrder = StudyMixOrder.REVIEW_FIRST,
    ): DayStudyPlan {
        val allReview = dictionaryWordKeys
            .filter { it in dueWordKeys && SmartFilterEvaluator.matchesStructure(it, filter) }
            // 先洗牌：稳定排序后，排序键相同的词顺序随机，不会每天一模一样。
            .shuffled(random)
            .sortedWith(
                compareBy<String> { progress[it]?.nextReviewEpochDay ?: 0L }
                    .thenBy { progress[it]?.familiarity ?: 0 }
                    .thenByDescending { progress[it]?.errorCount ?: 0 },
            )
        val review = if (reviewLimit > 0) allReview.take(reviewLimit) else allReview
        val newCandidates = dictionaryWordKeys.filter {
            !progress.containsKey(it) && SmartFilterEvaluator.matchesStructure(it, filter)
        }
        val newWords = when (order) {
            StudyOrder.DICTIONARY_ORDER -> newCandidates.take(newTarget)
            StudyOrder.RANDOM -> newCandidates.shuffled(random).take(newTarget)
        }
        return DayStudyPlan(
            goalWords = when (mixOrder) {
                StudyMixOrder.REVIEW_FIRST -> review + newWords
                StudyMixOrder.NEW_FIRST -> newWords + review
                StudyMixOrder.MIXED -> interleave(review, newWords)
            },
            reviewWords = review,
            newWords = newWords,
            plannedTotal = newTarget + review.size,
        )
    }

    /**
     * 按比例交错：每 `ceil(复习数 / 新词数)` 张复习卡后插入 1 张新词卡。
     * 某一边耗尽后剩下的顺序追加，总数不变。
     */
    private fun interleave(review: List<String>, newWords: List<String>): List<String> {
        if (review.isEmpty() || newWords.isEmpty()) return review + newWords
        val perNew = ((review.size + newWords.size - 1) / newWords.size).coerceAtLeast(1)
        val result = ArrayList<String>(review.size + newWords.size)
        var r = 0
        var n = 0
        while (r < review.size || n < newWords.size) {
            var taken = 0
            while (taken < perNew && r < review.size) {
                result += review[r++]
                taken += 1
            }
            if (n < newWords.size) result += newWords[n++]
        }
        return result
    }

    /**
     * 补充学习批次（需求 五.10、六.11）：
     * 目标队列之外、满足筛选器结构条件、全局从未学过的词，数量为 [count]；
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
                SmartFilterEvaluator.matchesStructure(it, filter)
        }
        return when (order) {
            StudyOrder.DICTIONARY_ORDER -> candidates.take(count)
            StudyOrder.RANDOM -> candidates.shuffled(random).take(count)
        }
    }

    /**
     * 词典学习统计（需求 三.5、五.5、十六.6、十六.10）。
     *
     * - y：应用筛选器结构条件（及内容排除）后的单词总数；
     * - x：曾标记“很熟悉”的不同单词数，后续复习不减少；
     * - 已学：有任意进度行的不同单词数；
     * - 已掌握：熟悉度超过 [FamiliarityRules.MASTERED_THRESHOLD] 或曾标记“很熟悉”；
     * - 未学：同时满足“通过筛选”和“从未学过”，即筛选集合减去其中的已学词
     *   （不能直接用筛选后总数减全词典已学总数：筛选集合可能不包含部分已学词）。
     */
    fun evaluateStats(
        dictionaryWordKeys: List<String>,
        progress: Map<String, WordProgressSnapshot>,
        filter: SmartFilter,
    ): DictionaryStudyStats {
        var remaining = 0
        var veryFamiliar = 0
        var learned = 0
        var mastered = 0
        var filteredUnlearned = 0
        for (word in dictionaryWordKeys) {
            val snapshot = progress[word]
            if (snapshot != null) {
                learned++
                if (snapshot.familiarity > FamiliarityRules.MASTERED_THRESHOLD ||
                    snapshot.everMarkedVeryFamiliar
                ) {
                    mastered++
                }
            }
            if (snapshot?.everMarkedVeryFamiliar == true) veryFamiliar++
            if (SmartFilterEvaluator.matchesStructure(word, filter)) {
                remaining++
                if (snapshot == null) filteredUnlearned++
            }
        }
        return DictionaryStudyStats(
            totalWords = dictionaryWordKeys.size,
            remainingWords = remaining,
            everVeryFamiliarCount = veryFamiliar,
            learnedWords = learned,
            masteredWords = mastered,
            filteredUnlearnedWords = filteredUnlearned,
        )
    }
}
