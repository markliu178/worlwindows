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
    /** 导入时的 MDX 原始名（与发音库扫描到的文件名匹配用）。 */
    val sourceName: String = "",
    val priority: Int,
    val status: ParseStatus,
    val entryCount: Long,
    /** 词典所在文件夹，用于读取封面图片等资源文件。 */
    val resourceFolderUri: String = "",
    /** MDX 文档 URI：封面图片所在的文件夹由它反推。 */
    val mdxUri: String = "",
)

fun DictionaryEntity.toSummary(): DictionarySummary = DictionarySummary(
    id = id,
    name = name,
    sourceName = sourceName,
    priority = priority,
    status = ParseStatus.fromStorage(parseStatus),
    entryCount = entryCount,
    resourceFolderUri = resourceFolderUri,
    mdxUri = mdxUri,
)
