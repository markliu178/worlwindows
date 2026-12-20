package worlwindow.app.backup

import worlwindow.app.engine.FamiliarityRules
import worlwindow.app.engine.SessionSnapshot
import worlwindow.app.engine.StudyOperationEntry

/** 合并后的每日记录：会话快照 + 操作记录（需求 十三.4“每日统计取并集，不累加”）。 */
data class MergedSession(
    val snapshot: SessionSnapshot,
    val operations: List<StudyOperationEntry>,
)

/**
 * 备份合并规则（第 11 层，需求 十三.3–13.6、跨层契约 5.5）。
 *
 * 纯函数、无 Android 依赖，便于单元测试；合并幂等：同一备份重复导入结果一致。
 *
 * - 同一单词熟悉度取较大值；
 * - 下次复习日期按合并后的较大熟悉度重新计算（以较晚一次操作日为基准，不取较晚日期）；
 * - 每日统计取并集不累加（目标词、操作记录并集，计数取较大值，标记取或）；
 * - everMarkedVeryFamiliar 取或。
 */
object ProgressMerger {

    /** 合并单个单词进度；[local] 为 null 表示本机尚无该词进度（直接采用备份值）。 */
    fun mergeWord(
        local: worlwindow.app.engine.WordProgressSnapshot?,
        incoming: BackupWordProgress,
    ): worlwindow.app.engine.WordProgressSnapshot {
        val incomingSnapshot = incoming.toSnapshot()
        if (local == null) return incomingSnapshot

        val familiarity = maxOf(local.familiarity, incoming.familiarity)
        val incomingNewer = incoming.lastActionEpochDay > local.lastActionEpochDay
        val baseDay = maxOf(local.lastActionEpochDay, incoming.lastActionEpochDay)

        // SM-2 参数：取间隔更大的一份（更成熟的记忆状态），并列时取熟悉度更高的一份。
        val incomingDominant = incoming.intervalDays > local.intervalDays ||
            (incoming.intervalDays == local.intervalDays && incoming.familiarity > local.familiarity)
        val dominantEfactor = if (incomingDominant) incoming.efactor else local.efactor
        val intervalDays = maxOf(local.intervalDays, incoming.intervalDays)
        // 旧备份没有间隔：用熟悉度阶梯补一个合理的初始间隔。
        val effectiveInterval = intervalDays.takeIf { it > 0 }
            ?: FamiliarityRules.reviewIntervalDays(familiarity)

        // 复习日期：本机记录已是最新状态时保留本机日期（含 00:00 结算提前的情况）；
        // 否则按“较晚操作日 + 间隔”重算，不直接取较晚日期。
        val nextReviewEpochDay = when {
            intervalDays == local.intervalDays && familiarity == local.familiarity && !incomingNewer ->
                local.nextReviewEpochDay
            baseDay > 0 -> baseDay + effectiveInterval
            else -> maxOf(local.nextReviewEpochDay, incoming.nextReviewEpochDay)
        }

        // 最后操作与当日剩余重现以较晚一次操作为准。
        val lastAction = if (incomingNewer) incoming.lastAction else local.lastAction
        val lastActionEpochDay = baseDay
        val remainingToday = if (incomingNewer) incoming.remainingToday else local.remainingToday

        return local.copy(
            familiarity = familiarity,
            nextReviewEpochDay = nextReviewEpochDay,
            remainingToday = remainingToday,
            lastAction = lastAction,
            lastActionEpochDay = lastActionEpochDay,
            everMarkedVeryFamiliar = local.everMarkedVeryFamiliar ||
                incoming.everMarkedVeryFamiliar,
            updatedAt = maxOf(local.updatedAt, incoming.updatedAt),
            displayWord = local.displayWord.ifBlank { incoming.displayWord },
            efactor = dominantEfactor,
            intervalDays = intervalDays,
            errorCount = maxOf(local.errorCount, incoming.errorCount),
            reviewCount = maxOf(local.reviewCount, incoming.reviewCount),
            lastRating = if (incomingNewer) incoming.lastRating else local.lastRating,
            lastReviewedAt = maxOf(local.lastReviewedAt, incoming.lastReviewedAt),
        )
    }

    /**
     * 合并每日记录；[local] 为 null 表示本机没有该日记录。
     * 操作记录按（单词、操作、时间戳、模式）去重取并集，同一记录的 undone 取或。
     */
    fun mergeSession(
        local: SessionSnapshot?,
        localOperations: List<StudyOperationEntry>,
        incoming: BackupDailySession,
    ): MergedSession {
        val incomingOperations = incoming.operations.map { it.toEntry() }
        if (local == null) {
            return MergedSession(
                snapshot = SessionSnapshot(
                    dateEpochDay = incoming.dateEpochDay,
                    newTarget = incoming.newTarget,
                    goalWords = incoming.goalWords,
                    plannedTotal = incoming.plannedTotal,
                    completedCount = incoming.completedCount,
                    extraCount = incoming.extraCount,
                    completionCelebrated = incoming.completionCelebrated,
                    sourceDictionaryId = incoming.sourceDictionaryId,
                    settled = incoming.settled,
                ),
                operations = incomingOperations,
            )
        }

        val goalWords = (local.goalWords + incoming.goalWords).distinct()
        val operations = LinkedHashMap<String, StudyOperationEntry>()
        localOperations.forEach { entry ->
            operations[key(entry)] = entry
        }
        incomingOperations.forEach { entry ->
            val existing = operations[key(entry)]
            operations[key(entry)] = if (existing == null) {
                entry
            } else {
                existing.copy(undone = existing.undone || entry.undone)
            }
        }

        return MergedSession(
            snapshot = local.copy(
                newTarget = maxOf(local.newTarget, incoming.newTarget),
                goalWords = goalWords,
                plannedTotal = maxOf(local.plannedTotal, incoming.plannedTotal),
                completedCount = maxOf(local.completedCount, incoming.completedCount),
                extraCount = maxOf(local.extraCount, incoming.extraCount),
                completionCelebrated = local.completionCelebrated || incoming.completionCelebrated,
                settled = local.settled || incoming.settled,
            ),
            operations = operations.values.toList(),
        )
    }

    private fun key(entry: StudyOperationEntry): String =
        "${entry.wordKey}\u0000${entry.action.name}\u0000${entry.timestampMillis}\u0000${entry.mode.name}"

    private fun BackupWordProgress.toSnapshot() = worlwindow.app.engine.WordProgressSnapshot(
        wordKey = wordKey,
        displayWord = displayWord,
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

    private fun BackupOperation.toEntry(): StudyOperationEntry = StudyOperationEntry(
        wordKey = wordKey,
        action = runCatching { worlwindow.app.engine.StudyAction.valueOf(action) }
            .getOrDefault(worlwindow.app.engine.StudyAction.KNOWN),
        epochDay = epochDay,
        timestampMillis = timestampMillis,
        reappearance = reappearance,
        mode = runCatching { worlwindow.app.engine.StudyMode.valueOf(mode) }
            .getOrDefault(worlwindow.app.engine.StudyMode.GOAL),
        undone = undone,
    )
}
