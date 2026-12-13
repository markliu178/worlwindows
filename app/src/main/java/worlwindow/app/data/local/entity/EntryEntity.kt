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
 */
@Entity(
    tableName = "entries",
    indices = [
        Index("dictionaryId"),
        Index("wordFolded"),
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
    val partOfSpeech: String? = null,
    /** MDX 原始 HTML/CSS 片段。 */
    val rawHtml: String = "",
    /** MDX 记录定位信息，按需读取原文。 */
    val articleOffset: Long = 0,
    val articleLength: Int = 0,
)
