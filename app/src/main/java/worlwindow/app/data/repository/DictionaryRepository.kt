package worlwindow.app.data.repository

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import worlwindow.app.data.local.AppDatabase
import worlwindow.app.data.local.dao.EntryKeyRow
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

    /** 按 MDX 原始名查找：显示名可被重命名，扫描/覆盖导入必须用原始名识别。 */
    suspend fun findBySourceName(name: String): DictionaryEntity? =
        dictionaryDao.findBySourceName(name)

    /** 重命名词典显示名；只改 name，学习/查词/详情等所有页面随数据流自动更新。 */
    suspend fun rename(id: String, name: String, updatedAt: Long = System.currentTimeMillis()) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        dictionaryDao.updateName(id, trimmed, updatedAt)
    }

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

    /**
     * 跨词典批量取词（词表、例句学习），按需解析正文。
     *
     * [words] 与 [dictionaryIds] 都会分批，避免超出 SQLite 变量上限；
     * 返回顺序不保证，调用方按 (wordFolded, dictionaryId) 自行分组。
     */
    suspend fun findEntriesWithContent(
        words: Collection<String>,
        dictionaryIds: Collection<String>,
    ): List<EntryEntity> {
        val wordList = words.map(WordKey::of).filter { it.isNotEmpty() }.distinct()
        val dictionaryList = dictionaryIds.filter { it.isNotBlank() }.distinct()
        if (wordList.isEmpty() || dictionaryList.isEmpty()) return emptyList()
        val entries = mutableListOf<EntryEntity>()
        wordList.chunked(BATCH_QUERY_WORDS).forEach { wordChunk ->
            dictionaryList.chunked(BATCH_QUERY_DICTIONARIES).forEach { dictionaryChunk ->
                entries += entryDao.findExactByWordsInDictionaries(wordChunk, dictionaryChunk)
            }
        }
        return withContent(entries)
    }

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

    /**
     * 前缀范围查询，返回结果含正文派生字段。
     *
     * [start] 为折叠后的前缀，[end] 为其字典序上界（见 SearchUseCase 的
     * prefixUpperBound）；SQL 侧由 (dictionaryId, wordFolded) 覆盖索引完成区间扫描。
     */
    suspend fun findPrefixEntriesWithContent(
        dictionaryId: String,
        start: String,
        end: String,
        limit: Int,
    ): List<EntryEntity> {
        val ids = entryDao.findPrefixIds(dictionaryId, start, end, limit)
        if (ids.isEmpty()) return emptyList()
        val byId = withContent(entryDao.getByIds(ids)).associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    /** 按键集逐页读取词头（只有主键与折叠单词，可由复合索引覆盖）。 */
    suspend fun getWordPageAfter(
        dictionaryId: String,
        lastWord: String,
        lastId: Long,
        limit: Int,
    ): List<EntryKeyRow> = entryDao.getWordPageAfter(dictionaryId, lastWord, lastId, limit)

    suspend fun countEntries(dictionaryId: String): Long = entryDao.countByDictionary(dictionaryId)

    /**
     * 按 `wordFolded, id` 升序逐行遍历一本词典的词头，供构建内存索引。
     *
     * 使用游标而不是 List 实体：几十万行时不会同时驻留几十万个对象；
     * 每 [CANCELLATION_CHECK_MASK] + 1 行检查一次协程取消。
     */
    suspend fun forEachHeadwordOrdered(
        dictionaryId: String,
        action: (id: Long, folded: String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        database.query(
            "SELECT id, wordFolded FROM entries WHERE dictionaryId = ? ORDER BY wordFolded, id",
            arrayOf<Any?>(dictionaryId),
        ).use { cursor ->
            var position = 0
            while (cursor.moveToNext()) {
                if (position++ and CANCELLATION_CHECK_MASK == 0) {
                    currentCoroutineContext().ensureActive()
                }
                action(cursor.getLong(0), cursor.getString(1))
            }
        }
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

    /** 前缀联想的轻量投影：只有词头，不解析正文。 */
    suspend fun findPrefixWords(
        dictionaryId: String,
        start: String,
        end: String,
        limit: Int,
    ): List<EntryWordRow> = entryDao.findPrefixWords(dictionaryId, start, end, limit)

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
     * 带回正文的查询入口：先按需解析，同一词头只读有正文的词条，再跟随 `@@@LINK=` 重定向。
     */
    private suspend fun withContent(entries: List<EntryEntity>): List<EntryEntity> =
        resolveRedirects(preferContentEntries(parsePendingContent(entries)))

    /**
     * 同一词头有多条词条时筛除纯跳转词条：只要有一条普通词条（无跳转目标），
     * 就只读它。该词头全部是跳转时全部保留，由 [resolveRedirects] 跟随目标。
     */
    private fun preferContentEntries(entries: List<EntryEntity>): List<EntryEntity> {
        if (entries.size < 2) return entries
        val contentWords = entries
            .filter { it.redirectTarget.isNullOrBlank() }
            .mapTo(HashSet()) { it.dictionaryId to it.wordFolded }
        if (contentWords.isEmpty()) return entries
        return entries.filter { entry ->
            entry.redirectTarget.isNullOrBlank() ||
                (entry.dictionaryId to entry.wordFolded) !in contentWords
        }
    }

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
     * 重定向词条（`@@@LINK=目标词`，或仅有 `Refer to X` 一类关联引用）没有独立正文：
     * 沿目标链找到真正词条，返回“别名词头 + 目标内容”的条目（不写回数据库，
     * 重定向记录保留）。返回条目的 [EntryEntity.redirectTarget] 为最终目标词，
     * 供发音查询；学习进度仍按别名词头记录。目标不存在、解析失败或成环时原样返回别名条目。
     *
     * 每条链最多 [MAX_REDIRECT_DEPTH] 跳；同一轮的所有目标词按词典批量查询、
     * 批量解析，避免 20 个同义别名打开 20 次 MDX。
     */
    private suspend fun resolveRedirects(entries: List<EntryEntity>): List<EntryEntity> {
        if (entries.none { !it.redirectTarget.isNullOrBlank() }) return entries

        val resolved = arrayOfNulls<EntryEntity>(entries.size)
        val pending = mutableListOf<RedirectChain>()
        entries.forEachIndexed { index, entry ->
            if (entry.redirectTarget.isNullOrBlank()) {
                resolved[index] = entry
            } else {
                pending += RedirectChain(index, entry, entry)
            }
        }

        var depth = 0
        while (pending.isNotEmpty() && depth < MAX_REDIRECT_DEPTH) {
            depth++
            val targetByWord = HashMap<Pair<String, String>, EntryEntity>()
            pending.groupBy { it.current.dictionaryId }.forEach { (dictionaryId, chains) ->
                val words = chains
                    .mapNotNull { it.current.redirectTarget?.trim()?.takeIf(String::isNotEmpty) }
                    .map(WordKey::of)
                    .distinct()
                if (words.isEmpty()) return@forEach
                entryDao.findExactByWords(dictionaryId, words).forEach { entry ->
                    targetByWord[dictionaryId to entry.wordFolded] = entry
                }
            }
            val parsedTargets = parsePendingContent(targetByWord.values.toList())
                .associateBy { it.id }

            val next = mutableListOf<RedirectChain>()
            for (chain in pending) {
                val targetWord = chain.current.redirectTarget?.trim()?.takeIf { it.isNotEmpty() }
                if (targetWord == null) {
                    resolved[chain.index] = chain.current
                    continue
                }
                if (!chain.visited.add(chain.current.wordFolded)) {
                    AppLog.w("REDIRECT", "${chain.original.word} 的重定向成环：$targetWord")
                    resolved[chain.index] = chain.original
                    continue
                }
                val target = targetByWord[chain.current.dictionaryId to WordKey.of(targetWord)]
                if (target == null) {
                    AppLog.w("REDIRECT", "${chain.original.word} 的目标词条不存在：$targetWord")
                    resolved[chain.index] = chain.original
                    continue
                }
                AppLog.d("REDIRECT", "${chain.current.word} → ${target.word}")
                val content = parsedTargets[target.id] ?: target
                if (content.redirectTarget.isNullOrBlank()) {
                    // 保留别名的主键与词头，内容替换为目标词条（详情页因此读取目标原文）。
                    // redirectTarget 保留最终目标词：卡片发音按目标词查音频，进度仍按别名。
                    resolved[chain.index] = content.copy(
                        id = chain.original.id,
                        word = chain.original.word,
                        wordFolded = chain.original.wordFolded,
                        redirectTarget = content.word,
                    )
                } else {
                    chain.current = content
                    next += chain
                }
            }
            pending.clear()
            pending += next
        }
        pending.forEach { chain -> resolved[chain.index] = chain.original }
        return entries.mapIndexed { index, entry -> resolved[index] ?: entry }
    }

    /** 一条待解析的重定向链：保留原始别名词条，[current] 指向当前跳转目标。 */
    private class RedirectChain(
        val index: Int,
        val original: EntryEntity,
        var current: EntryEntity,
        val visited: MutableSet<String> = HashSet(),
    )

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

        /** 批量查询时每批单词数：为词典 id 列表留出 SQLite 变量余量。 */
        const val BATCH_QUERY_WORDS = 200

        /** 批量查询时每批词典数。 */
        const val BATCH_QUERY_DICTIONARIES = 100

        /** 游标遍历时每 1024 行检查一次协程取消。 */
        const val CANCELLATION_CHECK_MASK = 1023
    }
}
