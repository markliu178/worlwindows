package worlwindow.app.parser.mdx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import worlwindow.app.parser.fixture.MdictFixture
import java.nio.charset.StandardCharsets

class MdxReaderTest {
    private val reader = MdxReader()

    @Test
    fun `解析标准 2_0 zlib 词条与展示字段`() {
        val appleHtml = """
            <style>.definition { color: red; }</style><div>Apple</div>
            <div class="phonetic">英 [ˈæpəl] 美 [ˈæpəl]</div>
            <span class="pos">n.</span><div class="definition">苹果</div>
            <div class="example">I eat an apple.</div>
        """.trimIndent()
        val bytes = MdictFixture.createMdx(
            entries = listOf(
                "Apple" to appleHtml,
                "example" to "<div>Example</div><div class=\"definition\">示例</div>",
            ),
            entriesPerKeyBlock = 1,
            recordChunkSize = 7,
        )

        MdictFixture.withChannel(bytes) { channel ->
            val header = reader.readHeader(channel)
            val entries = reader.readEntries(channel).toList()
            assertEquals("GoldenDict layout fixture", header.title)
            assertEquals(2, header.entryCount)
            assertEquals(listOf("Apple", "example"), entries.map { it.word })
            assertEquals("ˈæpəl", entries[0].phoneticUk)
            assertEquals("ˈæpəl", entries[0].phoneticUs)
            assertEquals(listOf("苹果"), entries[0].definitions)
            assertEquals(listOf("I eat an apple."), entries[0].examples)
            assertEquals("n.", entries[0].partOfSpeech)
            assertTrue(entries[0].rawHtml.contains("<style>"))
            assertEquals(
                appleHtml,
                reader.readArticle(channel, entries[0].articleOffset, entries[0].articleLength),
            )
            assertNull(entries[1].phoneticUk)
        }
    }

    @Test
    fun `解析 1_2 无压缩 UTF8 词典`() {
        val bytes = MdictFixture.createMdx(
            entries = listOf("one" to "<div class=\"definition\">一</div>"),
            version = 1.2,
            charset = StandardCharsets.UTF_8,
            compression = 0,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val entries = reader.readEntries(channel).toList()
            assertEquals("one", entries.single().word)
            assertEquals(listOf("一"), entries.single().definitions)
        }
    }

    @Test
    fun `解析 LZO1X 压缩块`() {
        val bytes = MdictFixture.createMdx(
            entries = listOf(
                "alpha" to "<div class=\"definition\">阿尔法</div>",
                "beta" to "<div class=\"definition\">贝塔</div>",
            ),
            compression = 1,
            recordChunkSize = 5,
        )
        MdictFixture.withChannel(bytes) { channel ->
            assertEquals(listOf("alpha", "beta"), reader.readEntries(channel).map { it.word }.toList())
        }
    }

    @Test
    fun `解析多行头部 StyleSheet 并展开词条样式`() {
        val bytes = MdictFixture.createMdx(
            entries = listOf("word" to "`1`n."),
            styleSheet = "1\r\n<span class=\"pos\">\r\n</span>",
        )
        MdictFixture.withChannel(bytes) { channel ->
            val entry = reader.readEntries(channel).single()
            assertEquals("<span class=\"pos\">n.</span>", entry.rawHtml)
            assertEquals("n.", entry.partOfSpeech)
        }
    }

    @Test
    fun `拒绝加密词典`() {
        val bytes = MdictFixture.createMdx(listOf("word" to "释义"), encrypted = 2)
        MdictFixture.withChannel(bytes) { channel ->
            assertThrows(MdxParseException::class.java) { reader.readHeader(channel) }
        }
    }

    @Test
    fun `损坏块校验失败且不影响其他文件`() {
        val valid = MdictFixture.createMdx(listOf("word" to "释义"))
        val corrupted = valid.copyOf()
        corrupted[corrupted.lastIndex] = (corrupted.last().toInt() xor 0x7f).toByte()
        MdictFixture.withChannel(corrupted) { channel ->
            assertThrows(MdxParseException::class.java) { reader.readEntries(channel).toList() }
        }
        MdictFixture.withChannel(valid) { channel ->
            assertEquals("word", reader.readEntries(channel).single().word)
        }
    }

    @Test
    fun `仅索引读取的位置与长度和全文读取一致，按需读出的正文相同`() {
        val bytes = MdictFixture.createMdx(
            entries = listOf(
                "Apple" to "<div class=\"definition\">苹果</div>",
                "example" to "<div>Example</div><div class=\"definition\">示例</div>",
                "zebra" to "<div class=\"definition\">斑马</div>",
            ),
            recordChunkSize = 11,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val entries = reader.readEntries(channel).toList()
            val keys = reader.readKeyLocations(channel).toList()
            assertEquals(entries.size, keys.size)
            assertEquals(
                entries.map { Triple(it.word, it.articleOffset, it.articleLength) },
                keys.map { Triple(it.word, it.offset, it.length) },
            )
            // 每条正文都落在这本小词典的记录区范围内，且首尾相接无空洞。
            val structure = reader.readStructure(channel)
            assertEquals(structure.totalRecordsSize, keys.sumOf { it.length.toLong() })
            assertEquals(entries.map { it.rawHtml }, reader.readArticles(channel, structure, keys))
        }
    }

    @Test
    fun `释义只保留中文行，纯英文释义回退原样`() {
        assertEquals(listOf("n. 苹果"), DefinitionFilter.chineseOnly(listOf("a round fruit", "n. 苹果")))
        assertEquals(listOf("a round fruit"), DefinitionFilter.chineseOnly(listOf("a round fruit")))
        assertEquals(emptyList<String>(), DefinitionFilter.chineseOnly(emptyList()))
    }

    @Test
    fun `提取 sound 引用并按出现顺序去重`() {
        val html = "<a href=\"sound://apple_us.mp3\"></a>" +
            "<a href='sound://apple_us.mp3'></a><a href=\"sound://apple_uk.mp3\"></a>"
        assertEquals(listOf("apple_us.mp3", "apple_uk.mp3"), MdxArticleParser.soundRefs(html))
        assertEquals(emptyList<String>(), MdxArticleParser.soundRefs("<div>无音频</div>"))
    }

    @Test
    fun `卡片释义不包含例句中的中文翻译`() {
        val html = """
            <div class="oaldpex">
            <div class="def">a round fruit</div>
            <deft><chn>苹果</chn></deft>
            <ul class="examples">
              <li><span class="x">I eat an apple.</span><chn>我吃苹果。</chn></li>
            </ul>
            <div class="example">An apple a day. <chn>一天一苹果。</chn></div>
            </div>
        """.trimIndent()
        val entry = MdxArticleParser.parse("apple", html, articleOffset = 0L, articleLength = html.length)
        assertEquals(listOf("苹果"), entry.definitions)
        assertTrue(entry.definitions.none { it.contains("我吃苹果") })
        assertTrue(entry.examples.any { it.contains("我吃苹果") })
    }
}
