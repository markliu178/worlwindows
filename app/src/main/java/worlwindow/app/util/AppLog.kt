package worlwindow.app.util

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 应用日志：内存环形缓冲 + 文件持久化 + 崩溃记录。
 *
 * - Logcat 照常输出（tag = [TAG]）；
 * - 最近 [MAX_MEMORY_LINES] 行留在内存，日志查看页可即时刷新；
 * - 同时异步追加到 filesDir/logs/app.log，超过 [MAX_FILE_BYTES] 滚动为 app.log.1，
 *   应用被杀后仍能取证；
 * - 未捕获异常在进程退出前同步写入 app.log 与 crash.log，
 *   下次启动日志页可直接看到“上次崩溃”。
 *
 * 普通日志的磁盘写入不在主线程完成；崩溃处理除外（进程即将退出，必须同步写完）。
 */
object AppLog {

    /** Logcat 统一 tag。 */
    const val TAG = "WW"

    private const val MAX_MEMORY_LINES = 1200
    private const val MAX_FILE_BYTES = 512 * 1024L

    /** 单条日志的最大长度：词典脚本常打印整段 HTML，截断后再入日志。 */
    private const val MAX_MESSAGE_CHARS = 600

    /** 崩溃日志中的内存数值换算。 */
    private const val MEGABYTE = 1024L * 1024L
    private const val LOG_DIR = "logs"
    private const val LOG_FILE = "app.log"
    private const val LOG_FILE_OLD = "app.log.1"
    private const val CRASH_FILE = "crash.log"

    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** 文件写入锁：普通日志与崩溃日志共用，避免两个线程交错写坏行。 */
    private val fileLock = Any()

    @Volatile
    private var logDir: File? = null

    @Volatile
    private var executor: ExecutorService? = null

    /** 初始化日志目录与后台写入线程；重复调用无副作用。 */
    fun init(context: Context) {
        val appContext = context.applicationContext
        if (logDir == null) {
            val dir = File(appContext.filesDir, LOG_DIR)
            runCatching { dir.mkdirs() }
            logDir = dir
        }
        if (executor == null) {
            executor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "ww-log").apply { isDaemon = true }
            }
        }
        i("APP", "启动 ${appVersion(appContext)}，设备 ${android.os.Build.MANUFACTURER} " +
            "${android.os.Build.MODEL}，Android ${android.os.Build.VERSION.RELEASE}")
    }

    /**
     * 安装全局未捕获异常处理器：先把崩溃写进日志，再交回系统默认处理
     * （保留系统崩溃弹窗/统计行为）。
     */
    fun installCrashHandler(context: Context) {
        init(context)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            writeCrash(thread, throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    /**
     * 是否收集详细日志（[v] 与 DictionaryDiagnostics 的资源/探测分类）。
     *
     * 默认关闭：内存缓冲与磁盘日志只保留关键信息；logcat 仍能看到详细输出。
     * 需要排查时在启动处设为 true 即可。
     */
    @Volatile
    var verbose: Boolean = false

    fun d(tag: String, message: String, error: Throwable? = null) = log("D", tag, message, error)

    /**
     * 详细日志：始终写 logcat，只有 [verbose] 时才进入内存缓冲与磁盘日志。
     * 用于资源请求、探测结果、预热池等高频细节。
     */
    fun v(tag: String, message: String) {
        if (verbose) {
            log("D", tag, message, null)
            return
        }
        Log.d(TAG, "$tag: $message")
    }

    fun i(tag: String, message: String, error: Throwable? = null) = log("I", tag, message, error)

    fun w(tag: String, message: String, error: Throwable? = null) = log("W", tag, message, error)

    fun e(tag: String, message: String, error: Throwable? = null) = log("E", tag, message, error)

    /** 当前进程的日志快照（旧 → 新）。 */
    fun snapshot(): List<String> = synchronized(lock) { lines.toList() }

    /** 上次崩溃记录（进程被杀后仍保留），没有则返回 null。 */
    fun readCrash(context: Context): String? = runCatching {
        val file = File(File(context.applicationContext.filesDir, LOG_DIR), CRASH_FILE)
        file.takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** 导出全部可用日志：上次崩溃 + 磁盘历史 + 本次运行内存。 */
    fun exportText(context: Context): String {
        val appContext = context.applicationContext
        val dir = File(appContext.filesDir, LOG_DIR)
        return buildList {
            readCrash(appContext)?.let { add("=== 上次崩溃 ===\n$it") }
            listOf(LOG_FILE_OLD, LOG_FILE).forEach { name ->
                runCatching { File(dir, name).takeIf { it.exists() }?.readText() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { add("=== $name ===\n$it") }
            }
            val memory = snapshot()
            if (memory.isNotEmpty()) add("=== 本次运行 ===\n" + memory.joinToString("\n"))
        }.joinToString("\n\n")
    }

    /** 清空内存日志与磁盘日志（包括上次崩溃记录）。 */
    fun clear(context: Context) {
        clearMemory()
        val dir = File(context.applicationContext.filesDir, LOG_DIR)
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    /** 只清空内存缓冲，磁盘日志保留。 */
    fun clearMemory() {
        synchronized(lock) { lines.clear() }
    }

    // ------------------------------------------------------------------ 内部

    private fun log(level: String, tag: String, message: String, error: Throwable?) {
        val shortMessage = if (message.length > MAX_MESSAGE_CHARS) {
            message.take(MAX_MESSAGE_CHARS) + "…(共 ${message.length} 字符)"
        } else {
            message
        }
        val line = synchronized(lock) {
            val formatted = "${timeFormat.format(Date())} $level/$tag: $shortMessage"
            lines.addLast(formatted)
            while (lines.size > MAX_MEMORY_LINES) lines.removeFirst()
            formatted
        }

        val logcatMessage = if (error != null) {
            "$tag: $shortMessage\n" + Log.getStackTraceString(error)
        } else {
            "$tag: $shortMessage"
        }
        Log.println(priorityOf(level), TAG, logcatMessage)

        val fileText = buildString {
            appendLine(line)
            if (error != null) appendLine(Log.getStackTraceString(error))
        }
        executor?.execute { appendToFile(fileText) }
    }

    private fun writeCrash(thread: Thread, throwable: Throwable) {
        val line = synchronized(lock) {
            val formatted = "${timeFormat.format(Date())} E/CRASH: " +
                "线程 ${thread.name} 未捕获异常 ${throwable.javaClass.name}: ${throwable.message}"
            lines.addLast(formatted)
            while (lines.size > MAX_MEMORY_LINES) lines.removeFirst()
            formatted
        }
        val runtime = Runtime.getRuntime()
        val text = buildString {
            appendLine(line)
            appendLine(
                "内存: max=${runtime.maxMemory() / MEGABYTE}MB " +
                    "total=${runtime.totalMemory() / MEGABYTE}MB " +
                    "free=${runtime.freeMemory() / MEGABYTE}MB",
            )
            appendLine(Log.getStackTraceString(throwable))
        }
        // 进程马上就要退出：同步写文件，不能交给后台线程。
        appendToFile(text)
        logDir?.let { dir -> runCatching { File(dir, CRASH_FILE).writeText(text) } }
        Log.e(TAG, "CRASH on ${thread.name}", throwable)
    }

    private fun appendToFile(text: String) {
        val dir = logDir ?: return
        synchronized(fileLock) {
            runCatching {
                val file = File(dir, LOG_FILE)
                if (file.length() > MAX_FILE_BYTES) {
                    val old = File(dir, LOG_FILE_OLD)
                    if (old.exists()) old.delete()
                    file.renameTo(old)
                }
                FileOutputStream(file, true).use { stream ->
                    stream.write(text.toByteArray())
                }
            }
        }
    }

    private fun priorityOf(level: String): Int = when (level) {
        "E" -> Log.ERROR
        "W" -> Log.WARN
        "I" -> Log.INFO
        else -> Log.DEBUG
    }

    private fun appVersion(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "v${info.versionName}"
    }.getOrDefault("v?")
}
