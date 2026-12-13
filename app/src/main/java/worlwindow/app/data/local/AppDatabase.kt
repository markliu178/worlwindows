package worlwindow.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import worlwindow.app.data.local.dao.DailySessionDao
import worlwindow.app.data.local.dao.DictionaryDao
import worlwindow.app.data.local.dao.EntryDao
import worlwindow.app.data.local.dao.ProgressDao
import worlwindow.app.data.local.dao.SettingDao
import worlwindow.app.data.local.entity.DailySessionEntity
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.local.entity.GlobalWordProgressEntity
import worlwindow.app.data.local.entity.SettingEntity

/**
 * 本地数据库。
 *
 * 第 1 层：version = 1 的完整 schema 骨架。
 * 第 2 层：迁移策略、索引调优、设置类型化。
 */
@Database(
    entities = [
        DictionaryEntity::class,
        EntryEntity::class,
        GlobalWordProgressEntity::class,
        DailySessionEntity::class,
        SettingEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun dictionaryDao(): DictionaryDao
    abstract fun entryDao(): EntryDao
    abstract fun progressDao(): ProgressDao
    abstract fun dailySessionDao(): DailySessionDao
    abstract fun settingDao(): SettingDao

    companion object {
        private const val DB_NAME = "worlwindow.db"

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME,
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}
