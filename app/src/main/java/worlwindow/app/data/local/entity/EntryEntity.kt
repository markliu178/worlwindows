package worlwindow.app.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 词条。
 *
 * 需求 2.8 / 四.4：所属词典、单词、英式/美式音标、翻译条目、例句、原始 HTML、MDD 资源索引。
 * 翻译条目与例句以 JSON 数组存储，避免为第 1 层引入额外表。
 *
 * 导入只写入单词与记录位置（[articleOffset] / [articleLength]，[contentParsed] = false）；
 * 音标、释义、例句、词性与音频引用在该词首次被查到或学到时从 MDX 按需解析并写回。
 * 原文不再整库保存（[rawHtml] 仅旧版本导入的数据保留），详情页按记录位置回读 MDX。
 */
@Entity(
    tableName = "entries",
    indices = [
        // 查词热路径：精确/前缀都要同时按词典与折叠单词定位。
        // 复合索引覆盖 dictionaryId 单列查询，因此不再保留两个单列索引。
        Index("dictionaryId", "wordFolded"),
    ],
    foreignKeys = [
        ForeignKey(
            entity = DictionaryEntity::class,
            parentColumns = ["id"],
            childColumns = ["dictionaryId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class EntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dictionaryId: String,
    val word: String,
    /** 折叠后的单词文本，用于大小写不敏感检索。 */
    val wordFolded: String,
    val phoneticUk: String? = null,
    val phoneticUs: String? = null,
    /** JSON: List<String>。 */
    val definitionsJson: String = "[]",
    /** JSON: List<String>。 */
    val examplesJson: String = "[]",
    /** JSON: Map<String, List<String>>，例句文本 → 该例句的 sound:// 音频引用。 */
    val exampleAudioJson: String = "{}",
    val partOfSpeech: String? = null,
    /** MDX 原始 HTML/CSS 片段。 */
    val rawHtml: String = "",
    /** MDX 记录定位信息，按需读取原文。 */
    val articleOffset: Long = 0,
    val articleLength: Int = 0,
    /** JSON: List<String>，词条内 sound:// 音频引用（第 9 层发音优先命中）。 */
    val soundRefsJson: String = "[]",
    /**
     * JSON: Map<String, List<String>>，按单词归属的 sound:// 引用。
     *
     * 同一词条里可能同时有主词条与派生词（runon）的音频，平铺列表无法区分；
     * 跳转别名据此优先使用自己的音频，而不是目标词条主词的音频。
     */
    val soundRefsByWordJson: String = "{}",
    /**
     * JSON: Map<String, {uk, us}>，按单词归属的书写音标。
     *
     * 跳转词条的正文属于目标词，派生词（runon）的音标混在其中；
     * 卡片据此显示自己词头的音标，而不是目标主词的。
     */
    val phoneticsByWordJson: String = "{}",
    /** 正文是否已按需解析并写回；false 表示各释义字段为空、需回读 MDX。 */
    val contentParsed: Boolean = false,
    /**
     * 跳转目标词：MDict 重定向（正文形如 `@@@LINK=目标词`），或只有关联引用
     * （`Refer to X` / `参见 X` / `entry://X`）而没有独立释义的词条。
     * 非空表示查词/学习时应跟随到目标词条；null 表示普通词条。
     * 解析后的内存副本也用该字段携带最终目标词，供发音查询（不写回）。
     */
    val redirectTarget: String? = null,
    /**
     * 内容检查结论位图（[EntryContentFlags]）：0 = 未检查。
     *
     * 与 [contentParsed] 独立：检查只判断“是否纯跳转 / 是否含中文”等结论，
     * 不提取释义，因此不会让数据库保存整篇正文。
     */
    val contentFlags: Int = 0,
)

/** [EntryEntity.contentFlags] 的位定义。 */
object EntryContentFlags {
    /** 已检查过正文（结论有效）。 */
    const val CHECKED = 1

    /** 纯跳转：没有独立正文，只有 `@@@LINK=` 或“参见 X”一类引用。 */
    const val REDIRECT = 2

    /** 正文含中文（预留给“无中文”筛选）。 */
    const val HAS_CHINESE = 4
}
