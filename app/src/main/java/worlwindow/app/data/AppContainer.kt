package worlwindow.app.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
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
import worlwindow.app.data.search.HeadwordIndexStore
import worlwindow.app.data.search.SearchHistoryStore
import worlwindow.app.data.session.ActiveStudySession
import worlwindow.app.data.session.ContentCheckMetaStore
import worlwindow.app.data.session.FilterStatsCache
import worlwindow.app.data.session.StudySessionCache
import worlwindow.app.data.session.StudyTabSnapshotStore
import worlwindow.app.data.session.TemporaryReviewHolder
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.AppearanceMirror
import worlwindow.app.data.settings.ShakeRecoveryStrategy
import worlwindow.app.domain.search.SearchUseCase
import worlwindow.app.engine.DictionaryRef
import worlwindow.app.engine.QuickLearnController
import worlwindow.app.engine.SessionManager
import worlwindow.app.engine.ShakeRecoveryPolicy
import worlwindow.app.engine.SmartFilter
import worlwindow.app.engine.StudyDataProvider
import worlwindow.app.engine.StudyQueueEngine
import worlwindow.app.engine.StudySessionController
import worlwindow.app.engine.WordProgressSnapshot
import worlwindow.app.feedback.VibrationFeedback
import worlwindow.app.util.AppConstants
import worlwindow.app.parser.DictionaryFolderScanner
import worlwindow.app.parser.DictionaryImporter
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.MdxEntryContentLoader
import worlwindow.app.parser.MdxParser
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.FolderResourceProvider
import worlwindow.app.parser.mdd.MddPairing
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

    /**
     * 应用级后台协程作用域：页面/ViewModel 销毁后仍需完成的工作
     * （学习会话缓存持久化等）不随页面取消；与 ViewModel 生命周期解耦。
     */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 系统内存压力事件（[android.content.ComponentCallbacks2] 常量）。
     * 一次性事件而不是状态：UI 收到后收缩 WebView 预热池，不残留旧压力值。
     */
    val memoryPressure = MutableSharedFlow<Int>(extraBufferCapacity = 1)

    val database: AppDatabase = AppDatabase.get(appContext)

    val mdxParser: MdxParser = MdxParserImpl(appContext)

    /** 词条正文按需解析（索引导入配套）：首次用到某词时回读 MDX 并写回词条行。 */
    val entryContentLoader: EntryContentLoader = MdxEntryContentLoader(mdxParser)

    /** 内容检查元数据：完成标记与内容版本，避免进入学习页时反复全表 COUNT。 */
    val contentCheckMetaStore: ContentCheckMetaStore = ContentCheckMetaStore(appContext)

    val dictionaryRepository: DictionaryRepository =
        DictionaryRepository(database, entryContentLoader, contentCheckMetaStore)

    val storageAccess: StorageAccess = StorageAccess(appContext)

    val dictionaryImporter: DictionaryImporter =
        DictionaryImporter(appContext, dictionaryRepository, mdxParser, storageAccess)

    /** 词典文件夹扫描器（需求变更：文件夹式导入）。 */
    val dictionaryFolderScanner: DictionaryFolderScanner = DictionaryFolderScanner(appContext)

    val progressRepository: ProgressRepository =
        ProgressRepository(database.progressDao(), database)

    val sessionRepository: SessionRepository =
        SessionRepository(database.dailySessionDao())

    /** 外观镜像：冷启动首帧同步读取真实外观（深/浅色与自定义底色），不等待数据库。 */
    val appearanceMirror: AppearanceMirror = AppearanceMirror(appContext)

    val settingsRepository: SettingsRepository =
        SettingsRepository(database.settingDao(), appearanceMirror)

    /** 搜索历史（第 4 层）：独立 DataStore，不进入学习设置与备份。 */
    val searchHistoryStore: SearchHistoryStore = SearchHistoryStore(appContext)

    /** 查词用例（第 4 层）：只读词典与词条，不修改全局进度。 */
    val searchUseCase: SearchUseCase = SearchUseCase(
        repository = dictionaryRepository,
        indexStore = HeadwordIndexStore(appContext),
    )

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

    /** 词表发起的临时复习队列：与每日目标会话隔离，进程内有效。 */
    val temporaryReviewHolder: TemporaryReviewHolder = TemporaryReviewHolder()

    /** 进行中的卡片学习会话：锁定会话日，跨 00:00 不自动结算。 */
    val activeStudySession: ActiveStudySession = ActiveStudySession()

    /** 智能筛选统计缓存：只在筛选设置/词典集合变化时重新过滤。 */
    val filterStatsCache: FilterStatsCache = FilterStatsCache(appContext)

    /** 学习 Tab 首屏快照：冷启动先用上次结果渲染书籍卡，后台再校准。 */
    val studyTabSnapshotStore: StudyTabSnapshotStore = StudyTabSnapshotStore(appContext)

    /**
     * 发音与音效仓库（第 9 层）：MDD 优先级回退、全局发音库、滑动音效。
     * 首次使用时才创建：构造函数里的 SoundPool 是 native 资源，不需要为冷启动首帧买单。
     */
    val audioRepository: AudioRepository by lazy {
        AudioRepository(appContext, dictionaryRepository, mdxParser)
    }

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
    fun createQuickLearnController(
        settings: AppSettings,
        dictation: Boolean = false,
    ): QuickLearnController =
        QuickLearnController(
            intervalMs = if (dictation) {
                settings.dictationQuickLearnIntervalMs
            } else {
                settings.quickLearnIntervalMs
            },
            maxIntervalMs = if (dictation) {
                AppSettings.MAX_DICTATION_QUICK_LEARN_INTERVAL_MS
            } else {
                AppConstants.MAX_QUICK_LEARN_INTERVAL_MS
            },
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

    /** 词典文件夹提供者缓存：同一文件夹只递归建一次索引（详情页注入 JS 与资源读取共用）。 */
    private val folderProviders = ConcurrentHashMap<String, FolderResourceProvider>()

    fun folderResourceProvider(uri: String): FolderResourceProvider {
        val key = uri.trim()
        return folderProviders.getOrPut(key) { FolderResourceProvider(appContext, Uri.parse(key)) }
    }

    /** 词典所在文件夹内的散文件相对路径（不含 MDX/MDD）；无文件夹或不可读返回空。 */
    suspend fun dictionaryFolderFiles(resourceFolderUri: String?): List<String> {
        val uri = resourceFolderUri?.trim().orEmpty()
        if (uri.isEmpty()) return emptyList()
        return try {
            folderResourceProvider(uri).listFiles()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            emptyList()
        }
    }

    /**
     * 词典资源读取器缓存（按 MDD 列表 + 资源文件夹）。
     *
     * 每个 MDD 首次读取资源时要解压全部文件名建立索引，大词典可达数秒；
     * 之前每次进入详情页都会重新建一遍。按最近使用缓存少量提供者，
     * 在“同一词典反复查词”和内存占用之间取平衡。
     */
    private val dictionaryResourceProviders =
        object : LinkedHashMap<String, MddResourceProvider>(4, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MddResourceProvider>?,
            ): Boolean = size > MAX_CACHED_RESOURCE_PROVIDERS
        }

    /**
     * 详情页资源读取器：优先词典文件夹中的散文件（CSS/JS/图片/字体），
     * 找不到时回退到 MDD；多卷 MDD 按 base、.1、.2… 顺序合并查找。
     * 同一词典返回同一个实例，MDD 文件名索引只建一次。
     */
    fun createDictionaryResourceProvider(
        mddUris: String,
        resourceFolderUri: String? = null,
    ): MddResourceProvider {
        val key = mddUris.trim() + "\n" + resourceFolderUri?.trim().orEmpty()
        synchronized(dictionaryResourceProviders) {
            dictionaryResourceProviders[key]?.let { return it }
            val providers = buildList {
                resourceFolderUri
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { uri -> add(folderResourceProvider(uri)) }
                addAll(
                    mddUris.lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .map { uri -> MddResourceProviderImpl(appContext, Uri.parse(uri)) },
                )
            }
            val provider = CompositeMddResourceProvider(providers)
            dictionaryResourceProviders[key] = provider
            return provider
        }
    }

    /**
     * 学习模式内存回收：释放词典资源读取器与文件夹文件列表缓存，
     * 让学习 Tab / 卡片页不背负查词/详情遗留的资源占用；下次查词按需重建。
     */
    fun trimForStudy() {
        synchronized(dictionaryResourceProviders) {
            dictionaryResourceProviders.clear()
        }
        synchronized(folderProviders) {
            folderProviders.clear()
        }
        mdxParser.clearCaches()
        MddResourceProviderImpl.clearCaches()
        audioRepository.clearCaches()
    }

    /**
     * 词典资源文件夹：只使用导入时为**这本词典**记录的文件夹。
     *
     * 绝不再回退到全局设置里的词典文件夹——那样会让所有词典共用同一批 JS/CSS/PNG，
     * 把某本词典（或用户另外发来的）文件变成全局文件。旧数据由启动时的 backfill
     * 按每本词典实际所在子文件夹补齐。
     */
    suspend fun resolveResourceFolderUri(dictionary: worlwindow.app.data.local.entity.DictionaryEntity): String =
        dictionary.resourceFolderUri.trim()

    init {
        CoroutineScope(Dispatchers.IO).launch {
            dictionaryRepository.recoverInterruptedImports()
            backfillDictionaryResourceFolders()
            resetCachesForNewSrsIfNeeded()
            resetContentFlagsForNewCheckIfNeeded()
        }
    }

    /**
     * 学习算法升级（熟悉度阶梯 → SM-2）后的缓存清理。
     *
     * 数据库迁移已清空单词进度与每日记录；这里再清掉基于旧算法生成的
     * 学习会话队列与筛选统计缓存，避免恢复到不兼容的旧队列。
     */
    private suspend fun resetCachesForNewSrsIfNeeded() {
        if (settingsRepository.srsAlgorithmVersion() >= SRS_ALGORITHM_VERSION) return
        studySessionCache.clear()
        filterStatsCache.clear()
        settingsRepository.setSrsAlgorithmVersion(SRS_ALGORITHM_VERSION)
    }

    /** 内容检查口径升级为「无释义（含无中文）」后，清一次旧结论并重跑检查。 */
    private suspend fun resetContentFlagsForNewCheckIfNeeded() {
        if (settingsRepository.contentCheckVersion() >= DictionaryRepository.CONTENT_CHECK_VERSION) return
        dictionaryRepository.resetContentFlags()
        studySessionCache.clear()
        filterStatsCache.clear()
        settingsRepository.setContentCheckVersion(DictionaryRepository.CONTENT_CHECK_VERSION)
    }

    /**
     * 旧版本导入的词典没有记录所在文件夹（详情页无法读取 CSS/JS/图片散文件）。
     * 启动时按已保存的词典文件夹补一次，只处理缺字段的词典；
     * 用户无需重新导入，也不用先打开“词典”Tab。
     */
    private suspend fun backfillDictionaryResourceFolders() {
        val existing = dictionaryRepository.getAll()
        if (existing.none { it.resourceFolderUri.isBlank() }) return
        val folder = settingsRepository.load().dictionaryFolderUri ?: return
        val scanned = runCatching {
            dictionaryFolderScanner.scan(Uri.parse(folder))
        }.getOrNull().orEmpty()
        if (scanned.isEmpty()) return
        // 按 MDX 原始名索引：显示名可被用户重命名，不能用于与文件名匹配。
        val byName = existing.associateBy { it.sourceName.ifBlank { it.name } }
        val now = System.currentTimeMillis()
        scanned.forEach { scannedDictionary ->
            val baseName = MddPairing.mdxBaseName(scannedDictionary.mdxName)
                ?: return@forEach
            val current = byName[baseName] ?: return@forEach
            if (current.resourceFolderUri.isNotBlank()) return@forEach
            runCatching {
                dictionaryRepository.fillResourceFolderUriIfBlank(
                    id = current.id,
                    folderUri = scannedDictionary.resourceFolderUri,
                    updatedAt = now,
                )
            }
        }
    }

    companion object {
        /** 资源提供者缓存数量：MDD 索引常驻内存，不宜过多。 */
        private const val MAX_CACHED_RESOURCE_PROVIDERS = 3

        /** 当前学习算法版本（SM-2 = 2）；升级时清空旧缓存。 */
        private const val SRS_ALGORITHM_VERSION = 2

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

    override suspend fun dictionaryWordKeys(dictionaryId: String, filter: SmartFilter): List<String> {
        val words = dictionaries.getDictionaryWordKeys(dictionaryId)
        if (!filter.excludeNoDefinitionWords) return words
        val excluded = dictionaries.getNoDefinitionWordKeys(dictionaryId)
        return if (excluded.isEmpty()) words else words.filterNot { it in excluded }
    }

    override suspend fun contentRevision(): String = dictionaries.contentRevision()

    override suspend fun allProgress(): List<WordProgressSnapshot> =
        progress.getAll().map { it.toSnapshot() }

    override suspend fun dueWordKeys(todayEpochDay: Long): List<String> =
        progress.dueWordKeys(todayEpochDay)

    override suspend fun progressRevision(): String = progress.progressRevision()

    override suspend fun pullReviewForward(wordKeys: Collection<String>, epochDay: Long) =
        progress.pullReviewForward(wordKeys, epochDay)
}

