package worlwindow.app.parser

import android.net.Uri
import worlwindow.app.data.local.dao.EntryDao
import worlwindow.app.data.repository.DictionaryRepository

/** 导入结果。 */
sealed interface ImportResult {
    data class Success(val dictionaryId: String, val entryCount: Long) : ImportResult
    data class Failure(val message: String) : ImportResult
    data object NotImplemented : ImportResult
}

/**
 * 词典导入器。
 *
 * 第 1 层：接口与依赖骨架。
 * 第 3 层：SAF 读取、MDX/MDD 同名配对、多 MDD 合并、词条落库、解析状态更新、失败隔离。
 */
class DictionaryImporter(
    private val dictionaryRepository: DictionaryRepository,
    private val entryDao: EntryDao,
    private val mdxParser: MdxParser,
) {
    suspend fun import(
        mdxUri: Uri,
        mddUris: List<Uri> = emptyList(),
    ): ImportResult {
        // TODO(L3): 解析头部 -> 建词典记录(PARSING) -> 逐词条入库 -> READY / FAILED。
        return ImportResult.NotImplemented
    }
}
