package worlwindow.app.parser.mdd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MddKeyBlockCacheTest {

    @Test
    fun `按最近使用淘汰超过字节上限的词块`() {
        val cache = MddKeyBlockCache(maxBytes = 10)
        cache.put(1L, ByteArray(4) { 1 })
        cache.put(2L, ByteArray(4) { 2 })
        // 命中一次 1 号：它变成最近使用。
        assertArrayEquals(ByteArray(4) { 1 }, cache.get(1L))

        cache.put(3L, ByteArray(4) { 3 })
        // 总大小 12 > 10：淘汰最久未使用的 2 号。
        assertArrayEquals(ByteArray(4) { 1 }, cache.get(1L))
        assertNull(cache.get(2L))
        assertArrayEquals(ByteArray(4) { 3 }, cache.get(3L))
    }

    @Test
    fun `单个词块超过上限时不缓存`() {
        val cache = MddKeyBlockCache(maxBytes = 4)
        cache.put(1L, ByteArray(5))
        assertNull(cache.get(1L))
    }

    @Test
    fun `同偏移重复写入不重复计字节`() {
        val cache = MddKeyBlockCache(maxBytes = 6)
        cache.put(1L, ByteArray(4))
        cache.put(1L, ByteArray(4))
        cache.put(2L, ByteArray(4))
        // 若字节重复累计，2 号会因超限被淘汰。
        assertEquals(4, cache.get(2L)?.size)
    }
}
