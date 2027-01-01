package worlwindow.app.engine

import kotlin.math.roundToInt
import kotlin.random.Random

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
    /** 重现卡插入位置随机化使用；测试可传固定种子。 */
    private val random: Random = Random.Default,
) {

    /** 当前会话状态；每次操作/撤回后整体替换，UI 可直接观察。 */
    var state: StudySessionState = StudySessionState()
        private set

    private var session: SessionSnapshot? = null
    private var undoRecord: UndoRecord? = null

    /** 临时复习队列固定不变：操作后不追加当日重现卡。 */
    private var allowReappearance = true

    /** 临时复习：同一张卡只记第一次操作，回退后再次操作不再改进度。 */
    private var rateOnce = false
    private val ratedWords = HashSet<String>()

    /** 听写练习：除“不认识”外只推进卡片，不写熟悉度与排期。 */
    private var dictationMode = false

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
        allowReappearance: Boolean = true,
        rateOnce: Boolean = false,
        dictationMode: Boolean = false,
    ): StudySessionState {
        this.session = session
        this.allowReappearance = allowReappearance
        this.rateOnce = rateOnce
        this.dictationMode = dictationMode
        ratedWords.clear()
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
     *
     * @param onAdvanced 内存状态已更新、数据库尚未写入时回调。界面据此立即切卡，
     *   落库与动画并行完成，滑动不再等待数据库（背屏等不需要即时切换的调用方传 null）。
     */
    suspend fun perform(
        action: StudyAction,
        nowMillis: Long,
        onAdvanced: ((StudySessionState) -> Unit)? = null,
    ): StudySessionState {
        val card = state.currentCard ?: return state.copy(goalJustCompleted = false)
        // 临时复习：同一张卡只记第一次操作；再次操作只前进，不重复写熟悉度。
        if (rateOnce && !ratedWords.add(card.wordKey)) {
            state = state.copy(
                currentIndex = (state.currentIndex + 1).coerceAtMost(state.cards.size),
                goalJustCompleted = false,
            )
            return state
        }
        // 听写练习：认识 / 很熟悉 / 快速学习只推进卡片，不改熟悉度与复习排期；
        // 选择“不认识”则继续走下方的正常不认识处理路径。
        if (dictationMode && action != StudyAction.UNKNOWN) {
            undoRecord = UndoRecord(
                wordKey = card.wordKey,
                cardsBefore = state.cards,
                indexBefore = state.currentIndex,
                progressBefore = null,
                wroteProgress = false,
            )
            state = state.copy(
                currentIndex = state.currentIndex + 1,
                canUndo = true,
                goalJustCompleted = false,
            )
            onAdvanced?.invoke(state)
            return state
        }
        val today = state.dateEpochDay
        val before = progress.findProgress(card.wordKey)
        // 当日已操作过的卡按重现卡规则处理（含“今日内容复习”中的重复操作）。
        val reappearance = card.reappearance || before?.lastActionEpochDay == today
        // 跨日到期复习的首卡：非当日重现卡且此前已学过，按计划 m 分档生成当日新重现卡。
        val crossDayReview = !reappearance && before != null
        val transition = FamiliarityRules.transition(
            before = before,
            action = action,
            reappearance = reappearance,
            crossDayReview = crossDayReview,
        )
        // SM-2 长期排期：熟悉度规则决定“学多少”，调度器决定“多久后再见”。
        // 跨日复习首卡不是当日重现卡，仍走正常的 SM-2 间隔增长。
        val schedule = scheduler.schedule(
            before = before,
            action = action,
            familiarityAfter = transition.familiarity,
            todayEpochDay = today,
            reappearance = reappearance,
            seed = card.wordKey.hashCode().toLong() * 31 + today,
        )
        val after = WordProgressSnapshot(
            wordKey = card.wordKey,
            displayWord = before?.displayWord?.ifBlank { card.displayWord } ?: card.displayWord,
            familiarity = transition.familiarity,
            nextReviewEpochDay = schedule.dueEpochDay,
            remainingToday = transition.remainingToday,
            lastAction = action.name,
            lastActionEpochDay = today,
            everMarkedVeryFamiliar = transition.everMarkedVeryFamiliar,
            updatedAt = nowMillis,
            efactor = schedule.efactor,
            intervalDays = schedule.intervalDays,
            errorCount = schedule.errorCount,
            reviewCount = schedule.reviewCount,
            lastRating = action.name,
            lastReviewedAt = nowMillis,
        )

        // 撤回记录：保存操作前的完整队列与进度，最多撤回一个单词（需求 七 手势.7）。
        undoRecord = UndoRecord(
            wordKey = card.wordKey,
            cardsBefore = state.cards,
            indexBefore = state.currentIndex,
            progressBefore = before,
            wroteProgress = true,
        )

        val cards = state.cards.toMutableList()
        if (allowReappearance) {
            syncReappearanceCards(
                cards = cards,
                fromIndex = state.currentIndex,
                wordKey = card.wordKey,
                remaining = after.remainingToday,
                struggling = transition.familiarity < 0,
            )
        }
        state = state.copy(
            cards = cards,
            currentIndex = state.currentIndex + 1,
            canUndo = true,
            goalJustCompleted = false,
        )
        // 先通知界面换卡，再落库：滑出的动画期间完成数据库写入。
        // finally 保证回调异常时进度仍然写入，不丢一次操作。
        try {
            onAdvanced?.invoke(state)
        } finally {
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
        }
        if (state.mode == StudyMode.GOAL) refreshGoalProgress()
        return state
    }

    /** 快速学习自动推进：等同右滑“认识”，其产生的卡同样可撤回。 */
    suspend fun performQuickLearn(
        nowMillis: Long,
        onAdvanced: ((StudySessionState) -> Unit)? = null,
    ): StudySessionState = perform(StudyAction.QUICK_LEARN, nowMillis, onAdvanced)

    /**
     * 左滑撤回：回滚上一个单词的熟悉度、复习计划、当日重现安排，并返回上一张重新学习。
     * 只能撤回一个单词；撤回后需新的操作才能再次撤回。
     *
     * @param onAdvanced 同 [perform]：内存状态更新后、落库前回调。
     */
    suspend fun undoLast(
        onAdvanced: ((StudySessionState) -> Unit)? = null,
    ): StudySessionState {
        val record = undoRecord ?: return state
        undoRecord = null
        state = state.copy(
            cards = record.cardsBefore,
            currentIndex = record.indexBefore,
            canUndo = false,
            goalJustCompleted = false,
        )
        try {
            onAdvanced?.invoke(state)
        } finally {
            if (record.wroteProgress) {
                progress.restoreProgress(record.wordKey, record.progressBefore)
                operations?.markLastOperationUndone(state.dateEpochDay, record.wordKey)
            }
        }
        if (state.mode == StudyMode.GOAL) refreshGoalProgress()
        return state
    }

    /**
     * 只移动当前卡位置，不改写任何单词进度（临时复习的左/右导航）。
     * 下标限制在现有卡片范围内；不会把队列置为“已学完”。
     */
    fun moveTo(index: Int): StudySessionState {
        if (state.cards.isEmpty()) return state
        undoRecord = null
        state = state.copy(
            currentIndex = index.coerceIn(0, state.cards.lastIndex),
            goalJustCompleted = false,
        )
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
        val updated = current.copy(
            completedCount = completed,
            // 卡片口径进度：与卡片页顶部进度条同源，学习 Tab 复用它。
            cardDone = state.currentIndex,
            cardTotal = state.cards.size,
        )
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
     * 应用设置中的 SM-2 参数（进入学习会话时由 UI 调用）。
     */
    fun configureSrs(config: SrsConfig) {
        scheduler.config = config
    }

    /**
     * 让某单词在 [fromIndex] 之后的重现卡数量等于 [remaining]。
     *
     * 新增的重现卡均匀铺开在剩余队列中（第 k 张位于 (k+1)/(n+1) 处），
     * 再乘以 ±30% 抖动；不熟词整体前移，保证很快再次见到。
     * 同一单词的卡片之间至少隔 [MIN_REAPPEARANCE_GAP] 张其它卡；
     * 同时尽量错开不同词的重现卡，避免连续多张重现卡扎堆。
     * 超出（很熟悉等导致减少）时从最远的重现卡开始移除，保留最近的复习安排。
     */
    private fun syncReappearanceCards(
        cards: MutableList<StudyCard>,
        fromIndex: Int,
        wordKey: String,
        remaining: Int,
        struggling: Boolean,
    ) {
        val pending = cards.indices
            .filter { it > fromIndex && cards[it].wordKey == wordKey }
        val delta = remaining - pending.size
        if (delta > 0) {
            val display = cards.getOrNull(fromIndex)?.displayWord ?: wordKey
            repeat(delta) { step ->
                insertReappearanceCard(
                    cards = cards,
                    fromIndex = fromIndex,
                    wordKey = wordKey,
                    displayWord = display,
                    ordinal = pending.size + step,
                    total = remaining,
                    struggling = struggling,
                )
            }
        } else if (delta < 0) {
            pending.takeLast(-delta).asReversed().forEach { cards.removeAt(it) }
        }
    }

    /**
     * 按“均匀分布 + 抖动”选一个不与同词卡相邻、且尽量不与其它重现卡紧挨的位置插入重现卡。
     *
     * @param ordinal 这是该单词的第几张待复习重现卡（0 起）。
     * @param total 该单词当日待复习重现卡总数，决定均匀分布的间隔。
     * @param struggling 本次评价后熟悉度仍为负：整体前移，尽快再见到。
     */
    private fun insertReappearanceCard(
        cards: MutableList<StudyCard>,
        fromIndex: Int,
        wordKey: String,
        displayWord: String,
        ordinal: Int,
        total: Int,
        struggling: Boolean,
    ) {
        val available = (cards.size - fromIndex - 1).coerceAtLeast(0)
        if (available <= 0) {
            cards.add(StudyCard(wordKey = wordKey, displayWord = displayWord, reappearance = true))
            return
        }
        val fraction = (ordinal + 1).toDouble() / (total + 1).coerceAtLeast(2).toDouble()
        var slot = (available * fraction).roundToInt()
        // ±30% 抖动（0.7~1.3），避免多张重现卡落在同一位置。
        slot = (slot * (0.7 + random.nextDouble() * 0.6)).roundToInt()
        if (struggling) slot = (slot * STRUGGLING_PULL_FACTOR).roundToInt()
        // 剩余队列很短时下限不能高于上限（coerceIn 不接受空区间）。
        slot = slot.coerceIn(minOf(MIN_REAPPEARANCE_GAP, available), available)

        val low = fromIndex + 1
        val high = cards.size
        val ideal = (low + slot).coerceIn(low, high)
        val maxRadius = maxOf(ideal - low, high - ideal)

        // 重现卡彼此错开：在同词间隔合法的前提下，优先选与已有重现卡不相邻的槽位；
        // 找不到时退而求其次（允许一侧相邻），最后才回退到只保证同词间隔。
        // 从理想位次向前后扩散，尽量不破坏按复习曲线均匀铺开的分布。
        var chosen: Int? = null
        for (allowedAdjacent in 0..1) {
            for (distance in 0..maxRadius) {
                val forward = ideal + distance
                if (forward <= high &&
                    !tooCloseToSameWord(cards, forward, wordKey) &&
                    adjacentReappearanceCount(cards, forward) <= allowedAdjacent
                ) {
                    chosen = forward
                    break
                }
                if (distance > 0) {
                    val backward = ideal - distance
                    if (backward >= low &&
                        !tooCloseToSameWord(cards, backward, wordKey) &&
                        adjacentReappearanceCount(cards, backward) <= allowedAdjacent
                    ) {
                        chosen = backward
                        break
                    }
                }
            }
            if (chosen != null) break
        }
        val position = chosen ?: findSameWordSafePosition(cards, low, high, ideal, wordKey)
        cards.add(position, StudyCard(wordKey = wordKey, displayWord = displayWord, reappearance = true))
    }

    /** 插入位置紧邻的其它重现卡数量（前/后各计 1）。 */
    private fun adjacentReappearanceCount(cards: List<StudyCard>, position: Int): Int {
        var count = 0
        if (position > 0 && cards[position - 1].reappearance) count++
        if (position < cards.size && cards[position].reappearance) count++
        return count
    }

    /** 队列中没有可错开的槽位时，退回只保证同词间隔的原选位逻辑。 */
    private fun findSameWordSafePosition(
        cards: List<StudyCard>,
        low: Int,
        high: Int,
        ideal: Int,
        wordKey: String,
    ): Int {
        var position = ideal
        while (position < high && tooCloseToSameWord(cards, position, wordKey)) position++
        if (position < high) return position
        var back = high
        while (back > low && tooCloseToSameWord(cards, back, wordKey)) back--
        return if (tooCloseToSameWord(cards, back, wordKey)) high else back
    }

    /** 在 [position] 插入后，前/后 [MIN_REAPPEARANCE_GAP] 张内是否有同词卡。 */
    private fun tooCloseToSameWord(
        cards: List<StudyCard>,
        position: Int,
        wordKey: String,
    ): Boolean {
        val before = (position - 1) downTo (position - MIN_REAPPEARANCE_GAP).coerceAtLeast(0)
        if (before.any { cards[it].wordKey == wordKey }) return true
        val after = position until (position + MIN_REAPPEARANCE_GAP).coerceAtMost(cards.size)
        return after.any { cards[it].wordKey == wordKey }
    }

    private data class UndoRecord(
        val wordKey: String,
        val cardsBefore: List<StudyCard>,
        val indexBefore: Int,
        val progressBefore: WordProgressSnapshot?,
        /** 本次操作是否写过进度；听写中仅推进卡片时为 false，撤回不得删除已有进度。 */
        val wroteProgress: Boolean = true,
    )
}

/** 同一单词的重现卡之间至少隔几张其它卡（避免连续出现同一张卡）。 */
private const val MIN_REAPPEARANCE_GAP = 7

/** 不熟词重现卡整体前移比例（0.7 = 提前到目标位次的 70%）。 */
private const val STRUGGLING_PULL_FACTOR = 0.7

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
