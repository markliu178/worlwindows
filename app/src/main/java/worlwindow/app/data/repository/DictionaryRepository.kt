package worlwindow.app.data.repository

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import worlwindow.app.data.local.AppDatabase
import worlwindow.app.data.local.dao.EntryWordRow
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.model.toSummary

/** 词典与词条的唯一数据入口；全局单词进度不在此处修改。 */
class DictionaryRepository(
    private val database: AppDatabase,
) {
    private val dictionaryDao = database.dictionaryDao()
    private val entryDao = database.entryDao()
    private val importMutex = Mutex()

    /** 启动恢复与新导入互斥，避免恢复任务误清理正在写入的词典。 */
    suspend fun <T> runExclusiveImport(block: suspend () -> T): T = importMutex.withLock { block() }

    /** 进程被杀不会执行 catch；下次启动把遗留中间态与部分词条原子清理。 */
    suspend fun recoverInterruptedImports(): Unit = importMutex.withLock {
        database.withTransaction {
            dictionaryDao.getAll()
                .filter {
                    it.parseStatus == ParseStatus.PENDING.name ||
                        it.parseStatus == ParseStatus.PARSING.name
                }
                .forEach { dictionary ->
                    entryDao.deleteByDictionary(dictionary.id)
                    dictionaryDao.updateParseStatus(
                        dictionary.id,
                        ParseStatus.FAILED.name,
                        0,
                        System.currentTimeMillis(),
                    )
                }
        }
    }

    fun observeDictionaries(): Flow<List<DictionarySummary>> =
        dictionaryDao.observeAll().map { list -> list.map { it.toSummary() } }

    suspend fun getAll(): List<DictionaryEntity> = dictionaryDao.getAll()

    /** 全部已就绪（READY）词典，供学习词典选择与筛选统计使用。 */
    suspend fun getReadyDictionaries(): List<DictionaryEntity> =
        dictionaryDao.getAll().filter { it.parseStatus == ParseStatus.READY.name }

    /** 词典全部单词（wordKey，词典原顺序，按单词去重），供学习队列生成使用。 */
    suspend fun getDictionaryWordKeys(dictionaryId: String): List<String> =
        entryDao.getDistinctWordKeys(dictionaryId)

    suspend fun findById(id: String): DictionaryEntity? = dictionaryDao.findById(id)

    suspend fun findByName(name: String): DictionaryEntity? = dictionaryDao.findByName(name)

    suspend fun upsert(dictionary: DictionaryEntity) = dictionaryDao.upsert(dictionary)

    /** 开始覆盖导入：状态与旧词条清理原子完成，绝不触碰 word_progress。 */
    suspend fun beginImport(dictionary: DictionaryEntity) = database.withTransaction {
        dictionaryDao.upsert(dictionary)
        entryDao.deleteByDictionary(dictionary.id)
    }

    suspend fun appendEntries(entries: List<EntryEntity>) {
        if (entries.isEmpty()) return
        database.withTransaction { entryDao.insertAll(entries) }
    }

    suspend fun markReady(id: String, entryCount: Long, updatedAt: Long) {
        dictionaryDao.updateParseStatus(id, ParseStatus.READY.name, entryCount, updatedAt)
    }

    /** 清除失败导入的部分词条，失败状态与清理在同一事务落库。 */
    suspend fun markFailed(id: String, updatedAt: Long) = database.withTransaction {
        entryDao.deleteByDictionary(id)
        dictionaryDao.updateParseStatus(id, ParseStatus.FAILED.name, 0, updatedAt)
    }

    /** entries 依赖外键级联删除；word_progress 无此外键，因此完整保留。 */
    suspend fun deleteById(id: String): DictionaryEntity? = database.withTransaction {
        val dictionary = dictionaryDao.findById(id)
        if (dictionary != null) dictionaryDao.deleteById(id)
        dictionary
    }

    suspend fun getEntries(
        dictionaryId: String,
        limit: Int = 100,
        offset: Int = 0,
    ): List<EntryEntity> = entryDao.getByDictionary(dictionaryId, limit, offset)

    // ------------------------------------------------------------ 查词（第 4 层）

    suspend fun findExactEntries(
        dictionaryId: String,
        wordFolded: String,
        limit: Int = 20,
    ): List<EntryEntity> = entryDao.findExact(dictionaryId, wordFolded, limit)

    suspend fun findPrefixEntries(
        dictionaryId: String,
        foldedPrefix: String,
        limit: Int,
    ): List<EntryEntity> = entryDao.findLike(
        dictionaryId,
        escapeLike(foldedPrefix) + "%",
        limit,
    )

    suspend fun findContainsEntries(
        dictionaryId: String,
        foldedQuery: String,
        limit: Int,
    ): List<EntryEntity> = entryDao.findLike(
        dictionaryId,
        "%" + escapeLike(foldedQuery) + "%",
        limit,
    )

    suspend fun getWordPage(
        dictionaryId: String,
        limit: Int,
        offset: Int,
    ): List<EntryWordRow> = entryDao.getWordPage(dictionaryId, limit, offset)

    suspend fun getEntriesByIds(ids: List<Long>): List<EntryEntity> =
        if (ids.isEmpty()) emptyList() else entryDao.getByIds(ids)

    suspend fun move(id: String, moveUp: Boolean, updatedAt: Long): Boolean =
        database.withTransaction {
            val ordered = dictionaryDao.getAll().toMutableList()
            val from = ordered.indexOfFirst { it.id == id }
            val to = if (moveUp) from - 1 else from + 1
            if (from < 0 || to !in ordered.indices) return@withTransaction false
            ordered.add(to, ordered.removeAt(from))
            dictionaryDao.updateAll(
                ordered.mapIndexed { index, dictionary ->
                    dictionary.copy(priority = index, updatedAt = updatedAt)
                },
            )
            true
        }

    /** LIKE 通配符转义，避免用户输入 % 或 _ 被当作通配符。 */
    private fun escapeLike(value: String): String = value
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")
}
