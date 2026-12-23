package worlwindow.app.data.repository

import androidx.room.withTransaction
import worlwindow.app.backup.BackupWordProgress
import worlwindow.app.backup.ProgressMerger
import worlwindow.app.data.local.AppDatabase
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
 * 第 11 层：备份合并——在同一事务内按单词批量合并导入（不覆盖）。
 */
class ProgressRepository(
    private val progressDao: ProgressDao,
    private val database: AppDatabase? = null,
) : WordProgressStore {

    /** 在数据库事务内执行 [block]（备份导入需要同时合并进度与每日记录）。 */
    suspend fun <T> withTransaction(block: suspend () -> T): T =
        if (database != null) database.withTransaction { block() } else block()

    /**
     * 第 11 层：合并导入单词进度（需求 十三.4），调用方负责事务。
     *
     * @return 合并涉及的单词数（去重后）与本机原本没有、由备份新增的单词数。
     */
    suspend fun mergeWords(incoming: List<BackupWordProgress>): Pair<Int, Int> {
        if (incoming.isEmpty()) return 0 to 0
        val byKey = incoming.associateBy { it.wordKey }
        val existing = byKey.keys.chunked(500)
            .flatMap { chunk -> progressDao.findByKeys(chunk) }
            .associateBy { it.wordKey }
        var added = 0
        val merged = byKey.values.map { word ->
            val local = existing[word.wordKey]?.toSnapshot()
            if (local == null) added += 1
            ProgressMerger.mergeWord(local, word)
        }
        // 以 SQLite 变量上限为界分批写入。
        merged.chunked(500).forEach { chunk ->
            progressDao.upsertAll(chunk.map { it.toEntity() })
        }
        return merged.size to added
    }

    suspend fun find(wordKey: String): GlobalWordProgressEntity? = progressDao.find(wordKey)

    /** 批量读取进度（快照/清理前确认用）。 */
    suspend fun findByKeys(wordKeys: Collection<String>): List<GlobalWordProgressEntity> =
        wordKeys.distinct().chunked(500).flatMap { chunk -> progressDao.findByKeys(chunk) }

    /** 批量删除进度（筛选器收紧后不再符合条件的单词）。 */
    suspend fun deleteByKeys(wordKeys: Collection<String>) {
        wordKeys.distinct().chunked(500).forEach { chunk -> progressDao.deleteByKeys(chunk) }
    }

    suspend fun dueOn(epochDay: Long): List<GlobalWordProgressEntity> = progressDao.dueOn(epochDay)

    suspend fun upsert(progress: GlobalWordProgressEntity) = progressDao.upsert(progress)

    suspend fun countEverMarkedVeryFamiliar(): Long = progressDao.countEverMarkedVeryFamiliar()

    suspend fun getAll(): List<GlobalWordProgressEntity> = progressDao.getAll()

    /** 当天到期复习词（wordKey，全局维度）。 */
    suspend fun dueWordKeys(epochDay: Long): List<String> =
        progressDao.dueOn(epochDay).map { it.wordKey }

    /** 学习进度版本（缓存失效用）：任何进度变化都会得到新值。 */
    suspend fun progressRevision(): String = progressDao.revision()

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
                efactor = snapshot.efactor,
                intervalDays = snapshot.intervalDays,
                errorCount = snapshot.errorCount,
                reviewCount = snapshot.reviewCount,
                lastRating = snapshot.lastRating,
                lastReviewedAt = snapshot.lastReviewedAt,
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

    /** 清除学习进度：删除全部单词进度（由“清除进度”入口在事务外调用）。 */
    suspend fun clearAll() = progressDao.clearAll()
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
    efactor = efactor,
    intervalDays = intervalDays,
    errorCount = errorCount,
    reviewCount = reviewCount,
    lastRating = lastRating,
    lastReviewedAt = lastReviewedAt,
)

/** engine 快照 → Room 实体（备份合并批量写入用，第 11 层）。 */
internal fun WordProgressSnapshot.toEntity() = GlobalWordProgressEntity(
    wordKey = wordKey,
    displayWord = displayWord.ifBlank { wordKey },
    familiarity = familiarity,
    nextReviewEpochDay = nextReviewEpochDay,
    remainingToday = remainingToday,
    lastAction = lastAction,
    lastActionEpochDay = lastActionEpochDay,
    everMarkedVeryFamiliar = everMarkedVeryFamiliar,
    updatedAt = updatedAt,
    efactor = efactor,
    intervalDays = intervalDays,
    errorCount = errorCount,
    reviewCount = reviewCount,
    lastRating = lastRating,
    lastReviewedAt = lastReviewedAt,
)
