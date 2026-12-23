package worlwindow.app.backup

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import worlwindow.app.util.WordKey

/** 备份中的单个单词进度（全局维度，需求 十三.5）。 */
data class BackupWordProgress(
    val wordKey: String,
    val displayWord: String = "",
    val familiarity: Int = 0,
    val nextReviewEpochDay: Long = 0,
    val remainingToday: Int = 0,
    val lastAction: String? = null,
    val lastActionEpochDay: Long = 0,
    val everMarkedVeryFamiliar: Boolean = false,
    val updatedAt: Long = 0,
    // SM-2 长期记忆参数（旧备份没有这些字段，解析时取默认值）
    val efactor: Double = 2.5,
    val intervalDays: Int = 0,
    val errorCount: Int = 0,
    val reviewCount: Int = 0,
    val lastRating: String? = null,
    val lastReviewedAt: Long = 0,
)

/** 备份中的一条当日操作记录（对应 daily_sessions.operationsJson）。 */
data class BackupOperation(
    val wordKey: String,
    val action: String,
    val epochDay: Long,
    val timestampMillis: Long,
    val reappearance: Boolean,
    val mode: String,
    val undone: Boolean = false,
)

/** 备份中的每日记录（需求 二.8 DailySession）。 */
data class BackupDailySession(
    val dateEpochDay: Long,
    val newTarget: Int = 0,
    val completedCount: Int = 0,
    val extraCount: Int = 0,
    val goalWords: List<String> = emptyList(),
    val plannedTotal: Int = 0,
    val completionCelebrated: Boolean = false,
    val sourceDictionaryId: String? = null,
    val settled: Boolean = false,
    val operations: List<BackupOperation> = emptyList(),
)

/** 备份文件数据体（只含进度数据，不含学习设置，需求 十三.3）。 */
data class BackupData(
    val formatVersion: Int = BackupHtmlCodec.FORMAT_VERSION,
    val exportedAt: Long,
    val words: List<BackupWordProgress>,
    val sessions: List<BackupDailySession>,
)

/** 备份文件无法识别或已损坏。 */
class BackupFormatException(message: String) : Exception(message)

/**
 * HTML 内嵌 JSON 备份编解码（第 11 层，需求 十三.1、跨层契约 5.5）。
 *
 * 文件是一个可直接用浏览器打开的 HTML，其中用固定标记
 * `<script type="application/json" id="worlwindow-backup-data">…</script>` 内嵌 JSON 数据块；
 * 导入时只依赖该标记，容忍未知字段。
 */
object BackupHtmlCodec {

    const val FORMAT_VERSION = 1

    /** 数据块元素 id（固定标记，导入解析依赖它）。 */
    const val DATA_ELEMENT_ID = "worlwindow-backup-data"

    private val DATA_BLOCK_REGEX = Regex(
        "<script[^>]*\\bid=[\"']$DATA_ELEMENT_ID[\"'][^>]*>(.*?)</script>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    /** 编码为 HTML 文档。 */
    fun encode(data: BackupData): String {
        val json = toJson(data).toString()
            // 防止单词内容中的 "</script>" 提前结束脚本块；JSON 允许 \u 转义。
            .replace("<", "\\u003c")
        val title = "世界之窗学习进度备份"
        val summary = "共 ${data.words.size} 个单词、${data.sessions.size} 天记录；" +
            "可在“词典”页通过“导入备份”合并恢复。"
        return buildString {
            append("<!DOCTYPE html>\n")
            append("<html lang=\"zh-CN\">\n<head>\n")
            append("<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
            append("<title>").append(title).append("</title>\n")
            append("<style>body{font-family:system-ui,sans-serif;margin:24px;line-height:1.6}h1{font-size:20px}</style>\n")
            append("</head>\n<body>\n")
            append("<h1>").append(title).append("</h1>\n")
            append("<p>").append(summary).append("</p>\n")
            append("<script type=\"application/json\" id=\"").append(DATA_ELEMENT_ID).append("\">")
            append(json)
            append("</script>\n")
            append("</body>\n</html>\n")
        }
    }

    /** 从 HTML 文本中解析数据块；缺失或损坏时抛出 [BackupFormatException]。 */
    fun decode(html: String): BackupData {
        val raw = DATA_BLOCK_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: throw BackupFormatException("备份文件中没有进度数据块")
        val root = try {
            JSONObject(raw)
        } catch (error: JSONException) {
            throw BackupFormatException("备份数据块不是合法 JSON")
        }
        if (!root.has("words") && !root.has("sessions")) {
            throw BackupFormatException("备份数据缺少单词进度")
        }
        return try {
            val words = root.optJSONArray("words")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let { parseWord(it) }
                }
            }.orEmpty()
            val sessions = root.optJSONArray("sessions")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let { parseSession(it) }
                }
            }.orEmpty()
            BackupData(
                formatVersion = root.optInt("formatVersion", FORMAT_VERSION),
                exportedAt = root.optLong("exportedAt", 0L),
                words = words,
                sessions = sessions,
            )
        } catch (error: JSONException) {
            throw BackupFormatException("备份数据字段格式错误")
        }
    }

    // ------------------------------------------------------------------ 编码

    private fun toJson(data: BackupData): JSONObject = JSONObject()
        .put("formatVersion", data.formatVersion)
        .put("exportedAt", data.exportedAt)
        .put("app", "worlwindow")
        .put("words", JSONArray().also { array ->
            data.words.forEach { array.put(wordJson(it)) }
        })
        .put("sessions", JSONArray().also { array ->
            data.sessions.forEach { array.put(sessionJson(it)) }
        })

    private fun wordJson(word: BackupWordProgress): JSONObject = JSONObject()
        .put("wordKey", word.wordKey)
        .put("displayWord", word.displayWord)
        .put("familiarity", word.familiarity)
        .put("nextReviewEpochDay", word.nextReviewEpochDay)
        .put("remainingToday", word.remainingToday)
        .put("lastAction", word.lastAction ?: JSONObject.NULL)
        .put("lastActionEpochDay", word.lastActionEpochDay)
        .put("everMarkedVeryFamiliar", word.everMarkedVeryFamiliar)
        .put("updatedAt", word.updatedAt)
        .put("efactor", word.efactor)
        .put("intervalDays", word.intervalDays)
        .put("errorCount", word.errorCount)
        .put("reviewCount", word.reviewCount)
        .put("lastRating", word.lastRating ?: JSONObject.NULL)
        .put("lastReviewedAt", word.lastReviewedAt)

    /**
     * 被筛除进度删除前的快照（与备份 words 数组同格式）。
     * 写入应用目录，用户需要时可以手工恢复。
     */
    fun encodeWordProgressSnapshot(words: List<BackupWordProgress>): String =
        JSONArray().also { array -> words.forEach { array.put(wordJson(it)) } }.toString()

    private fun sessionJson(session: BackupDailySession): JSONObject = JSONObject()
        .put("dateEpochDay", session.dateEpochDay)
        .put("newTarget", session.newTarget)
        .put("completedCount", session.completedCount)
        .put("extraCount", session.extraCount)
        .put("goalWords", JSONArray(session.goalWords))
        .put("plannedTotal", session.plannedTotal)
        .put("completionCelebrated", session.completionCelebrated)
        .put("sourceDictionaryId", session.sourceDictionaryId ?: JSONObject.NULL)
        .put("settled", session.settled)
        .put("operations", JSONArray().also { array ->
            session.operations.forEach { operation ->
                array.put(
                    JSONObject()
                        .put("wordKey", operation.wordKey)
                        .put("action", operation.action)
                        .put("epochDay", operation.epochDay)
                        .put("timestampMillis", operation.timestampMillis)
                        .put("reappearance", operation.reappearance)
                        .put("mode", operation.mode)
                        .put("undone", operation.undone),
                )
            }
        })

    // ------------------------------------------------------------------ 解码（容忍未知字段）

    private fun parseWord(json: JSONObject): BackupWordProgress? {
        // 匹配按单词文本，大小写处理与全局搜索一致（需求 十三.6）。
        val wordKey = WordKey.of(json.optString("wordKey", ""))
        if (wordKey.isEmpty()) return null
        return BackupWordProgress(
            wordKey = wordKey,
            displayWord = json.optString("displayWord", ""),
            familiarity = json.optInt("familiarity", 0),
            nextReviewEpochDay = json.optLong("nextReviewEpochDay", 0L),
            remainingToday = json.optInt("remainingToday", 0).coerceAtLeast(0),
            lastAction = json.optString("lastAction", "")
                .takeIf { it.isNotEmpty() && it != "null" },
            lastActionEpochDay = json.optLong("lastActionEpochDay", 0L),
            everMarkedVeryFamiliar = json.optBoolean("everMarkedVeryFamiliar", false),
            updatedAt = json.optLong("updatedAt", 0L),
            efactor = json.optDouble("efactor", 2.5),
            intervalDays = json.optInt("intervalDays", 0).coerceAtLeast(0),
            errorCount = json.optInt("errorCount", 0).coerceAtLeast(0),
            reviewCount = json.optInt("reviewCount", 0).coerceAtLeast(0),
            lastRating = json.optString("lastRating", "")
                .takeIf { it.isNotEmpty() && it != "null" },
            lastReviewedAt = json.optLong("lastReviewedAt", 0L),
        )
    }

    private fun parseSession(json: JSONObject): BackupDailySession = BackupDailySession(
        dateEpochDay = json.optLong("dateEpochDay", 0L),
        newTarget = json.optInt("newTarget", 0),
        completedCount = json.optInt("completedCount", 0),
        extraCount = json.optInt("extraCount", 0),
        goalWords = json.optJSONArray("goalWords")?.let { array ->
            (0 until array.length()).map { WordKey.of(array.optString(it)) }
        }.orEmpty(),
        plannedTotal = json.optInt("plannedTotal", 0),
        completionCelebrated = json.optBoolean("completionCelebrated", false),
        sourceDictionaryId = json.optString("sourceDictionaryId", "")
            .takeIf { it.isNotEmpty() && it != "null" },
        settled = json.optBoolean("settled", false),
        operations = json.optJSONArray("operations")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { item ->
                    val wordKey = WordKey.of(item.optString("wordKey", ""))
                    if (wordKey.isEmpty()) {
                        null
                    } else {
                        BackupOperation(
                            wordKey = wordKey,
                            action = item.optString("action", "KNOWN"),
                            epochDay = item.optLong("epochDay", 0L),
                            timestampMillis = item.optLong("timestampMillis", 0L),
                            reappearance = item.optBoolean("reappearance", false),
                            mode = item.optString("mode", "GOAL"),
                            undone = item.optBoolean("undone", false),
                        )
                    }
                }
            }
        }.orEmpty(),
    )
}
