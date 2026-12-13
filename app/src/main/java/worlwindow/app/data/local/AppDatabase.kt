package worlwindow.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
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
 * 第 2 层：去掉 destructive migration；字段变更必须升 version 并登记 Migration。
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

        /**
         * 全部数据库迁移。当前 version = 1，无历史迁移。
         * 后续层任何字段或索引变更都必须：升 version + 在此登记 Migration。
         * 禁止使用 fallbackToDestructiveMigration（跨层契约 5.1）。
         */
        private val MIGRATIONS: Array<Migration> = emptyArray()

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME,
                )
                    .addMigrations(*MIGRATIONS)
                    .build()
                    .also { instance = it }
            }
    }
}
