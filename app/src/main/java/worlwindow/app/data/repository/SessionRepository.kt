package worlwindow.app.data.repository

import worlwindow.app.data.local.dao.DailySessionDao
import worlwindow.app.data.local.entity.DailySessionEntity

/**
 * 每日学习记录仓库。
 *
 * 第 1 层：基础读写。
 * 第 5 层：目标生成、进度统计、00:00 结算、跨日缓存作废。
 */
class SessionRepository(
    private val dailySessionDao: DailySessionDao,
) {
    suspend fun find(epochDay: Long): DailySessionEntity? = dailySessionDao.find(epochDay)

    suspend fun upsert(session: DailySessionEntity) = dailySessionDao.upsert(session)

    suspend fun findUnsettledBefore(epochDay: Long): List<DailySessionEntity> =
        dailySessionDao.findUnsettledBefore(epochDay)
}
