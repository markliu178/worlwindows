package worlwindow.app

import android.app.Application
import worlwindow.app.data.AppContainer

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
        container = AppContainer.get(this)
    }
}
