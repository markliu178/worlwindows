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
 * 第 5 层：version = 3，word_progress 增加 lastActionEpochDay；
 *          daily_sessions 增加 goalWords / plannedTotal / completionCelebrated。
 * 索引导入：version = 4，entries 增加 soundRefsJson 与 contentParsed；
 *          旧数据原有字段保留，全部标记为未解析，首次使用时回读 MDX 补齐音频引用等字段
 *          （MDX 不可用时沿用旧字段）。
 * 详情页资源：version = 5，dictionaries 增加 resourceFolderUri，
 *          用于从词典文件夹读取 MDX 引用的 CSS/JS/图片等散文件。
 * 词条重定向：version = 6，entries 增加 redirectTarget（@@@LINK= 目标词），
 *          旧词条标记为未解析，首次查词时按新规则重新识别。
 */
@Database(
    entities = [
        DictionaryEntity::class,
        EntryEntity::class,
        GlobalWordProgressEntity::class,
        DailySessionEntity::class,
        SettingEntity::class,
    ],
    version = 6,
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

        /** 第 5 层新增学习会话与进度字段，保留全部已有数据。 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE word_progress ADD COLUMN lastActionEpochDay " +
                        "INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE daily_sessions ADD COLUMN goalWords TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE daily_sessions ADD COLUMN plannedTotal INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE daily_sessions ADD COLUMN completionCelebrated " +
                        "INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        /** 索引导入：entries 增加音频引用与“正文已解析”标记，已有数据全部保留。 */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE entries ADD COLUMN soundRefsJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE entries ADD COLUMN contentParsed INTEGER NOT NULL DEFAULT 0")
                // 旧数据保持 contentParsed = 0：首次使用时回读 MDX 补齐音频引用，
                // MDX 不可用时加载失败、原有释义字段原样保留。
            }
        }

        /** 详情页资源：记录词典所在文件夹，已有数据默认空（重新扫描文件夹后补齐）。 */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE dictionaries ADD COLUMN resourceFolderUri " +
                        "TEXT NOT NULL DEFAULT ''",
                )
                // 释义提取规则更新（例句翻译不再混入单词释义）：旧词条标记为未解析，
                // 首次查词/学习时按新规则回读 MDX 重新生成释义，避免卡片继续显示旧结果。
                db.execSQL("UPDATE entries SET contentParsed = 0")
            }
        }

        /** 词条重定向：记录 @@@LINK= 目标词；旧词条需重新解析才能识别。 */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE entries ADD COLUMN redirectTarget TEXT")
                // 旧版本的解析不识别 @@@LINK=：已解析的重定向词条被当成了空释义。
                // 标记为未解析，首次查词/学习时按新规则重新识别（按需、不阻塞启动）。
                db.execSQL("UPDATE entries SET contentParsed = 0")
            }
        }

        private val MIGRATIONS: Array<Migration> =
            arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)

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
