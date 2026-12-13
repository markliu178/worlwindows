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

    @Query("UPDATE dictionaries SET priority = :priority, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updatePriority(id: String, priority: Int, updatedAt: Long)
}
