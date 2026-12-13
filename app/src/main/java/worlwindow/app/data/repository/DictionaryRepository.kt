package worlwindow.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import worlwindow.app.data.local.dao.DictionaryDao
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.toSummary

/**
 * 词典仓库。
 *
 * 第 1 层：基础 CRUD。
 * 第 3 层：SAF 导入、MDX/MDD 配对、解析状态机、优先级重排、删除级联。
 */
class DictionaryRepository(
    private val dictionaryDao: DictionaryDao,
) {
    fun observeDictionaries(): Flow<List<DictionarySummary>> =
        dictionaryDao.observeAll().map { list -> list.map { it.toSummary() } }

    suspend fun getAll(): List<DictionaryEntity> = dictionaryDao.getAll()

    suspend fun findById(id: String): DictionaryEntity? = dictionaryDao.findById(id)

    suspend fun upsert(dictionary: DictionaryEntity) = dictionaryDao.upsert(dictionary)

    suspend fun deleteById(id: String) = dictionaryDao.deleteById(id)

    suspend fun updatePriority(id: String, priority: Int, updatedAt: Long) =
        dictionaryDao.updatePriority(id, priority, updatedAt)

    // TODO(L3): 导入 MDX/MDD（同名配对、多 MDD 合并、失败隔离）。
}
