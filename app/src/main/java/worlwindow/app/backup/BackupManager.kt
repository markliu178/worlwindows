package worlwindow.app.backup

/** 合并导入结果（需求 十三）。 */
sealed interface MergeResult {
    data class Success(val mergedWords: Int, val addedWords: Int) : MergeResult
    data class Failure(val message: String) : MergeResult
    data object NotImplemented : MergeResult
}

/**
 * 备份与合并。
 *
 * 第 1 层：接口。
 * 第 11 层：HTML 内嵌 JSON 导出；导入合并不覆盖；熟悉度取大、复习日期按较大熟悉度重算、
 *           每日统计取并集；学习设置不导入。
 */
object BackupManager {

    suspend fun exportHtml(wordKeys: Collection<String>): String =
        TODO("L11: 生成内嵌 JSON 的 HTML 备份")

    suspend fun importHtml(html: String): MergeResult =
        TODO("L11: 解析内嵌 JSON 并合并")
}
