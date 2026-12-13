package worlwindow.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import worlwindow.app.data.local.entity.DailySessionEntity

@Dao
interface DailySessionDao {

    @Query("SELECT * FROM daily_sessions WHERE dateEpochDay = :epochDay")
    suspend fun find(epochDay: Long): DailySessionEntity?

    @Upsert
    suspend fun upsert(session: DailySessionEntity)

    @Query("SELECT * FROM daily_sessions WHERE dateEpochDay < :epochDay AND settled = 0")
    suspend fun findUnsettledBefore(epochDay: Long): List<DailySessionEntity>

    /** 00:00 结算：把早于今天的未结算会话标记为已结算。 */
    @Query("UPDATE daily_sessions SET settled = 1, updatedAt = :updatedAt WHERE dateEpochDay < :epochDay AND settled = 0")
    suspend fun markSettledBefore(epochDay: Long, updatedAt: Long): Int

    @Query(
        "UPDATE daily_sessions SET targetWordsJson = :targetWordsJson, " +
            "updatedAt = :updatedAt WHERE dateEpochDay = :epochDay",
    )
    suspend fun updateTargetWords(epochDay: Long, targetWordsJson: String, updatedAt: Long): Int

    @Query(
        "UPDATE daily_sessions SET completedCount = :completedCount, " +
            "updatedAt = :updatedAt WHERE dateEpochDay = :epochDay",
    )
    suspend fun updateCompletedCount(epochDay: Long, completedCount: Int, updatedAt: Long): Int

    @Query(
        "UPDATE daily_sessions SET completionPopupShown = :shown, " +
            "updatedAt = :updatedAt WHERE dateEpochDay = :epochDay",
    )
    suspend fun updateCompletionPopupShown(epochDay: Long, shown: Boolean, updatedAt: Long): Int

    @Query(
        "UPDATE daily_sessions SET extraCount = extraCount + :delta, " +
            "updatedAt = :updatedAt WHERE dateEpochDay = :epochDay",
    )
    suspend fun addExtraCount(epochDay: Long, delta: Int, updatedAt: Long): Int
}
