package worlwindow.app

import android.app.Application
import worlwindow.app.data.AppContainer
import worlwindow.app.util.AppLog

/**
 * 应用入口。
 *
 * 第 2 层起由 AppContainer 统一装配数据库、仓库与 SAF 访问入口；
 * 后续层的 ViewModel / 引擎从 container 取依赖。
 */
class WorlWindowApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // 先装崩溃记录与日志，再初始化依赖：初始化过程中的异常也能留下现场。
        AppLog.installCrashHandler(this)
        container = AppContainer.get(this)
    }
}
