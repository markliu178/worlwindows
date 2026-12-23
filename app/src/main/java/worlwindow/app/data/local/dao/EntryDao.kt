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

/** 只有主键与折叠单词的投影：可由 (dictionaryId, wordFolded) 覆盖索引直接提供。 */
data class EntryKeyRow(
    val id: Long,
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

    /** 批量精确查找（重定向解析）：一次查询取回本轮所有目标词。 */
    @Query(
        "SELECT * FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND wordFolded IN (:words) ORDER BY id",
    )
    suspend fun findExactByWords(dictionaryId: String, words: List<String>): List<EntryEntity>

    /** 跨词典批量取词（词表、例句学习）：调用方负责分批，避免 SQLite 变量上限。 */
    @Query(
        "SELECT * FROM entries WHERE wordFolded IN (:words) " +
            "AND dictionaryId IN (:dictionaryIds) ORDER BY id",
    )
    suspend fun findExactByWordsInDictionaries(
        words: List<String>,
        dictionaryIds: List<String>,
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

    /**
     * 前缀范围查询（`start <= wordFolded < end`）。
     *
     * 与 `LIKE '前缀%'` 结果一致，但走 (dictionaryId, wordFolded) 覆盖索引，
     * 只按索引顺序扫描目标区间；排序仍保持旧行为（长度、单词、id）。
     */
    @Query(
        "SELECT id FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND wordFolded >= :start AND wordFolded < :end " +
            "ORDER BY LENGTH(wordFolded), wordFolded, id LIMIT :limit",
    )
    suspend fun findPrefixIds(
        dictionaryId: String,
        start: String,
        end: String,
        limit: Int,
    ): List<Long>

    /**
     * 前缀联想：只取词头投影（id / 单词 / 折叠单词），不读正文。
     *
     * 走 (dictionaryId, wordFolded) 索引做区间扫描；联想列表只需要词头，
     * 不触发 MDX 解析，这是即时查词跟手的关键。按索引顺序取数，LIMIT 可提前停止，
     * 不在这里排序（合并后的展示顺序由上层统一决定）。
     */
    @Query(
        "SELECT id, word, wordFolded FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND wordFolded >= :start AND wordFolded < :end " +
            "ORDER BY wordFolded, id LIMIT :limit",
    )
    suspend fun findPrefixWords(
        dictionaryId: String,
        start: String,
        end: String,
        limit: Int,
    ): List<EntryWordRow>

    @Query(
        "SELECT id, word, wordFolded FROM entries WHERE dictionaryId = :dictionaryId " +
            "ORDER BY id LIMIT :limit OFFSET :offset",
    )
    suspend fun getWordPage(
        dictionaryId: String,
        limit: Int,
        offset: Int,
    ): List<EntryWordRow>

    /**
     * 按键集翻页（替代 OFFSET）：`(wordFolded, id)` 严格大于上一页末行。
     * 走 (dictionaryId, wordFolded) 索引，总代价 O(n)，不会随页码平方增长。
     */
    @Query(
        "SELECT id, wordFolded FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND (wordFolded > :lastWord OR (wordFolded = :lastWord AND id > :lastId)) " +
            "ORDER BY wordFolded, id LIMIT :limit",
    )
    suspend fun getWordPageAfter(
        dictionaryId: String,
        lastWord: String,
        lastId: Long,
        limit: Int,
    ): List<EntryKeyRow>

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

    // -------------------------------------------------- 内容检查（跳转词筛选）

    /**
     * 待检查的一页词条：已解析过的词条（可直接用库内 redirectTarget）
     * 或足够短、可能只是跳转的词条（跳转别名通常只有十几个字符）。
     * 未检查的长词条不读 MDX，避免为极少数跳转别名扫描整本词典。
     */
    @Query(
        "SELECT * FROM entries WHERE dictionaryId = :dictionaryId AND contentFlags = 0 " +
            "AND (contentParsed = 1 OR articleLength <= :maxArticleLength) ORDER BY id LIMIT :limit",
    )
    suspend fun getEntriesPendingContentCheck(
        dictionaryId: String,
        maxArticleLength: Int,
        limit: Int,
    ): List<EntryEntity>

    /** 待检查词条数（进度显示）。 */
    @Query(
        "SELECT COUNT(*) FROM entries WHERE dictionaryId = :dictionaryId AND contentFlags = 0 " +
            "AND (contentParsed = 1 OR articleLength <= :maxArticleLength)",
    )
    suspend fun countEntriesPendingContentCheck(
        dictionaryId: String,
        maxArticleLength: Int,
    ): Int

    /** 本词典参与内容检查的词条总数（含已检查）。 */
    @Query(
        "SELECT COUNT(*) FROM entries WHERE dictionaryId = :dictionaryId " +
            "AND (contentParsed = 1 OR articleLength <= :maxArticleLength)",
    )
    suspend fun countContentCheckCandidates(
        dictionaryId: String,
        maxArticleLength: Int,
    ): Int

    /** 已检查词条数（筛选统计缓存版本）。 */
    @Query("SELECT COUNT(*) FROM entries WHERE contentFlags != 0")
    suspend fun countCheckedEntries(): Int

    /** 批量写回内容检查结论（同一结论的词条一次更新）。 */
    @Query("UPDATE entries SET contentFlags = :flags WHERE id IN (:ids)")
    suspend fun updateContentFlags(ids: List<Long>, flags: Int)

    /**
     * 纯跳转单词：该词头的全部词条都已检查且都是跳转。
     * 还有未检查词条、或任意一条词条有正文时都不算。
     */
    @Query(
        "SELECT wordFolded FROM entries WHERE dictionaryId = :dictionaryId " +
            "GROUP BY wordFolded " +
            "HAVING SUM(CASE WHEN contentFlags & 1 = 0 THEN 1 ELSE 0 END) = 0 " +
            "AND SUM(CASE WHEN contentFlags & 2 != 0 THEN 1 ELSE 0 END) = COUNT(*)",
    )
    suspend fun getRedirectOnlyWordKeys(dictionaryId: String): List<String>

    @Query("DELETE FROM entries WHERE dictionaryId = :dictionaryId")
    suspend fun deleteByDictionary(dictionaryId: String)
}
