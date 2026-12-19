package worlwindow.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import worlwindow.app.data.local.entity.DictionaryEntity

@Dao
interface DictionaryDao {

    @Query("SELECT * FROM dictionaries ORDER BY priority ASC, addedAt ASC, name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<DictionaryEntity>>

    @Query("SELECT * FROM dictionaries ORDER BY priority ASC, addedAt ASC, name COLLATE NOCASE ASC")
    suspend fun getAll(): List<DictionaryEntity>

    @Query("SELECT * FROM dictionaries WHERE id = :id")
    suspend fun findById(id: String): DictionaryEntity?

    @Query("SELECT * FROM dictionaries WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findByName(name: String): DictionaryEntity?

    /** 按 MDX 原始名查找（`name` 可能已被用户重命名）。 */
    @Query("SELECT * FROM dictionaries WHERE sourceName = :name COLLATE NOCASE LIMIT 1")
    suspend fun findBySourceName(name: String): DictionaryEntity?

    /** 只改显示名；sourceName 保持不变，重新扫描仍识别为同一本词典。 */
    @Query("UPDATE dictionaries SET name = :name, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateName(id: String, name: String, updatedAt: Long)

    @Upsert
    suspend fun upsert(dictionary: DictionaryEntity)

    @Update
    suspend fun updateAll(dictionaries: List<DictionaryEntity>)

    @Query(
        "UPDATE dictionaries SET parseStatus = :status, entryCount = :entryCount, " +
            "updatedAt = :updatedAt WHERE id = :id",
    )
    suspend fun updateParseStatus(id: String, status: String, entryCount: Long, updatedAt: Long)

    @Query("DELETE FROM dictionaries WHERE id = :id")
    suspend fun deleteById(id: String)

    /** 详情页资源文件夹：只更新该列，避免覆盖并发修改的解析状态等字段。 */
    @Query(
        "UPDATE dictionaries SET resourceFolderUri = :folderUri, updatedAt = :updatedAt " +
            "WHERE id = :id",
    )
    suspend fun updateResourceFolderUri(id: String, folderUri: String, updatedAt: Long)

    /** 仅补齐空值：旧版本导入的词典在启动时回填文件夹。 */
    @Query(
        "UPDATE dictionaries SET resourceFolderUri = :folderUri, updatedAt = :updatedAt " +
            "WHERE id = :id AND resourceFolderUri = ''",
    )
    suspend fun fillResourceFolderUriIfBlank(id: String, folderUri: String, updatedAt: Long)

    @Query("UPDATE dictionaries SET priority = :priority, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updatePriority(id: String, priority: Int, updatedAt: Long)
}
