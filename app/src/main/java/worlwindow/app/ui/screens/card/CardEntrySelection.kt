package worlwindow.app.ui.screens.card

/**
 * 同一词头下的一条词条对学习卡片的价值信号。
 *
 * 真实词典（如 Cambridge）常把同一个词头拆成多条记录：语法长文、单词释义、
 * 纯跳转等。它们都折叠到同一个 wordKey，卡片必须自己判断用哪一条，
 * 不能只取数据库里的第一条。
 */
internal data class CardEntrySignals(
    /** 该词自己的 sound:// 引用数（soundRefsByWordJson）。 */
    val ownSoundRefs: Int = 0,
    /** 词条内全部 sound:// 引用数（soundRefsJson）。 */
    val soundRefs: Int = 0,
    /** 该词自己的书写音标是否存在（phoneticsByWordJson）。 */
    val ownPhonetic: Boolean = false,
    /** 词条级音标是否存在。 */
    val phonetic: Boolean = false,
    /** 释义条数。 */
    val definitions: Int = 0,
    /** 是否是跳转词条（上游通常已剔除，这里仍作为最低优先级）。 */
    val redirect: Boolean = false,
)

/**
 * 从同一词头的多条词条中选出最适合学习卡片的一条，返回下标。
 *
 * 优先级：本词自己的发音 > 任意发音 > 本词音标 > 任意音标 > 释义 > 原顺序。
 * 分数相同时保留靠前的一条（[selectCardEntryIndex] 只在严格更大时替换）。
 */
internal fun selectCardEntryIndex(signals: List<CardEntrySignals>): Int {
    if (signals.isEmpty()) return -1
    var bestIndex = 0
    var bestScore = Int.MIN_VALUE
    signals.forEachIndexed { index, signal ->
        val score = scoreOf(signal)
        if (score > bestScore) {
            bestScore = score
            bestIndex = index
        }
    }
    return bestIndex
}

private fun scoreOf(signal: CardEntrySignals): Int {
    var score = 0
    if (signal.redirect) score -= 100
    if (signal.ownSoundRefs > 0) score += 16
    if (signal.soundRefs > 0) score += 8
    if (signal.ownPhonetic) score += 4
    if (signal.phonetic) score += 2
    if (signal.definitions > 0) score += 1
    return score
}
