package worlwindow.app.domain.search

import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.PriorityQueue
import kotlin.math.abs

/**
 * 紧凑的词典词头索引（按 `wordFolded` 升序）。
 *
 * 参考词悦（Ciyue）`dict_reader` 的 `_keyList` / `_lookupKeys`：
 * - 词头以 UTF-8 连续存放，用偏移表切分，不保存 String 对象；
 * - 精确/前缀匹配在内存里二分查找；
 * - 包含/编辑距离模糊匹配顺序扫描内存，命中结果用有界堆只保留最优的 N 条；
 * - 结果排序与旧 SQL 完全一致：前缀/包含按（长度、单词、id），模糊按（距离、id）。
 *
 * 数据量大时内存占用约为“单词总字节数 + 4 字节偏移 + 8 字节词条 id”，
 * 50 万词条通常在 10MB 左右。
 */
class HeadwordIndex internal constructor(
    internal val keys: ByteArray,
    internal val offsets: IntArray,
    internal val ids: LongArray,
) {
    val size: Int get() = ids.size

    /** 估算占用字节数，供缓存按内存上限淘汰。 */
    fun sizeBytes(): Long = keys.size.toLong() + offsets.size * 4L + ids.size * 8L + OBJECT_OVERHEAD_BYTES

    /** 精确匹配：同一单词的全部词条 id，保持（单词、id）索引顺序。 */
    fun exact(word: String, limit: Int = Int.MAX_VALUE): List<Long> {
        if (word.isEmpty() || limit <= 0) return emptyList()
        val query = word.toByteArray(Charsets.UTF_8)
        var index = lowerBound(query)
        val result = ArrayList<Long>(minOf(limit, 8))
        while (index < size && result.size < limit && compareKey(index, query) == 0) {
            result += ids[index]
            index++
        }
        return result
    }

    /** 前缀匹配：按（长度、单词、id）升序取前 [limit] 条。 */
    fun prefix(prefix: String, limit: Int = Int.MAX_VALUE): List<Long> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val query = prefix.toByteArray(Charsets.UTF_8)
        var index = lowerBound(query)
        val best = PriorityQueue<Candidate>(worstFirst)
        while (index < size && startsWith(index, query)) {
            offer(best, Candidate(ids[index], charLength(index), index), limit)
            index++
        }
        return best.sortedWith(bestFirst).map { it.id }
    }

    /** 包含匹配：按（长度、单词、id）升序取前 [limit] 条。 */
    fun contains(needle: String, limit: Int = Int.MAX_VALUE): List<Long> {
        if (needle.isEmpty() || limit <= 0) return emptyList()
        val query = needle.toByteArray(Charsets.UTF_8)
        val best = PriorityQueue<Candidate>(worstFirst)
        for (index in 0 until size) {
            if (indexOf(index, query) >= 0) {
                offer(best, Candidate(ids[index], charLength(index), index), limit)
            }
        }
        return best.sortedWith(bestFirst).map { it.id }
    }

    /**
     * 编辑距离模糊匹配：按（距离、id）升序取前 [limit] 条。
     *
     * 先按字符长度差剪枝，只有可能命中的词头才解码成 String 做有上限的
     * Levenshtein 计算（与旧实现同一算法）。
     */
    fun fuzzy(query: String, maxDistance: Int, limit: Int = Int.MAX_VALUE): List<Pair<Long, Int>> {
        if (query.isEmpty() || maxDistance < 0 || limit <= 0) return emptyList()
        val queryLength = query.codePointCount(0, query.length)
        val best = PriorityQueue<FuzzyCandidate>(FUZZY_WORST_FIRST)
        for (index in 0 until size) {
            val length = charLength(index)
            if (abs(length - queryLength) > maxDistance) continue
            val candidate = String(keys, offsets[index], offsets[index + 1] - offsets[index], Charsets.UTF_8)
            val distance = EditDistance.distanceWithin(query, candidate, maxDistance) ?: continue
            val entry = FuzzyCandidate(ids[index], distance)
            if (best.size < limit) {
                best.add(entry)
            } else if (FUZZY_BEST_FIRST.compare(entry, best.peek()) < 0) {
                best.poll()
                best.add(entry)
            }
        }
        return best.sortedWith(FUZZY_BEST_FIRST).map { it.id to it.distance }
    }

    // ------------------------------------------------------------ 字节层工具

    private fun lowerBound(query: ByteArray): Int {
        var low = 0
        var high = size
        while (low < high) {
            val middle = (low + high).ushr(1)
            if (compareKey(middle, query) < 0) low = middle + 1 else high = middle
        }
        return low
    }

    /** 词头与查询的 UTF-8 字节比较；UTF-8 字节序与 SQLite BINARY 排序一致。 */
    private fun compareKey(index: Int, other: ByteArray): Int {
        val start = offsets[index]
        val end = offsets[index + 1]
        var position = start
        var queryPosition = 0
        while (position < end && queryPosition < other.size) {
            val left = keys[position].toInt() and 0xff
            val right = other[queryPosition].toInt() and 0xff
            if (left != right) return left - right
            position++
            queryPosition++
        }
        return (end - start) - other.size
    }

    private fun startsWith(index: Int, prefix: ByteArray): Boolean {
        val start = offsets[index]
        val end = offsets[index + 1]
        if (end - start < prefix.size) return false
        for (offset in prefix.indices) {
            if (keys[start + offset] != prefix[offset]) return false
        }
        return true
    }

    private fun indexOf(index: Int, needle: ByteArray): Int {
        val start = offsets[index]
        val end = offsets[index + 1]
        if (needle.size > end - start) return -1
        val first = needle[0]
        val lastStart = end - needle.size
        var position = start
        while (position <= lastStart) {
            if (keys[position] == first) {
                var matched = 1
                while (matched < needle.size && keys[position + matched] == needle[matched]) matched++
                if (matched == needle.size) return position
            }
            position++
        }
        return -1
    }

    /** UTF-8 码点数量，与 SQLite LENGTH() 的字符计数一致。 */
    private fun charLength(index: Int): Int {
        var count = 0
        for (position in offsets[index] until offsets[index + 1]) {
            if ((keys[position].toInt() and 0xC0) != 0x80) count++
        }
        return count
    }

    private data class Candidate(val id: Long, val length: Int, val index: Int)

    private data class FuzzyCandidate(val id: Long, val distance: Int)

    private val bestFirst: Comparator<Candidate> = Comparator { left, right ->
        when {
            left.length != right.length -> left.length.compareTo(right.length)
            left.index != right.index -> compareKeys(left.index, right.index)
            else -> left.id.compareTo(right.id)
        }
    }

    private val worstFirst: Comparator<Candidate> = Comparator { left, right ->
        bestFirst.compare(right, left)
    }

    private fun compareKeys(first: Int, second: Int): Int {
        var left = offsets[first]
        var right = offsets[second]
        val leftEnd = offsets[first + 1]
        val rightEnd = offsets[second + 1]
        while (left < leftEnd && right < rightEnd) {
            val leftByte = keys[left].toInt() and 0xff
            val rightByte = keys[right].toInt() and 0xff
            if (leftByte != rightByte) return leftByte - rightByte
            left++
            right++
        }
        return (leftEnd - offsets[first]) - (rightEnd - offsets[second])
    }

    private fun offer(heap: PriorityQueue<Candidate>, candidate: Candidate, limit: Int) {
        if (heap.size < limit) {
            heap.add(candidate)
        } else if (bestFirst.compare(candidate, heap.peek()) < 0) {
            heap.poll()
            heap.add(candidate)
        }
    }

    // ------------------------------------------------------------ 持久化（.cidx 对应）

    fun writeTo(output: DataOutputStream) {
        output.writeInt(MAGIC)
        output.writeInt(VERSION)
        output.writeInt(size)
        output.writeInt(keys.size)
        output.write(keys)
        for (index in 0..size) output.writeInt(offsets[index])
        ids.forEach(output::writeLong)
    }

    companion object {
        private const val MAGIC = 0x57574944 // "WWID"
        private const val VERSION = 1
        private const val OBJECT_OVERHEAD_BYTES = 64L

        /** 防御损坏索引文件：词条数与词头字节数的硬上限。 */
        private const val MAX_ENTRIES = 5_000_000
        private const val MAX_KEY_BYTES = 256 * 1024 * 1024

        private val FUZZY_BEST_FIRST: Comparator<FuzzyCandidate> = Comparator { left, right ->
            when {
                left.distance != right.distance -> left.distance.compareTo(right.distance)
                else -> left.id.compareTo(right.id)
            }
        }

        private val FUZZY_WORST_FIRST: Comparator<FuzzyCandidate> = Comparator { left, right ->
            FUZZY_BEST_FIRST.compare(right, left)
        }

        fun readFrom(input: DataInputStream): HeadwordIndex {
            val magic = input.readInt()
            if (magic != MAGIC) throw java.io.IOException("不是词头索引文件")
            val version = input.readInt()
            if (version != VERSION) throw java.io.IOException("不支持的词头索引版本: $version")
            val count = input.readInt()
            val keyBytes = input.readInt()
            if (count !in 0..MAX_ENTRIES || keyBytes !in 0..MAX_KEY_BYTES) {
                throw java.io.IOException("词头索引长度无效: count=$count keys=$keyBytes")
            }
            val keys = ByteArray(keyBytes)
            input.readFully(keys)
            val offsets = IntArray(count + 1)
            for (index in 0..count) offsets[index] = input.readInt()
            if (offsets[0] != 0 || offsets[count] != keyBytes) {
                throw java.io.IOException("词头索引偏移表无效")
            }
            for (index in 0 until count) {
                if (offsets[index] > offsets[index + 1]) throw java.io.IOException("词头索引偏移表未排序")
            }
            val ids = LongArray(count)
            for (index in 0 until count) ids[index] = input.readLong()
            return HeadwordIndex(keys, offsets, ids)
        }

        /**
         * 构造器：词头必须已按 `wordFolded` 升序传入（由 SQL `ORDER BY wordFolded, id` 保证）。
         */
        fun builder(capacity: Int): Builder = Builder(capacity)
    }

    /** 逐行构建索引；容量不足时自动扩容。 */
    class Builder(capacity: Int) {
        private var keys = ByteArray(initialKeyCapacity(capacity))
        private var keySize = 0
        private var offsets = IntArray(capacity + 1)
        private var ids = LongArray(capacity)
        private var count = 0

        fun add(id: Long, key: String) {
            if (count == ids.size) growEntries()
            val bytes = key.toByteArray(Charsets.UTF_8)
            ensureKeyCapacity(bytes.size)
            offsets[count] = keySize
            bytes.copyInto(keys, keySize)
            keySize += bytes.size
            ids[count] = id
            count++
        }

        fun build(): HeadwordIndex {
            offsets[count] = keySize
            return HeadwordIndex(
                keys = keys.copyOf(keySize),
                offsets = offsets.copyOf(count + 1),
                ids = ids.copyOf(count),
            )
        }

        private fun growEntries() {
            val newSize = maxOf(16, ids.size * 2)
            offsets = offsets.copyOf(newSize + 1)
            ids = ids.copyOf(newSize)
        }

        private fun ensureKeyCapacity(additional: Int) {
            if (keySize + additional <= keys.size) return
            val needed = keySize.toLong() + additional
            val grown = maxOf(keys.size.toLong() * 2, needed)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
            keys = keys.copyOf(grown)
        }

        private fun initialKeyCapacity(capacity: Int): Int =
            maxOf(16, (capacity.toLong() * 8L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}
