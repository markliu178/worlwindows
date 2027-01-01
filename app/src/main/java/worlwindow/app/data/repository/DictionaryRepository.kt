package worlwindow.app.data.repository

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import worlwindow.app.data.session.ContentCheckMetaStore
import worlwindow.app.util.AppLog
import worlwindow.app.util.WordKey
import java.util.concurrent.ConcurrentHashMap

/** 词条内容检查进度：已检查 / 参与检查的词条总数。 */
data class ContentCheckProgress(val checked: Int, val total: Int)

/** 按需解析 MDX 正文的入口（parser 层实现，数据层通过接口调用，保持分层）。 */
interface EntryContentLoader {
    /**
     * 按 [entries] 的记录位置读取并解析正文，返回更新后的词条（contentParsed = true）。
     * 实现应只解析一次文件头；单条解析失败时保持该条原样返回。
     */
    suspend fun load(mdxUri: String, entries: List<EntryEntity>): List<EntryEntity>

    /**
     * 只为展示读取正文：返回带原文（rawHtml）与内存中 redirectTarget 的词条副本，
     * 不做释义/例句等字段提取，也不写回数据库。
     *
     * 详情页只需要原文渲染；把“展示”和“学习字段解析”分开，避免查词等待重解析。
     */
    suspend fun loadForDisplay(mdxUri: String, entries: List<EntryEntity>): List<EntryEntity>

    /**
     * 内容检查：只给词条打上“已检查 / 无释义”等结论（[EntryEntity.contentFlags]），
     * 不提取释义、不写回词条的其它字段。读不到正文的词条保持未检查，下次再试。
     */
    suspend fun inspect(mdxUri: String, entries: List<EntryEntity>): List<EntryEntity>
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
    private val contentCheckMeta: ContentCheckMetaStore? = null,
) {
    private val dictionaryDao = database.dictionaryDao()
    private val entryDao = database.entryDao()
    private val importMutex = Mutex()

    /** 无释义单词集合缓存：内容标记写入或词条被删除时整体清空。 */
    private val noDefinitionCache = ConcurrentHashMap<String, Set<String>>()

    /** 每本词典去重后的词头列表缓存：避免每次统计/建队列都做整表 GROUP BY。 */
    private val wordKeysCache = ConcurrentHashMap<String, List<String>>()

    /**
     * 正在解析正文的词条（按词条 id）：查词页与详情页常同时请求同一个词，
     * 只让先到者真正解析，后来者等待并复用结果，避免双份 MDX 读取与 HTML 解析。
     */
    private val parsingEntries = ConcurrentHashMap<Long, CompletableDeferred<EntryEntity>>()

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
        wordKeysCache[dictionaryId] ?: entryDao.getDistinctWordKeys(dictionaryId).also {
            wordKeysCache[dictionaryId] = it
        }

    /** 内存紧张时释放词头列表缓存（下次需要时重新查库）。 */
    fun clearWordKeysCache() {
        wordKeysCache.clear()
    }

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
    suspend fun beginImport(dictionary: DictionaryEntity) {
        database.withTransaction {
            dictionaryDao.upsert(dictionary)
            entryDao.deleteByDictionary(dictionary.id)
        }
        noDefinitionCache.clear()
        wordKeysCache.remove(dictionary.id)
        contentCheckMeta?.invalidateDictionary(dictionary.id)
    }

    suspend fun appendEntries(entries: List<EntryEntity>) {
        if (entries.isEmpty()) return
        database.withTransaction { entryDao.insertAll(entries) }
    }

    // ------------------------------------------------------ 内容检查（无释义）

    /**
     * 分批检查词条内容（判定无释义），每批写回 [EntryEntity.contentFlags]。
     *
     * SQL 层用宽松的压缩字节阈值预筛，读出原文后再按 ≤500 字符做精确判定
     * （见 [EntryContentLoader.inspect]）。已检查的标记落库，可断点续查。
     *
     * @param onProgress 首批与每批完成后回调（已检查数 / 参与检查的词条总数）
     * @return 本次是否确实检查了词条（没有待检查词条或读取失败时为 false）
     */
    suspend fun checkEntryContents(
        dictionaryId: String,
        onProgress: suspend (ContentCheckProgress) -> Unit = {},
    ): Boolean {
        val loader = contentLoader ?: return false
        val dictionary = dictionaryDao.findById(dictionaryId) ?: return false
        val total = entryDao.countContentCheckCandidates(
            dictionaryId,
            CONTENT_CHECK_SQL_MAX_BYTES,
        )
        var pending = entryDao.countEntriesPendingContentCheck(
            dictionaryId,
            CONTENT_CHECK_SQL_MAX_BYTES,
        )
        onProgress(ContentCheckProgress(checked = total - pending, total = total))
        val meta = contentCheckMeta
        // 标记即将写入：先推进内容版本，让筛选统计缓存失效（检查期间学习 Tab 在等待，不会并发读）。
        if (pending > 0) meta?.bumpRevision()
        var checked = 0
        while (pending > 0) {
            currentCoroutineContext().ensureActive()
            val page = entryDao.getEntriesPendingContentCheck(
                dictionaryId,
                CONTENT_CHECK_SQL_MAX_BYTES,
                CONTENT_CHECK_BATCH_SIZE,
            )
            if (page.isEmpty()) break
            val inspected = loader.inspect(dictionary.mdxUri, page)
            var written = 0
            inspected.groupBy { it.contentFlags }.forEach { (flags, group) ->
                if (flags == 0) return@forEach
                group.chunked(MAX_SQL_IDS).forEach { chunk ->
                    entryDao.updateContentFlags(chunk.map { it.id }, flags)
                }
                written += group.size
            }
            // 一条也写不进去说明正文读不出来：停止本次检查，下次再试（避免死循环）。
            if (written == 0) break
            noDefinitionCache.clear()
            pending -= written
            checked += written
            onProgress(ContentCheckProgress(checked = total - pending, total = total))
        }
        // 全部检查完成：写入完成标记，之后进入学习 Tab 直接命中标记，不再扫表。
        if (pending == 0) meta?.markCompleted(dictionaryId, contentCheckSignature(dictionary))
        return checked > 0
    }

    /** 学习词典是否还有未完成的内容检查（就绪前置条件）。 */
    suspend fun hasPendingContentCheck(dictionaryId: String): Boolean {
        val dictionary = dictionaryDao.findById(dictionaryId) ?: return false
        val meta = contentCheckMeta
        val signature = contentCheckSignature(dictionary)
        if (meta != null && meta.isCompleted(dictionaryId, signature)) return false
        val pending = entryDao.countEntriesPendingContentCheck(
            dictionaryId,
            CONTENT_CHECK_SQL_MAX_BYTES,
        ) > 0
        if (!pending && meta != null) meta.markCompleted(dictionaryId, signature)
        return pending
    }

    /** 内容检查完成标记的签名：口径版本 + 词条数 + 词典更新时间（重导入后自动失效）。 */
    private fun contentCheckSignature(dictionary: DictionaryEntity): String =
        "$CONTENT_CHECK_VERSION:${dictionary.entryCount}:${dictionary.updatedAt}"

    /**
     * 无释义单词：该词头的全部词条检查完成且均为无释义。
     *
     * 学习词典就绪时已完成一次性预处理，因此这里是完备的结论集合。
     *
     * 按词典缓存，检查写入或词典变化时失效（见 [noDefinitionCache]）。
     */
    suspend fun getNoDefinitionWordKeys(dictionaryId: String): Set<String> {
        noDefinitionCache[dictionaryId]?.let { return it }
        val words = entryDao.getNoDefinitionWordKeys(dictionaryId).toHashSet()
        noDefinitionCache[dictionaryId] = words
        return words
    }

    /** 清空全部旧内容检查结论（口径变更或测试期重跑检查）。 */
    suspend fun resetContentFlags() {
        entryDao.clearContentFlags()
        noDefinitionCache.clear()
        contentCheckMeta?.resetAll()
    }

    /** 内容版本（检查结论变化时递增）：筛选统计缓存按它失效，无需再扫表 COUNT。 */
    suspend fun contentRevision(): String =
        contentCheckMeta?.revision()?.toString()
            ?: entryDao.countCheckedEntries().toString()

    suspend fun markReady(id: String, entryCount: Long, updatedAt: Long) {
        dictionaryDao.updateParseStatus(id, ParseStatus.READY.name, entryCount, updatedAt)
    }

    /** 清除失败导入的部分词条，失败状态与清理在同一事务落库。 */
    suspend fun markFailed(id: String, updatedAt: Long) {
        database.withTransaction {
            dictionaryDao.updateParseStatus(id, ParseStatus.FAILED.name, 0, updatedAt)
            entryDao.deleteByDictionary(id)
        }
        noDefinitionCache.clear()
        wordKeysCache.remove(id)
        contentCheckMeta?.invalidateDictionary(id)
    }

    /** entries 依赖外键级联删除；word_progress 无此外键，因此完整保留。 */
    suspend fun deleteById(id: String): DictionaryEntity? {
        val dictionary = database.withTransaction {
            val row = dictionaryDao.findById(id)
            if (row != null) dictionaryDao.deleteById(id)
            row
        }
        noDefinitionCache.clear()
        wordKeysCache.remove(id)
        if (dictionary != null) contentCheckMeta?.invalidateDictionary(id)
        return dictionary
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
     * 详情展示专用查询：只读原文，不解析学习字段。
     *
     * 与 [findExactEntriesWithContent] 的区别：
     * - 不调用 [EntryContentLoader.load]，因此没有释义/例句/音标归属等重提取；
     * - 只读 MDX 原文并识别 `@@@LINK=` 重定向（必要时按索引跟随目标词）；
     * - 返回的词条 rawHtml 是内存副本，不写回数据库。
     *
     * 同一词头既有普通词条又有跳转词条时，只返回普通词条；全部是跳转时跟随目标。
     */
    suspend fun findExactEntriesForDisplay(
        dictionaryId: String,
        wordFolded: String,
        limit: Int = 20,
    ): List<EntryEntity> {
        val loader = contentLoader ?: return entryDao.findExact(dictionaryId, wordFolded, limit)
        val dictionary = dictionaryDao.findById(dictionaryId) ?: return emptyList()
        var entries = entryDao.findExact(dictionaryId, wordFolded, limit)
        val visited = HashSet<String>()
        visited += wordFolded
        var depth = 0
        while (entries.isNotEmpty() && depth <= MAX_REDIRECT_DEPTH) {
            val loaded = loader.loadForDisplay(dictionary.mdxUri, entries)
            // 同一词头有普通词条时不再读跳转词条（与 preferContentEntries 一致）。
            val contentEntries = loaded.filter { it.redirectTarget.isNullOrBlank() }
            if (contentEntries.isNotEmpty()) return contentEntries
            val targets = loaded
                .mapNotNull { it.redirectTarget?.trim()?.takeIf(String::isNotEmpty) }
                .map(WordKey::of)
                .filter { it.isNotEmpty() && visited.add(it) }
                .distinct()
            if (targets.isEmpty()) return emptyList()
            entries = targets.flatMap { target ->
                entryDao.findExact(dictionaryId, target, limit)
            }
            depth++
        }
        return emptyList()
    }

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
     *
     * 同一条词条被并发请求时（查词页与详情页同时打开同一个词），只有一个协程解析，
     * 其余等待并复用它的结果。
     */
    private suspend fun parsePendingContent(entries: List<EntryEntity>): List<EntryEntity> {
        val loader = contentLoader ?: return entries
        if (entries.none { !it.contentParsed }) return entries

        // 先登记：每个待解析词条只有一个“拥有者”，其余记下要等待的结果。
        val owned = mutableListOf<EntryEntity>()
        val ownedIds = HashSet<Long>()
        val ownedDeferred = HashMap<Int, CompletableDeferred<EntryEntity>>()
        val waiting = mutableListOf<Pair<Int, CompletableDeferred<EntryEntity>>>()
        entries.forEachIndexed { index, entry ->
            if (entry.contentParsed) return@forEachIndexed
            val deferred = CompletableDeferred<EntryEntity>()
            val existing = parsingEntries.putIfAbsent(entry.id, deferred)
            when {
                existing == null -> {
                    owned += entry
                    ownedIds += entry.id
                    ownedDeferred[index] = deferred
                }
                // 同一批里重复出现的词条：由第一次出现负责，避免等待自己。
                entry.id in ownedIds -> Unit
                else -> waiting += index to existing
            }
        }

        val parsedById = HashMap<Long, EntryEntity>()
        if (owned.isNotEmpty()) {
            val startedAt = System.currentTimeMillis()
            var readAndParseMs = 0L
            var writeMs = 0L
            try {
                val parsed = owned.groupBy { it.dictionaryId }.flatMap { (dictionaryId, group) ->
                    val dictionary = dictionaryDao.findById(dictionaryId)
                        ?: return@flatMap emptyList()
                    val groupStartedAt = System.currentTimeMillis()
                    val loaded = loader.loadSafely(dictionary.mdxUri, group)
                    readAndParseMs += System.currentTimeMillis() - groupStartedAt
                    loaded
                }
                if (parsed.isNotEmpty()) {
                    val writeStartedAt = System.currentTimeMillis()
                    entryDao.updateAll(parsed)
                    writeMs = System.currentTimeMillis() - writeStartedAt
                }
                parsed.forEach { parsedById[it.id] = it }
                // 正常解析只需几十毫秒：只在明显变慢时记录，避免每张卡刷一行。
                val elapsed = System.currentTimeMillis() - startedAt
                if (elapsed >= SLOW_PARSE_MS) {
                    AppLog.d(
                        CONTENT_TAG,
                        "解析词条 ${owned.size} 条（复用等待 ${waiting.size} 条）慢：" +
                            "读取+解析 ${readAndParseMs}ms，写回 ${writeMs}ms，" +
                            "总耗时 ${elapsed}ms",
                    )
                }
            } finally {
                // 成功、失败或取消都要唤醒等待者并移除登记，避免永久挂起。
                ownedDeferred.forEach { (index, deferred) ->
                    val entry = entries[index]
                    deferred.complete(parsedById[entry.id] ?: entry)
                    parsingEntries.remove(entry.id, deferred)
                }
            }
        }

        val waitedById = HashMap<Long, EntryEntity>()
        waiting.forEach { (index, deferred) ->
            waitedById[entries[index].id] = deferred.await()
        }
        return entries.map { entry -> parsedById[entry.id] ?: waitedById[entry.id] ?: entry }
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

    companion object {
        /** 内容检查口径版本（2 = 无释义：跳转 / Refer to / 无中文）；升级时清旧结论并重跑。 */
        const val CONTENT_CHECK_VERSION = 2

        /** @@@LINK 链最大跟随深度（防止异常数据导致无限跳转）。 */
        const val MAX_REDIRECT_DEPTH = 5

        /** 批量查询时每批单词数：为词典 id 列表留出 SQLite 变量余量。 */
        const val BATCH_QUERY_WORDS = 200

        /** 批量查询时每批词典数。 */
        const val BATCH_QUERY_DICTIONARIES = 100

        /** 游标遍历时每 1024 行检查一次协程取消。 */
        const val CANCELLATION_CHECK_MASK = 1023

        /** 词条解析总耗时超过该值才写日志（正常路径不再刷屏）。 */
        const val SLOW_PARSE_MS = 500L

        /** 按需正文解析的耗时日志标签。 */
        const val CONTENT_TAG = "CONTENT"

        /**
         * SQL 预筛的压缩字节上限：articleLength 是 MDX 压缩后字节数，并非正文字符数。
         * 取宽松值以保证解压后 ≤500 字符的词条都能进入精确判定，同时避免全库读取。
         */
        const val CONTENT_CHECK_SQL_MAX_BYTES = 1024

        /** 每批检查的词条数（一批只打开一次 MDX）。 */
        const val CONTENT_CHECK_BATCH_SIZE = 200

        /** 单条 SQL 的 IN 列表上限（SQLite 变量数限制）。 */
        private const val MAX_SQL_IDS = 900
    }
}
