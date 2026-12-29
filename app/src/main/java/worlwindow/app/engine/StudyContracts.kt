package worlwindow.app.engine

/**
 * 第 5 层跨层契约（跨层契约 5.4）。
 *
 * engine 保持纯 JVM 可单元测试：所有数据访问通过接口注入，
 * 由 data 层在 AppContainer 装配时实现；engine 不依赖 Room / Android。
 */

/** 全局单词进度快照（engine 视角，脱离 Room 实体）。 */
data class WordProgressSnapshot(
    val wordKey: String,
    val familiarity: Int = 0,
    /** 下次复习日期（EpochDay），0 表示未安排。 */
    val nextReviewEpochDay: Long = 0,
    /** 当日剩余重现次数。 */
    val remainingToday: Int = 0,
    /** 最后一次操作名称：KNOWN / UNKNOWN / VERY_FAMILIAR / QUICK_LEARN。 */
    val lastAction: String? = null,
    /** 最近一次操作发生在本地哪一天（EpochDay）；0 表示从未操作。 */
    val lastActionEpochDay: Long = 0,
    val everMarkedVeryFamiliar: Boolean = false,
    /** 用于展示的原始单词文本（第 6 层：新建进度时需要写入实体）。 */
    val displayWord: String = "",
    /** 最近更新时间（毫秒时间戳，由调用方注入）。 */
    val updatedAt: Long = 0,
    // ---------------------------------------------------- SM-2 长期记忆参数
    /** SM-2 难度因子 EF，默认 2.5，范围 1.3–3.0。 */
    val efactor: Double = 2.5,
    /** 当前复习间隔（天）。 */
    val intervalDays: Int = 0,
    /** 累计遗忘次数（难词判定依据）。 */
    val errorCount: Int = 0,
    /** 成功复习次数（SM-2 间隔增长的依据）。 */
    val reviewCount: Int = 0,
    /** 最近一次评价：KNOWN / UNKNOWN / VERY_FAMILIAR / QUICK_LEARN。 */
    val lastRating: String? = null,
    /** 最近一次复习时刻（毫秒时间戳）。 */
    val lastReviewedAt: Long = 0,
)

/** 每日学习会话快照（对应 daily_sessions 表）。 */
data class SessionSnapshot(
    /** 本地日期（EpochDay）。 */
    val dateEpochDay: Long,
    val newTarget: Int = 0,
    /** 当日目标队列：复习在前、新学在后（wordKey 列表）。 */
    val goalWords: List<String> = emptyList(),
    /** 顶部 b = 每日新学目标 + 当天到期复习总数。 */
    val plannedTotal: Int = 0,
    /** 顶部 a：当日目标队列中已完成的不同单词数。 */
    val completedCount: Int = 0,
    /** 当日补充学习数量累计。 */
    val extraCount: Int = 0,
    /** 完成弹窗是否已展示（仅一次）。 */
    val completionCelebrated: Boolean = false,
    /** 来源词典（学习只能选一本）。 */
    val sourceDictionaryId: String? = null,
    /** 是否已结算（00:00 未完成自动结算，不可补学）。 */
    val settled: Boolean = false,
    /** 卡片口径进度：当前队列已完成的卡片数（与卡片页顶部进度一致）。 */
    val cardDone: Int = 0,
    /** 卡片口径进度：当前队列卡片总数（含动态重现卡）。 */
    val cardTotal: Int = 0,
)

/** 词典引用（id + 名称），供筛选统计与词典选择展示。 */
data class DictionaryRef(
    val id: String,
    val name: String,
)

/** 学习模式。 */
enum class StudyMode {
    /** 每日目标队列。 */
    GOAL,

    /** 今日内容复习：不改变每日目标计数（需求 六.10）。 */
    CONTENT_REVIEW,

    /** 再学一些（补充学习，需求 六.11）。 */
    EXTRA,
}

/** engine 所需的数据访问能力，由数据层在装配时实现。 */
interface StudyDataProvider {

    /** 全部已就绪（READY）词典。 */
    suspend fun readyDictionaries(): List<DictionaryRef>

    /**
     * 词典全部单词（wordKey，词典原顺序，按单词去重）。
     *
     * [filter] 的内容类条件（如筛除无释义单词）在数据层生效：未检查或超长词条默认保留。
     */
    suspend fun dictionaryWordKeys(dictionaryId: String, filter: SmartFilter): List<String>

    /** 全部全局单词进度。 */
    suspend fun allProgress(): List<WordProgressSnapshot>

    /** 当天到期复习词（wordKey，全局维度，未做词典过滤）。 */
    suspend fun dueWordKeys(todayEpochDay: Long): List<String>

    /**
     * 学习进度版本（行数 + 熟悉度合计 + 很熟悉标记合计 + 最近更新时间）。
     * 任何一次学习、撤回、导入都会得到新值，供筛选统计等缓存失效。
     */
    suspend fun progressRevision(): String

    /** 内容检查版本（已检查词条数）；标记位变化时筛选统计缓存据此失效。 */
    suspend fun contentRevision(): String = ""

    /**
     * 结算专用：把 [wordKeys] 的复习日期提前到 [epochDay]
     * （仅当当前未安排或比 [epochDay] 更晚时生效）。
     * 用于“昨日已操作但未完成的目标卡，次日算复习”（需求 六.7）。
     */
    suspend fun pullReviewForward(wordKeys: Collection<String>, epochDay: Long)
}

/** daily_sessions 表的 engine 侧访问接口，由 SessionRepository 实现。 */
interface DailySessionStore {

    suspend fun findSession(epochDay: Long): SessionSnapshot?

    suspend fun saveSession(snapshot: SessionSnapshot)

    /** 日期早于 [epochDay] 且未结算的会话。 */
    suspend fun unsettledBefore(epochDay: Long): List<SessionSnapshot>
}

/**
 * 全局单词进度的读写入口（第 6 层），由 ProgressRepository 实现。
 * 学习行为统一走 engine，UI 不直接改熟悉度（跨层契约 5.4）。
 */
interface WordProgressStore {

    suspend fun findProgress(wordKey: String): WordProgressSnapshot?

    /** 批量读取（目标完成判定 / a 统计用）。 */
    suspend fun progressFor(wordKeys: Collection<String>): List<WordProgressSnapshot>

    /** 全量写入操作后的进度（新建或覆盖同一 wordKey）。 */
    suspend fun saveProgress(snapshot: WordProgressSnapshot)

    /** 撤回：恢复到操作前的进度；[snapshot] 为 null 表示删除该词的进度记录。 */
    suspend fun restoreProgress(wordKey: String, snapshot: WordProgressSnapshot?)
}

/** 一条当日操作记录（需求 二.8 DailySession.operationsJson）。 */
data class StudyOperationEntry(
    val wordKey: String,
    val action: StudyAction,
    val epochDay: Long,
    val timestampMillis: Long,
    /** 是否当日重现卡上的操作。 */
    val reappearance: Boolean,
    /** 学习模式：GOAL / CONTENT_REVIEW / EXTRA。 */
    val mode: StudyMode,
    /** 该操作是否已被撤回（撤回保留记录但标记回滚）。 */
    val undone: Boolean = false,
)

/** 当日操作记录写入入口（第 6 层），由 SessionRepository 实现。 */
interface StudyOperationLog {

    suspend fun appendOperation(entry: StudyOperationEntry)

    /** 撤回时把该词当日最后一条未撤回记录标记为已撤回。 */
    suspend fun markLastOperationUndone(epochDay: Long, wordKey: String)
}

