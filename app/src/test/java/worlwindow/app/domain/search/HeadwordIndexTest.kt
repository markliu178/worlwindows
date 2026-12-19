package worlwindow.app.domain.search

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class HeadwordIndexTest {

    private val entries = listOf(
        4L to "ape",
        7L to "app",
        8L to "app",
        1L to "apple",
        2L to "apples",
        3L to "apply",
        5L to "banana",
        6L to "band",
    )

    private fun index(): HeadwordIndex {
        val builder = HeadwordIndex.builder(entries.size)
        // 与 SQL ORDER BY wordFolded, id 一致：构建前排序。
        entries.sortedWith(compareBy({ it.second }, { it.first })).forEach { (id, word) ->
            builder.add(id, word)
        }
        return builder.build()
    }

    @Test
    fun exactReturnsAllDuplicatesInIdOrder() {
        assertEquals(listOf(7L, 8L), index().exact("app"))
        assertEquals(listOf(1L), index().exact("apple"))
        assertEquals(emptyList<Long>(), index().exact("missing"))
    }

    @Test
    fun prefixKeepsShortestThenWordThenId() {
        assertEquals(listOf(7L, 8L, 1L, 3L, 2L), index().prefix("app"))
    }

    @Test
    fun containsKeepsOldSqlOrdering() {
        assertEquals(listOf(1L, 3L, 2L), index().contains("ppl"))
    }

    @Test
    fun fuzzyOrdersByDistanceThenId() {
        assertEquals(listOf(1L, 3L, 7L, 8L), index().fuzzy("appl", maxDistance = 1).map { it.first })
    }

    @Test
    fun limitKeepsOnlyBestCandidates() {
        assertEquals(listOf(7L, 8L), index().prefix("app", limit = 2))
    }

    @Test
    fun prefixLimitKeepsShortestEvenIfLongerComesFirstInByteOrder() {
        val builder = HeadwordIndex.builder(2)
        builder.add(1L, "abzzz")
        builder.add(2L, "ac")
        assertEquals(listOf(2L), builder.build().prefix("a", limit = 1))
    }

    @Test
    fun unicodeHeadwordsMatchByUtf8Slices() {
        val builder = HeadwordIndex.builder(4)
        listOf(1L to "abc", 2L to "词", 3L to "词典", 4L to "词语")
            .sortedBy { it.second }
            .forEach { (id, word) -> builder.add(id, word) }
        val index = builder.build()
        assertEquals(listOf(2L), index.exact("词"))
        assertEquals(listOf(2L, 3L, 4L), index.prefix("词"))
        assertEquals(listOf(3L), index.contains("典"))
    }

    @Test
    fun serializationRoundTrip() {
        val original = index()
        val bytes = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use(original::writeTo)
        }.toByteArray()

        val restored = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            HeadwordIndex.readFrom(input)
        }

        assertEquals(original.size, restored.size)
        assertArrayEquals(original.exact("app").toLongArray(), restored.exact("app").toLongArray())
        assertEquals(original.prefix("app"), restored.prefix("app"))
        assertEquals(original.contains("an"), restored.contains("an"))
    }

    @Test
    fun prefixUpperBoundCoversWholePrefix() {
        assertEquals("ac", SearchUseCase.prefixUpperBound("ab"))
        assertEquals("b", SearchUseCase.prefixUpperBound("a"))
        assertEquals("a{", SearchUseCase.prefixUpperBound("az"))
        // U+FFFF 的下一个码点是 U+10000，按码点加一而不是按 UTF-16 单元。
        assertEquals("a\uD800\uDC00", SearchUseCase.prefixUpperBound("a\uFFFF"))
    }
}
