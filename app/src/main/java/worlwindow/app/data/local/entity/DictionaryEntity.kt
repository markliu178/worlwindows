package worlwindow.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 词典。
 *
 * 需求 2.8：词典标识、名称、文件路径或 URI、排序优先级、解析状态。
 */
@Entity(tableName = "dictionaries")
data class DictionaryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val mdxUri: String,
    /** MDD URI 列表，换行分隔；多个 MDD 按顺序合并。 */
    val mddUris: String = "",
    val priority: Int = 0,
    /** ParseStatus 名称：PENDING / PARSING / READY / FAILED。 */
    val parseStatus: String = "PENDING",
    val entryCount: Long = 0,
    val addedAt: Long = 0,
    val updatedAt: Long = 0,
)
