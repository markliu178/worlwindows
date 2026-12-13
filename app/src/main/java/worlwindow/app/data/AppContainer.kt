package worlwindow.app.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import worlwindow.app.data.local.AppDatabase
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.repository.ProgressRepository
import worlwindow.app.data.repository.SessionRepository
import worlwindow.app.data.repository.SettingsRepository
import worlwindow.app.data.saf.StorageAccess
import worlwindow.app.data.search.SearchHistoryStore
import worlwindow.app.domain.search.SearchUseCase
import worlwindow.app.parser.DictionaryImporter
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.MdxParser
import worlwindow.app.parser.mdd.CompositeMddResourceProvider
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import worlwindow.app.parser.mdx.MdxParserImpl

/**
 * 依赖装配容器（跨层契约 5.2）。
 *
 * 单例持有数据库、仓库与 SAF 访问入口；ViewModel / 引擎统一从这里取依赖，
 * UI 不得直接持有 DAO。
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val database: AppDatabase = AppDatabase.get(appContext)

    val dictionaryRepository: DictionaryRepository =
        DictionaryRepository(database)

    val mdxParser: MdxParser = MdxParserImpl(appContext)

    val storageAccess: StorageAccess = StorageAccess(appContext)

    val dictionaryImporter: DictionaryImporter =
        DictionaryImporter(appContext, dictionaryRepository, mdxParser, storageAccess)

    val progressRepository: ProgressRepository =
        ProgressRepository(database.progressDao())

    val sessionRepository: SessionRepository =
        SessionRepository(database.dailySessionDao())

    val settingsRepository: SettingsRepository =
        SettingsRepository(database.settingDao())

    /** 搜索历史（第 4 层）：独立 DataStore，不进入学习设置与备份。 */
    val searchHistoryStore: SearchHistoryStore = SearchHistoryStore(appContext)

    /** 查词用例（第 4 层）：只读词典与词条，不修改全局进度。 */
    val searchUseCase: SearchUseCase = SearchUseCase(dictionaryRepository)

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
