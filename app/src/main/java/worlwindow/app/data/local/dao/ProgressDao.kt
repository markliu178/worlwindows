package worlwindow.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import worlwindow.app.data.local.entity.GlobalWordProgressEntity

@Dao
interface ProgressDao {

    @Query("SELECT * FROM word_progress WHERE wordKey = :wordKey")
    suspend fun find(wordKey: String): GlobalWordProgressEntity?

    @Query(
        "SELECT * FROM word_progress WHERE nextReviewEpochDay > 0 " +
            "AND nextReviewEpochDay <= :epochDay ORDER BY nextReviewEpochDay",
    )
    suspend fun dueOn(epochDay: Long): List<GlobalWordProgressEntity>

    @Upsert
    suspend fun upsert(progress: GlobalWordProgressEntity)

    /** 第 11 层：备份合并批量写入。 */
    @Upsert
    suspend fun upsertAll(progress: List<GlobalWordProgressEntity>)

    @Query("SELECT COUNT(*) FROM word_progress WHERE everMarkedVeryFamiliar = 1")
    suspend fun countEverMarkedVeryFamiliar(): Long

    @Query("SELECT * FROM word_progress")
    suspend fun getAll(): List<GlobalWordProgressEntity>

    /**
     * 学习进度版本：行数、熟悉度合计、很熟悉标记合计与最近更新时间。
     * 任何进度写入/删除都会得到新值，用于缓存失效（比逐行比较便宜）。
     */
    @Query(
        "SELECT COUNT(*) || ':' || IFNULL(SUM(familiarity), 0) || ':' || " +
            "IFNULL(SUM(everMarkedVeryFamiliar), 0) || ':' || IFNULL(MAX(updatedAt), 0) " +
            "FROM word_progress",
    )
    suspend fun revision(): String

    /** 第 6 层：批量读取（目标完成判定与 a 统计）。 */
    @Query("SELECT * FROM word_progress WHERE wordKey IN (:wordKeys)")
    suspend fun findByKeys(wordKeys: List<String>): List<GlobalWordProgressEntity>

    /** 第 6 层：撤回到“从未学过”时删除该词的进度记录。 */
    @Query("DELETE FROM word_progress WHERE wordKey = :wordKey")
    suspend fun delete(wordKey: String)

    /** 筛选器收紧后批量删除不再符合条件的单词进度。 */
    @Query("DELETE FROM word_progress WHERE wordKey IN (:wordKeys)")
    suspend fun deleteByKeys(wordKeys: List<String>)

    /** 清除学习进度：删除全部单词进度（词典与设置保留）。 */
    @Query("DELETE FROM word_progress")
    suspend fun clearAll()

    /**
     * 第 5 层：把复习日期提前到 [epochDay]
     * （仅当当前未安排或比 [epochDay] 更晚时生效）。
     * 用于结算时“昨日已操作但未完成的目标卡，次日算复习”。
     */
    @Query(
        "UPDATE word_progress SET nextReviewEpochDay = :epochDay WHERE wordKey IN (:wordKeys) " +
            "AND (nextReviewEpochDay = 0 OR nextReviewEpochDay > :epochDay)",
    )
    suspend fun pullReviewForward(wordKeys: List<String>, epochDay: Long)
}
