package worlwindow.app.data.repository

import worlwindow.app.data.local.dao.ProgressDao
import worlwindow.app.data.local.entity.GlobalWordProgressEntity
import worlwindow.app.engine.WordProgressSnapshot
import worlwindow.app.engine.WordProgressStore

/**
 * 全局单词进度仓库。进度按单词文本全局共享，不以词典为主键（需求 四.8）。
 *
 * 第 1 层：基础读写。
 * 第 5 层：到期复习词、结算时未完成卡提前复习。
 * 第 6 层：实现 [WordProgressStore]，熟悉度更新、当日重现、复习计划、
 * 撤回全部由学习引擎（StudySessionController）经本仓库落库。
 */
class ProgressRepository(
    private val progressDao: ProgressDao,
) : WordProgressStore {

    suspend fun find(wordKey: String): GlobalWordProgressEntity? = progressDao.find(wordKey)

    suspend fun dueOn(epochDay: Long): List<GlobalWordProgressEntity> = progressDao.dueOn(epochDay)

    suspend fun upsert(progress: GlobalWordProgressEntity) = progressDao.upsert(progress)

    suspend fun countEverMarkedVeryFamiliar(): Long = progressDao.countEverMarkedVeryFamiliar()

    suspend fun getAll(): List<GlobalWordProgressEntity> = progressDao.getAll()

    /** 当天到期复习词（wordKey，全局维度）。 */
    suspend fun dueWordKeys(epochDay: Long): List<String> =
        progressDao.dueOn(epochDay).map { it.wordKey }

    /**
     * 结算：把 [wordKeys] 的复习日期提前到 [epochDay]
     * （仅当当前未安排或更晚时生效），用于“昨日未完成卡次日算复习”。
     */
    suspend fun pullReviewForward(wordKeys: Collection<String>, epochDay: Long) {
        if (wordKeys.isEmpty()) return
        progressDao.pullReviewForward(wordKeys.toList(), epochDay)
    }

    // ------------------------------------------- WordProgressStore（第 6 层）

    override suspend fun findProgress(wordKey: String): WordProgressSnapshot? =
        progressDao.find(wordKey)?.toSnapshot()

    override suspend fun progressFor(wordKeys: Collection<String>): List<WordProgressSnapshot> {
        if (wordKeys.isEmpty()) return emptyList()
        // SQLite 变量上限保护：分批查询。
        return wordKeys.distinct().chunked(500)
            .flatMap { chunk -> progressDao.findByKeys(chunk) }
            .map { it.toSnapshot() }
    }

    override suspend fun saveProgress(snapshot: WordProgressSnapshot) {
        val existing = progressDao.find(snapshot.wordKey)
        progressDao.upsert(
            GlobalWordProgressEntity(
                wordKey = snapshot.wordKey,
                displayWord = snapshot.displayWord.ifBlank {
                    existing?.displayWord ?: snapshot.wordKey
                },
                familiarity = snapshot.familiarity,
                nextReviewEpochDay = snapshot.nextReviewEpochDay,
                remainingToday = snapshot.remainingToday,
                lastAction = snapshot.lastAction,
                lastActionEpochDay = snapshot.lastActionEpochDay,
                everMarkedVeryFamiliar = snapshot.everMarkedVeryFamiliar,
                updatedAt = snapshot.updatedAt,
            ),
        )
    }

    override suspend fun restoreProgress(wordKey: String, snapshot: WordProgressSnapshot?) {
        if (snapshot == null) {
            // 操作前从未学过：撤回后回到“无进度”状态。
            progressDao.delete(wordKey)
        } else {
            saveProgress(snapshot)
        }
    }
}

/** Room 实体 → engine 快照。 */
fun GlobalWordProgressEntity.toSnapshot() = WordProgressSnapshot(
    wordKey = wordKey,
    familiarity = familiarity,
    nextReviewEpochDay = nextReviewEpochDay,
    remainingToday = remainingToday,
    lastAction = lastAction,
    lastActionEpochDay = lastActionEpochDay,
    everMarkedVeryFamiliar = everMarkedVeryFamiliar,
    displayWord = displayWord,
    updatedAt = updatedAt,
)
