package worlwindow.app.data.repository

import worlwindow.app.data.local.dao.ProgressDao
import worlwindow.app.data.local.entity.GlobalWordProgressEntity

/**
 * 全局单词进度仓库。进度按单词文本全局共享，不以词典为主键（需求 四.8）。
 *
 * 第 1 层：基础读写。
 * 第 6 层：熟悉度更新、当日重现、复习计划、撤回全部经由学习引擎调用本仓库。
 */
class ProgressRepository(
    private val progressDao: ProgressDao,
) {
    suspend fun find(wordKey: String): GlobalWordProgressEntity? = progressDao.find(wordKey)

    suspend fun dueOn(epochDay: Long): List<GlobalWordProgressEntity> = progressDao.dueOn(epochDay)

    suspend fun upsert(progress: GlobalWordProgressEntity) = progressDao.upsert(progress)

    suspend fun countEverMarkedVeryFamiliar(): Long = progressDao.countEverMarkedVeryFamiliar()

    suspend fun getAll(): List<GlobalWordProgressEntity> = progressDao.getAll()
}
