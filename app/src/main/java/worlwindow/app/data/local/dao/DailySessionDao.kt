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

    /** 第 6 层：单独更新当日操作记录，避免覆盖其他会话字段。 */
    @Query("UPDATE daily_sessions SET operationsJson = :operationsJson WHERE dateEpochDay = :epochDay")
    suspend fun updateOperations(epochDay: Long, operationsJson: String)

    /** 第 11 层：全部每日记录（备份导出）。 */
    @Query("SELECT * FROM daily_sessions ORDER BY dateEpochDay")
    suspend fun getAll(): List<DailySessionEntity>

    /** 清除学习进度：删除全部每日记录（含其中的操作记录）。 */
    @Query("DELETE FROM daily_sessions")
    suspend fun clearAll()
}
