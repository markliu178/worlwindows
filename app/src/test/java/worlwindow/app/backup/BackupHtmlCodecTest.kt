package worlwindow.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 验收 十六.19：备份为 HTML 内嵌 JSON；导出→导入往返一致；容忍未知字段与损坏输入。 */
class BackupHtmlCodecTest {

    private val data = BackupData(
        exportedAt = 1_700_000_000_000L,
        words = listOf(
            BackupWordProgress("apple", "Apple", 3, 105, 1, "KNOWN", 100, true, 9),
            BackupWordProgress("book", "Book", -3, 101, 3, "UNKNOWN", 100, false, 10),
        ),
        sessions = listOf(
            BackupDailySession(
                dateEpochDay = 100, newTarget = 2, completedCount = 1, extraCount = 0,
                goalWords = listOf("apple", "book"), plannedTotal = 2,
                operations = listOf(BackupOperation("apple", "KNOWN", 100, 5, false, "GOAL")),
            ),
        ),
    )

    @Test
    fun `导出为 HTML 且包含固定标记数据块`() {
        val html = BackupHtmlCodec.encode(data)
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("id=\"${BackupHtmlCodec.DATA_ELEMENT_ID}\""))
        assertTrue(html.contains("application/json"))
    }

    @Test
    fun `导出导入往返数据一致`() {
        val decoded = BackupHtmlCodec.decode(BackupHtmlCodec.encode(data))
        assertEquals(data, decoded)
    }

    @Test
    fun `单词大小写按全局规则归一化`() {
        val html = BackupHtmlCodec.encode(
            data.copy(words = listOf(data.words.first().copy(wordKey = "Apple"))),
        )
        assertEquals("apple", BackupHtmlCodec.decode(html).words.first().wordKey)
    }

    @Test
    fun `容忍未知字段与缺失字段`() {
        val html = """
            <html><body>
            <script type="application/json" id="worlwindow-backup-data">
            {"formatVersion":1,"exportedAt":1,"futureField":{"x":1},
             "words":[{"wordKey":"cat","familiarity":4,"unknownSub":"keep"}],
             "sessions":[]}
            </script></body></html>
        """.trimIndent()
        val decoded = BackupHtmlCodec.decode(html)
        assertEquals(1, decoded.words.size)
        assertEquals(4, decoded.words.first().familiarity)
        assertEquals("cat", decoded.words.first().displayWord.ifBlank { "cat" })
    }

    @Test
    fun `单词内容含脚本结束标签不破坏数据块`() {
        val html = BackupHtmlCodec.encode(
            data.copy(words = listOf(BackupWordProgress("a</script>", "a</script>"))),
        )
        assertEquals("a</script>", BackupHtmlCodec.decode(html).words.first().wordKey)
    }

    @Test
    fun `无数据块或损坏 JSON 报格式错误`() {
        try {
            BackupHtmlCodec.decode("<html><body>没有数据</body></html>")
            fail("应抛出 BackupFormatException")
        } catch (expected: BackupFormatException) {
            // 预期
        }
        try {
            BackupHtmlCodec.decode(
                "<script type=\"application/json\" id=\"worlwindow-backup-data\">{broken</script>",
            )
            fail("应抛出 BackupFormatException")
        } catch (expected: BackupFormatException) {
            // 预期
        }
    }
}
