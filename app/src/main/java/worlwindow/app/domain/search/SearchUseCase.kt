package worlwindow.app.domain.search

import org.json.JSONArray
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.repository.DictionaryRepository
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.parser.mdx.DefinitionFilter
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
 * 匹配顺序：精确 → 前缀 → 包含 → 编辑距离模糊；
 * 大小写不敏感统一使用 [WordKey]；只查询解析完成的词典，并按 priority 排序。
 */
class SearchUseCase(private val repository: DictionaryRepository) {

    suspend fun search(rawQuery: String): List<SearchResultGroup> {
        val query = WordKey.of(rawQuery)
        if (query.isEmpty()) return emptyList()

        val maxDistance = EditDistance.allowedDistanceByLength(query.length)
        val dictionaries = repository.getAll()
            .filter { it.parseStatus == ParseStatus.READY.name }

        return dictionaries.mapNotNull { dictionary ->
            val matches = findMatches(dictionary.id, query, maxDistance)
            if (matches.isEmpty()) {
                null
            } else {
                SearchResultGroup(
                    dictionaryId = dictionary.id,
                    dictionaryName = dictionary.name,
                    priority = dictionary.priority,
                    entries = matches.take(RESULT_LIMIT).map { entry ->
                        SearchEntry(
                            dictionaryId = dictionary.id,
                            dictionaryName = dictionary.name,
                            word = entry.word,
                            partOfSpeech = entry.partOfSpeech,
                            phoneticUk = entry.phoneticUk,
                            phoneticUs = entry.phoneticUs,
                            definitions = parseDefinitions(entry.definitionsJson),
                        )
                    },
                )
            }
        }
    }

    private suspend fun findMatches(
        dictionaryId: String,
        query: String,
        maxDistance: Int,
    ): List<EntryEntity> {
        // 结果列表要展示释义，统一走“含正文”的查询：未解析过的词条在此按需回读 MDX。
        val exact = repository.findExactEntriesWithContent(dictionaryId, query, RESULT_LIMIT)
        if (exact.isNotEmpty()) return exact

        val prefix = repository.findLikeEntriesWithContent(dictionaryId, query, prefixOnly = true, RESULT_LIMIT)
        if (prefix.isNotEmpty()) return prefix

        val contains = repository.findLikeEntriesWithContent(dictionaryId, query, prefixOnly = false, RESULT_LIMIT)
        if (contains.isNotEmpty()) return contains

        if (maxDistance <= 0) return emptyList()
        return findFuzzy(dictionaryId, query, maxDistance)
    }

    /**
     * 编辑距离模糊兜底：只读取 id/word 投影并逐页扫描，命中上限立即停止；
     * 扫描总量有硬上限，避免超大词典长时间占用 IO。
     */
    private suspend fun findFuzzy(
        dictionaryId: String,
        query: String,
        maxDistance: Int,
    ): List<EntryEntity> {
        val matches = mutableListOf<Pair<Long, Int>>()
        var offset = 0
        while (offset < MAX_FUZZY_SCAN_ROWS && matches.size < RESULT_LIMIT) {
            val page = repository.getWordPage(dictionaryId, WORD_PAGE_SIZE, offset)
            if (page.isEmpty()) break
            page.forEach { row ->
                val distance = EditDistance.distanceWithin(query, row.wordFolded, maxDistance)
                    ?: return@forEach
                matches += row.id to distance
            }
            offset += page.size
            if (page.size < WORD_PAGE_SIZE) break
        }
        if (matches.isEmpty()) return emptyList()

        val orderedIds = matches
            .sortedWith(compareBy({ it.second }, { it.first }))
            .map { it.first }
            .take(RESULT_LIMIT)
        val entriesById = repository.getEntriesByIdsWithContent(orderedIds).associateBy { it.id }
        return orderedIds.mapNotNull { entriesById[it] }
    }

    /** 释义列表只保留中文意思（旧版本导入的数据在此同样过滤）。 */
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

    private companion object {
        const val RESULT_LIMIT = 20
        const val WORD_PAGE_SIZE = 2_000
        const val MAX_FUZZY_SCAN_ROWS = 200_000
    }
}
