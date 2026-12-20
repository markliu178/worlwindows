package worlwindow.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 全局单词进度。
 *
 * 需求 2.8 / 四.8：按单词文本全局共享，不以词典为主键。
 */
@Entity(tableName = "word_progress")
data class GlobalWordProgressEntity(
    /** 归一化后的单词（小写、去首尾空白）。 */
    @PrimaryKey val wordKey: String,
    /** 用于展示的原始单词文本。 */
    val displayWord: String,
    /** 熟悉度，初始 0，可为负。 */
    val familiarity: Int = 0,
    /** 下次复习日期（EpochDay），0 表示未安排。 */
    val nextReviewEpochDay: Long = 0,
    /** 当日剩余重现次数。 */
    val remainingToday: Int = 0,
    /** 最后一次操作：KNOWN / UNKNOWN / VERY_FAMILIAR / QUICK_LEARN。 */
    val lastAction: String? = null,
    /** 最近一次操作发生在本地哪一天（EpochDay）；0 表示从未操作。第 5 层新增。 */
    @ColumnInfo(defaultValue = "0") val lastActionEpochDay: Long = 0,
    val everMarkedVeryFamiliar: Boolean = false,
    val updatedAt: Long = 0,
    // ---------------------------------------------------- SM-2 长期记忆参数（v11）
    /** SM-2 难度因子，默认 2.5，范围 1.3–3.0。 */
    @ColumnInfo(defaultValue = "2.5") val efactor: Double = 2.5,
    /** 当前复习间隔（天）。 */
    @ColumnInfo(defaultValue = "0") val intervalDays: Int = 0,
    /** 累计遗忘次数（难词判定依据）。 */
    @ColumnInfo(defaultValue = "0") val errorCount: Int = 0,
    /** 成功复习次数。 */
    @ColumnInfo(defaultValue = "0") val reviewCount: Int = 0,
    /** 最近一次评价：KNOWN / UNKNOWN / VERY_FAMILIAR / QUICK_LEARN。 */
    val lastRating: String? = null,
    /** 最近一次复习时刻（毫秒时间戳）。 */
    @ColumnInfo(defaultValue = "0") val lastReviewedAt: Long = 0,
)
