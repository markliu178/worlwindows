package worlwindow.app.domain.search

import kotlin.math.abs

/**
 * 编辑距离模糊匹配阈值（需求 三.4）。
 *
 * 单词长度 ≥15 时最多允许 1；8–14 时最多允许 2；小于 8 不做编辑距离模糊。
 */
object EditDistance {

    fun allowedDistanceByLength(length: Int): Int = when {
        length >= 15 -> 1
        length in 8..14 -> 2
        else -> 0
    }

    /**
     * 有上限的 Levenshtein 距离。
     *
     * 超过 [maxDistance] 或长度差已不可能满足时返回 null；
     * 逐行动态规划并在整行最小值超过上限时提前结束，避免大词典全量比较。
     */
    fun distanceWithin(first: CharSequence, second: CharSequence, maxDistance: Int): Int? {
        if (maxDistance < 0) return null
        if (first == second) return 0
        if (abs(first.length - second.length) > maxDistance) return null

        val longer = if (first.length >= second.length) first else second
        val shorter = if (first.length >= second.length) second else first

        var previous = IntArray(shorter.length + 1) { it }
        var current = IntArray(shorter.length + 1)
        for (row in 1..longer.length) {
            current[0] = row
            var rowMinimum = current[0]
            for (column in 1..shorter.length) {
                val substitution = previous[column - 1] +
                    if (longer[row - 1] == shorter[column - 1]) 0 else 1
                val deletion = previous[column] + 1
                val insertion = current[column - 1] + 1
                val value = minOf(substitution, deletion, insertion)
                current[column] = value
                if (value < rowMinimum) rowMinimum = value
            }
            if (rowMinimum > maxDistance) return null
            val swap = previous
            previous = current
            current = swap
        }
        return previous[shorter.length].takeIf { it <= maxDistance }
    }
}
