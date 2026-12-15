package worlwindow.app.parser.mdx

/**
 * 释义过滤：学习卡片只列出中文意思。
 *
 * 混在释义里的纯英文行（英英解释、英文例句被识别为释义等）被剔除；
 * 若整个词条没有任何含中文的行（纯英英词典），则原样保留，避免卡片空白。
 */
object DefinitionFilter {

    private val CJK = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")

    /** 该行是否含有中日韩统一表意文字（中文释义的最小判据）。 */
    fun containsChinese(line: String): Boolean = CJK.containsMatchIn(line)

    /** 只保留含中文的释义行；全部不含中文时返回原列表。 */
    fun chineseOnly(definitions: List<String>): List<String> {
        val chinese = definitions.filter(::containsChinese)
        return chinese.ifEmpty { definitions }
    }
}
