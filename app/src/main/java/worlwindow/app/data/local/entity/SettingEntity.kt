package worlwindow.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 设置项，key-value 存储；第 2 层负责类型化读写与默认值。 */
@Entity(tableName = "settings")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)
