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
}
