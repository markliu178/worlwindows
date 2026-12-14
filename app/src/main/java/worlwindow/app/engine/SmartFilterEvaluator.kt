package worlwindow.app.engine

import java.util.Locale

/**
 * 智能筛选器（需求 五.5、十六.10）。
 *
 * 多项筛选 AND 叠加：
 * 1) 剔除包含阿拉伯数字的单词；
 * 2) 按单词长度筛选（null 表示不限制）；
 * 3) 按熟悉度区间筛选（默认 0–13，可自定义上下限）；
 * 4) 按前缀剔除（逗号分隔、大小写不敏感）。
 */
object SmartFilterEvaluator {

    /**
     * 判断单词是否通过筛选。
     *
     * @param word 归一化 wordKey（小写、去首尾空白）
     * @param familiarity 当前全局熟悉度；null 表示从未学习（按初始值 0 处理）
     */
    fun matches(word: String, familiarity: Int?, filter: SmartFilter): Boolean {
        if (filter.excludeArabicDigits && containsArabicDigit(word)) return false
        val length = word.length
        filter.minLength?.let { if (length < it) return false }
        filter.maxLength?.let { if (length > it) return false }
        val value = familiarity ?: 0
        if (value < filter.familiarityMin || value > filter.familiarityMax) return false
        if (hasExcludedPrefix(word, filter.excludedPrefixes)) return false
        return true
    }

    /** 单词中是否包含阿拉伯数字。 */
    fun containsArabicDigit(word: String): Boolean = word.any { it in '0'..'9' }

    /** 前缀剔除，大小写不敏感（需求 五.5）。 */
    fun hasExcludedPrefix(word: String, prefixes: List<String>): Boolean {
        for (prefix in prefixes) {
            val trimmed = prefix.trim()
            if (trimmed.isEmpty()) continue
            if (word.startsWith(trimmed.lowercase(Locale.ROOT))) return true
        }
        return false
    }
}
