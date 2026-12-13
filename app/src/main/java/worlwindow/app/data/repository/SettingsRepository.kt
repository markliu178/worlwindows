package worlwindow.app.data.repository

import kotlinx.coroutines.flow.Flow
import worlwindow.app.data.local.dao.SettingDao
import worlwindow.app.data.local.entity.SettingEntity

/**
 * 设置仓库。
 *
 * 第 1 层：key-value 基础读写。
 * 第 2 层：类型化设置（学习/快速学习/发音/手势/外观/背屏）、默认值、迁移。
 */
class SettingsRepository(
    private val settingDao: SettingDao,
) {
    suspend fun get(key: String): String? = settingDao.get(key)

    suspend fun put(key: String, value: String) =
        settingDao.put(SettingEntity(key = key, value = value))

    fun observeAll(): Flow<List<SettingEntity>> = settingDao.observeAll()
}
