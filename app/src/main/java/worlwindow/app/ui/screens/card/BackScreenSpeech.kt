package worlwindow.app.ui.screens.card

/** 除圆括号外的大中小括号（含全角写法）：遇到即中断，括号内的内容不朗读。 */
private const val OPEN_BRACKETS = "[【{｛〔〖〘〚"
private const val CLOSE_BRACKETS = "]】}｝〕〗〙〛"

/**
 * 省略号（…、⋯）：不朗读、不留停顿，只作为中文串的延续。
 * “使……沮丧”朗读为“使沮丧”。
 */
private val ELLIPSIS_CODE_POINTS = setOf(0x2026, 0x22EF)

/**
 * 背屏中文朗读文本：第一个连续的、括号之外的中文串。
 *
 * 只保留中文表意字符：标点、字母、数字、空白等任何符号都会中断；
 * 两条例外：
 * - 省略号不断开中文串，也不会被朗读；
 * - 圆括号（）（含半角）及其内容整体跳过，但不断开中文串：
 *   “把（计划）定下”朗读为“把定下”。
 * 其它大中小括号保持原行为：遇到即中断，括号内内容跳过。没有中文时返回 null。
 */
internal fun firstChineseRun(text: String): String? {
    // 其它括号的嵌套深度；圆括号单独计数，用于“跳过但不打断”。
    var depth = 0
    var roundDepth = 0
    var started = false
    val result = StringBuilder()
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        val char = text[index]
        when {
            char == '(' || char == '（' -> roundDepth++
            char == ')' || char == '）' -> {
                if (roundDepth > 0) {
                    roundDepth--
                } else {
                    depth = (depth - 1).coerceAtLeast(0)
                    if (started) break
                }
            }
            // 圆括号内一律跳过（含嵌套与其它括号），但继续后续中文。
            roundDepth > 0 -> Unit
            char in OPEN_BRACKETS -> {
                depth++
                if (started) break
            }
            char in CLOSE_BRACKETS -> {
                depth = (depth - 1).coerceAtLeast(0)
                if (started) break
            }
            // 其它括号内一律跳过（含嵌套）。
            depth > 0 -> Unit
            Character.isIdeographic(codePoint) -> {
                started = true
                result.appendCodePoint(codePoint)
            }
            // 省略号只延续中文串，不写入朗读文本；串未开始时直接忽略。
            codePoint in ELLIPSIS_CODE_POINTS -> Unit
            started -> break
        }
        index += Character.charCount(codePoint)
    }
    return if (started) result.toString() else null
}
