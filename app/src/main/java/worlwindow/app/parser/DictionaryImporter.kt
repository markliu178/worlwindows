package worlwindow.app.parser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.saf.StorageAccess
import worlwindow.app.parser.mdd.MddPairing
import worlwindow.app.parser.mdd.MddResourceProviderImpl
import worlwindow.app.parser.mdx.MdxParseException
import worlwindow.app.util.AppLog
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** 导入结果。 */
sealed interface ImportResult {
    data class Success(val dictionaryId: String, val entryCount: Long) : ImportResult
    data class Failure(val message: String, val dictionaryId: String? = null) : ImportResult
}

data class ImportProgress(
    val dictionaryId: String,
    val importedEntries: Long,
    val totalEntries: Long,
) {
    val percent: Int
        get() = if (totalEntries <= 0) 0 else
            (importedEntries * 100.0 / totalEntries).toInt().coerceIn(0, 100)
}

/** 标准未加密 MDX 与同名多卷 MDD 的流式导入器。 */
class DictionaryImporter(
    private val context: Context,
    private val dictionaryRepository: DictionaryRepository,
    private val mdxParser: MdxParser,
    private val storageAccess: StorageAccess,
) {
    suspend fun import(
        mdxUri: Uri,
        mddUris: List<Uri> = emptyList(),
        /** 文件夹导入时传入词典所在文件夹的 SAF 树 URI，供详情页读取 CSS/JS/图片散文件。 */
        resourceFolderUri: String? = null,
        onProgress: suspend (ImportProgress) -> Unit = {},
    ): ImportResult = dictionaryRepository.runExclusiveImport {
        withContext(Dispatchers.IO) {
            var dictionaryId: String? = null
            var replacedDictionary: DictionaryEntity? = null
            // 导入会覆盖 MDD/MDX，先清掉按 URI 缓存的索引与资源内容。
            runCatching { MddResourceProviderImpl.clearCaches() }
            try {
                val mdxName = displayName(mdxUri)
                val baseName = MddPairing.mdxBaseName(mdxName) ?: throw MdxParseException()
                val namedMdds = mddUris.map { NamedUri(it, displayName(it)) }
                val pairedMdds = MddPairing.pair(mdxName, namedMdds, NamedUri::name)
                // 优先按 MDX 原始名识别同一本词典：显示名可能已被用户重命名。
                val existing = dictionaryRepository.findBySourceName(baseName)
                    ?: dictionaryRepository.findByName(baseName)
                replacedDictionary = existing
                val id = existing?.id ?: UUID.randomUUID().toString()
                dictionaryId = id
                val now = System.currentTimeMillis()
                val priority = existing?.priority
                    ?: ((dictionaryRepository.getAll().maxOfOrNull { it.priority } ?: -1) + 1)
                val pending = DictionaryEntity(
                    id = id,
                    name = existing?.name ?: baseName,
                    sourceName = existing?.sourceName?.takeIf { it.isNotBlank() } ?: baseName,
                    mdxUri = mdxUri.toString(),
                    mddUris = pairedMdds.joinToString("\n") { it.uri.toString() },
                    resourceFolderUri = resourceFolderUri?.takeIf { it.isNotBlank() }
                        ?: existing?.resourceFolderUri.orEmpty(),
                    priority = priority,
                    parseStatus = ParseStatus.PENDING.name,
                    entryCount = 0,
                    addedAt = existing?.addedAt ?: now,
                    updatedAt = now,
                )
                dictionaryRepository.upsert(pending)

                val header = mdxParser.readHeader(mdxUri)
                dictionaryRepository.beginImport(
                    pending.copy(
                        parseStatus = ParseStatus.PARSING.name,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                onProgress(ImportProgress(id, 0, header.entryCount.toLong()))

                // 导入时校验全部 MDD 的文件头与块索引（不读取全部文件名）。
                // 损坏的发音/图片分卷只记录警告，不让整本词典（词条索引）导入失败：
                // 与 MDict / 词悦一致，MDD 缺失时词典仍可查词，只是没有图片/发音。
                pairedMdds.forEach { mdd ->
                    try {
                        MddResourceProviderImpl(context, mdd.uri).validate()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        AppLog.w("IMPORT", "MDD 校验失败（继续导入 MDX）: ${mdd.uri}", error)
                    }
                }

                // 与欧路 / MDict 等阅读器一致：只读取词条索引（单词 → 记录位置），
                // 不解压正文、不解析 HTML、不整库保存原文；正文在查词/学习到该词时按需解析。
                val batch = ArrayList<EntryEntity>(BATCH_SIZE)
                var imported = 0L
                mdxParser.forEachKey(mdxUri) { key ->
                    batch += key.toEntity(id)
                    if (batch.size >= BATCH_SIZE) {
                        dictionaryRepository.appendEntries(batch)
                        imported += batch.size
                        batch.clear()
                        onProgress(ImportProgress(id, imported, header.entryCount.toLong()))
                    }
                }
                if (batch.isNotEmpty()) {
                    dictionaryRepository.appendEntries(batch)
                    imported += batch.size
                    batch.clear()
                }
                onProgress(ImportProgress(id, imported, maxOf(imported, header.entryCount.toLong())))
                dictionaryRepository.markReady(id, imported, System.currentTimeMillis())
                releaseReplacedPermissions(replacedDictionary)
                AppLog.i("IMPORT", "导入完成 $mdxName: $imported 条词条")
                ImportResult.Success(id, imported)
            } catch (error: CancellationException) {
                dictionaryId?.let { id ->
                    withContext(NonCancellable) {
                        runCatching {
                            dictionaryRepository.markFailed(id, System.currentTimeMillis())
                            releaseReplacedPermissions(replacedDictionary)
                        }
                    }
                }
                throw error
            } catch (error: Exception) {
                // 记录真实原因（日志 + 返回给界面），不再只显示笼统的“解析失败”。
                AppLog.e("IMPORT", "导入失败: $mdxUri", error)
                dictionaryId?.let { id ->
                    runCatching {
                        dictionaryRepository.markFailed(id, System.currentTimeMillis())
                        releaseReplacedPermissions(replacedDictionary)
                    }
                }
                ImportResult.Failure(error.message ?: "解析失败", dictionaryId)
            }
        }
    }

    /** 释放被替换词典不再被引用的 SAF 权限；失败只记日志，不影响导入结果。 */
    private suspend fun releaseReplacedPermissions(previous: DictionaryEntity?) {
        if (previous == null) return
        try {
            val retainedUris = dictionaryRepository.getAll().flatMap { dictionary ->
                listOf(dictionary.mdxUri) + dictionary.mddUris.lines().filter { it.isNotBlank() }
            }.toSet()
            val previousUris = listOf(previous.mdxUri) +
                previous.mddUris.lines().filter { it.isNotBlank() }
            previousUris.filterNot { it in retainedUris }
                .forEach { uri -> storageAccess.releasePersistedPermission(Uri.parse(uri)) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AppLog.w("IMPORT", "释放旧词典权限失败（忽略）", error)
        }
    }

    private fun displayName(uri: Uri): String {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) {
                cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        val fallback = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
        return fallback?.let(Uri::decode)?.takeIf { it.isNotBlank() } ?: throw MdxParseException()
    }

    /** 索引行：只有单词与记录位置，正文派生字段留给按需解析。 */
    private fun MdxKeyLocation.toEntity(dictionaryId: String): EntryEntity = EntryEntity(
        dictionaryId = dictionaryId,
        word = word,
        wordFolded = word.trim().lowercase(Locale.ROOT),
        articleOffset = offset,
        articleLength = length,
    )

    private data class NamedUri(val uri: Uri, val name: String)

    private companion object {
        /** 每批写入的索引行数；索引行很小，大批量事务可显著缩短大词典的导入时间。 */
        const val BATCH_SIZE = 1000
    }
}
