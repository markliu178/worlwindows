package worlwindow.app.engine

/**
 * 学习会话控制器（第 6 层，需求 七、八、十六.12–14）。
 *
 * 职责：当前卡、操作执行、当日重现队列维护、单步撤回、目标完成判定与 a/b 刷新。
 * 纯 JVM 实现：数据经 [WordProgressStore] / [DailySessionStore] / [StudyOperationLog] 注入，
 * 时间由参数注入；UI（第 7 层）只调用本控制器，不直接改熟悉度。
 *
 * 队列模型：目标队列中的每个单词首次出现为“首次学习卡”；操作后按
 * remainingToday 在该词之后追加对应数量的“当日重现卡”（追加到队尾）。
 * 缓存恢复时，同一单词第 2 次及以后的出现即为重现卡（与第 5 层缓存格式兼容）。
 */
class StudySessionController(
    private val progress: WordProgressStore,
    private val sessions: DailySessionStore,
    private val operations: StudyOperationLog? = null,
    private val scheduler: ReviewScheduler = ReviewScheduler(),
) {

    /** 当前会话状态；每次操作/撤回后整体替换，UI 可直接观察。 */
    var state: StudySessionState = StudySessionState()
        private set

    private var session: SessionSnapshot? = null
    private var undoRecord: UndoRecord? = null

    /**
     * 开始（或恢复）一个学习会话。
     *
     * @param queueWords 队列单词；目标学习传当日目标队列或缓存队列，
     * 今日内容复习传目标队列，补充学习传补充批次。
     * @param currentIndex 缓存的当前卡下标；新会话传 0。
     */
    suspend fun start(
        session: SessionSnapshot,
        mode: StudyMode,
        queueWords: List<String>,
        currentIndex: Int = 0,
        displayWords: Map<String, String> = emptyMap(),
    ): StudySessionState {
        this.session = session
        undoRecord = null
        val seen = HashSet<String>()
        val cards = queueWords.map { word ->
            StudyCard(
                wordKey = word,
                displayWord = displayWords[word] ?: word,
                reappearance = !seen.add(word),
            )
        }
        state = StudySessionState(
            dateEpochDay = session.dateEpochDay,
            dictionaryId = session.sourceDictionaryId.orEmpty(),
            mode = mode,
            cards = cards,
            currentIndex = currentIndex.coerceIn(0, cards.size),
            plannedTotal = session.plannedTotal,
            completedCount = session.completedCount,
        )
        if (mode == StudyMode.GOAL) refreshGoalProgress()
        return state
    }

    /**
     * 对当前卡执行操作（右滑认识 / 不认识 / 上滑很熟悉 / 快速学习）。
     *
     * 快速学习等同右滑“认识”（需求 七.8）。每次操作都更新熟悉度、
     * 复习计划（按当天最后一次操作后的熟悉度）与当日重现队列。
     */
    suspend fun perform(action: StudyAction, nowMillis: Long): StudySessionState {
        val card = state.currentCard ?: return state.copy(goalJustCompleted = false)
        val today = state.dateEpochDay
        val before = progress.findProgress(card.wordKey)
        // 当日已操作过的卡按重现卡规则处理（含“今日内容复习”中的重复操作）。
        val reappearance = card.reappearance || before?.lastActionEpochDay == today
        val transition = FamiliarityRules.transition(before, action, reappearance)
        val after = WordProgressSnapshot(
            wordKey = card.wordKey,
            displayWord = before?.displayWord?.ifBlank { card.displayWord } ?: card.displayWord,
            familiarity = transition.familiarity,
            nextReviewEpochDay = scheduler.nextReviewEpochDay(transition.familiarity, today),
            remainingToday = transition.remainingToday,
            lastAction = action.name,
            lastActionEpochDay = today,
            everMarkedVeryFamiliar = transition.everMarkedVeryFamiliar,
            updatedAt = nowMillis,
        )
        progress.saveProgress(after)
        operations?.appendOperation(
            StudyOperationEntry(
                wordKey = card.wordKey,
                action = action,
                epochDay = today,
                timestampMillis = nowMillis,
                reappearance = reappearance,
                mode = state.mode,
            ),
        )

        // 撤回记录：保存操作前的完整队列与进度，最多撤回一个单词（需求 七 手势.7）。
        undoRecord = UndoRecord(
            wordKey = card.wordKey,
            cardsBefore = state.cards,
            indexBefore = state.currentIndex,
            progressBefore = before,
        )

        val cards = state.cards.toMutableList()
        syncReappearanceCards(cards, state.currentIndex, card.wordKey, after.remainingToday)
        state = state.copy(
            cards = cards,
            currentIndex = state.currentIndex + 1,
            canUndo = true,
            goalJustCompleted = false,
        )
        if (state.mode == StudyMode.GOAL) refreshGoalProgress()
        return state
    }

    /** 快速学习自动推进：等同右滑“认识”，其产生的卡同样可撤回。 */
    suspend fun performQuickLearn(nowMillis: Long): StudySessionState =
        perform(StudyAction.QUICK_LEARN, nowMillis)

    /**
     * 左滑撤回：回滚上一个单词的熟悉度、复习计划、当日重现安排，并返回上一张重新学习。
     * 只能撤回一个单词；撤回后需新的操作才能再次撤回。
     */
    suspend fun undoLast(): StudySessionState {
        val record = undoRecord ?: return state
        progress.restoreProgress(record.wordKey, record.progressBefore)
        operations?.markLastOperationUndone(state.dateEpochDay, record.wordKey)
        undoRecord = null
        state = state.copy(
            cards = record.cardsBefore,
            currentIndex = record.indexBefore,
            canUndo = false,
            goalJustCompleted = false,
        )
        if (state.mode == StudyMode.GOAL) refreshGoalProgress()
        return state
    }

    /** 供第 5 层缓存（StudySessionCache）保存：队列单词与当前卡下标。 */
    fun cacheState(): Pair<List<String>, Int> = state.cards.map { it.wordKey } to state.currentIndex

    /** 刷新 a 与目标完成状态并落库；目标达成瞬间置 goalJustCompleted（仅 GOAL 模式）。 */
    private suspend fun refreshGoalProgress() {
        val current = session ?: return
        val snapshots = progress.progressFor(current.goalWords).associateBy { it.wordKey }
        val completed = DailyGoalEvaluator.countCompleted(
            current.goalWords, snapshots, state.dateEpochDay,
        )
        val goalCompleted = DailyGoalEvaluator.isGoalCompleted(
            current.goalWords, snapshots, state.dateEpochDay,
        )
        val justCompleted = goalCompleted &&
            !state.goalCompleted &&
            current.goalWords.isNotEmpty() &&
            !current.completionCelebrated
        val updated = current.copy(completedCount = completed)
        sessions.saveSession(updated)
        session = updated
        state = state.copy(
            completedCount = completed,
            plannedTotal = updated.plannedTotal,
            goalCompleted = goalCompleted,
            goalJustCompleted = justCompleted,
        )
    }

    /**
     * 让某单词在 [fromIndex] 之后的重现卡数量等于 [remaining]：
     * 不足则在队尾补足，超出（很熟悉 / 撤回外的减少）则从队尾移除多余重现卡。
     */
    private fun syncReappearanceCards(
        cards: MutableList<StudyCard>,
        fromIndex: Int,
        wordKey: String,
        remaining: Int,
    ) {
        val pending = cards.indices
            .filter { it > fromIndex && cards[it].wordKey == wordKey }
        val delta = remaining - pending.size
        if (delta > 0) {
            val display = cards.getOrNull(fromIndex)?.displayWord ?: wordKey
            repeat(delta) {
                cards.add(StudyCard(wordKey = wordKey, displayWord = display, reappearance = true))
            }
        } else if (delta < 0) {
            pending.takeLast(-delta).asReversed().forEach { cards.removeAt(it) }
        }
    }

    private data class UndoRecord(
        val wordKey: String,
        val cardsBefore: List<StudyCard>,
        val indexBefore: Int,
        val progressBefore: WordProgressSnapshot?,
    )
}

/** 一张学习卡（首次学习卡或当日重现卡）。 */
data class StudyCard(
    val wordKey: String,
    val displayWord: String,
    val reappearance: Boolean,
)

/** 学习会话 UI 无关状态。 */
data class StudySessionState(
    val dateEpochDay: Long = 0,
    val dictionaryId: String = "",
    val mode: StudyMode = StudyMode.GOAL,
    val cards: List<StudyCard> = emptyList(),
    val currentIndex: Int = 0,
    /** 是否可撤回（最多撤回一个单词）。 */
    val canUndo: Boolean = false,
    val goalCompleted: Boolean = false,
    /** 本次操作首次达成每日目标：第 7 层用于即时弹窗与停止快速学习。 */
    val goalJustCompleted: Boolean = false,
    /** 顶部 a：当日目标队列中已完成的不同单词数。 */
    val completedCount: Int = 0,
    /** 顶部 b = 每日新学目标 + 当天到期复习总数。 */
    val plannedTotal: Int = 0,
) {
    val currentCard: StudyCard? get() = cards.getOrNull(currentIndex)

    /** 队列是否已走到末尾（无更多卡）。 */
    val exhausted: Boolean get() = currentIndex >= cards.size
}
