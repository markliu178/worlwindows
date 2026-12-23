package worlwindow.app.ui.web

import worlwindow.app.util.AppLog

/**
 * 词典诊断日志。
 *
 * 详情页 WebView 的脚本/CSS/音频加载、词典自带 JS 的控制台错误与运行环境探测
 * 都汇总到这里：既输出到 Logcat，也进入 [AppLog] 的内存缓冲与磁盘日志，
 * 供“诊断日志”页查看/复制/分享，方便在没有 adb 的机器上直接取证。
 */
object DictionaryDiagnostics {

    const val TAG = "WW-DICT"

    fun log(section: String, message: String) {
        // 默认只收集错误类信息：资源请求/命中、运行环境探测、脚本注入配置
        // 属于排查细节，需要时把 AppLog.verbose 设为 true。
        if (!AppLog.verbose && isVerboseOnly(section, message)) return
        AppLog.i("DICT", "[$section] $message")
    }

    /** 本轮不需要的细节日志分类；MISS / TIMEOUT / DENY / ERROR 始终保留。 */
    private fun isVerboseOnly(section: String, message: String): Boolean = when (section) {
        "setup", "probe" -> true
        "res" -> RESULT_PREFIXES.none { message.startsWith(it) }
        else -> false
    }

    private val RESULT_PREFIXES = listOf("MISS", "TIMEOUT", "DENY", "ERROR")

    /** 当前进程内的词典日志（诊断用）。 */
    fun dump(): String = AppLog.snapshot()
        .filter { it.contains("/DICT") }
        .joinToString("\n")

    /** 只清空内存中的词典日志，磁盘日志保留。 */
    fun clear() = AppLog.clearMemory()
}
