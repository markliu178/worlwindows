package worlwindow.app.ui.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryArticleTest {

    @Test
    fun `mdx 是否直接位于资源文件夹根层`() {
        val folder = "content://provider/tree/primary%3A%E8%AF%8D%E5%85%B8"
        // 根层：共享父目录，脚本兜底必须限制在根层。
        assertTrue(
            isMdxAtResourceFolderRoot(
                "content://provider/document/primary%3A%E8%AF%8D%E5%85%B8%2F%E4%BC%98%E8%AF%8D%E8%AF%8D%E6%A0%B9.mdx",
                folder,
            ),
        )
        // 子目录：MDX 与自己的脚本在同一目录下，可以兜底子目录脚本。
        assertFalse(
            isMdxAtResourceFolderRoot(
                "content://provider/document/primary%3A%E8%AF%8D%E5%85%B8%2F%E7%89%9B%E6%B4%A5%E4%B8%AD%E9%98%B6%2F%E7%89%9B%E6%B4%A5%E4%B8%AD%E9%98%B6.mdx",
                folder,
            ),
        )
        assertFalse(isMdxAtResourceFolderRoot("content://provider/document/x.mdx", ""))
    }

    @Test
    fun `共享父目录时只注入根层脚本`() {
        val folderFiles = listOf(
            "jquery.js",
            "OALDPEX/oaldpex.js",
            "Cambridge Dictionary/Cambridge Dictionary.js",
        )
        // 无名字匹配、且不允许子目录兜底：只保留根层依赖，不注入别的词典脚本。
        assertEquals(
            listOf("jquery.js"),
            selectDictionaryScriptsToInject(
                folderFiles = folderFiles,
                dictionaryName = "优词词根",
                html = "<html></html>",
                allowNestedScriptFallback = false,
            ),
        )
        // 非共享目录仍保留原来的兜底行为。
        assertEquals(
            folderFiles,
            selectDictionaryScriptsToInject(
                folderFiles = folderFiles,
                dictionaryName = "优词词根",
                html = "<html></html>",
                allowNestedScriptFallback = true,
            ),
        )
    }

    @Test
    fun `只取 mdx 目录根层唯一的 css`() {
        // 子目录里的 CSS 不参与：共享父目录时不会误拿别的词典文件。
        assertEquals(
            "Cambridge English-Chinese (Simplified) Dictionary.css",
            uniqueRootStylesheet(
                listOf(
                    "Cambridge English-Chinese (Simplified) Dictionary.css",
                    "Cambridge English-Chinese (Simplified) Dictionary.js",
                    "sub/other.css",
                ),
            ),
        )
        // 根层有多个 CSS：不猜。
        assertNull(uniqueRootStylesheet(listOf("a.css", "b.css")))
        // 只有子目录 CSS：不取。
        assertNull(uniqueRootStylesheet(listOf("sub/a.css")))
        // 大小写不同视为同一个文件。
        assertEquals("A.CSS", uniqueRootStylesheet(listOf("A.CSS", "a.css")))
        // 没有 CSS。
        assertNull(uniqueRootStylesheet(listOf("a.js", "b.png")))
    }
}
