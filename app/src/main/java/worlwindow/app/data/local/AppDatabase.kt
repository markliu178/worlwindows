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
 * 词典重命名：version = 7，dictionaries 增加 sourceName（MDX 原始名，用于识别同一本词典），
 *          name 变为可编辑的显示名；旧数据 sourceName = name。
 * 查词性能：version = 8，entries 的 dictionaryId / wordFolded 单列索引合并为
 *          (dictionaryId, wordFolded) 复合索引，精确与前缀查询都走同一棵 B 树。
 * 解析规则更新：version = 9，表结构不变；旧词条标记为未解析，按新的音标结构提取与
 *          软关联（Refer to X）规则重新解析；旧默认字距设置一并重置。
 * 释义与引用再解析：version = 10，表结构不变；分行引用合并、释义清洗、@@@LINK= 跟随
 *          规则更新，旧词条再次标记为未解析。
 * SM-2 学习算法：version = 11，word_progress 增加 EF / 间隔 / 错误数 / 复习次数 /
 *          最近评价字段；按需求“全部重置”，迁移时清空单词进度与每日记录
 *          （词典与设置保留）。
 * 卡片口径进度：version = 12，daily_sessions 增加 cardDone / cardTotal，
 *          学习 Tab 与卡片页统一显示“已完成卡片 / 队列卡片总数”。
 * 派生词音频归属：version = 13，entries 增加 soundRefsByWordJson，
 *          跳转别名优先使用自己的音频；旧词条标记为未解析，按需回读 MDX 补齐。
 * 派生词音标归属：version = 14，entries 增加 phoneticsByWordJson，
 *          跳转别名显示自己的音标；旧词条标记为未解析，按需回读 MDX 补齐。
 * 例句音频：version = 15，entries 增加 exampleAudioJson（例句 → sound://），
 *          旧词条标记为未解析，按需回读 MDX 补齐。
 * 例句提取规则更新：version = 16，表结构不变；例句改为按最窄单元提取、
 *          中文翻译按结构移除、音频只归属同一单元，旧词条标记为未解析。
 * 内容筛选（跳转词 / 无中文）：version = 17，entries 增加 contentFlags
 *          （已检查 / 跳转 / 含中文）；旧词条默认为未检查，按需分批检查。
 */
@Database(
    entities = [
        DictionaryEntity::class,
        EntryEntity::class,
        GlobalWordProgressEntity::class,
        DailySessionEntity::class,
        SettingEntity::class,
    ],
    version = 17,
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

        /** 词典重命名：记录导入时的原始名，`name` 从此可由用户修改。 */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE dictionaries ADD COLUMN sourceName TEXT NOT NULL DEFAULT ''",
                )
                // 旧数据的显示名即原始名（用户此前无法改名），直接回填。
                db.execSQL("UPDATE dictionaries SET sourceName = name")
            }
        }

        /**
         * 查词性能：两个单列索引合并为复合索引。
         *
         * 复合索引的最左列就是 dictionaryId，原单列索引的所有用途都被覆盖；
         * 前缀查询 `wordFolded >= ? AND < ?` 也因此可以在目标区间内顺序扫描。
         */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS index_entries_dictionaryId")
                db.execSQL("DROP INDEX IF EXISTS index_entries_wordFolded")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_entries_dictionaryId_wordFolded " +
                        "ON entries (dictionaryId, wordFolded)",
                )
            }
        }

        /**
         * 音标与软关联解析规则更新：表结构不变，旧词条标记为未解析，
         * 首次查词/学习时按新规则回读 MDX（英式音标结构提取、Refer to X 跟随）。
         * 单词字距若仍是旧默认值 0.12em，则删除设置恢复为新默认；手动调过的值保留。
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE entries SET contentParsed = 0")
                db.execSQL(
                    "DELETE FROM settings " +
                        "WHERE key = 'appearance.word_letter_spacing_em' AND value = '0.12'",
                )
            }
        }

        /**
         * 释义与引用解析规则更新：表结构不变。
         * 旧词条重新按需解析（分行引用合并、释义清洗、@@@LINK= 跟随）。
         */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE entries SET contentParsed = 0")
            }
        }

        /**
         * SM-2 学习算法：新增长期记忆参数列。
         *
         * 按用户选择“全部重置”：清空单词进度与每日记录，旧熟悉度不再迁移；
         * 词典、设置、发音库与外观保持不变。学习会话缓存由 AppContainer 在
         * 算法版本升级时一并清除。
         */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE word_progress ADD COLUMN efactor REAL NOT NULL DEFAULT 2.5")
                db.execSQL("ALTER TABLE word_progress ADD COLUMN intervalDays INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE word_progress ADD COLUMN errorCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE word_progress ADD COLUMN reviewCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE word_progress ADD COLUMN lastRating TEXT")
                db.execSQL("ALTER TABLE word_progress ADD COLUMN lastReviewedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("DELETE FROM word_progress")
                db.execSQL("DELETE FROM daily_sessions")
            }
        }

        /** 卡片口径进度：每日记录保存当前队列的已完成数 / 总数。 */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE daily_sessions ADD COLUMN cardDone INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE daily_sessions ADD COLUMN cardTotal INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * 派生词音频归属：词条保存“单词 → sound:// 引用”的分组。
         * 旧词条没有归属信息，标记为未解析，首次查词/学习时回读 MDX 重新生成。
         */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE entries ADD COLUMN soundRefsByWordJson " +
                        "TEXT NOT NULL DEFAULT '{}'",
                )
                db.execSQL("UPDATE entries SET contentParsed = 0")
            }
        }

        /**
         * 派生词音标归属：词条保存“单词 → 音标”的分组。
         * 旧词条没有归属信息，标记为未解析，首次查词/学习时回读 MDX 重新生成。
         */
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE entries ADD COLUMN phoneticsByWordJson " +
                        "TEXT NOT NULL DEFAULT '{}'",
                )
                db.execSQL("UPDATE entries SET contentParsed = 0")
            }
        }

        /**
         * 例句音频：保存“例句文本 → sound:// 引用”。
         * 旧词条没有该映射，标记为未解析，首次查词/学习时回读 MDX 重新生成。
         */
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE entries ADD COLUMN exampleAudioJson " +
                        "TEXT NOT NULL DEFAULT '{}'",
                )
                db.execSQL("UPDATE entries SET contentParsed = 0")
            }
        }

        /**
         * 例句提取规则更新：表结构不变。
         * 旧词条按旧规则缓存了例句与音频映射，标记为未解析，首次查词/学习时重新生成。
         */
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE entries SET contentParsed = 0")
            }
        }

        /**
         * 内容筛选：词条增加检查结论位图（已检查 / 跳转 / 含中文）。
         * 旧词条默认未检查，由学习页按需分批检查并写回。
         */
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE entries ADD COLUMN contentFlags INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        private val MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
        )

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
