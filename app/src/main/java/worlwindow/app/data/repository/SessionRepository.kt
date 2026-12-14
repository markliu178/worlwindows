package worlwindow.app.data.repository

import worlwindow.app.data.local.dao.DailySessionDao
import worlwindow.app.data.local.entity.DailySessionEntity
import worlwindow.app.engine.DailySessionStore
import worlwindow.app.engine.SessionSnapshot

/**
 * 每日学习记录仓库。
 *
 * 第 1 层：基础读写。
 * 第 5 层：实现 [DailySessionStore]，为 engine 提供当日目标队列、
 * a/b 计数、完成弹窗标记、00:00 结算的数据访问。
 */
class SessionRepository(
    private val dailySessionDao: DailySessionDao,
) : DailySessionStore {

    suspend fun find(epochDay: Long): DailySessionEntity? = dailySessionDao.find(epochDay)

    suspend fun upsert(session: DailySessionEntity) = dailySessionDao.upsert(session)

    suspend fun findUnsettledBefore(epochDay: Long): List<DailySessionEntity> =
        dailySessionDao.findUnsettledBefore(epochDay)

    // ------------------------------------------- DailySessionStore（第 5 层）

    override suspend fun findSession(epochDay: Long): SessionSnapshot? =
        find(epochDay)?.toSnapshot()

    /**
     * 保存会话快照。当日操作记录（operationsJson）由第 6 层维护，
     * 此处保留既有记录，避免覆盖丢失。
     */
    override suspend fun saveSession(snapshot: SessionSnapshot) {
        val existing = find(snapshot.dateEpochDay)
        dailySessionDao.upsert(snapshot.toEntity(existing?.operationsJson ?: "[]"))
    }

    override suspend fun unsettledBefore(epochDay: Long): List<SessionSnapshot> =
        findUnsettledBefore(epochDay).map { it.toSnapshot() }
}

/** 目标队列以换行分隔存储（wordKey 归一化后不含换行）。 */
private fun DailySessionEntity.toSnapshot(): SessionSnapshot = SessionSnapshot(
    dateEpochDay = dateEpochDay,
    newTarget = newTarget,
    goalWords = goalWords.lines().filter { it.isNotBlank() },
    plannedTotal = plannedTotal,
    completedCount = completedCount,
    extraCount = extraCount,
    completionCelebrated = completionCelebrated,
    sourceDictionaryId = sourceDictionaryId,
    settled = settled,
)

private fun SessionSnapshot.toEntity(operationsJson: String): DailySessionEntity =
    DailySessionEntity(
        dateEpochDay = dateEpochDay,
        newTarget = newTarget,
        completedCount = completedCount,
        extraCount = extraCount,
        operationsJson = operationsJson,
        goalWords = goalWords.joinToString("\n"),
        plannedTotal = plannedTotal,
        completionCelebrated = completionCelebrated,
        sourceDictionaryId = sourceDictionaryId,
        settled = settled,
    )
