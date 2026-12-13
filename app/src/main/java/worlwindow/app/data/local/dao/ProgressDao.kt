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

    @Query("SELECT COUNT(*) FROM word_progress WHERE everMarkedVeryFamiliar = 1")
    suspend fun countEverMarkedVeryFamiliar(): Long

    @Query("SELECT * FROM word_progress")
    suspend fun getAll(): List<GlobalWordProgressEntity>
}
