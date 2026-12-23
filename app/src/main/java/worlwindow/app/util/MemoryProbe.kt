package worlwindow.app.util

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 详情页短暂的内存采样器：记录应用堆、native 堆与系统可用内存的峰值。
 *
 * WebView 的 DOM 主要在渲染进程里，不属于应用进程的 Java 堆；因此除了
 * `Runtime` 与 [Debug.getNativeHeapAllocatedSize]，同时记录系统 `availMem`
 * 的最低值作为整体压力指标。只在详情页打开期间采样，退出时输出一行汇总。
 */
class MemoryProbe(context: Context) {

    private val activityManager =
        context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var job: Job? = null
    private var peakAppBytes = 0L
    private var peakNativeBytes = 0L
    private var minAvailableBytes = Long.MAX_VALUE

    fun start() {
        synchronized(lock) {
            if (job != null) return
            peakAppBytes = 0L
            peakNativeBytes = 0L
            minAvailableBytes = Long.MAX_VALUE
            job = scope.launch {
                while (isActive) {
                    sample()
                    delay(SAMPLE_INTERVAL_MS)
                }
            }
        }
    }

    /** 停止采样并输出峰值汇总；[extra] 用于附带本轮其它统计。 */
    fun stopAndLog(label: String, extra: String = "") {
        val current = synchronized(lock) { job } ?: return
        sample()
        current.cancel()
        synchronized(lock) { job = null }
        val runtime = Runtime.getRuntime()
        val (app, native, available) = synchronized(lock) {
            Triple(peakAppBytes, peakNativeBytes, minAvailableBytes)
        }
        val availableText = if (available == Long.MAX_VALUE) "?" else "${available / MEGABYTE}MB"
        AppLog.i(
            "MEM",
            "$label 峰值: app堆=${app / MEGABYTE}MB（上限 ${runtime.maxMemory() / MEGABYTE}MB）, " +
                "native=${native / MEGABYTE}MB, 系统最低可用=$availableText" +
                if (extra.isBlank()) "" else ", $extra",
        )
        scope.cancel()
    }

    private fun sample() {
        val runtime = Runtime.getRuntime()
        val appUsed = runtime.totalMemory() - runtime.freeMemory()
        val nativeUsed = Debug.getNativeHeapAllocatedSize()
        val info = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(info)
        synchronized(lock) {
            if (appUsed > peakAppBytes) peakAppBytes = appUsed
            if (nativeUsed > peakNativeBytes) peakNativeBytes = nativeUsed
            if (info.availMem < minAvailableBytes) minAvailableBytes = info.availMem
        }
    }

    private companion object {
        /** 查词会话很短，400ms 一次足以覆盖 WebView 预热与首帧。 */
        const val SAMPLE_INTERVAL_MS = 400L
        const val MEGABYTE = 1024L * 1024L
    }
}
