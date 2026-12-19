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
import org.json.JSONArray
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.search.HeadwordIndexStore
import worlwindow.app.parser.mdx.DefinitionFilter
import worlwindow.app.util.AppLog
import worlwindow.app.util.WordKey

/** 单条查词结果（UI 直接展示）。 */
data class SearchEntry(
    val dictionaryId: String,
    val dictionaryName: String,
    val word: String,
    val partOfSpeech: String?,
    val phoneticUk: String?,
    val phoneticUs: String?,
    val definitions: List<String>,
)

/** 按词典分组的结果，组顺序即词典 priority 顺序（需求 三.5）。 */
data class SearchResultGroup(
    val dictionaryId: String,
    val dictionaryName: String,
    val priority: Int,
    val entries: List<SearchEntry>,
)

/**
 * 查词用例（需求 三.2–三.6、四.6）。
 *
 * 匹配顺序：精确 → 前缀 → 包含 → 编辑距离模糊；大小写不敏感统一使用 [WordKey]。
 *
 * 性能设计参考词悦（Ciyue）：
 * - 各词典并行查询，单次查词耗时取最慢的一本而不是全部相加；
 * - 精确/前缀是 (dictionaryId, wordFolded) 索引上的点查与区间扫描，
 *   不做 `%LIKE%` 全表扫描；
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

    suspend fun search(rawQuery: String): List<SearchResultGroup> {
        val query = WordKey.of(rawQuery)
        if (query.isEmpty()) return emptyList()

        val maxDistance = EditDistance.allowedDistanceByLength(query.length)
        val dictionaries = repository.getAll()
            .filter { it.parseStatus == ParseStatus.READY.name }
        val startedAt = System.currentTimeMillis()

        val groups = coroutineScope {
            dictionaries.map { dictionary ->
                async(Dispatchers.Default) {
                    val dictionaryStartedAt = System.currentTimeMillis()
                    val matches = try {
                        searchPermits.withPermit {
                            findMatches(dictionary, query, maxDistance)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        AppLog.w(TAG, "词典“${dictionary.name}”查词失败", error)
                        emptyList()
                    }
                    AppLog.d(
                        TAG,
                        "词典“${dictionary.name}” ${System.currentTimeMillis() - dictionaryStartedAt}ms，" +
                            "${matches.size} 条",
                    )
                    matches.takeIf { it.isNotEmpty() }?.let { entries ->
                        SearchResultGroup(
                            dictionaryId = dictionary.id,
                            dictionaryName = dictionary.name,
                            priority = dictionary.priority,
                            entries = entries.map { entry -> entry.toSearchEntry(dictionary) },
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
        AppLog.i(
            TAG,
            "查词 '$query'：${groups.size} 组，总耗时 ${System.currentTimeMillis() - startedAt}ms",
        )
        return groups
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
    ): List<EntryEntity> {
        // 1. 精确：复合索引点查，通常是最常见的路径。
        val exact = repository.findExactEntriesWithContent(dictionary.id, query, RESULT_LIMIT)
        if (exact.isNotEmpty()) return exact

        // 2. 前缀：索引区间扫描，不做 LIKE 全表扫描。
        val prefix = repository.findPrefixEntriesWithContent(
            dictionaryId = dictionary.id,
            start = query,
            end = prefixUpperBound(query),
            limit = RESULT_LIMIT,
        )
        if (prefix.isNotEmpty()) return prefix

        // 3. 包含 / 4. 模糊：内存词头索引。
        val index = runCatching { obtainIndex(dictionary) }.getOrNull()
        if (index != null) {
            val containsIds = index.contains(query, RESULT_LIMIT)
            if (containsIds.isNotEmpty()) return loadEntries(containsIds)
            if (maxDistance <= 0) return emptyList()
            val fuzzy = index.fuzzy(query, maxDistance, RESULT_LIMIT)
            return loadEntries(fuzzy.map { it.first })
        }

        // 内存索引不可用（构建失败/超过上限）时的兜底，仍保持 O(n) 的键集扫描。
        val contains = repository.findLikeEntriesWithContent(
            dictionaryId = dictionary.id,
            foldedQuery = query,
            prefixOnly = false,
            limit = RESULT_LIMIT,
        )
        if (contains.isNotEmpty()) return contains
        if (maxDistance <= 0) return emptyList()
        return findFuzzyByKeyset(dictionary.id, query, maxDistance)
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
        private const val RESULT_LIMIT = 20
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
