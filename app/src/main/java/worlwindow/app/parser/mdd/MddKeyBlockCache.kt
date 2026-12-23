package worlwindow.app.parser.mdd

/**
 * 解压后词块内容的字节上限 LRU。
 *
 * 发音查找会对同一个 MDD 连续二分几十个候选名，相邻候选（同一目录前缀的同名
 * 变体）落在同一词块；重复从 SAF 读盘并解压是主要耗时，因此按 MDD 各缓存一份。
 * 键为词块的压缩偏移（同一文件内唯一）。
 */
internal class MddKeyBlockCache(private val maxBytes: Long) {

    private val map = LinkedHashMap<Long, ByteArray>(32, 0.75f, true)
    private var bytes = 0L

    @Synchronized
    fun get(offset: Long): ByteArray? = map[offset]

    @Synchronized
    fun put(offset: Long, block: ByteArray) {
        if (block.size > maxBytes) return
        map.put(offset, block)?.let { bytes -= it.size }
        bytes += block.size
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
