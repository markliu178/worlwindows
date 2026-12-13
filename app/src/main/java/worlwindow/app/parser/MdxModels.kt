package worlwindow.app.parser

/** MDX 头部信息。 */
data class MdxHeader(
    val title: String,
    val description: String?,
    val entryCount: Int,
)

/**
 * 单条 MDX 词条。
 *
 * 需求 四.4：单词、英式/美式音标、翻译条目汇总、例句、原始 HTML/CSS。
 */
data class MdxEntry(
    val word: String,
    val phoneticUk: String? = null,
    val phoneticUs: String? = null,
    val definitions: List<String> = emptyList(),
    val examples: List<String> = emptyList(),
    val partOfSpeech: String? = null,
    val rawHtml: String = "",
    /** 原文定位信息，供详情页按需读取。 */
    val articleOffset: Long = 0,
    val articleLength: Int = 0,
)
