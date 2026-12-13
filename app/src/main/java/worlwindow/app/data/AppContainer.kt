package worlwindow.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import worlwindow.app.data.local.AppDatabase
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.repository.ProgressRepository
import worlwindow.app.data.repository.SessionRepository
import worlwindow.app.data.repository.SettingsRepository
import worlwindow.app.data.saf.StorageAccess
import worlwindow.app.parser.DictionaryImporter
import worlwindow.app.parser.MdxParser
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
