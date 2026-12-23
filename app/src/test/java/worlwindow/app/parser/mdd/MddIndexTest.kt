package worlwindow.app.parser.mdd

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.fixture.MdictFixture
import worlwindow.app.parser.mdx.MdxReader
import java.io.ByteArrayInputStream
import java.io.InputStream

class MddIndexTest {

    @Test
    fun `文件名索引可按需读取跨记录块的二进制资源`() {
        val image = ByteArray(37) { it.toByte() }
        val audio = byteArrayOf(9, 8, 7, 6)
        val bytes = MdictFixture.createMdd(
            resources = listOf("\\images\\a.png" to image, "\\audio\\b.mp3" to audio),
            entriesPerKeyBlock = 1,
            recordChunkSize = 6,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val index = MddIndex.read(channel)
            // listFiles 返回规范化后的名字（与查找键共用同一批字符串，节省内存）。
            assertEquals(listOf("images\\a.png", "audio\\b.mp3"), index.listFiles())
            index.open(channel, "/IMAGES/A.PNG")!!.use { assertArrayEquals(image, it.readBytes()) }
            index.open(channel, "audio/b.mp3")!!.use { assertArrayEquals(audio, it.readBytes()) }
            assertNull(index.open(channel, "missing.png"))
        }
    }

    @Test
    fun `按词块二分查找单个资源与全量索引结果一致`() {
        // 每个词块 2 条：验证跨块边界（目标恰为块内最后一条）时长度仍取到下一个块的偏移。
        val resources = (1..7).map { index ->
            "\\dir\\file$index.bin" to ByteArray(index * 3) { (it + index).toByte() }
        }
        val bytes = MdictFixture.createMdd(
            resources = resources,
            entriesPerKeyBlock = 2,
            recordChunkSize = 5,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val index = MddIndex.read(channel)
            val structure = index.structure
            val reader = MdxReader()
            resources.forEach { (name, expected) ->
                val lookup = MddIndex.findResource(channel, reader, structure, name)
                assertTrue("未找到 $name: $lookup", lookup is ResourceLookup.Found)
                val location = (lookup as ResourceLookup.Found).location
                assertEquals(index.find(name), location)
                reader.openRecord(channel, structure, location.offset, location.length).use {
                    assertArrayEquals(expected, it.readBytes())
                }
            }
            // 确定不存在：调用方不再为未命中建立全量索引。
            assertEquals(
                ResourceLookup.Missing,
                MddIndex.findResource(channel, reader, structure, "\\dir\\missing.bin"),
            )
            assertEquals(
                ResourceLookup.Missing,
                MddIndex.findResource(channel, reader, structure, "\\aaa\\before-first.bin"),
            )
        }
    }

    @Test
    fun `全量索引可按目录或分隔符差异近似查找图片`() {
        val resources = listOf(
            "\\img\\spkr.png" to ByteArray(3) { it.toByte() },
            "\\fonts\\Optima_LT.ttf" to ByteArray(2),
            "\\CECSD.css" to ByteArray(1),
            "\\a\\dup.png" to ByteArray(1),
            "\\b\\dup.png" to ByteArray(1),
        )
        val bytes = MdictFixture.createMdd(resources = resources)
        MdictFixture.withChannel(bytes) { channel ->
            val index = MddIndex.read(channel)
            // 请求少了目录、大小写/分隔符不同、或带版本号后缀，都能唯一命中。
            assertEquals(index.find("\\img\\spkr.png"), index.findApproximate("spkr.png"))
            assertEquals(index.find("\\img\\spkr.png"), index.findApproximate("/IMG/SPKR.PNG"))
            assertEquals(
                index.find("\\fonts\\Optima_LT.ttf"),
                index.findApproximate("fonts/Optima LT.ttf"),
            )
            assertEquals(index.find("\\CECSD.css"), index.findApproximate("CECSD_01.03.12.css"))
            // 同名文件存在于多个目录：有歧义时绝不乱选。
            assertNull(index.findApproximate("dup.png"))
        }
    }

    @Test
    fun `批量查找多个资源名与单名查找结果一致且每个词块只读一次`() {
        val resources = (1..8).map { index -> "\\dir\\file$index.bin" to ByteArray(index) }
        val bytes = MdictFixture.createMdd(
            resources = resources,
            entriesPerKeyBlock = 4,
            recordChunkSize = 5,
        )
        MdictFixture.withChannel(bytes) { channel ->
            val structure = MddIndex.read(channel).structure
            val reader = MdxReader()
            val readsByBlock = HashMap<Long, Int>()
            val names = resources.map { it.first } + "\\dir\\missing.bin"
            val results = MddIndex.findResources(channel, reader, structure, names) { block ->
                readsByBlock[block.compressedOffset] =
                    (readsByBlock[block.compressedOffset] ?: 0) + 1
                reader.readKeyBlock(channel, block)
            }
            // 顺序与输入一致。
            assertEquals(names, results.keys.toList())
            resources.forEach { (name, _) ->
                assertTrue("未找到 $name: ${results[name]}", results[name] is ResourceLookup.Found)
                // 与单名版本结果完全相同（同一段实现，批量只做去重）。
                assertEquals(MddIndex.findResource(channel, reader, structure, name), results[name])
            }
            assertEquals(ResourceLookup.Missing, results["\\dir\\missing.bin"])
            // 每个词块最多读取一次：批量查找不会为每个候选重复解压同一块。
            assertTrue(readsByBlock.values.all { it == 1 })
        }
    }

    @Test
    fun `同名 base 与数字分卷按顺序配对`() {
        val candidates = listOf("demo.2.mdd", "other.mdd", "demo.1.mdd", "demo.mdd", "demo.txt")
        assertEquals(
            listOf("demo.mdd", "demo.1.mdd", "demo.2.mdd"),
            MddPairing.pair("Demo.MDX", candidates) { it },
        )
        assertEquals("demo", MddPairing.mdxBaseName("demo.mdx"))
        assertNull(MddPairing.mdxBaseName("demo.txt"))
    }

    @Test
    fun `多 MDD 合并后所有分卷资源均可命中`() = runBlocking {
        val first = FakeProvider(mapOf("a.png" to byteArrayOf(1)))
        val second = FakeProvider(mapOf("b.png" to byteArrayOf(2)))
        val provider = CompositeMddResourceProvider(listOf(first, second))

        assertEquals(listOf("a.png", "b.png"), provider.listFiles())
        provider.open("a.png")!!.use { assertArrayEquals(byteArrayOf(1), it.readBytes()) }
        provider.open("b.png")!!.use { assertArrayEquals(byteArrayOf(2), it.readBytes()) }
        assertNull(provider.open("none.png"))
        assertTrue(first.opened && second.opened)
    }

    private class FakeProvider(
        private val resources: Map<String, ByteArray>,
    ) : MddResourceProvider {
        var opened = false

        override suspend fun listFiles(): List<String> = resources.keys.toList()

        override suspend fun open(name: String): InputStream? {
            opened = true
            return resources[name]?.let(::ByteArrayInputStream)
        }
    }
}
