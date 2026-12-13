package worlwindow.app.engine

/** 学习顺序（需求 五.4）。 */
enum class StudyOrder {
    RANDOM,
    DICTIONARY_ORDER,
}

/** 智能筛选器（需求 五.5，多项 AND 叠加）。 */
data class SmartFilter(
    val excludeArabicDigits: Boolean = false,
    val minLength: Int? = null,
    val maxLength: Int? = null,
    val familiarityMin: Int = 0,
    val familiarityMax: Int = 13,
    val excludedPrefixes: List<String> = emptyList(),
)

data class StudyQueueRequest(
    val dictionaryId: String,
    val newTarget: Int,
    val todayEpochDay: Long,
    val filter: SmartFilter = SmartFilter(),
    val order: StudyOrder = StudyOrder.RANDOM,
)

/**
 * 学习队列生成。
 *
 * 第 1 层：数据结构与接口。
 * 第 5 层：新学队列、到期复习队列、x/y 统计、缓存恢复、跨日作废。
 */
class StudyQueueEngine {

    suspend fun buildNewQueue(request: StudyQueueRequest): List<String> =
        TODO("L5: 当前词典中全局从未学过的词，应用筛选与顺序")

    suspend fun buildReviewQueue(todayEpochDay: Long): List<String> =
        TODO("L5: 当天到期复习词全部入队")
}
