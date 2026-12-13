package worlwindow.app.data

import android.content.Context
import worlwindow.app.data.local.AppDatabase
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.repository.ProgressRepository
import worlwindow.app.data.repository.SessionRepository
import worlwindow.app.data.repository.SettingsRepository
import worlwindow.app.data.saf.StorageAccess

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
        DictionaryRepository(database.dictionaryDao())

    val progressRepository: ProgressRepository =
        ProgressRepository(database.progressDao())

    val sessionRepository: SessionRepository =
        SessionRepository(database.dailySessionDao())

    val settingsRepository: SettingsRepository =
        SettingsRepository(database.settingDao())

    val storageAccess: StorageAccess = StorageAccess(appContext)

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}
