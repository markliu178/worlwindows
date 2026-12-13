package worlwindow.app.engine

/**
 * 每日会话管理。
 *
 * 第 1 层：接口。
 * 第 5 层：目标卡统计、完成判定、00:00 结算、中断缓存、补充学习计数。
 */
class SessionManager {

    suspend fun settleIfNeeded(todayEpochDay: Long): Unit =
        TODO("L5: 结算未完成的昨日会话；跨日缓存作废")

    suspend fun isDailyGoalCompleted(todayEpochDay: Long): Boolean =
        TODO("L5: 所有目标卡最后一次操作不是“不认识”且当日重现队列清空")
}
