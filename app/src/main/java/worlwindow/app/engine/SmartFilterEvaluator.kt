package worlwindow.app.engine

import java.util.Locale

/**
 * 智能筛选器（需求 五.5、十六.10）。
 *
 * 多项筛选 AND 叠加：
 * 1) 剔除包含阿拉伯数字的单词；
 * 2) 按单词长度筛选（null 表示不限制）；
 * 3) 按熟悉度区间筛选（默认 0–13，可自定义上下限）；
 * 4) 按前缀剔除（逗号分隔、大小写不敏感）；
 * 5) 只保留纯英文单词（可选）；
 * 6) 按后缀剔除（大小写不敏感）。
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
        if (filter.pureEnglishOnly && !isPureEnglishWord(word)) return false
        if (hasExcludedSuffix(word, filter.excludedSuffixes)) return false
        return true
    }

    /** 单词中是否包含阿拉伯数字。 */
    fun containsArabicDigit(word: String): Boolean = word.any { it in '0'..'9' }

    /**
     * 纯英文单词：只含英文字母，以及词内常见的空格、连字符、撇号
     * （如 ice cream、well-known、don't），且至少有一个字母。
     *
     * 数字、中文、@ = / 等符号都视为“非纯英文”。
     */
    fun isPureEnglishWord(word: String): Boolean {
        if (word.isEmpty()) return false
        var hasLetter = false
        for (char in word) {
            when {
                char in 'a'..'z' || char in 'A'..'Z' -> hasLetter = true
                char == ' ' || char == '-' || char == '\'' || char == '’' -> Unit
                else -> return false
            }
        }
        return hasLetter
    }

    /** 后缀剔除，大小写不敏感；空白后缀忽略。 */
    fun hasExcludedSuffix(word: String, suffixes: Set<String>): Boolean {
        if (suffixes.isEmpty()) return false
        val lower = word.lowercase(Locale.ROOT)
        return suffixes.any { suffix ->
            val trimmed = suffix.trim().lowercase(Locale.ROOT)
            trimmed.isNotEmpty() && lower.endsWith(trimmed)
        }
    }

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
