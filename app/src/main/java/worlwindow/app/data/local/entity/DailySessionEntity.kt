package worlwindow.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 每日学习记录。
 *
 * 需求 2.8 / 六：日期、当日目标、已完成数量、补充学习数量、当日操作记录、来源词典。
 */
@Entity(tableName = "daily_sessions")
data class DailySessionEntity(
    /** 本地日期（EpochDay）。 */
    @PrimaryKey val dateEpochDay: Long,
    val newTarget: Int = 0,
    /** 当日目标队列中已完成的不同单词数。 */
    val completedCount: Int = 0,
    /** 补充学习数量。 */
    val extraCount: Int = 0,
    /** 当日目标词队列（wordKey 列表的 JSON），用于杀进程恢复与结算判定。 */
    val targetWordsJson: String = "[]",
    /** 当日操作记录 JSON，用于撤回与结算。 */
    val operationsJson: String = "[]",
    val sourceDictionaryId: String? = null,
    val settled: Boolean = false,
    /** 每日目标完成弹窗当日是否已展示（每天只弹一次）。 */
    val completionPopupShown: Boolean = false,
    val updatedAt: Long = 0,
)
