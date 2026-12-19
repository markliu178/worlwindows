package worlwindow.app.data.local.entity

import androidx.room.ColumnInfo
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
    /** 显示名称：用户可重命名，学习/查词/详情页统一使用。 */
    val name: String,
    /**
     * 导入时的 MDX 原始基名（不可被用户修改）。
     * 重新扫描文件夹、覆盖导入时用它识别“同一本词典”，避免改名后被当成新词典重复导入。
     */
    @ColumnInfo(defaultValue = "")
    val sourceName: String = "",
    val mdxUri: String,
    /** MDD URI 列表，换行分隔；多个 MDD 按顺序合并。 */
    val mddUris: String = "",
    /**
     * 词典所在文件夹的 SAF 树 URI（文件夹导入时记录）。
     * 详情页会优先从该文件夹读取 MDX 引用的 CSS/JS/图片/字体等散文件，
     * 找不到时再回退到 MDD 内资源。
     */
    val resourceFolderUri: String = "",
    val priority: Int = 0,
    /** ParseStatus 名称：PENDING / PARSING / READY / FAILED。 */
    val parseStatus: String = "PENDING",
    val entryCount: Long = 0,
    val addedAt: Long = 0,
    val updatedAt: Long = 0,
)
