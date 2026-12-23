package worlwindow.app.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.IOException

/** 当前学习词典的筛选统计（只存数值；名称展示时按词典 id 取最新名字）。 */
data class CachedDictionaryStats(
    val dictionaryId: String,
    val remaining: Int,
    val total: Int,
    val everVeryFamiliar: Int,
    /** 有学习进度的不同单词数。 */
    val learned: Int = 0,
    /** 已掌握的不同单词数。 */
    val mastered: Int = 0,
    /** 通过筛选且从未学过的不同单词数。 */
    val filteredUnlearned: Int = 0,
)

/** 一次筛选统计的结果与它对应的设置签名（只针对当前学习词典）。 */
data class FilterStatsSnapshot(
    val signature: String,
    val stat: CachedDictionaryStats,
)

private val Context.filterStatsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "filter_stats_cache")

/**
 * 智能筛选统计缓存。
 *
 * 统计只需对当前学习词典的全部单词 + 学习进度做一次过滤，大词典时也不便宜。
 * 这里按“筛选设置 + 当前词典 + 进度/内容检查版本”的签名持久化结果：进入学习 Tab
 * 直接读缓存，只有改了筛选条目、切换词典或导入/删除词典才重新计算。
 * 学习后数字可能过期，可在学习页手动“重新统计”。
 */
class FilterStatsCache(context: Context) {

    private val dataStore = context.applicationContext.filterStatsDataStore

    suspend fun read(): FilterStatsSnapshot? {
        val preferences = dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()
        val signature = preferences[KEY_SIGNATURE] ?: return null
        val json = preferences[KEY_STATS] ?: return null
        return runCatching {
            FilterStatsSnapshot(signature, decode(json))
        }.getOrNull()
    }

    suspend fun save(signature: String, stat: CachedDictionaryStats) {
        dataStore.edit { preferences ->
            preferences[KEY_SIGNATURE] = signature
            preferences[KEY_STATS] = encode(stat)
        }
    }

    suspend fun clear() {
        dataStore.edit { preferences -> preferences.clear() }
    }

    private fun encode(stat: CachedDictionaryStats): String = JSONObject().apply {
        put("id", stat.dictionaryId)
        put("remaining", stat.remaining)
        put("total", stat.total)
        put("x", stat.everVeryFamiliar)
        put("learned", stat.learned)
        put("mastered", stat.mastered)
        put("filteredUnlearned", stat.filteredUnlearned)
    }.toString()

    private fun decode(json: String): CachedDictionaryStats {
        val item = JSONObject(json)
        return CachedDictionaryStats(
            dictionaryId = item.optString("id"),
            remaining = item.optInt("remaining"),
            total = item.optInt("total"),
            everVeryFamiliar = item.optInt("x"),
            learned = item.optInt("learned"),
            mastered = item.optInt("mastered"),
            filteredUnlearned = item.optInt("filteredUnlearned"),
        )
    }

    private companion object {
        val KEY_SIGNATURE = stringPreferencesKey("signature")
        val KEY_STATS = stringPreferencesKey("stats")
    }
}
