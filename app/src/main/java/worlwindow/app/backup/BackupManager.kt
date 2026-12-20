package worlwindow.app.backup

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import worlwindow.app.data.local.entity.GlobalWordProgressEntity
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.repository.ProgressRepository
import worlwindow.app.data.repository.SessionRepository
import worlwindow.app.engine.StudyOperationEntry
import java.io.IOException

/** 合并导入结果（需求 十三）。 */
sealed interface MergeResult {
    /** [mergedWords] 为合并涉及的单词数（含新增），[addedWords] 为本机原本没有的单词数。 */
    data class Success(val mergedWords: Int, val addedWords: Int, val mergedSessions: Int) : MergeResult

    data class Failure(val message: String) : MergeResult
}

/**
 * 备份与合并（第 11 层，需求 十三 全部、三 词典 Tab 5、十六.19）。
 *
 * - 导出：HTML 内嵌 JSON（[BackupHtmlCodec]）；从某词典发起时只导出该词典词条涉及的
 *   全局进度与相关每日记录；不导出学习设置；
 * - 导入：执行合并不覆盖（[ProgressMerger]），在同一数据库事务内完成，
 *   失败不破坏现有数据。
 *
 * UI 只调用 [buildExportHtml] / [importHtml]，文件读写经 SAF 由 [BackupFiles] 完成。
 */
class BackupManager(
    private val progressRepository: ProgressRepository,
    private val sessionRepository: SessionRepository,
    private val dictionaryRepository: DictionaryRepository,
) {

    /**
     * 生成备份 HTML。
     *
     * @param dictionaryId 为 null 时导出全部全局进度；否则只导出该词典词条涉及的进度
     *   （需求 十三.2）。
     *
     * 只备份真正学过的单词：没有任何操作记录的进度行等价于 0 进度，不收录；
     * 每日记录里的目标词表与操作记录同样只保留学过的词，避免导出大量无用数据。
     */
    suspend fun buildExportHtml(
        dictionaryId: String?,
        exportedAt: Long = System.currentTimeMillis(),
    ): ExportResult {
        val scope: Set<String>? = dictionaryId?.let { id ->
            dictionaryRepository.getDictionaryWordKeys(id).toHashSet()
        }
        val words = progressRepository.getAll()
            .filter { it.hasStudyProgress() }
            .filter { scope == null || it.wordKey in scope }
            .map { it.toBackupWord() }
        val wordKeys = words.map { it.wordKey }.toHashSet()
        val sessions = sessionRepository.allSessions()
            .filter { entity ->
                scope == null ||
                    entity.sourceDictionaryId == dictionaryId ||
                    entity.goalWords.split('\n').any { it.isNotBlank() && it in wordKeys }
            }
            .mapNotNull { entity -> sessionRepository.toBackupSession(entity, limitTo = wordKeys) }
        val html = BackupHtmlCodec.encode(
            BackupData(exportedAt = exportedAt, words = words, sessions = sessions),
        )
        return ExportResult(html = html, wordCount = words.size, sessionCount = sessions.size)
    }

    /** 导出结果：HTML 内容与统计。 */
    data class ExportResult(val html: String, val wordCount: Int, val sessionCount: Int)

    /** 解析备份 HTML 并合并导入；任何失败都返回 [MergeResult.Failure] 且不改动现有数据。 */
    suspend fun importHtml(html: String): MergeResult {
        val data = try {
            BackupHtmlCodec.decode(html)
        } catch (error: BackupFormatException) {
            return MergeResult.Failure(error.message ?: "备份文件格式无法识别")
        }
        if (data.words.isEmpty() && data.sessions.isEmpty()) {
            return MergeResult.Failure("备份文件中没有可导入的进度")
        }
        // 只处理有进度的单词：没有操作记录的条目等价于 0 进度，不建库、不占记录。
        val studied = data.words.filter { it.hasProgress() }.map { it.wordKey }.toHashSet()
        val words = data.words.filter { it.wordKey in studied }
        val sessions = data.sessions
            .map { session ->
                session.copy(
                    goalWords = session.goalWords.filter { it in studied },
                    operations = session.operations.filter { it.wordKey in studied },
                )
            }
            .filter { it.goalWords.isNotEmpty() || it.operations.isNotEmpty() }
        if (words.isEmpty() && sessions.isEmpty()) {
            return MergeResult.Failure("备份文件中没有可导入的进度")
        }
        return try {
            progressRepository.withTransaction {
                val (merged, added) = progressRepository.mergeWords(words)
                val mergedSessions = sessionRepository.mergeImported(sessions)
                MergeResult.Success(
                    mergedWords = merged,
                    addedWords = added,
                    mergedSessions = mergedSessions,
                )
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            MergeResult.Failure("导入失败，现有学习进度未被修改")
        }
    }
}

/** 备份文件读写（SAF URI，IO 线程）。 */
object BackupFiles {

    /** 读取备份上限，防止误选超大文件占满内存。 */
    private const val MAX_BACKUP_BYTES = 32L * 1024 * 1024

    suspend fun read(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (out.size().toLong() + read > MAX_BACKUP_BYTES) {
                        throw IOException("备份文件过大")
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            } ?: throw IOException("无法打开备份文件")
            String(bytes, Charsets.UTF_8)
        } catch (error: IOException) {
            throw IOException("无法读取备份文件：${error.message}")
        }
    }

    suspend fun write(context: Context, uri: Uri, html: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                    output.write(html.toByteArray(Charsets.UTF_8))
                } ?: throw IOException("无法打开导出位置")
            }.isSuccess
        }

    /** 默认导出文件名。 */
    fun defaultFileName(prefix: String, epochDay: Long): String = "$prefix-$epochDay.html"
}

// ------------------------------------------------------------------ 实体 ↔ 备份模型

internal fun GlobalWordProgressEntity.toBackupWord() = BackupWordProgress(
    wordKey = wordKey,
    displayWord = displayWord,
    familiarity = familiarity,
    nextReviewEpochDay = nextReviewEpochDay,
    remainingToday = remainingToday,
    lastAction = lastAction,
    lastActionEpochDay = lastActionEpochDay,
    everMarkedVeryFamiliar = everMarkedVeryFamiliar,
    updatedAt = updatedAt,
    efactor = efactor,
    intervalDays = intervalDays,
    errorCount = errorCount,
    reviewCount = reviewCount,
    lastRating = lastRating,
    lastReviewedAt = lastReviewedAt,
)

/** 是否有真实学习进度：没有任何操作记录的记录等价于 0 进度，不参与备份。 */
internal fun GlobalWordProgressEntity.hasStudyProgress(): Boolean =
    lastAction != null || familiarity > 0 || everMarkedVeryFamiliar ||
        lastActionEpochDay > 0 || intervalDays > 0

/** 备份条目是否有真实学习进度（导入时同样只处理这些条目）。 */
internal fun BackupWordProgress.hasProgress(): Boolean =
    lastAction != null || familiarity > 0 || everMarkedVeryFamiliar ||
        lastActionEpochDay > 0 || intervalDays > 0

internal fun StudyOperationEntry.toBackupOperation() = BackupOperation(
    wordKey = wordKey,
    action = action.name,
    epochDay = epochDay,
    timestampMillis = timestampMillis,
    reappearance = reappearance,
    mode = mode.name,
    undone = undone,
)
