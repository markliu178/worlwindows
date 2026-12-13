package worlwindow.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import worlwindow.app.data.local.entity.EntryEntity

@Dao
interface EntryDao {

    @Query(
        "SELECT * FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND wordFolded = :wordFolded ORDER BY id LIMIT :limit",
    )
    suspend fun findExact(
        dictionaryId: String,
        wordFolded: String,
        limit: Int = 20,
    ): List<EntryEntity>

    @Query(
        "SELECT * FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND wordFolded LIKE :prefix || '%' ORDER BY wordFolded LIMIT :limit",
    )
    suspend fun findPrefix(
        dictionaryId: String,
        prefix: String,
        limit: Int,
    ): List<EntryEntity>

    @Query(
        "SELECT * FROM entries WHERE dictionaryId = :dictionaryId " +
            "ORDER BY id LIMIT :limit OFFSET :offset",
    )
    suspend fun getByDictionary(
        dictionaryId: String,
        limit: Int = 100,
        offset: Int = 0,
    ): List<EntryEntity>

    @Insert
    suspend fun insertAll(entries: List<EntryEntity>)

    @Query("SELECT COUNT(*) FROM entries WHERE dictionaryId = :dictionaryId")
    suspend fun countByDictionary(dictionaryId: String): Long

    @Query("DELETE FROM entries WHERE dictionaryId = :dictionaryId")
    suspend fun deleteByDictionary(dictionaryId: String)
}
