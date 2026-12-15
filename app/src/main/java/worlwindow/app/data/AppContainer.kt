package worlwindow.app.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import worlwindow.app.audio.AudioRepository
import worlwindow.app.audio.SystemTtsSpeaker
import worlwindow.app.backup.BackupManager
import worlwindow.app.data.local.AppDatabase
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.repository.EntryContentLoader
import worlwindow.app.data.repository.ProgressRepository
import worlwindow.app.data.repository.SessionRepository
import worlwindow.app.data.repository.SettingsRepository
import worlwindow.app.data.repository.toSnapshot
import worlwindow.app.data.saf.StorageAccess
import worlwindow.app.data.search.SearchHistoryStore
import worlwindow.app.data.session.StudySessionCache
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.ShakeRecoveryStrategy
import worlwindow.app.domain.search.SearchUseCase
import worlwindow.app.engine.DictionaryRef
import worlwindow.app.engine.QuickLearnController
import worlwindow.app.engine.SessionManager
import worlwindow.app.engine.ShakeRecoveryPolicy
import worlwindow.app.engine.StudyDataProvider
import worlwindow.app.engine.StudyQueueEngine
import worlwindow.app.engine.StudySessionController
import worlwindow.app.engine.WordProgressSnapshot
import worlwindow.app.feedback.VibrationFeedback
import worlwindow.app.parser.DictionaryFolderScanner
import worlwindow.app.parser.DictionaryImporter
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.MdxEntryContentLoader
import worlwindow.app.parser.MdxParser
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import worlwindow.app.parser.mdx.MdxParserImpl
import worlwindow.app.ui.screens.backscreen.BackScreenController

/**
 * 依赖装配容器（跨层契约 5.2）。
 *
 * 单例持有数据库、仓库与 SAF 访问入口；ViewModel / 引擎统一从这里取依赖，
 * UI 不得直接持有 DAO。
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val database: AppDatabase = AppDatabase.get(appContext)

    val mdxParser: MdxParser = MdxParserImpl(appContext)

    /** 词条正文按需解析（索引导入配套）：首次用到某词时回读 MDX 并写回词条行。 */
    val entryContentLoader: EntryContentLoader = MdxEntryContentLoader(mdxParser)

    val dictionaryRepository: DictionaryRepository =
        DictionaryRepository(database, entryContentLoader)

    val storageAccess: StorageAccess = StorageAccess(appContext)

    val dictionaryImporter: DictionaryImporter =
        DictionaryImporter(appContext, dictionaryRepository, mdxParser, storageAccess)

    /** 词典文件夹扫描器（需求变更：文件夹式导入）。 */
    val dictionaryFolderScanner: DictionaryFolderScanner = DictionaryFolderScanner(appContext)

    val progressRepository: ProgressRepository =
        ProgressRepository(database.progressDao(), database)

    val sessionRepository: SessionRepository =
        SessionRepository(database.dailySessionDao())

    val settingsRepository: SettingsRepository =
        SettingsRepository(database.settingDao())

    /** 搜索历史（第 4 层）：独立 DataStore，不进入学习设置与备份。 */
    val searchHistoryStore: SearchHistoryStore = SearchHistoryStore(appContext)

    /** 查词用例（第 4 层）：只读词典与词条，不修改全局进度。 */
    val searchUseCase: SearchUseCase = SearchUseCase(dictionaryRepository)

    /** 学习队列引擎（第 5 层）：纯 JVM 实现，数据经 provider 注入。 */
    val studyQueueEngine: StudyQueueEngine = StudyQueueEngine()

    /** engine 所需的数据访问能力（第 5 层）：由仓库适配实现。 */
    val studyDataProvider: StudyDataProvider =
        RepositoryStudyDataProvider(dictionaryRepository, progressRepository)

    /** 每日会话管理（第 5 层）：队列生成、结算、目标判定、补充学习。 */
    val sessionManager: SessionManager =
        SessionManager(studyDataProvider, sessionRepository, studyQueueEngine)

    /** 学习会话缓存（第 5 层）：队列与当前卡，跨 00:00 作废。 */
    val studySessionCache: StudySessionCache = StudySessionCache(appContext)

    /** 发音与音效仓库（第 9 层）：MDD 优先级回退、全局发音库、滑动音效。 */
    val audioRepository: AudioRepository =
        AudioRepository(appContext, dictionaryRepository)

    /** 振动反馈（第 9 层）：操作时触发，开关由设置控制。 */
    val vibrationFeedback: VibrationFeedback = VibrationFeedback(appContext)

    /**
     * 学习会话控制器（第 6 层）：当前卡、操作、当日重现、单步撤回与目标完成判定。
     * 由第 7 层卡片页使用；每次进入学习会话调用 start 重置状态。
     */
    val studySessionController: StudySessionController =
        StudySessionController(progressRepository, sessionRepository, sessionRepository)

    /** 系统中文 TTS（第 10 层）：仅背屏学习模式读取第一个中文翻译；普通模式绝不调用。 */
    val systemTtsSpeaker: SystemTtsSpeaker = SystemTtsSpeaker(appContext)

    /** 背屏学习模式控制器（第 10 层，需求 九）：锁屏进入/解锁退出、前台服务、音量键转发。 */
    val backScreenController: BackScreenController = BackScreenController(appContext)

    /** 备份与合并导入（第 11 层，需求 十三）：HTML 内嵌 JSON，导入合并不覆盖。 */
    val backupManager: BackupManager =
        BackupManager(progressRepository, sessionRepository, dictionaryRepository)

    /**
     * 快速学习控制器工厂（第 6 层）：按当前设置创建计时/暂停/恢复状态机。
     * 设置为“每个会话一个实例”，避免不同会话间残留暂停状态。
     */
    fun createQuickLearnController(settings: AppSettings): QuickLearnController =
        QuickLearnController(
            intervalMs = settings.quickLearnIntervalMs,
            shakePolicy = ShakeRecoveryPolicy(
                strategy = when (settings.shakeRecoveryStrategy) {
                    ShakeRecoveryStrategy.CLOSE_QUICK_LEARN ->
                        ShakeRecoveryPolicy.Strategy.CLOSE_QUICK_LEARN
                    ShakeRecoveryStrategy.PAUSE_THEN_RESUME ->
                        ShakeRecoveryPolicy.Strategy.PAUSE_THEN_RESUME
                },
                pauseSeconds = settings.shakePauseSeconds,
            ),
        )

    /**
     * 按词典记录的 MDD URI 建立合并资源读取器。
     *
     * base.mdd、base.1.mdd… 按存储顺序串联，任一命中即返回；无 MDD 时返回空实现。
     */
    fun createMddResourceProvider(mddUris: String): MddResourceProvider =
        CompositeMddResourceProvider(
            mddUris.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { uri -> MddResourceProviderImpl(appContext, Uri.parse(uri)) },
        )

    init {
        CoroutineScope(Dispatchers.IO).launch {
            dictionaryRepository.recoverInterruptedImports()
        }
    }

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}

/**
 * 第 5 层：把仓库适配为 engine 所需的 [StudyDataProvider]，
 * engine 保持纯 JVM 可测试（跨层契约 5.4）。
 */
private class RepositoryStudyDataProvider(
    private val dictionaries: DictionaryRepository,
    private val progress: ProgressRepository,
) : StudyDataProvider {

    override suspend fun readyDictionaries(): List<DictionaryRef> =
        dictionaries.getReadyDictionaries().map { DictionaryRef(it.id, it.name) }

    override suspend fun dictionaryWordKeys(dictionaryId: String): List<String> =
        dictionaries.getDictionaryWordKeys(dictionaryId)

    override suspend fun allProgress(): List<WordProgressSnapshot> =
        progress.getAll().map { it.toSnapshot() }

    override suspend fun dueWordKeys(todayEpochDay: Long): List<String> =
        progress.dueWordKeys(todayEpochDay)

    override suspend fun pullReviewForward(wordKeys: Collection<String>, epochDay: Long) =
        progress.pullReviewForward(wordKeys, epochDay)
}

