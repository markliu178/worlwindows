package worlwindow.app.data.local.entity

import androidx.room.ColumnInfo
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
    /** 当日目标队列中已完成的不同单词数（a）。 */
    val completedCount: Int = 0,
    /** 补充学习数量（当日累计）。 */
    val extraCount: Int = 0,
    /** 当日操作记录 JSON，用于撤回与结算。 */
    val operationsJson: String = "[]",
    /** 当日目标队列（wordKey，换行分隔）。第 5 层新增。 */
    @ColumnInfo(defaultValue = "") val goalWords: String = "",
    /** 顶部 b = 每日新学目标 + 当天到期复习总数。第 5 层新增。 */
    @ColumnInfo(defaultValue = "0") val plannedTotal: Int = 0,
    /** 完成弹窗是否已展示（仅一次）。第 5 层新增。 */
    @ColumnInfo(defaultValue = "0") val completionCelebrated: Boolean = false,
    val sourceDictionaryId: String? = null,
    val settled: Boolean = false,
    val updatedAt: Long = 0,
    /** 卡片口径进度：已完成卡片数（与卡片页顶部进度一致）。 */
    @ColumnInfo(defaultValue = "0") val cardDone: Int = 0,
    /** 卡片口径进度：队列卡片总数（含动态重现卡）。 */
    @ColumnInfo(defaultValue = "0") val cardTotal: Int = 0,
)
