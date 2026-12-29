package worlwindow.app.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import worlwindow.app.data.local.entity.EntryContentFlags
import worlwindow.app.parser.mdx.MdxArticleParser

/** 词条内容检查口径测试（无释义判定 + 500 字符上限）。 */
class MdxEntryContentLoaderTest {

    private fun flags(article: String): Int = MdxEntryContentLoader.inspectFlags(article)

    private fun isNoDefinition(article: String): Boolean =
        flags(article) and EntryContentFlags.NO_DEFINITION != 0

    @Test
    fun `三条口径都判为无释义`() {
        assertTrue(isNoDefinition("@@@LINK=apple"))
        assertTrue(isNoDefinition("<div><span>Refer to</span></div>"))
        assertTrue(isNoDefinition("<div>only english text without any chinese</div>"))
    }

    @Test
    fun `含中文的普通词条不算无释义`() {
        assertFalse(isNoDefinition("<div>苹果：一种水果</div>"))
        assertFalse(isNoDefinition("<b>apple</b><span>苹果</span>"))
        // 即使含 Refer to 字样，只要有中文释义就保留。
        assertFalse(isNoDefinition("<div>Refer to 苹果：见 apple</div>"))
    }

    @Test
    fun `超过500字符的词条只标已检查不判无释义`() {
        val exact = "a".repeat(500)
        val tooLong = "a".repeat(501)
        assertEquals(EntryContentFlags.CHECKED or EntryContentFlags.NO_DEFINITION, flags(exact))
        assertEquals(EntryContentFlags.CHECKED, flags(tooLong))

        // 超长的 @@@LINK= 或 >Refer to< 同样按合格保留，保证预处理收敛。
        val longRedirect = "@@@LINK=apple " + "x".repeat(500)
        assertEquals(EntryContentFlags.CHECKED, flags(longRedirect))
    }

    @Test
    fun `中文判定基于正文纯文本`() {
        assertFalse(MdxArticleParser.isNoDefinitionArticle("<div class=\"chn\">中文</div>"))
        assertFalse(MdxArticleParser.isNoDefinitionArticle("<div class=\"eng\">apple</div><p>苹果</p>"))
        assertTrue(MdxArticleParser.isNoDefinitionArticle("<div class=\"eng\">apple</div>"))
    }
}
