package worlwindow.app.ui.screens.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 背屏中文朗读文本提取。 */
class BackScreenSpeechTest {

    @Test
    fun `取第一个连续中文串，符号中断`() {
        assertEquals("苹果", firstChineseRun("n. 苹果；家伙"))
        assertEquals("苹果", firstChineseRun("苹果，香蕉"))
        assertEquals("香蕉", firstChineseRun("abc 香蕉"))
        assertEquals("苹果", firstChineseRun("①苹果"))
    }

    @Test
    fun `省略号不断开中文串，也不朗读`() {
        assertEquals("使沮丧", firstChineseRun("使……沮丧"))
        assertEquals("使沮丧", firstChineseRun("使…沮丧"))
        assertEquals("苹果香蕉", firstChineseRun("苹果……香蕉"))
        assertEquals("苹果", firstChineseRun("苹果……"))
        assertEquals("苹果", firstChineseRun("……苹果"))
        assertEquals("苹果", firstChineseRun("…、苹果"))
    }

    @Test
    fun `圆括号不打断中文串，其它括号仍然打断`() {
        // 圆括号及其内容跳过，但中文串继续。
        assertEquals("香蕉", firstChineseRun("（苹果）香蕉"))
        assertEquals("苹果香蕉", firstChineseRun("苹果（水果）香蕉"))
        assertEquals("把定下", firstChineseRun("把（计划）定下"))
        assertEquals("苹果香蕉", firstChineseRun("苹果(水果)香蕉"))
        assertEquals("苹果香蕉", firstChineseRun("苹果（a（b）c）香蕉"))
        // 其它括号保持原行为：遇到即中断。
        assertEquals("苹果", firstChineseRun("苹果[注]香蕉"))
        assertEquals("梨子", firstChineseRun("[注：见 apple] 梨子"))
        assertEquals("桃子", firstChineseRun("（a（b）c）桃子"))
    }

    @Test
    fun `没有中文时返回 null`() {
        assertNull(firstChineseRun("apple"))
        assertNull(firstChineseRun("( apple )"))
        assertNull(firstChineseRun(""))
    }
}
