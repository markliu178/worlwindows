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
)
