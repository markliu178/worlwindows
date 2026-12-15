package worlwindow.app.parser

/** MDX 头部信息。 */
data class MdxHeader(
    val title: String,
    val description: String?,
    val entryCount: Int,
)

/**
 * 词条索引项：单词在 MDX 中的记录位置（不含正文）。
 *
 * 导入只读取这些索引（与欧路 / MDict 等阅读器的做法一致，不做全量转换）；
 * 正文在查词、学习到该词时再按 [offset] + [length] 从 MDX 按需读取并解析。
 * 同一正文可被多个单词（同偏移）共享，此时它们的 [length] 相同。
 */
data class MdxKeyLocation(
    val word: String,
    val offset: Long,
    val length: Int,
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
