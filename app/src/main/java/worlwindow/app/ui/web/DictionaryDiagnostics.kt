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
        AppLog.i("DICT", "[$section] $message")
    }

    /** 当前进程内的词典日志（诊断用）。 */
    fun dump(): String = AppLog.snapshot()
        .filter { it.contains("/DICT") }
        .joinToString("\n")

    /** 只清空内存中的词典日志，磁盘日志保留。 */
    fun clear() = AppLog.clearMemory()
}
