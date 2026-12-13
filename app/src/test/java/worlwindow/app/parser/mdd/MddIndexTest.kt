package worlwindow.app.parser.mdd

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.fixture.MdictFixture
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
            assertEquals(listOf("\\images\\a.png", "\\audio\\b.mp3"), index.listFiles())
            index.open(channel, "/IMAGES/A.PNG")!!.use { assertArrayEquals(image, it.readBytes()) }
            index.open(channel, "audio/b.mp3")!!.use { assertArrayEquals(audio, it.readBytes()) }
            assertNull(index.open(channel, "missing.png"))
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
