package worlwindow.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 智能筛选器规则测试（需求 五.5、十六.10）。 */
class SmartFilterEvaluatorTest {

    private val filter = SmartFilter(
        excludeArabicDigits = true,
        minLength = 3,
        maxLength = 8,
        familiarityMin = 0,
        familiarityMax = 13,
        excludedPrefixes = listOf("un", "re"),
    )

    @Test
    fun `通过全部筛选条件的单词保留`() {
        assertTrue(SmartFilterEvaluator.matches("apple", null, filter))
    }

    @Test
    fun `剔除包含阿拉伯数字的单词`() {
        assertFalse(SmartFilterEvaluator.matches("abc3", null, filter))
        assertTrue(SmartFilterEvaluator.matches("abc3", null, filter.copy(excludeArabicDigits = false)))
    }

    @Test
    fun `长度区间筛选`() {
        assertFalse(SmartFilterEvaluator.matches("at", null, filter)) // 2 < 3
        assertFalse(SmartFilterEvaluator.matches("beginning", null, filter)) // 9 > 8
        assertTrue(SmartFilterEvaluator.matches("begin", null, filter))
        // null 表示不限制
        val unlimited = filter.copy(minLength = null, maxLength = null)
        assertTrue(SmartFilterEvaluator.matches("at", null, unlimited))
        assertTrue(SmartFilterEvaluator.matches("beginning", null, unlimited))
    }

    @Test
    fun `熟悉度区间筛选且未学按 0 处理`() {
        // 未学（null）按初始 0 处理，默认区间内
        assertTrue(SmartFilterEvaluator.matches("apple", null, filter))
        assertTrue(SmartFilterEvaluator.matches("apple", 13, filter))
        assertFalse(SmartFilterEvaluator.matches("apple", 14, filter)) // 已掌握被剔除
        assertFalse(SmartFilterEvaluator.matches("apple", -3, filter)) // 不认识被剔除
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
    fun `纯英文筛选保留常见词内符号`() {
        val englishOnly = SmartFilter(
            familiarityMin = 0,
            familiarityMax = 13,
            pureEnglishOnly = true,
        )
        assertTrue(SmartFilterEvaluator.matches("apple", null, englishOnly))
        assertTrue(SmartFilterEvaluator.matches("ice cream", null, englishOnly))
        assertTrue(SmartFilterEvaluator.matches("well-known", null, englishOnly))
        assertTrue(SmartFilterEvaluator.matches("don't", null, englishOnly))
        assertFalse(SmartFilterEvaluator.matches("a@b", null, englishOnly))
        assertFalse(SmartFilterEvaluator.matches("苹果", null, englishOnly))
        assertFalse(SmartFilterEvaluator.matches("abc3", null, englishOnly))
        // 关闭时不限制
        assertTrue(SmartFilterEvaluator.matches("a@b", null, filter))
    }

    @Test
    fun `多项条件 AND 叠加缺一不可`() {
        val word = "abc12" // 含数字且长度 5
        val onlyLength = filter.copy(excludeArabicDigits = false, excludedPrefixes = emptyList())
        assertTrue(SmartFilterEvaluator.matches(word, null, onlyLength))
        // 打开数字剔除后，即使长度满足也被剔除
        assertFalse(SmartFilterEvaluator.matches(word, null, onlyLength.copy(excludeArabicDigits = true)))
    }
}
