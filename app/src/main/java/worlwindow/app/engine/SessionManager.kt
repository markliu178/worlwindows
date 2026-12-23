package worlwindow.app.engine

import kotlin.random.Random

/**
 * 每日会话管理（需求 六 全部）。
 *
 * 职责：当日目标会话生成与恢复、00:00 结算、未完成卡次日转复习、
 * 补充学习批次、词典 x/y 与筛选统计。
 * 数据访问经 [StudyDataProvider] / [DailySessionStore] 注入（跨层契约 5.4）。
 * 当日计划的复习上限与混合方式由 UI 从设置传入 [ensureTodayPlan]。
 */
class SessionManager(
    private val data: StudyDataProvider,
    private val sessions: DailySessionStore,
    private val queueEngine: StudyQueueEngine = StudyQueueEngine(),
) {

    /**
     * 结算检查（需求 六.6–6.7、六.9、十六.9）。
     *
     * 00:00 未完成的会话自动结算，不可补学：
     * - 昨日已操作但未完成的目标卡：复习日期提前到次日，次日作为复习优先处理，
     *   不占次日新学目标；
     * - 已完成的目标卡（如已标记“很熟悉”、当日重现已清空）：保持 SM-2 排期不变，
     *   不能因为整场会话没学完就被拉回次日；
     * - 完全未操作的目标卡：不产生进度，仍算“从未学过”，继续进入新学池。
     *
     * 无后台权限时，由 UI 在前台到点或下次打开应用时调用（需求 六.6）。
     */
    suspend fun settleIfNeeded(todayEpochDay: Long) {
        val unsettled = sessions.unsettledBefore(todayEpochDay)
        if (unsettled.isEmpty()) return
        val progressByWord = data.allProgress().associateBy { it.wordKey }
        for (session in unsettled) {
            val operatedWords = session.goalWords.filter { word ->
                val snapshot = progressByWord[word] ?: return@filter false
                snapshot.lastActionEpochDay == session.dateEpochDay &&
                    !DailyGoalEvaluator.isWordCompleted(snapshot, session.dateEpochDay)
            }
            if (operatedWords.isNotEmpty()) {
                data.pullReviewForward(operatedWords, session.dateEpochDay + 1)
            }
            sessions.saveSession(session.copy(settled = true))
        }
    }

    /**
     * 取当日会话；不存在、词典已切换或 [forceRegenerate] 时生成新计划。
     *
     * 当日已存在且未被要求重建时保持原目标队列：
     * 学习中断的恢复沿用原队列，不因设置变化重建（需求 六.8）。
     * [forceRegenerate] 由 UI 在“当日尚未开始学习（无目标缓存且无完成记录）”时传入，
     * 保证修改筛选器/目标后，未开始的当日队列按最新设置生成。
     */
    suspend fun ensureTodayPlan(
        todayEpochDay: Long,
        dictionaryId: String,
        newTarget: Int,
        filter: SmartFilter,
        order: StudyOrder,
        random: Random,
        forceRegenerate: Boolean = false,
        reviewLimit: Int = 0,
        mixOrder: StudyMixOrder = StudyMixOrder.REVIEW_FIRST,
    ): SessionSnapshot {
        val existing = sessions.findSession(todayEpochDay)
        if (existing != null && existing.sourceDictionaryId == dictionaryId && !forceRegenerate) {
            return existing
        }
        val words = data.dictionaryWordKeys(dictionaryId)
        val progress = data.allProgress().associateBy { it.wordKey }
        val due = data.dueWordKeys(todayEpochDay).toHashSet()
        val plan = queueEngine.buildDayPlan(
            dictionaryWordKeys = words,
            progress = progress,
            dueWordKeys = due,
            newTarget = newTarget,
            filter = filter,
            order = order,
            random = random,
            reviewLimit = reviewLimit,
            mixOrder = mixOrder,
        )
        val snapshot = SessionSnapshot(
            dateEpochDay = todayEpochDay,
            newTarget = newTarget,
            goalWords = plan.goalWords,
            plannedTotal = plan.plannedTotal,
            sourceDictionaryId = dictionaryId,
        )
        sessions.saveSession(snapshot)
        return snapshot
    }

    /** 今日会话快照（可能不存在）。 */
    suspend fun todaySnapshot(todayEpochDay: Long): SessionSnapshot? =
        sessions.findSession(todayEpochDay)

    /** 刷新当日完成状态：重算 a 并落库，返回最新快照。 */
    suspend fun refreshCompletion(snapshot: SessionSnapshot, todayEpochDay: Long): SessionSnapshot {
        val progress = data.allProgress().associateBy { it.wordKey }
        val completed = DailyGoalEvaluator.countCompleted(snapshot.goalWords, progress, todayEpochDay)
        if (completed == snapshot.completedCount) return snapshot
        val updated = snapshot.copy(completedCount = completed)
        sessions.saveSession(updated)
        return updated
    }

    /**
     * 筛选器收紧后从当日目标队列移除被删除进度的单词，并重算完成数。
     * 词表/进度的删除由调用方完成；这里只保证会话快照不再引用它们。
     */
    suspend fun removeWordsFromToday(
        todayEpochDay: Long,
        wordKeys: Collection<String>,
    ): SessionSnapshot? {
        val session = sessions.findSession(todayEpochDay) ?: return null
        if (wordKeys.isEmpty()) return session
        val removed = wordKeys.toSet()
        val goalWords = session.goalWords.filterNot { it in removed }
        if (goalWords.size == session.goalWords.size) return session
        val updated = session.copy(goalWords = goalWords, plannedTotal = goalWords.size)
        sessions.saveSession(updated)
        return refreshCompletion(updated, todayEpochDay)
    }

    /** 每日目标是否完成（需求 六.4）。 */
    suspend fun isGoalCompleted(snapshot: SessionSnapshot, todayEpochDay: Long): Boolean {
        val progress = data.allProgress().associateBy { it.wordKey }
        return DailyGoalEvaluator.isGoalCompleted(snapshot.goalWords, progress, todayEpochDay)
    }

    /**
     * 标记完成弹窗已展示（仅一次，需求 六.5）。
     *
     * 基于库里最新的会话只改这一个标记：调用方手里的快照可能已过期（如卡片页进入时
     * 缓存的那份），整行保存会把学习过程中写入的卡片进度 a/b 冲回旧值。
     */
    suspend fun markCelebrated(epochDay: Long): SessionSnapshot? {
        val latest = sessions.findSession(epochDay) ?: return null
        if (latest.completionCelebrated) return latest
        val updated = latest.copy(completionCelebrated = true)
        sessions.saveSession(updated)
        return updated
    }

    /**
     * “再学一些”（需求 五.10、六.11）：生成补充学习批次并累计当日补充数量。
     * 可反复点击，无“完成”设定；每次都更新单词进度与复习计划（由第 6 层操作执行）。
     */
    suspend fun startExtraStudy(
        snapshot: SessionSnapshot,
        dictionaryId: String,
        count: Int,
        filter: SmartFilter,
        order: StudyOrder,
        random: Random,
    ): Pair<SessionSnapshot, List<String>> {
        val words = data.dictionaryWordKeys(dictionaryId)
        val progress = data.allProgress().associateBy { it.wordKey }
        val batch = queueEngine.buildExtraQueue(
            words, progress, snapshot.goalWords, count, filter, order, random,
        )
        val updated = snapshot.copy(extraCount = snapshot.extraCount + batch.size)
        sessions.saveSession(updated)
        return updated to batch
    }

    /**
     * 设置里的新学数量即时作用于今天的队列。
     *
     * - 调大：按筛选条件补入未学新词，追加到目标队列末尾；
     * - 调小：从队尾移除尚未开始（没有任何进度）的新词，已学过的词不动；
     * - 目标已完成时只同步 [SessionSnapshot.newTarget]，不重新打开已完成的每日目标。
     *
     * 返回实际增删的目标词，调用方据此同步当天学习缓存；null 表示数量未变化。
     */
    suspend fun adjustTodayNewTarget(
        session: SessionSnapshot,
        requestedTarget: Int,
        filter: SmartFilter,
        order: StudyOrder,
        random: Random,
    ): NewTargetAdjustment? {
        if (session.newTarget == requestedTarget) return null
        val progress = data.allProgress().associateBy { it.wordKey }
        if (DailyGoalEvaluator.isGoalCompleted(session.goalWords, progress, session.dateEpochDay)) {
            val updated = session.copy(newTarget = requestedTarget)
            sessions.saveSession(updated)
            return NewTargetAdjustment(updated)
        }

        val goalWords = session.goalWords.toMutableList()
        val added = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val delta = requestedTarget - session.newTarget
        if (delta > 0) {
            val dictionaryId = session.sourceDictionaryId ?: return null
            val words = data.dictionaryWordKeys(dictionaryId)
            // 与“再学一些”同一选词规则：筛选通过、全局未学、且不在目标队列中。
            added += queueEngine.buildExtraQueue(
                words, progress, goalWords, delta, filter, order, random,
            )
            goalWords += added
        } else {
            var remaining = -delta
            for (index in goalWords.indices.reversed()) {
                if (remaining == 0) break
                val word = goalWords[index]
                if (progress[word] == null) {
                    removed += word
                    goalWords.removeAt(index)
                    remaining--
                }
            }
        }

        val updated = session.copy(
            goalWords = goalWords,
            newTarget = requestedTarget,
            // 还没进过卡片页时顶部 b 用实际队列长度。
            plannedTotal = goalWords.size,
        )
        sessions.saveSession(updated)
        return NewTargetAdjustment(updated, added, removed)
    }

    /**
     * 本次补充学习中操作过的不同单词数（需求 六.12 的 X）。
     * 杀进程后没有本次批次记录，自然不提示。
     */
    suspend fun countExtraOperated(batch: List<String>, todayEpochDay: Long): Int {
        if (batch.isEmpty()) return 0
        val progress = data.allProgress().associateBy { it.wordKey }
        return batch.distinct().count { word ->
            val snapshot = progress[word]
            snapshot != null && snapshot.lastActionEpochDay == todayEpochDay
        }
    }

    /** 当前词典 x/y 统计（需求 三.5、十六.6）。 */
    suspend fun studyStats(dictionaryId: String, filter: SmartFilter): DictionaryStudyStats {
        val words = data.dictionaryWordKeys(dictionaryId)
        val progress = data.allProgress().associateBy { it.wordKey }
        return queueEngine.evaluateStats(words, progress, filter)
    }

    /** 学习进度版本：筛选统计缓存据此失效（学习后数字立即更新）。 */
    suspend fun progressRevision(): String = data.progressRevision()

    /** 每本词典的“剩余 X / 共 Y”统计（需求 五.5、十六.10）。 */
    suspend fun filterStatsForAll(
        filter: SmartFilter,
    ): List<Pair<DictionaryRef, DictionaryStudyStats>> =
        data.readyDictionaries().map { ref -> ref to studyStats(ref.id, filter) }
}

/** 新学数量调整结果：更新后的会话与实际增删的目标词（用于同步学习缓存）。 */
data class NewTargetAdjustment(
    val session: SessionSnapshot,
    val added: List<String> = emptyList(),
    val removed: List<String> = emptyList(),
)
