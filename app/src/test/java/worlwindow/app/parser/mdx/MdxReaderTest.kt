package worlwindow.app.parser.mdx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import worlwindow.app.parser.MdxKeyLocation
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
    fun `保留 Encrypted 标记但数据可读的词典正常解析`() {
        // 很多转换词典仍保留来源的 Encrypted="2"，实际词块/记录块可读（MDict、词悦可正常使用）。
        val bytes = MdictFixture.createMdx(listOf("word" to "释义"), encrypted = 2)
        MdictFixture.withChannel(bytes) { channel ->
            val structure = reader.readStructure(channel)
            assertEquals(2, structure.encrypted)
            assertEquals("word", reader.readEntries(channel).single().word)
        }
    }

    @Test
    fun `Encrypted 含 0x02 时解密词块索引`() {
        val bytes = MdictFixture.createMdx(
            entries = listOf(
                "alpha" to "<div class=\"definition\">阿尔法</div>",
                "beta" to "<div class=\"definition\">贝塔</div>",
                "gamma" to "<div class=\"definition\">伽马</div>",
            ),
            entriesPerKeyBlock = 1,
            encrypted = 2,
            encryptKeyInfo = true,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val structure = reader.readStructure(channel)
            assertEquals(2, structure.encrypted)
            // 解密成功：不需要走词块顺序扫描兜底。
            assertTrue(!structure.keyIndexScanned)
            assertEquals(
                listOf("alpha", "beta", "gamma"),
                reader.readKeyLocations(channel).map { it.word }.toList(),
            )
        }
    }

    @Test
    fun `RIPEMD128 标准测试向量`() {
        assertEquals(
            "cdf26213a150dc3ecb610f18f6b38b46",
            Ripemd128.hash(ByteArray(0)).toHex(),
        )
        assertEquals(
            "c14a12199c66e4ba84636b0f69144c77",
            Ripemd128.hash("abc".toByteArray()).toHex(),
        )
        assertEquals(
            "3fa9b57f053c053fbe2735b2380db596",
            Ripemd128.hash("The quick brown fox jumps over the lazy dog".toByteArray()).toHex(),
        )
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test
    fun `词块索引损坏时按词块流边界扫描恢复`() {
        val bytes = MdictFixture.createMdx(
            entries = listOf(
                "alpha" to "<div class=\"definition\">阿尔法</div>",
                "beta" to "<div class=\"definition\">贝塔</div>",
                "gamma" to "<div class=\"definition\">伽马</div>",
            ),
            entriesPerKeyBlock = 1,
            corruptKeyInfo = true,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val structure = reader.readStructure(channel)
            assertTrue(structure.keyIndexScanned)
            assertEquals(
                listOf("alpha", "beta", "gamma"),
                reader.readKeyLocations(channel).map { it.word }.toList(),
            )
        }
    }

    @Test
    fun `LDOCE6 风格词条提取中文释义`() {
        val html = """
            <span class="entry"><span class="hwd">symbolism</span>
            <span class="pron"><span class="neutral">/</span>ˈsɪmbəlɪz<i>ə</i>m<span class="neutral">/</span></span>
            <span class="pos">noun</span> <span class="gram">[uncountable]</span>
            <span class="sense"><span class="def"><EN>the use of symbols to represent ideas or qualities</EN><TRAN>象征主义[手法]</TRAN></span>
            <deft></deft><l6></l6><span class="neutral">:</span>
            <span class="example"><EXAEN>religious symbolism</EXAEN><EXAMPLE>宗教象征主义</EXAMPLE></span>
            <exat></exat><l6></l6></span></span>
        """.trimIndent()
        val entry = MdxArticleParser.parse("symbolism", html, articleOffset = 0L, articleLength = html.length)
        assertTrue(entry.definitions.any { it.contains("象征主义") })
        assertTrue(entry.definitions.none { it.contains("宗教象征主义") })
        assertEquals("noun", entry.partOfSpeech)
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
    fun `按单词二分查找词条位置且正文长度与全文索引一致`() {
        val entries = listOf(
            "Apple" to "<div class=\"definition\">苹果</div>",
            "banana" to "<div class=\"definition\">香蕉</div>",
            "cherry" to "<div class=\"definition\">樱桃</div>",
            "zebra" to "<div class=\"definition\">斑马</div>",
        )
        val bytes = MdictFixture.createMdx(
            entries = entries,
            entriesPerKeyBlock = 1,
            recordChunkSize = 9,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val structure = reader.readStructure(channel)
            val keys = reader.readKeyLocations(channel).toList()
            entries.forEach { (word, html) ->
                // 大小写不敏感：用大写查询也能命中。
                val found = reader.findKeyLocations(channel, structure, word.uppercase())
                assertEquals(1, found.size)
                assertEquals(word, found.single().word)
                assertEquals(
                    html,
                    reader.readArticle(channel, structure, found.single().offset, found.single().length),
                )
            }
            assertEquals(emptyList<MdxKeyLocation>(), reader.findKeyLocations(channel, structure, "missing"))
            assertEquals(
                keys.map { Triple(it.word, it.offset, it.length) },
                entries.map { (word, _) ->
                    reader.findKeyLocations(channel, structure, word).single()
                        .let { Triple(it.word, it.offset, it.length) }
                },
            )
        }
    }

    @Test
    fun `释义只保留中文行，纯英文释义回退原样`() {
        assertEquals(listOf("苹果"), DefinitionFilter.chineseOnly(listOf("a round fruit", "n. 苹果")))
        assertEquals(listOf("a round fruit"), DefinitionFilter.chineseOnly(listOf("a round fruit")))
        assertEquals(emptyList<String>(), DefinitionFilter.chineseOnly(emptyList()))
        // 同一行里的词性、语法标签、口音标记与音标被清洗掉。
        assertEquals(
            listOf("缓慢流动"),
            DefinitionFilter.chineseOnly(
                listOf("verb [ I or T ] (FLOW SLOWLY)缓慢流动 uk us /'drɪb.l/"),
            ),
        )
        // 括号类全角符号归一化为英文符号，中文逗号/分号保留。
        assertEquals(
            listOf("(使)高兴，愉快；[口]好"),
            DefinitionFilter.chineseOnly(listOf("（使）高兴，愉快；【口】好")),
        )
    }

    @Test
    fun `提取 sound 引用并按出现顺序去重`() {
        val html = "<a href=\"sound://apple_us.mp3\"></a>" +
            "<a href='sound://apple_us.mp3'></a><a href=\"sound://apple_uk.mp3\"></a>"
        assertEquals(listOf("apple_us.mp3", "apple_uk.mp3"), MdxArticleParser.soundRefs(html))
        assertEquals(emptyList<String>(), MdxArticleParser.soundRefs("<div>无音频</div>"))
    }

    @Test
    fun `卡片释义与例句都不包含例句中文翻译`() {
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
        assertTrue(entry.examples.any { it.contains("I eat an apple") })
        assertTrue(entry.examples.none { it.contains("我吃苹果") })
    }
}
