package worlwindow.app.parser.mdd

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.mdx.KeyBlockInfo
import worlwindow.app.parser.mdx.MdxStructure
import worlwindow.app.parser.mdx.openMdictInput
import worlwindow.app.parser.mdx.withMdictChannel
import worlwindow.app.util.AppLog
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.lang.ref.SoftReference
import java.nio.channels.SeekableByteChannel
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 单个 MDD 的按需资源读取器。
 *
 * 与 MDict 的读取方式一致：
 * - 打开单个资源时先按词块首尾词二分定位，只解压命中的词块，不建立全量索引；
 * - 全量索引（文件名列表）只在确实需要时建立，并按 MDD URI 在整个进程内共享，
 *   不再每个页面/每个 provider 重建；
 * - 找不到时才回退全量索引，保证正确性；
 * - 查过的资源/确定不存在的名字在进程内缓存：重复查词、切换词典不再反复打开 SAF 文件。
 */
class MddResourceProviderImpl(
    context: Context,
    private val uri: Uri,
) : MddResourceProvider {
    private val appContext = context.applicationContext
    private val reader = worlwindow.app.parser.mdx.MdxReader()

    /** 唯一后缀匹配缓存：空串表示已确认没有唯一匹配。 */
    private val suffixCache = ConcurrentHashMap<String, String>()

    override suspend fun listFiles(): List<String> = requireIndex().listFiles()

    /**
     * 只校验文件头、校验和与索引块布局，不读取全部文件名。
     * 导入时用它代替 [listFiles]：带大量音频/图片的 MDD 不再因建全量索引拖慢导入。
     */
    suspend fun validate() {
        withContext(Dispatchers.IO) {
            withMdictChannel(appContext, uri) { channel -> MddIndex.validate(channel) }
        }
    }



    override suspend fun open(name: String): InputStream? = withContext(Dispatchers.IO) {
        val normalized = MddIndex.normalizeName(name)
        val cacheKey = "${uri}|$normalized"
        // 1. 已读过的资源直接给内存副本；确定不存在的名字不再打开文件。
        resourceCache.get(cacheKey)?.let { return@withContext ByteArrayInputStream(it) }
        if (isKnownMissing(cacheKey)) return@withContext null

        val startedAt = System.currentTimeMillis()
        val input = openMdictInput(appContext, uri)
        val openedAt = System.currentTimeMillis()
        try {
            val channel = input.channel
            val fileSize = channel.size()
            val cached = cachedIndex(uri.toString())
                ?.takeIf { it.fileSize == fileSize }
            val structure = cached?.index?.structure ?: structureFor(channel)
            val structureAt = System.currentTimeMillis()
            // 已有全量索引时它最权威；否则按词块二分懒查找。
            val lookup = if (cached != null) {
                cached.index.find(name)
                    ?.let { ResourceLookup.Found(it) }
                    ?: ResourceLookup.Missing
            } else {
                MddIndex.findResource(channel, reader, structure, name, keyBlockReader(channel))
            }
            val lookupAt = System.currentTimeMillis()
            val result: InputStream? = when (lookup) {
                // 确定不在本分卷：直接返回，绝不为一个未命中的文件建立 16 万条全量索引。
                ResourceLookup.Missing -> {
                    markMissing(cacheKey)
                    input.close()
                    null
                }

                is ResourceLookup.Found -> {
                    val location = lookup.location
                    if (location.length <= MAX_CACHED_RESOURCE_BYTES) {
                        // 小资源（JS/CSS/图片/字体）整条读入内存：立即释放 SAF 句柄，
                        // 同时让同一资源在后续请求/预取中直接命中。
                        val bytes = reader.openRecord(
                            channel,
                            structure,
                            location.offset,
                            location.length,
                        ).use { it.readBytes() }
                        input.close()
                        resourceCache.put(cacheKey, bytes)
                        ByteArrayInputStream(bytes)
                    } else {
                        openRecordStream(input, channel, structure, location)
                    }
                }

                // 只有无法确定（索引损坏后的兜底扫描等）才回退全量索引，保证正确性。
                ResourceLookup.Unknown -> {
                    val fallback = cached?.index ?: requireIndex()
                    val fallbackLocation = fallback.find(name)
                    if (fallbackLocation == null) {
                        markMissing(cacheKey)
                        input.close()
                        null
                    } else {
                        openRecordStream(input, channel, fallback.structure, fallbackLocation)
                    }
                }
            }
            val finishedAt = System.currentTimeMillis()
            if (finishedAt - startedAt >= SLOW_RESOURCE_MS) {
                AppLog.d(
                    "DICT/res",
                    "MDD ${finishedAt - startedAt}ms ${uri.lastPathSegment}/$normalized " +
                        "[打开 ${openedAt - startedAt}, 结构 ${structureAt - openedAt}, " +
                        "查找 ${lookupAt - structureAt}, 读取 ${finishedAt - lookupAt}]",
                )
            }
            result
        } catch (error: Exception) {
            runCatching { input.close() }
            throw error
        }
    }

    /**
     * 精确名失败后的图片近似查找：使用**已在内存**的完整资源索引 + 严格唯一匹配。
     *
     * 不会为了一张图标去建立全量索引（大 MDD 可达数秒并占用大量内存）；
     * 索引尚未建立时返回 null，由页面上的内联 SVG 喇叭兜底显示。
     * 索引已在内存时（例如刚做过 listFiles），`spkr.png` 可以命中
     * `\img\spkr.png`、`Optima LT.png` 可以命中 `fonts/Optima_LT.png` 这类
     * 只有目录/分隔符差异的资源；不确定的候选一律不返回。
     */
    override suspend fun openApproximate(name: String): InputStream? = withContext(Dispatchers.IO) {
        val normalized = MddIndex.normalizeName(name)
        if (!isApproximateResource(normalized)) return@withContext null
        val cacheKey = "${uri}|$normalized"
        resourceCache.get(cacheKey)?.let { return@withContext ByteArrayInputStream(it) }

        val index = cachedIndex(uri.toString())?.index ?: return@withContext null
        val location = index.find(normalized) ?: index.findApproximate(normalized)
            ?: return@withContext null

        val input = openMdictInput(appContext, uri)
        try {
            val bytes = reader.openRecord(input.channel, index.structure, location.offset, location.length)
                .use { it.readBytes() }
            input.close()
            if (bytes.size <= MAX_CACHED_RESOURCE_BYTES) resourceCache.put(cacheKey, bytes)
            ByteArrayInputStream(bytes)
        } catch (error: Exception) {
            runCatching { input.close() }
            throw error
        }
    }

    /**
     * 一次打开文件、依次尝试多个候选名（发音查找）。
     *
     * 与 [open] 相同的懒查找，但复用同一个文件句柄：候选再多也只打开一次文件，
     * 且绝不为了找发音而建立全量索引（索引已在内存时直接查）。
     */
    override suspend fun openFirst(names: List<String>): Pair<String, InputStream>? =
        withContext(Dispatchers.IO) {
            if (names.isEmpty()) return@withContext null
            // 进程内缓存优先：命中的资源直接返回；全部已知不存在时连文件都不打开。
            for (name in names) {
                resourceCache.get("${uri}|${MddIndex.normalizeName(name)}")?.let { bytes ->
                    return@withContext name to ByteArrayInputStream(bytes)
                }
            }
            if (names.all { isKnownMissing("${uri}|${MddIndex.normalizeName(it)}") }) {
                return@withContext null
            }
            val startedAt = System.currentTimeMillis()
            val input = openMdictInput(appContext, uri)
            val openedAt = System.currentTimeMillis()
            try {
                val channel = input.channel
                val fileSize = channel.size()
                val cached = cachedIndex(uri.toString())?.takeIf { it.fileSize == fileSize }
                val structure = cached?.index?.structure ?: structureFor(channel)
                val structureAt = System.currentTimeMillis()
                // 需要真正查找的候选先批量定位：每个词块只读一次、解析一次。
                val pending = names.distinct().filter { name ->
                    val cacheKey = "${uri}|${MddIndex.normalizeName(name)}"
                    resourceCache.get(cacheKey) == null && !isKnownMissing(cacheKey)
                }
                val lookups: Map<String, ResourceLookup> = when {
                    pending.isEmpty() -> emptyMap()
                    cached != null -> pending.associateWith { name ->
                        cached.index.find(name)
                            ?.let { ResourceLookup.Found(it) }
                            ?: ResourceLookup.Missing
                    }
                    else -> MddIndex.findResources(
                        channel,
                        reader,
                        structure,
                        pending,
                        keyBlockReader(channel),
                    )
                }
                var hit: Pair<String, InputStream>? = null
                for (name in names) {
                    // 外层可能已超时取消：在候选之间检查，尽快结束而不是读完所有名字。
                    currentCoroutineContext().ensureActive()
                    val cacheKey = "${uri}|${MddIndex.normalizeName(name)}"
                    val cachedBytes = resourceCache.get(cacheKey)
                    if (cachedBytes != null) {
                        hit = name to ByteArrayInputStream(cachedBytes)
                        break
                    }
                    if (isKnownMissing(cacheKey)) continue
                    when (val lookup = lookups[name]) {
                        null -> continue
                        ResourceLookup.Missing -> markMissing(cacheKey)
                        // 无法确定时跳过该候选：不在这里建立全量索引。
                        ResourceLookup.Unknown -> Unit
                        is ResourceLookup.Found -> {
                            val location = lookup.location
                            hit = if (location.length <= MAX_CACHED_RESOURCE_BYTES) {
                                val bytes = reader.openRecord(
                                    channel,
                                    structure,
                                    location.offset,
                                    location.length,
                                ).use { it.readBytes() }
                                input.close()
                                resourceCache.put(cacheKey, bytes)
                                name to ByteArrayInputStream(bytes)
                            } else {
                                name to openRecordStream(input, channel, structure, location)
                            }
                            break
                        }
                    }
                }
                if (hit == null) input.close()
                val finishedAt = System.currentTimeMillis()
                if (finishedAt - startedAt >= SLOW_RESOURCE_MS) {
                    AppLog.d(
                        "DICT/res",
                        "MDD openFirst ${finishedAt - startedAt}ms ${uri.lastPathSegment} " +
                            "候选=${names.size} 命中=${hit?.first ?: "无"} " +
                            "[打开 ${openedAt - startedAt}, 结构 ${structureAt - openedAt}, " +
                            "查找 ${finishedAt - structureAt}]",
                    )
                }
                hit
            } catch (error: Exception) {
                runCatching { input.close() }
                throw error
            }
        }

    /**
     * 批量存在性检查：一次打开文件，逐个名字在索引上查找，不读取资源内容。
     * 例句音频后台校验用，避免每条例句都重新打开 MDD。
     */
    override suspend fun existing(names: Collection<String>): Set<String> =
        withContext(Dispatchers.IO) {
            if (names.isEmpty()) return@withContext emptySet()
            val input = openMdictInput(appContext, uri)
            try {
                val channel = input.channel
                val fileSize = channel.size()
                val cached = cachedIndex(uri.toString())?.takeIf { it.fileSize == fileSize }
                val structure = cached?.index?.structure ?: structureFor(channel)
                val lookups: Map<String, ResourceLookup> = if (cached != null) {
                    names.associateWith { name ->
                        cached.index.find(name)
                            ?.let { ResourceLookup.Found(it) }
                            ?: ResourceLookup.Missing
                    }
                } else {
                    MddIndex.findResources(
                        channel,
                        reader,
                        structure,
                        names,
                        keyBlockReader(channel),
                    )
                }
                // Unknown 按存在处理：宁可播放时失败跳过，也不误删有效音频。
                names.filterTo(LinkedHashSet()) { name ->
                    val lookup = lookups[name]
                    lookup != null && lookup !is ResourceLookup.Missing
                }
            } finally {
                input.close()
            }
        }

    /**
     * 唯一后缀匹配：流式扫描键块，不保留全量索引。
     * 命中多个不同键时返回 null（不猜）；结果（含无匹配）缓存。
     */
    override suspend fun findUniqueSuffix(suffix: String): String? = withContext(Dispatchers.IO) {
        val normalizedSuffix = MddIndex.normalizeName(suffix)
        if (normalizedSuffix.isEmpty()) return@withContext null
        suffixCache[normalizedSuffix]?.let { return@withContext it.ifEmpty { null } }
        val input = openMdictInput(appContext, uri)
        try {
            val channel = input.channel
            val structure = structureFor(channel)
            var match: String? = null
            val deadline = System.currentTimeMillis() + SUFFIX_SCAN_TIMEOUT_MS
            for (block in structure.keyBlocks) {
                // 大 MDD 上不无限扫描：超时就放弃（不缓存，下次可重试）。
                if (System.currentTimeMillis() > deadline) {
                    AppLog.d("MDD", "后缀扫描超时 $normalizedSuffix @${uri.lastPathSegment}")
                    return@withContext null
                }
                val records = reader.parseKeyBlock(
                    reader.readKeyBlock(channel, block),
                    structure,
                )
                for (record in records) {
                    val key = MddIndex.normalizeName(record.word)
                    if (key != normalizedSuffix && !key.endsWith("\\$normalizedSuffix")) {
                        continue
                    }
                    if (match == null) {
                        match = record.word
                    } else if (!match.equals(record.word, ignoreCase = true)) {
                        suffixCache[normalizedSuffix] = ""
                        return@withContext null
                    }
                }
            }
            suffixCache[normalizedSuffix] = match.orEmpty()
            match
        } finally {
            input.close()
        }
    }

    private fun isApproximateResource(name: String): Boolean {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return extension in APPROXIMATE_EXTENSIONS
    }

    /**
     * 文件结构（头 + 块表）按 URI 缓存：每次资源请求不再重复解析。
     * 并发预取同一 MDD 时只解析一次，其余请求等待结果。
     */
    private suspend fun structureFor(channel: SeekableByteChannel): MdxStructure {
        val key = uri.toString()
        val fileSize = channel.size()
        synchronized(structureCache) { structureCache[key] }
            ?.takeIf { it.fileSize == fileSize }
            ?.let { return it.structure }
        val mutex = structureLocks.getOrPut(key) { Mutex() }
        return mutex.withLock {
            synchronized(structureCache) { structureCache[key] }
                ?.takeIf { it.fileSize == fileSize }
                ?.let { return@withLock it.structure }
            reader.readStructure(channel).also { structure ->
                synchronized(structureCache) {
                    structureCache[key] = CachedStructure(fileSize, structure)
                }
            }
        }
    }

    private fun openRecordStream(
        input: java.io.Closeable,
        channel: SeekableByteChannel,
        structure: MdxStructure,
        location: MddIndex.ResourceLocation,
    ): InputStream {
        val resource = reader.openRecord(channel, structure, location.offset, location.length)
        return object : FilterInputStream(resource) {
            override fun close() {
                runCatching { super.close() }
                input.close()
            }
        }
    }

    /** 该 MDD 的解压词块缓存：按 URI 跨 provider / 页面共享。 */
    private fun keyBlockCache(): MddKeyBlockCache = synchronized(keyBlockCaches) {
        keyBlockCaches.getOrPut(uri.toString()) { MddKeyBlockCache(MAX_KEY_BLOCK_CACHE_BYTES) }
    }

    /**
     * 带缓存的词块读取：发音查找会对同一文件连续二分几十个候选名，
     * 同一词块不再重复从 SAF 读盘并解压。
     */
    private fun keyBlockReader(channel: SeekableByteChannel): (KeyBlockInfo) -> ByteArray {
        val cache = keyBlockCache()
        return { block ->
            cache.get(block.compressedOffset)
                ?: reader.readKeyBlock(channel, block).also { cache.put(block.compressedOffset, it) }
        }
    }

    /**
     * 全量索引：按 MDD URI 进程内共享（MDict 同样每本词典只建一次），
     * 并发请求同一 MDD 时只建一份。
     */
    private suspend fun requireIndex(): MddIndex {
        val key = uri.toString()
        cachedIndex(key)?.let { return it.index }
        val mutex = indexLocks.getOrPut(key) { Mutex() }
        return mutex.withLock {
            cachedIndex(key)?.let { return@withLock it.index }
            withMdictChannel(appContext, uri) { channel ->
                val fileSize = channel.size()
                val startedAt = System.currentTimeMillis()
                MddIndex.read(channel).also { index ->
                    putIndex(key, CachedIndex(fileSize, index))
                    AppLog.i(
                        "MDD",
                        "建立索引 ${uri.lastPathSegment}: ${index.listFiles().size} 条, " +
                            "${System.currentTimeMillis() - startedAt}ms",
                    )
                }
            }
        }
    }

    private data class CachedIndex(val fileSize: Long, val index: MddIndex)

    private data class CachedStructure(val fileSize: Long, val structure: MdxStructure)

    /** 按总字节数淘汰的 LRU：缓存小资源内容，避免重复打开 SAF 文件。 */
    private class ByteLruCache(private val maxBytes: Long) {
        private val map = LinkedHashMap<String, ByteArray>(64, 0.75f, true)
        private var bytes = 0L

        @Synchronized
        fun get(key: String): ByteArray? = map[key]

        @Synchronized
        fun put(key: String, value: ByteArray) {
            if (value.size > maxBytes) return
            map.put(key, value)?.let { bytes -= it.size }
            bytes += value.size
            val iterator = map.entries.iterator()
            while (bytes > maxBytes && iterator.hasNext()) {
                val entry = iterator.next()
                bytes -= entry.value.size
                iterator.remove()
            }
        }

        @Synchronized
        fun clear() {
            map.clear()
            bytes = 0
        }
    }

    companion object {
        /** 最多常驻的全量索引数量：索引含全部文件名，过多会占用大量内存。 */
        private const val MAX_CACHED_INDEXES = 4

        /** 最多常驻的文件结构数量（很小：块表 + 词块边界）。 */
        private const val MAX_CACHED_STRUCTURES = 8

        /** 单个可整体缓存的小资源上限（JS/CSS/图片/字体）。 */
        private const val MAX_CACHED_RESOURCE_BYTES = 1024L * 1024L

        /** 资源内容缓存总量上限；内存紧张时由 [clearCaches] 整体释放。 */
        private const val MAX_RESOURCE_CACHE_BYTES = 8L * 1024L * 1024L

        /** “确定不存在”的名字最多记录数量。 */
        private const val MAX_MISSING_NAMES = 8192

        /** 超过该耗时的资源打开才写日志。 */
        private const val SLOW_RESOURCE_MS = 80L

        /** 每本 MDD 解压后词块的缓存容量：发音查找会复用同一批词块。 */
        private const val MAX_KEY_BLOCK_CACHE_BYTES = 2L * 1024L * 1024L

        /** 最多常驻词块缓存的 MDD 数量（小词典很多时按最近使用淘汰）。 */
        private const val MAX_KEY_BLOCK_CACHES = 6

        /** 唯一后缀扫描的单次时间上限：大 MDD 不无限扫描。 */
        private const val SUFFIX_SCAN_TIMEOUT_MS = 1_000L

        /** 只有图片走完整索引近似兜底：喇叭等图标都是图片，字体/CSS 缺失不致命。 */
        private val APPROXIMATE_EXTENSIONS = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "svg", "bmp",
        )

        /**
         * 全量索引用软引用持有：内存紧张时 GC 可以先回收它们（下次按需重建），
         * 而不是让 WebView/Compose 分配失败直接 OOM。
         */
        private val indexCache = object :
            LinkedHashMap<String, SoftReference<CachedIndex>>(MAX_CACHED_INDEXES, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, SoftReference<CachedIndex>>?,
            ): Boolean = size > MAX_CACHED_INDEXES
        }

        private val structureCache =
            object : LinkedHashMap<String, CachedStructure>(MAX_CACHED_STRUCTURES, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, CachedStructure>?,
                ): Boolean = size > MAX_CACHED_STRUCTURES
            }
        private val indexLocks = ConcurrentHashMap<String, Mutex>()
        private val structureLocks = ConcurrentHashMap<String, Mutex>()
        private val resourceCache = ByteLruCache(MAX_RESOURCE_CACHE_BYTES)

        /** 每本 MDD 一份解压词块缓存（发音查找的重复二分不再读盘）。 */
        private val keyBlockCaches =
            object : LinkedHashMap<String, MddKeyBlockCache>(MAX_KEY_BLOCK_CACHES, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, MddKeyBlockCache>?,
                ): Boolean = size > MAX_KEY_BLOCK_CACHES
            }
        private val missingNames = object : LinkedHashMap<String, Unit>(1024, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean =
                size > MAX_MISSING_NAMES
        }

        private fun cachedIndex(key: String): CachedIndex? = synchronized(indexCache) {
            val reference = indexCache[key] ?: return@synchronized null
            val value = reference.get()
            if (value == null) indexCache.remove(key)
            value
        }

        private fun putIndex(key: String, value: CachedIndex) {
            synchronized(indexCache) { indexCache[key] = SoftReference(value) }
        }

        private fun isKnownMissing(key: String): Boolean =
            synchronized(missingNames) { missingNames.containsKey(key) }

        private fun markMissing(key: String) {
            synchronized(missingNames) { missingNames[key] = Unit }
        }

        /**
         * 词典重新导入或系统内存紧张时调用：清掉索引/结构/资源内容与“不存在”记录。
         * 软引用的索引即使不及时清理也能被 GC 回收；这里主动释放让回收更早发生。
         */
        fun clearCaches() {
            resourceCache.clear()
            synchronized(missingNames) { missingNames.clear() }
            synchronized(indexCache) { indexCache.clear() }
            synchronized(structureCache) { structureCache.clear() }
            synchronized(keyBlockCaches) {
                keyBlockCaches.values.forEach { it.clear() }
                keyBlockCaches.clear()
            }
        }
    }
}

/** 按 base MDD、.1.mdd、.2.mdd… 的顺序合并查找，所有分卷均可命中。 */
class CompositeMddResourceProvider(
    private val providers: List<MddResourceProvider>,
) : MddResourceProvider {
    override suspend fun listFiles(): List<String> {
        val result = LinkedHashMap<String, String>()
        providers.forEach { provider ->
            provider.listFiles().forEach { name ->
                result.putIfAbsent(MddIndex.normalizeName(name), name)
            }
        }
        return result.values.toList()
    }

    override suspend fun open(name: String): InputStream? {
        // 1. 先在所有来源中做精确匹配：文件夹里的近似名兜底不得挡住 MDD/其它分卷中
        //    同名资源的真实匹配（例如 oaldpex 的 oaldpex_sen.js 常在 MDD 内）。
        providers.forEach { provider ->
            provider.openExact(name)?.let { return it }
        }
        // 2. 精确匹配全部落空后，再做近似名兜底（只有文件夹提供者支持）。
        providers.forEach { provider ->
            provider.openApproximate(name)?.let { return it }
        }
        return null
    }

    /** 严格精确匹配：发音图标决策用它，避免近似名把错误图片当成喇叭。 */
    override suspend fun openExact(name: String): InputStream? {
        providers.forEach { provider ->
            provider.openExact(name)?.let { return it }
        }
        return null
    }

    /** 每个来源只打开一次文件，逐个候选查找（发音查找）。 */
    override suspend fun openFirst(names: List<String>): Pair<String, InputStream>? {
        providers.forEach { provider ->
            provider.openFirst(names)?.let { return it }
        }
        return null
    }

    /** 批量存在性检查：每个来源只打开一次文件。 */
    override suspend fun existing(names: Collection<String>): Set<String> {
        if (names.isEmpty()) return emptySet()
        val result = LinkedHashSet<String>()
        providers.forEach { provider -> result += provider.existing(names) }
        return result
    }

    /** 严格近似匹配：按来源顺序，每个来源内按候选顺序。 */
    override suspend fun openApproximateFirst(names: List<String>): Pair<String, InputStream>? {
        providers.forEach { provider ->
            provider.openApproximateFirst(names)?.let { return it }
        }
        return null
    }

    /** 唯一后缀匹配：所有来源命中的不同键恰好一个时才返回。 */
    override suspend fun findUniqueSuffix(suffix: String): String? {
        val hits = providers.mapNotNull { provider -> provider.findUniqueSuffix(suffix) }
            .map { name -> MddIndex.normalizeName(name) }
            .distinct()
        return hits.singleOrNull()
    }
}
