package worlwindow.app.parser.mdx

/**
 * 释义过滤：学习卡片只列出中文意思。
 *
 * 先清洗每行（去掉音标、纯英文标签、词性/口音标记），再剔除不含中文的行；
 * 若整个词条没有任何含中文的行（纯英英词典），则保留清洗后的原列表，避免卡片空白。
 */
object DefinitionFilter {

    private val CJK = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")

    /** 斜杠包裹且含 IPA 特征字符的音标片段（避免误删 A/B 这类普通斜杠文本）。 */
    private val PHONETIC = Regex("/[^/\\n]*[ˈˌːəɪʊɔæɑʌθðʃʒŋɜɒɚɝɐɵœøɨʉɘ][^/\\n]*/")

    /** 不含中文的方括号/圆括号标签：语法标记、大写义项提示等。 */
    private val LATIN_ONLY_BRACKET = Regex("\\[[^\\]\\u3400-\\u9FFF]*]|\\([^)\\u3400-\\u9FFF]*\\)")

    /** 独立的词性、语法、口音标记。 */
    private val LATIN_LABEL = Regex(
        "(?i)\\b(?:n|v|vt|vi|adj|adv|prep|pron|conj|num|art|int|abbr|aux|det|" +
            "verb|noun|adjective|adverb|uk|us|ame|bre|gb|rp|na)\\b\\.?",
    )

    private val SPACES = Regex("[\\t\\x0B\\f ]+")

    /** 只归一化括号类全角符号；中文逗号、分号、句号保留以保证可读性。 */
    private val PUNCTUATION_MAP = mapOf(
        '（' to '(', '）' to ')',
        '［' to '[', '］' to ']',
        '【' to '[', '】' to ']',
        '｛' to '{', '｝' to '}',
    )

    /** 该行是否含有中日韩统一表意文字（中文释义的最小判据）。 */
    fun containsChinese(line: String): Boolean = CJK.containsMatchIn(line)

    /**
     * 清洗一行释义：去掉音标、纯英文括号标签、词性/口音标记，
     * 合并空白并清理首尾多余标点。幂等，可重复调用。
     */
    fun clean(line: String): String {
        val normalized = buildString(line.length) {
            line.forEach { append(PUNCTUATION_MAP[it] ?: it) }
        }
        return normalized
            .replace(PHONETIC, " ")
            .replace(LATIN_ONLY_BRACKET, " ")
            .replace(LATIN_LABEL, " ")
            .replace(SPACES, " ")
            .trim()
            .trim('-', ',', ';', ':', '，', '；', '：', '/')
    }

    /** 清洗后只保留含中文的释义行；全部不含中文时返回清洗后的原列表。 */
    fun chineseOnly(definitions: List<String>): List<String> {
        val cleaned = definitions.map(::clean).filter { it.isNotEmpty() }
        val chinese = cleaned.filter(::containsChinese)
        return chinese.ifEmpty { cleaned }
    }
}
