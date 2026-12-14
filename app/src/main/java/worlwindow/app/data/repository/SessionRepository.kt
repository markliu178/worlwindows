package worlwindow.app.data.repository

import org.json.JSONArray
import org.json.JSONObject
import worlwindow.app.data.local.dao.DailySessionDao
import worlwindow.app.data.local.entity.DailySessionEntity
import worlwindow.app.engine.DailySessionStore
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyAction
import worlwindow.app.engine.StudyMode
import worlwindow.app.engine.StudyOperationEntry
import worlwindow.app.engine.StudyOperationLog

/**
 * 每日学习记录仓库。
 *
 * 第 1 层：基础读写。
 * 第 5 层：实现 [DailySessionStore]，为 engine 提供当日目标队列、
 * a/b 计数、完成弹窗标记、00:00 结算的数据访问。
 * 第 6 层：实现 [StudyOperationLog]，维护当日操作记录（operationsJson），
 * 撤回时把对应记录标记为已撤回（保留痕迹，便于排查与备份）。
 */
class SessionRepository(
    private val dailySessionDao: DailySessionDao,
) : DailySessionStore, StudyOperationLog {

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

    // ------------------------------------------- StudyOperationLog（第 6 层）

    override suspend fun appendOperation(entry: StudyOperationEntry) {
        val existing = find(entry.epochDay) ?: return
        val array = parseOperations(existing.operationsJson)
        array.put(
            JSONObject()
                .put("wordKey", entry.wordKey)
                .put("action", entry.action.name)
                .put("epochDay", entry.epochDay)
                .put("timestampMillis", entry.timestampMillis)
                .put("reappearance", entry.reappearance)
                .put("mode", entry.mode.name)
                .put("undone", entry.undone),
        )
        dailySessionDao.updateOperations(entry.epochDay, array.toString())
    }

    override suspend fun markLastOperationUndone(epochDay: Long, wordKey: String) {
        val existing = find(epochDay) ?: return
        val array = parseOperations(existing.operationsJson)
        for (index in array.length() - 1 downTo 0) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("wordKey") == wordKey && !item.optBoolean("undone")) {
                item.put("undone", true)
                dailySessionDao.updateOperations(epochDay, array.toString())
                return
            }
        }
    }

    /** 读取当日操作记录（调试用；容忍未知字段与损坏数据）。 */
    suspend fun operations(epochDay: Long): List<StudyOperationEntry> {
        val array = parseOperations(find(epochDay)?.operationsJson ?: "[]")
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    StudyOperationEntry(
                        wordKey = item.optString("wordKey"),
                        action = runCatching {
                            StudyAction.valueOf(item.optString("action"))
                        }.getOrDefault(StudyAction.KNOWN),
                        epochDay = item.optLong("epochDay", epochDay),
                        timestampMillis = item.optLong("timestampMillis"),
                        reappearance = item.optBoolean("reappearance"),
                        mode = runCatching {
                            StudyMode.valueOf(item.optString("mode"))
                        }.getOrDefault(StudyMode.GOAL),
                        undone = item.optBoolean("undone"),
                    ),
                )
            }
        }
    }

    private fun parseOperations(raw: String): JSONArray =
        runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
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
