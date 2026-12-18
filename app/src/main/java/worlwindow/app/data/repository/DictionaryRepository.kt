package worlwindow.app.data.repository

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import worlwindow.app.data.local.AppDatabase
import worlwindow.app.data.local.dao.EntryWordRow
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.model.toSummary
import worlwindow.app.util.AppLog
import worlwindow.app.util.WordKey

/** 按需解析 MDX 正文的入口（parser 层实现，数据层通过接口调用，保持分层）。 */
fun interface EntryContentLoader {
    /**
     * 按 [entries] 的记录位置读取并解析正文，返回更新后的词条（contentParsed = true）。
     * 实现应只解析一次文件头；单条解析失败时保持该条原样返回。
     */
    suspend fun load(mdxUri: String, entries: List<EntryEntity>): List<EntryEntity>
}

/**
 * 词典与词条的唯一数据入口；全局单词进度不在此处修改。
 *
 * 词条正文按需解析：导入只写索引，首次用到某词时经 [EntryContentLoader] 回读 MDX 并写回；
 * 之后直接读库。带 `WithContent` 的查询返回已含释义/音标等字段的词条。
 */
class DictionaryRepository(
    private val database: AppDatabase,
    private val contentLoader: EntryContentLoader? = null,
) {
    private val dictionaryDao = database.dictionaryDao()
    private val entryDao = database.entryDao()
    private val importMutex = Mutex()

    /** 启动恢复与新导入互斥，避免恢复任务误清理正在写入的词典。 */
    suspend fun <T> runExclusiveImport(block: suspend () -> T): T = importMutex.withLock { block() }

    /** 进程被杀不会执行 catch；下次启动把遗留中间态与部分词条原子清理。 */
    suspend fun recoverInterruptedImports(): Unit = importMutex.withLock {
        database.withTransaction {
            dictionaryDao.getAll()
                .filter {
                    it.parseStatus == ParseStatus.PENDING.name ||
                        it.parseStatus == ParseStatus.PARSING.name
                }
                .forEach { dictionary ->
                    entryDao.deleteByDictionary(dictionary.id)
                    dictionaryDao.updateParseStatus(
                        dictionary.id,
                        ParseStatus.FAILED.name,
                        0,
                        System.currentTimeMillis(),
                    )
                }
        }
    }

    fun observeDictionaries(): Flow<List<DictionarySummary>> =
        dictionaryDao.observeAll().map { list -> list.map { it.toSummary() } }

    suspend fun getAll(): List<DictionaryEntity> = dictionaryDao.getAll()

    /** 全部已就绪（READY）词典，供学习词典选择与筛选统计使用。 */
    suspend fun getReadyDictionaries(): List<DictionaryEntity> =
        dictionaryDao.getAll().filter { it.parseStatus == ParseStatus.READY.name }

    /** 词典全部单词（wordKey，词典原顺序，按单词去重），供学习队列生成使用。 */
    suspend fun getDictionaryWordKeys(dictionaryId: String): List<String> =
        entryDao.getDistinctWordKeys(dictionaryId)

    suspend fun findById(id: String): DictionaryEntity? = dictionaryDao.findById(id)

    suspend fun findByName(name: String): DictionaryEntity? = dictionaryDao.findByName(name)

    suspend fun upsert(dictionary: DictionaryEntity) = dictionaryDao.upsert(dictionary)

    /** 详情页资源文件夹：只更新该列。 */
    suspend fun setResourceFolderUri(id: String, folderUri: String, updatedAt: Long) =
        dictionaryDao.updateResourceFolderUri(id, folderUri, updatedAt)

    /** 旧数据回填：仅当文件夹字段为空时写入。 */
    suspend fun fillResourceFolderUriIfBlank(id: String, folderUri: String, updatedAt: Long) =
        dictionaryDao.fillResourceFolderUriIfBlank(id, folderUri, updatedAt)

    /** 开始覆盖导入：状态与旧词条清理原子完成，绝不触碰 word_progress。 */
    suspend fun beginImport(dictionary: DictionaryEntity) = database.withTransaction {
        dictionaryDao.upsert(dictionary)
        entryDao.deleteByDictionary(dictionary.id)
    }

    suspend fun appendEntries(entries: List<EntryEntity>) {
        if (entries.isEmpty()) return
        database.withTransaction { entryDao.insertAll(entries) }
    }

    suspend fun markReady(id: String, entryCount: Long, updatedAt: Long) {
        dictionaryDao.updateParseStatus(id, ParseStatus.READY.name, entryCount, updatedAt)
    }

    /** 清除失败导入的部分词条，失败状态与清理在同一事务落库。 */
    suspend fun markFailed(id: String, updatedAt: Long) = database.withTransaction {
        entryDao.deleteByDictionary(id)
        dictionaryDao.updateParseStatus(id, ParseStatus.FAILED.name, 0, updatedAt)
    }

    /** entries 依赖外键级联删除；word_progress 无此外键，因此完整保留。 */
    suspend fun deleteById(id: String): DictionaryEntity? = database.withTransaction {
        val dictionary = dictionaryDao.findById(id)
        if (dictionary != null) dictionaryDao.deleteById(id)
        dictionary
    }

    suspend fun getEntries(
        dictionaryId: String,
        limit: Int = 100,
        offset: Int = 0,
    ): List<EntryEntity> = entryDao.getByDictionary(dictionaryId, limit, offset)

    /** 词典页词条预览：前 limit 条，含按需解析后的词性与音标。 */
    suspend fun getEntriesWithContent(
        dictionaryId: String,
        limit: Int = 100,
        offset: Int = 0,
    ): List<EntryEntity> =
        withContent(entryDao.getByDictionary(dictionaryId, limit, offset))

    // ------------------------------------------------------------ 查词（第 4 层）

    /** 仅索引查询（单词、记录位置），不触发正文解析；供只要单词文本的场景使用。 */
    suspend fun findExactEntries(
        dictionaryId: String,
        wordFolded: String,
        limit: Int = 20,
    ): List<EntryEntity> = entryDao.findExact(dictionaryId, wordFolded, limit)

    suspend fun findExactEntriesWithContent(
        dictionaryId: String,
        wordFolded: String,
        limit: Int = 20,
    ): List<EntryEntity> = withContent(entryDao.findExact(dictionaryId, wordFolded, limit))

    /** 前缀（[prefixOnly] = true）或包含匹配，结果含正文派生字段。 */
    suspend fun findLikeEntriesWithContent(
        dictionaryId: String,
        foldedQuery: String,
        prefixOnly: Boolean,
        limit: Int,
    ): List<EntryEntity> {
        val pattern = escapeLike(foldedQuery).let { if (prefixOnly) "$it%" else "%$it%" }
        return withContent(entryDao.findLike(dictionaryId, pattern, limit))
    }

    suspend fun findPrefixEntries(
        dictionaryId: String,
        foldedPrefix: String,
        limit: Int,
    ): List<EntryEntity> = entryDao.findLike(
        dictionaryId,
        escapeLike(foldedPrefix) + "%",
        limit,
    )

    suspend fun findContainsEntries(
        dictionaryId: String,
        foldedQuery: String,
        limit: Int,
    ): List<EntryEntity> = entryDao.findLike(
        dictionaryId,
        "%" + escapeLike(foldedQuery) + "%",
        limit,
    )

    suspend fun getWordPage(
        dictionaryId: String,
        limit: Int,
        offset: Int,
    ): List<EntryWordRow> = entryDao.getWordPage(dictionaryId, limit, offset)

    suspend fun getEntriesByIds(ids: List<Long>): List<EntryEntity> =
        if (ids.isEmpty()) emptyList() else entryDao.getByIds(ids)

    suspend fun getEntriesByIdsWithContent(ids: List<Long>): List<EntryEntity> =
        if (ids.isEmpty()) emptyList() else withContent(entryDao.getByIds(ids))

    // -------------------------------------------------------- 正文按需解析

    /**
     * 带回正文的查询入口：先按需解析，再跟随 `@@@LINK=` 重定向。
     */
    private suspend fun withContent(entries: List<EntryEntity>): List<EntryEntity> =
        resolveRedirects(parsePendingContent(entries))

    /**
     * 对尚未解析正文的词条回读 MDX 并写回；解析失败的条目原样返回（卡片显示“无”），
     * 单个词条失败不影响其余词条，也不向上抛出。结果按词典分组，各打开一次文件。
     */
    private suspend fun parsePendingContent(entries: List<EntryEntity>): List<EntryEntity> {
        val loader = contentLoader ?: return entries
        val pending = entries.filterNot { it.contentParsed }
        if (pending.isEmpty()) return entries
        val parsed = pending
            .groupBy { it.dictionaryId }
            .flatMap { (dictionaryId, group) ->
                val dictionary = dictionaryDao.findById(dictionaryId)
                    ?: return@flatMap emptyList()
                loader.loadSafely(dictionary.mdxUri, group)
            }
        if (parsed.isEmpty()) return entries
        entryDao.updateAll(parsed)
        val byId = parsed.associateBy { it.id }
        return entries.map { byId[it.id] ?: it }
    }

    /**
     * 重定向词条（`@@@LINK=目标词`）没有独立正文：沿目标链找到真正词条，
     * 返回“别名词头 + 目标内容”的条目（不写回数据库，重定向记录保留）。
     * 目标不存在、解析失败或成环时原样返回别名条目。
     */
    private suspend fun resolveRedirects(entries: List<EntryEntity>): List<EntryEntity> {
        if (entries.none { !it.redirectTarget.isNullOrBlank() }) return entries
        return entries.map { entry -> resolveRedirect(entry) ?: entry }
    }

    private suspend fun resolveRedirect(entry: EntryEntity): EntryEntity? {
        var current = entry
        val visited = HashSet<String>()
        repeat(MAX_REDIRECT_DEPTH) {
            val targetWord = current.redirectTarget?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
            if (!visited.add(current.wordFolded)) {
                AppLog.w("REDIRECT", "${entry.word} 的重定向成环：$targetWord")
                return null
            }
            val target = entryDao.findExact(entry.dictionaryId, WordKey.of(targetWord), 1)
                .firstOrNull()
            if (target == null) {
                AppLog.w("REDIRECT", "${entry.word} 的目标词条不存在：$targetWord")
                return null
            }
            AppLog.d("REDIRECT", "${current.word} → ${target.word}")
            val parsed = parsePendingContent(listOf(target)).firstOrNull() ?: target
            if (parsed.redirectTarget.isNullOrBlank()) {
                // 保留别名的主键与词头，内容替换为目标词条（详情页因此读取目标原文）。
                return parsed.copy(
                    id = entry.id,
                    word = entry.word,
                    wordFolded = entry.wordFolded,
                    redirectTarget = null,
                )
            }
            current = parsed
        }
        return null
    }

    /** 取消异常照常向上传播；其余失败按“解析失败”处理，不阻断调用方。 */
    private suspend fun EntryContentLoader.loadSafely(
        mdxUri: String,
        entries: List<EntryEntity>,
    ): List<EntryEntity> = try {
        load(mdxUri, entries)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        // 损坏/异常巨大的词条 HTML 可能在解析时抛 StackOverflowError 等 Error，
        // 按“解析失败”降级，不让学习卡片切换协程崩溃闪退。
        emptyList()
    }

    suspend fun move(id: String, moveUp: Boolean, updatedAt: Long): Boolean =
        database.withTransaction {
            val ordered = dictionaryDao.getAll().toMutableList()
            val from = ordered.indexOfFirst { it.id == id }
            val to = if (moveUp) from - 1 else from + 1
            if (from < 0 || to !in ordered.indices) return@withTransaction false
            ordered.add(to, ordered.removeAt(from))
            dictionaryDao.updateAll(
                ordered.mapIndexed { index, dictionary ->
                    dictionary.copy(priority = index, updatedAt = updatedAt)
                },
            )
            true
        }

    /** LIKE 通配符转义，避免用户输入 % 或 _ 被当作通配符。 */
    private fun escapeLike(value: String): String = value
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

    private companion object {
        /** @@@LINK 链最大跟随深度（防止异常数据导致无限跳转）。 */
        const val MAX_REDIRECT_DEPTH = 5
    }
}
