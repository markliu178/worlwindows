package worlwindow.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import worlwindow.app.data.local.entity.EntryEntity

/** 词条简短投影，供编辑距离模糊匹配时逐页扫描，避免加载完整 HTML。 */
data class EntryWordRow(
    val id: Long,
    val word: String,
    val wordFolded: String,
)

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

    /** 前缀或包含匹配；[pattern] 由数据层转义并附加 %。 */
    @Query(
        "SELECT * FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND wordFolded LIKE :pattern ESCAPE '\\' " +
            "ORDER BY LENGTH(wordFolded), wordFolded, id LIMIT :limit",
    )
    suspend fun findLike(
        dictionaryId: String,
        pattern: String,
        limit: Int,
    ): List<EntryEntity>

    @Query(
        "SELECT id, word, wordFolded FROM entries WHERE dictionaryId = :dictionaryId " +
            "ORDER BY id LIMIT :limit OFFSET :offset",
    )
    suspend fun getWordPage(
        dictionaryId: String,
        limit: Int,
        offset: Int,
    ): List<EntryWordRow>

    @Query(
        "SELECT * FROM entries WHERE id IN (:ids) " +
            "ORDER BY LENGTH(wordFolded), wordFolded, id",
    )
    suspend fun getByIds(ids: List<Long>): List<EntryEntity>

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

    /** 按需解析后写回正文派生字段（按主键整行更新）。 */
    @Update
    suspend fun updateAll(entries: List<EntryEntity>)

    @Query("SELECT COUNT(*) FROM entries WHERE dictionaryId = :dictionaryId")
    suspend fun countByDictionary(dictionaryId: String): Long

    /** 第 5 层：词典全部单词（wordKey，词典原顺序，按单词去重）。 */
    @Query(
        "SELECT wordFolded FROM entries WHERE dictionaryId = :dictionaryId " +
            "GROUP BY wordFolded ORDER BY MIN(id)",
    )
    suspend fun getDistinctWordKeys(dictionaryId: String): List<String>

    @Query("DELETE FROM entries WHERE dictionaryId = :dictionaryId")
    suspend fun deleteByDictionary(dictionaryId: String)
}
