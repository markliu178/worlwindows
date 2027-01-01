package worlwindow.app

import android.app.Application
import android.content.ComponentCallbacks2
import worlwindow.app.data.AppContainer
import worlwindow.app.parser.mdd.MddResourceProviderImpl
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

    /**
     * 系统内存压力回调：优先释放可重建的词典/发音缓存，
     * 把堆让给 WebView 与 Compose，避免分配失败直接 OOM。
     *
     * 仅切后台（UI_HIDDEN / BACKGROUND）不清缓存，避免回到查词详情后切词重新加载；
     * RUNNING_LOW 只收缩 WebView 预热池，更高压力才清词典缓存。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            return
        }
        if (level < ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return
        if (!::container.isInitialized) return
        // 通知详情页收缩 WebView 预热池（只保留当前词典，冷却后恢复）。
        container.memoryPressure.tryEmit(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            MddResourceProviderImpl.clearCaches()
            container.mdxParser.clearCaches()
            container.audioRepository.clearCaches()
            container.dictionaryRepository.clearWordKeysCache()
            AppLog.i("APP", "内存紧张（level=$level），已释放词典缓存")
        }
    }
}
