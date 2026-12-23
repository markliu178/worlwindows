package worlwindow.app.engine

import java.util.Locale

/**
 * 智能筛选器（需求 五.5）。
 *
 * 逐字符分类后按上限判定，全部条件 AND 叠加：
 * 1) 空格、连字符、单引号、其它字符、数字的出现次数；
 * 2) 有效长度（不含空格、连字符、单引号）区间；
 * 3) 屏蔽开头 / 结尾；
 * 4) 熟悉度区间（最后判定）。
 *
 * “字母”只认 ASCII 英文字母：中文、é、@、= 等都算“其它字符”。
 */
object SmartFilterEvaluator {

    /** 一个单词的字符分类结果。 */
    data class WordStats(
        val spaces: Int,
        val hyphens: Int,
        val apostrophes: Int,
        val digits: Int,
        val others: Int,
        /** 有效长度：字母 + 数字 + 其它字符（不含空格、连字符、单引号）。 */
        val effectiveLength: Int,
    )

    /**
     * 判断单词是否通过筛选。
     *
     * @param word 归一化 wordKey（小写、去首尾空白）
     * @param familiarity 当前全局熟悉度；null 表示从未学习（按初始值 0 处理）
     */
    fun matches(word: String, familiarity: Int?, filter: SmartFilter): Boolean {
        if (!matchesStructure(word, filter)) return false
        // 熟悉度区间最后判定。
        val value = familiarity ?: 0
        return value in filter.familiarityMin..filter.familiarityMax
    }

    /**
     * 只看结构条件（字符数、长度、开头/结尾），不看熟悉度。
     *
     * 筛选器更新后清理进度只用它：熟悉度会随学习变化，
     * 不能因为熟悉度落在区间外就删除学习进度。
     */
    fun matchesStructure(word: String, filter: SmartFilter): Boolean {
        val stats = analyze(word)
        if (stats.spaces > filter.maxSpaces) return false
        if (stats.hyphens > filter.maxHyphens) return false
        if (stats.apostrophes > filter.maxApostrophes) return false
        if (stats.others > filter.maxOtherChars) return false
        if (stats.digits > filter.maxDigits) return false
        if (stats.effectiveLength < filter.minLength ||
            stats.effectiveLength > filter.maxLength
        ) {
            return false
        }
        if (hasExcludedPrefix(word, filter.excludedPrefixes)) return false
        if (hasExcludedSuffix(word, filter.excludedSuffixes)) return false
        return true
    }

    /** 逐字符统计：字母只认 ASCII，数字按 Unicode 数字，单引号含弯引号 ’。 */
    fun analyze(word: String): WordStats {
        var spaces = 0
        var hyphens = 0
        var apostrophes = 0
        var digits = 0
        var others = 0
        var effectiveLength = 0
        for (char in word) {
            when {
                char == ' ' -> spaces++
                char == '-' -> hyphens++
                char == '\'' || char == '’' -> apostrophes++
                char.isDigit() -> {
                    digits++
                    effectiveLength++
                }
                char in 'a'..'z' || char in 'A'..'Z' -> effectiveLength++
                else -> {
                    others++
                    effectiveLength++
                }
            }
        }
        return WordStats(spaces, hyphens, apostrophes, digits, others, effectiveLength)
    }

    /** 有效长度（不含空格、连字符、单引号）。 */
    fun effectiveLength(word: String): Int = analyze(word).effectiveLength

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
        if (prefixes.isEmpty()) return false
        val lower = word.lowercase(Locale.ROOT)
        for (prefix in prefixes) {
            val trimmed = prefix.trim().lowercase(Locale.ROOT)
            if (trimmed.isNotEmpty() && lower.startsWith(trimmed)) return true
        }
        return false
    }
}
