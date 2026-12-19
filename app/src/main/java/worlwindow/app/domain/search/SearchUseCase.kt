package worlwindow.app.domain.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import worlwindow.app.data.local.dao.EntryWordRow
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.search.HeadwordIndexStore
import worlwindow.app.parser.mdx.DefinitionFilter
import worlwindow.app.util.AppLog
import worlwindow.app.util.WordKey

/** 单条查词结果（UI 直接展示）。联想结果只填词头与来源词典，释义字段为空。 */
data class SearchEntry(
    val dictionaryId: String,
    val dictionaryName: String,
    val word: String,
    val partOfSpeech: String?,
    val phoneticUk: String?,
    val phoneticUs: String?,
    val definitions: List<String>,
)

/**
 * 查词用例（需求 三.2–三.6、四.6）。
 *
 * 匹配顺序：精确 → 前缀 → 包含 → 编辑距离模糊；大小写不敏感统一使用 [WordKey]。
 * 对外返回按单词去重后的扁平列表，不按词典分组（同一单词只保留最优先的一条）。
 *
 * 性能设计参考词悦（Ciyue）：
 * - 各词典并行查询，单次查词耗时取最慢的一本而不是全部相加；
 * - 联想只读词头投影，绝不解析 MDX 正文（词悦的 `DictionarySource.search` 也只返回词头）；
 * - 前缀是 (dictionaryId, wordFolded) 索引上的区间扫描，不做 `%LIKE%` 全表扫描；
 * - 前缀结果带增量缓存：更长查询直接过滤较短查询的完整结果，不再查库；
 * - 包含/模糊在内存词头索引 [HeadwordIndex] 上做二分/线性扫描，
 *   索引按词典懒加载并带 LRU 与磁盘缓存（[HeadwordIndexStore]，对应 `.cidx`）；
 * - 模糊兜底使用键集分页，不再用 OFFSET 每页从头跳过。
 */
class SearchUseCase(
    private val repository: DictionaryRepository,
    private val indexStore: HeadwordIndexStore? = null,
) {

    private val indexCache = HeadwordIndexCache(MAX_INDEX_CACHE_BYTES)
    private val searchPermits = Semaphore(MAX_PARALLEL_DICTIONARIES)
    private val suggestionCache = SuggestionCache(MAX_SUGGESTION_CACHE_ENTRIES)
    private var suggestionCacheFingerprint: String? = null

    /**
     * 完整查词：精确 → 前缀 → 包含 → 模糊，全部 READY 词典并行。
     *
     * 返回扁平、去重（同一单词保留最优先词典）的结果；
     * [dictionaryIds] 非空时只查这些词典。
     */
    suspend fun search(
        rawQuery: String,
        dictionaryIds: Collection<String>? = null,
    ): List<SearchEntry> {
        val query = WordKey.of(rawQuery)
        if (query.isEmpty()) return emptyList()

        val maxDistance = EditDistance.allowedDistanceByLength(query.length)
        val dictionaries = readyDictionaries(dictionaryIds)
        val startedAt = System.currentTimeMillis()

        val batches = coroutineScope {
            dictionaries.map { dictionary ->
                async(Dispatchers.Default) {
                    val dictionaryStartedAt = System.currentTimeMillis()
                    val batch = try {
                        searchPermits.withPermit {
                            findMatches(dictionary, query, maxDistance)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        AppLog.w(TAG, "词典“${dictionary.name}”查词失败", error)
                        MatchBatch.EMPTY
                    }
                    AppLog.d(
                        TAG,
                        "词典“${dictionary.name}” ${System.currentTimeMillis() - dictionaryStartedAt}ms，" +
                            "${batch.entries.size} 条",
                    )
                    dictionary to batch
                }
            }.awaitAll()
        }
        val results = mergeFullResults(batches)
        AppLog.i(
            TAG,
            "查词 '$query'：${results.size} 条，总耗时 ${System.currentTimeMillis() - startedAt}ms",
        )
        return results
    }

    /**
     * 即时查询（输入联想）：只做前缀匹配，全部 READY 词典并行。
     *
     * 与 [search] 的区别：只读词头投影（不解析正文），不做包含/编辑距离兜底，
     * 因此每次按键都只是 `(dictionaryId, wordFolded)` 索引上的区间扫描，
     * 输入 `go` 时 `go / god / gold …` 会一起出现。
     *
     * 结果扁平合并、同一单词只出现一次，并按词头排序（与词悦一致）。
     */
    suspend fun suggest(
        rawQuery: String,
        dictionaryIds: Collection<String>? = null,
    ): List<SearchEntry> {
        val query = WordKey.of(rawQuery)
        if (query.isEmpty()) return emptyList()

        val dictionaries = readyDictionaries(dictionaryIds)
        val useCache = dictionaryIds == null
        if (useCache) {
            val fingerprint = dictionaries.joinToString("|") {
                "${it.id}:${it.entryCount}:${it.updatedAt}"
            }
            if (fingerprint != suggestionCacheFingerprint) {
                // 词典集合变了：旧缓存可能来自已删除/重导入的词典。
                suggestionCache.clear()
                suggestionCacheFingerprint = fingerprint
            }
            suggestionCache.get(query)?.let { return it }
            // 增量过滤：更长查询的前缀命中一定包含在更短查询的完整结果里。
            suggestionCache.extend(query)?.let { filtered ->
                suggestionCache.put(query, filtered, complete = true)
                return filtered
            }
        }

        val startedAt = System.currentTimeMillis()
        val perDictionary = coroutineScope {
            dictionaries.map { dictionary ->
                async(Dispatchers.Default) {
                    val rows = try {
                        // 单本超时兜底：一本慢词典不能拖住整条联想。
                        withTimeoutOrNull(SUGGESTION_TIMEOUT_MS) {
                            searchPermits.withPermit { findHeadwords(dictionary, query) }
                        }.orEmpty()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        AppLog.w(TAG, "词典“${dictionary.name}”联想失败", error)
                        emptyList()
                    }
                    dictionary to rows
                }
            }.awaitAll()
        }

        // 扁平合并：按 priority 顺序保留第一个来源，同一单词只出现一次。
        val merged = LinkedHashMap<String, SearchEntry>()
        var truncated = false
        for ((dictionary, rows) in perDictionary) {
            if (rows.size >= SUGGESTION_LIMIT_PER_DICTIONARY) truncated = true
            for (row in rows) {
                val key = row.wordFolded.ifEmpty { WordKey.of(row.word) }
                merged.putIfAbsent(
                    key,
                    SearchEntry(
                        dictionaryId = dictionary.id,
                        dictionaryName = dictionary.name,
                        word = row.word,
                        partOfSpeech = null,
                        phoneticUk = null,
                        phoneticUs = null,
                        definitions = emptyList(),
                    ),
                )
            }
        }
        val results = merged.values.sortedBy { WordKey.of(it.word) }
        if (useCache) {
            suggestionCache.put(query, results, complete = !truncated)
        }
        AppLog.d(
            TAG,
            "联想 '$query'：${results.size} 条，总耗时 ${System.currentTimeMillis() - startedAt}ms",
        )
        return results
    }

    /** 已就绪的词典，按 priority 顺序；[dictionaryIds] 非空时只保留指定词典。 */
    private suspend fun readyDictionaries(
        dictionaryIds: Collection<String>?,
    ): List<DictionaryEntity> = repository.getAll()
        .filter { it.parseStatus == ParseStatus.READY.name }
        .filter { dictionaryIds == null || it.id in dictionaryIds }

    /** 联想前缀：只取词头投影，不触发正文解析。 */
    private suspend fun findHeadwords(
        dictionary: DictionaryEntity,
        query: String,
    ): List<EntryWordRow> = repository.findPrefixWords(
        dictionaryId = dictionary.id,
        start = query,
        end = prefixUpperBound(query),
        limit = SUGGESTION_LIMIT_PER_DICTIONARY,
    )

    /** 单本词典的一档命中：rank 越小越优先（精确 < 前缀 < 包含 < 模糊）。 */
    private data class MatchBatch(val rank: Int, val entries: List<EntryEntity>) {
        companion object {
            val EMPTY = MatchBatch(Int.MAX_VALUE, emptyList())
        }
    }

    private data class RankedEntry(
        val dictionary: DictionaryEntity,
        val rank: Int,
        val entry: EntryEntity,
    )

    /**
     * 全词典结果合并：先按（匹配档位、词长、单词、词典优先级）排序，再按单词去重。
     *
     * 先排序后去重保证同一单词留下的是“匹配得更好、词典更优先”的那一条，
     * 而不是碰巧先被遍历到的那一条。
     */
    private fun mergeFullResults(
        batches: List<Pair<DictionaryEntity, MatchBatch>>,
    ): List<SearchEntry> {
        val seen = HashSet<String>()
        return batches
            .flatMap { (dictionary, batch) ->
                batch.entries.map { entry -> RankedEntry(dictionary, batch.rank, entry) }
            }
            .sortedWith(
                compareBy(
                    { ranked: RankedEntry -> ranked.rank },
                    { ranked: RankedEntry -> ranked.entry.wordFolded.length },
                    { ranked: RankedEntry -> ranked.entry.wordFolded },
                    { ranked: RankedEntry -> ranked.dictionary.priority },
                ),
            )
            .mapNotNull { ranked ->
                val key = ranked.entry.wordFolded.ifEmpty { WordKey.of(ranked.entry.word) }
                if (!seen.add(key)) null else ranked.entry.toSearchEntry(ranked.dictionary)
            }
    }

    private fun EntryEntity.toSearchEntry(dictionary: DictionaryEntity): SearchEntry = SearchEntry(
        dictionaryId = dictionary.id,
        dictionaryName = dictionary.name,
        word = word,
        partOfSpeech = partOfSpeech,
        phoneticUk = phoneticUk,
        phoneticUs = phoneticUs,
        definitions = parseDefinitions(definitionsJson),
    )

    private suspend fun findMatches(
        dictionary: DictionaryEntity,
        query: String,
        maxDistance: Int,
    ): MatchBatch {
        // 1. 精确：复合索引点查，通常是最常见的路径。
        val exact = repository.findExactEntriesWithContent(dictionary.id, query, RESULT_LIMIT)
        if (exact.isNotEmpty()) return MatchBatch(RANK_EXACT, exact)

        // 2. 前缀：索引区间扫描，不做 LIKE 全表扫描。
        val prefix = repository.findPrefixEntriesWithContent(
            dictionaryId = dictionary.id,
            start = query,
            end = prefixUpperBound(query),
            limit = RESULT_LIMIT,
        )
        if (prefix.isNotEmpty()) return MatchBatch(RANK_PREFIX, prefix)

        // 3. 包含 / 4. 模糊：内存词头索引。
        val index = runCatching { obtainIndex(dictionary) }.getOrNull()
        if (index != null) {
            val containsIds = index.contains(query, RESULT_LIMIT)
            if (containsIds.isNotEmpty()) {
                return MatchBatch(RANK_CONTAINS, loadEntries(containsIds))
            }
            if (maxDistance <= 0) return MatchBatch.EMPTY
            val fuzzy = index.fuzzy(query, maxDistance, RESULT_LIMIT)
            return MatchBatch(RANK_FUZZY, loadEntries(fuzzy.map { it.first }))
        }

        // 内存索引不可用（构建失败/超过上限）时的兜底，仍保持 O(n) 的键集扫描。
        val contains = repository.findLikeEntriesWithContent(
            dictionaryId = dictionary.id,
            foldedQuery = query,
            prefixOnly = false,
            limit = RESULT_LIMIT,
        )
        if (contains.isNotEmpty()) return MatchBatch(RANK_CONTAINS, contains)
        if (maxDistance <= 0) return MatchBatch.EMPTY
        return MatchBatch(RANK_FUZZY, findFuzzyByKeyset(dictionary.id, query, maxDistance))
    }

    /** 按键集页扫描做编辑距离兜底；总扫描量有硬上限，并可随查词任务取消。 */
    private suspend fun findFuzzyByKeyset(
        dictionaryId: String,
        query: String,
        maxDistance: Int,
    ): List<EntryEntity> {
        val matches = mutableListOf<Pair<Long, Int>>()
        var lastWord = ""
        var lastId = 0L
        var scanned = 0
        while (scanned < MAX_FUZZY_SCAN_ROWS && matches.size < RESULT_LIMIT) {
            currentCoroutineContext().ensureActive()
            val page = repository.getWordPageAfter(dictionaryId, lastWord, lastId, WORD_PAGE_SIZE)
            if (page.isEmpty()) break
            page.forEach { row ->
                val distance = EditDistance.distanceWithin(query, row.wordFolded, maxDistance)
                    ?: return@forEach
                matches += row.id to distance
            }
            scanned += page.size
            val last = page.last()
            lastWord = last.wordFolded
            lastId = last.id
            if (page.size < WORD_PAGE_SIZE) break
        }
        if (matches.isEmpty()) return emptyList()
        val orderedIds = matches
            .sortedWith(compareBy({ it.second }, { it.first }))
            .map { it.first }
            .take(RESULT_LIMIT)
        return loadEntries(orderedIds)
    }

    /** 按给定 id 顺序返回词条（含按需解析后的正文派生字段）。 */
    private suspend fun loadEntries(ids: List<Long>): List<EntryEntity> {
        if (ids.isEmpty()) return emptyList()
        val byId = repository.getEntriesByIdsWithContent(ids).associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    // --------------------------------------------------- 内存词头索引（对应词悦的 keyList/cidx）

    private suspend fun obtainIndex(dictionary: DictionaryEntity): HeadwordIndex {
        val signature = IndexSignature(dictionary.entryCount, dictionary.updatedAt)
        indexCache.get(dictionary.id, signature)?.let { return it }

        indexStore?.let { store ->
            withContext(Dispatchers.IO) {
                store.load(dictionary.id, signature.entryCount, signature.updatedAt)
            }
        }?.let { cached ->
            indexCache.put(dictionary.id, signature, cached)
            AppLog.d(TAG, "词头索引命中磁盘缓存：${dictionary.name}（${cached.size} 条）")
            return cached
        }

        val total = repository.countEntries(dictionary.id)
        if (total > MAX_INDEX_ENTRIES) {
            throw IllegalStateException("词条数 $total 超过内存索引上限 $MAX_INDEX_ENTRIES")
        }
        val startedAt = System.currentTimeMillis()
        val builder = HeadwordIndex.builder(total.toInt())
        repository.forEachHeadwordOrdered(dictionary.id) { id, folded ->
            builder.add(id, folded)
        }
        val index = builder.build()
        indexCache.put(dictionary.id, signature, index)
        indexStore?.let { store ->
            withContext(Dispatchers.IO) {
                store.save(dictionary.id, signature.entryCount, signature.updatedAt, index)
            }
        }
        AppLog.d(
            TAG,
            "构建词头索引：${dictionary.name} ${index.size} 条，" +
                "${System.currentTimeMillis() - startedAt}ms",
        )
        return index
    }

    private data class IndexSignature(val entryCount: Long, val updatedAt: Long)

    /** 按总字节数淘汰的 LRU；词条内容更新不影响索引（只存 id 与折叠单词）。 */
    private class HeadwordIndexCache(private val maxBytes: Long) {
        private data class Cached(val signature: IndexSignature, val index: HeadwordIndex)

        private val entries = LinkedHashMap<String, Cached>(8, 0.75f, true)
        private var totalBytes = 0L

        @Synchronized
        fun get(dictionaryId: String, signature: IndexSignature): HeadwordIndex? {
            val cached = entries[dictionaryId] ?: return null
            if (cached.signature != signature) {
                totalBytes -= cached.index.sizeBytes()
                entries.remove(dictionaryId)
                return null
            }
            return cached.index
        }

        @Synchronized
        fun put(dictionaryId: String, signature: IndexSignature, index: HeadwordIndex) {
            entries.remove(dictionaryId)?.let { totalBytes -= it.index.sizeBytes() }
            entries[dictionaryId] = Cached(signature, index)
            totalBytes += index.sizeBytes()
            val iterator = entries.entries.iterator()
            while (totalBytes > maxBytes && iterator.hasNext()) {
                val eldest = iterator.next()
                if (eldest.key == dictionaryId && entries.size == 1) break
                totalBytes -= eldest.value.index.sizeBytes()
                iterator.remove()
            }
        }
    }

    /**
     * 联想 LRU（对应词悦的 `_prefixCache`）。
     *
     * 只有“完整”的结果（没有被单本词典上限截断）才能用于增量过滤：
     * 更长查询的命中一定是更短查询命中的子集。
     */
    private class SuggestionCache(private val maxEntries: Int) {
        private data class Cached(
            val query: String,
            val results: List<SearchEntry>,
            val complete: Boolean,
        )

        private val entries = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?): Boolean =
                size > maxEntries
        }

        @Synchronized
        fun get(query: String): List<SearchEntry>? = entries[query]?.results

        @Synchronized
        fun put(query: String, results: List<SearchEntry>, complete: Boolean) {
            entries[query] = Cached(query, results, complete)
        }

        /** 用最长的、完整的前缀缓存过滤出 [query] 的结果；没有可用缓存时返回 null。 */
        @Synchronized
        fun extend(query: String): List<SearchEntry>? {
            val base = entries.values
                .filter { it.complete && it.query.length < query.length && query.startsWith(it.query) }
                .maxByOrNull { it.query.length }
                ?: return null
            return base.results.filter { WordKey.of(it.word).startsWith(query) }
        }

        @Synchronized
        fun clear() = entries.clear()
    }

    private fun parseDefinitions(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        buildList {
            for (index in 0 until array.length()) {
                array.optString(index)
                    .takeIf { it.isNotBlank() }
                    ?.let(::add)
            }
        }
    }.getOrDefault(emptyList()).let(DefinitionFilter::chineseOnly)

    companion object {
        private const val TAG = "SEARCH"

        /** 完整查词时单本词典每档的最多条数。 */
        private const val RESULT_LIMIT = 20

        /** 联想时单本词典的最多条数（与词悦的默认值一致）。 */
        private const val SUGGESTION_LIMIT_PER_DICTIONARY = 30

        /** 联想缓存条数（对应词悦的 `_maxPrefixCacheEntries`）。 */
        private const val MAX_SUGGESTION_CACHE_ENTRIES = 64

        /** 单本词典联想的最长等待：正常是毫秒级，超时视为这本没有贡献。 */
        private const val SUGGESTION_TIMEOUT_MS = 500L

        private const val RANK_EXACT = 0
        private const val RANK_PREFIX = 1
        private const val RANK_CONTAINS = 2
        private const val RANK_FUZZY = 3

        private const val WORD_PAGE_SIZE = 2_000
        private const val MAX_FUZZY_SCAN_ROWS = 200_000

        /** 同时查询的词典数上限：并行提速，又不至于同时打开过多 MDX/MDD。 */
        private const val MAX_PARALLEL_DICTIONARIES = 4

        /** 单本词典词头索引的最大词条数（约 40MB）；超过则退回 SQL 兜底。 */
        private const val MAX_INDEX_ENTRIES = 2_000_000L

        /** 词头索引 LRU 总上限，约覆盖 4–8 本中型词典。 */
        private const val MAX_INDEX_CACHE_BYTES = 48L * 1024 * 1024

        /**
         * 前缀的字典序上界：把最后一个非最大码点加一，截断其后部分。
         * 例如 `ab` → `ac`，`a` → `b`；`[a, b)` 恰好覆盖所有以 `a` 开头的单词。
         * 按码点处理，代理对（emoji 等）不会被拆成半个字符。
         */
        internal fun prefixUpperBound(prefix: String): String {
            var end = prefix.length
            while (end > 0) {
                val codePoint = prefix.codePointBefore(end)
                if (codePoint != Character.MAX_CODE_POINT) {
                    val head = prefix.substring(0, end - Character.charCount(codePoint))
                    return head + String(Character.toChars(codePoint + 1))
                }
                end -= Character.charCount(codePoint)
            }
            // 全部是最大码点：没有可表示的上界，退化为“前缀 + 最大字符”仍能排除绝大多数。
            return prefix + Char.MAX_VALUE
        }
    }
}
