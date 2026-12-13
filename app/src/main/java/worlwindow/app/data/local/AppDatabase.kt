package worlwindow.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
 * 第 3 层：version = 2，新增词条词性字段并提供 1→2 迁移。
 */
@Database(
    entities = [
        DictionaryEntity::class,
        EntryEntity::class,
        GlobalWordProgressEntity::class,
        DailySessionEntity::class,
        SettingEntity::class,
    ],
    version = 2,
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

        /** 第 3 层新增词条词性字段，保留全部已有数据。 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE entries ADD COLUMN partOfSpeech TEXT")
            }
        }

        private val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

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
