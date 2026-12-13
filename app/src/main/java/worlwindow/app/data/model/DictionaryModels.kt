package worlwindow.app.data.model

import worlwindow.app.data.local.entity.DictionaryEntity

/** 词典解析状态，对应需求三.1“每本词典显示解析状态”。 */
enum class ParseStatus {
    PENDING,
    PARSING,
    READY,
    FAILED,
    ;

    companion object {
        fun fromStorage(value: String): ParseStatus =
            entries.firstOrNull { it.name == value } ?: PENDING
    }
}

/** UI 使用的词典摘要。 */
data class DictionarySummary(
    val id: String,
    val name: String,
    val priority: Int,
    val status: ParseStatus,
    val entryCount: Long,
)

fun DictionaryEntity.toSummary(): DictionarySummary = DictionarySummary(
    id = id,
    name = name,
    priority = priority,
    status = ParseStatus.fromStorage(parseStatus),
    entryCount = entryCount,
)
