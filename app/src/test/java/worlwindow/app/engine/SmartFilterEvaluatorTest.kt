package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 智能筛选器规则测试（需求 五.5、十六.10）。 */
class SmartFilterEvaluatorTest {

    private val filter = SmartFilter(
        maxSpaces = 2,
        maxHyphens = 1,
        maxApostrophes = 1,
        maxOtherChars = 0,
        maxDigits = 0,
        minLength = 3,
        maxLength = 8,
        excludedPrefixes = listOf("un", "re"),
    )

    @Test
    fun `通过全部筛选条件的单词保留`() {
        assertTrue(SmartFilterEvaluator.matches("apple", null, filter))
    }

    @Test
    fun `数字出现次数不超过上限`() {
        assertFalse(SmartFilterEvaluator.matches("abc3", null, filter))
        assertTrue(SmartFilterEvaluator.matches("abc3", null, filter.copy(maxDigits = 1)))
        assertFalse(SmartFilterEvaluator.matches("abc33", null, filter.copy(maxDigits = 1)))
        // 非 ASCII 数字同样计数。
        assertFalse(SmartFilterEvaluator.matches("abc３", null, filter))
    }

    @Test
    fun `空格出现次数不超过上限`() {
        assertTrue(SmartFilterEvaluator.matches("ice cream", null, filter))
        assertTrue(SmartFilterEvaluator.matches("a b c", null, filter))
        assertFalse(SmartFilterEvaluator.matches("a b c d", null, filter))
        assertTrue(SmartFilterEvaluator.matches("a b c d", null, filter.copy(maxSpaces = 3)))
    }

    @Test
    fun `连字符出现次数不超过上限`() {
        val wide = filter.copy(maxLength = 12)
        assertTrue(SmartFilterEvaluator.matches("well-known", null, wide))
        assertFalse(SmartFilterEvaluator.matches("a-b-c", null, wide))
        assertTrue(SmartFilterEvaluator.matches("a-b-c", null, wide.copy(maxHyphens = 2)))
    }

    @Test
    fun `单引号出现次数不超过上限`() {
        assertTrue(SmartFilterEvaluator.matches("don't", null, filter))
        assertFalse(SmartFilterEvaluator.matches("ab''cd", null, filter))
        // 弯引号与直引号同等对待。
        assertTrue(SmartFilterEvaluator.matches("don’t", null, filter))
        assertFalse(SmartFilterEvaluator.matches("don’t'x", null, filter))
    }

    @Test
    fun `其他字符出现次数不超过上限`() {
        assertFalse(SmartFilterEvaluator.matches("abc@def", null, filter))
        assertFalse(SmartFilterEvaluator.matches("苹果香蕉", null, filter))
        assertTrue(SmartFilterEvaluator.matches("abc@def", null, filter.copy(maxOtherChars = 1)))
        val stats = SmartFilterEvaluator.analyze("a@中1 b-c'")
        assertEquals(1, stats.spaces)
        assertEquals(1, stats.hyphens)
        assertEquals(1, stats.apostrophes)
        assertEquals(1, stats.digits)
        assertEquals(2, stats.others)
    }

    @Test
    fun `长度区间按有效长度计算`() {
        assertFalse(SmartFilterEvaluator.matches("at", null, filter)) // 2 < 3
        assertFalse(SmartFilterEvaluator.matches("beginning", null, filter)) // 9 > 8
        assertTrue(SmartFilterEvaluator.matches("begin", null, filter))
        // 空格、连字符、单引号不计入长度。
        assertEquals(4, SmartFilterEvaluator.effectiveLength("don't"))
        assertEquals(9, SmartFilterEvaluator.effectiveLength("well-known"))
        assertEquals(8, SmartFilterEvaluator.effectiveLength("ice cream"))
        val wide = filter.copy(minLength = 0, maxLength = 30)
        assertTrue(SmartFilterEvaluator.matches("at", null, wide))
        assertTrue(SmartFilterEvaluator.matches("beginning", null, wide))
    }

    @Test
    fun `熟悉度区间筛选且未学按 0 处理`() {
        // 未学（null）按初始 0 处理，默认区间内
        assertTrue(SmartFilterEvaluator.matches("apple", null, filter))
        assertTrue(SmartFilterEvaluator.matches("apple", 19, filter))
        assertFalse(SmartFilterEvaluator.matches("apple", 20, filter)) // 超出上限被剔除
        // 下限默认 -3：不排除“不认识”的词。
        assertTrue(SmartFilterEvaluator.matches("apple", -3, filter))
        assertFalse(SmartFilterEvaluator.matches("apple", -3, filter.copy(familiarityMin = 0)))
        // 熟悉度区间可自定义上下限（默认 0–13）
        val wide = filter.copy(familiarityMin = -3, familiarityMax = 100)
        assertTrue(SmartFilterEvaluator.matches("apple", -3, wide))
        assertTrue(SmartFilterEvaluator.matches("apple", 30, wide))
    }

    @Test
    fun `前缀剔除大小写不敏感`() {
        assertFalse(SmartFilterEvaluator.matches("under", null, filter))
        assertFalse(SmartFilterEvaluator.matches("review", null, filter))
        assertTrue(SmartFilterEvaluator.matches("apple", null, filter))
        // 传入的前缀也做大小写折叠
        assertFalse(
            SmartFilterEvaluator.matches(
                "university",
                null,
                filter.copy(excludedPrefixes = listOf("UN", "Re")),
            ),
        )
    }

    @Test
    fun `后缀剔除大小写不敏感`() {
        val withSuffixes = filter.copy(excludedSuffixes = setOf("ing", "ED"))
        assertFalse(SmartFilterEvaluator.matches("running", null, withSuffixes))
        assertFalse(SmartFilterEvaluator.matches("played", null, withSuffixes))
        assertTrue(SmartFilterEvaluator.matches("apple", null, withSuffixes))
        // 未配置后缀时不限制
        assertTrue(SmartFilterEvaluator.matches("running", null, filter))
    }

    @Test
    fun `多项条件 AND 叠加缺一不可`() {
        val word = "abc12" // 含数字且长度 5
        val onlyLength = filter.copy(maxDigits = 5, excludedPrefixes = emptyList())
        assertTrue(SmartFilterEvaluator.matches(word, null, onlyLength))
        // 收紧数字上限后，即使长度满足也被剔除
        assertFalse(SmartFilterEvaluator.matches(word, null, onlyLength.copy(maxDigits = 0)))
    }
}
